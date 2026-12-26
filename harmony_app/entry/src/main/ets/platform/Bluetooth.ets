import { ART_ID, syncArtwork } from '../core/TpmsArtwork';
import { findVehicleProfile } from '../core/VehicleProfile';
import { currentArtworkKey, readArtwork } from './TpmsCache';
import { GaugeLayout } from '../core/GaugeLayout';
import { syncRefuel, syncCustom, mutateRefuel } from '../core/IntervalSync';
import { bootSettingPacket, GaugeSettings, parseSettings, settingPacket, parseOdometer, odometerPacket } from '../core/Gauge';
import { util } from '@kit.ArkTS';
import { utf8Decode } from '../core/Archive';
import { parseFirmware } from '../core/Gauge';
import { access, ble, constant } from '@kit.ConnectivityKit';
import { abilityAccessCtrl, common } from '@kit.AbilityKit';
import { Row, Snapshot, ScanItem } from '../core/Models';
import { INFO_SERVICE, characteristic } from '../core/Protocol';
import { GaugeTransport, SyncResult, SyncSchedule, synchronize } from '../core/Sync';
import { need } from '../core/Garage';
import { repository } from './Repository';
import { firmwareVerification } from './FirmwareVerification';

export class Bluetooth implements GaugeTransport {
  private client: ble.GattClientDevice | undefined = undefined;
  private sessionContext: common.Context | undefined = undefined;
  private characteristics: ble.BLECharacteristic[] = [];
  private generation: number = 0;
  private lastGattAt: number = 0;
  private schedule: SyncSchedule = new SyncSchedule();
  private scanListener: ((items: ble.ScanResult[]) => void) | undefined = undefined;
  private stopScanWait: (() => void) | undefined = undefined;
  private disconnectWait: ((reason: string) => void) | undefined = undefined;
  private cancelled: boolean = false;
  private occupied: boolean = false;
  private background: boolean = false;
  isBusy(): boolean { return this.occupied; }
  permissionGranted(context: common.Context): boolean {
    try { return abilityAccessCtrl.createAtManager().checkAccessTokenSync(context.applicationInfo.accessTokenId,'ohos.permission.ACCESS_BLUETOOTH') === 0; }
    catch (_) { return false; }
  }
  adapterState(): string {
    try {
      const state = access.getState();
      if (state === access.BluetoothState.STATE_ON || state === access.BluetoothState.STATE_BLE_ON) return '已开启';
      if (state === access.BluetoothState.STATE_OFF) return '已关闭';
      return '状态切换中';
    } catch (_) { return '无法读取'; }
  }
  isConnected(): boolean { return this.client !== undefined && this.characteristics.length > 0; }
  cancelBackground(): void { if (this.background) this.close(); }
  async syncBackground(context: common.Context, address: string): Promise<void> {
    need(!this.occupied, '蓝牙正在使用'); this.occupied = true; this.background = true;
    const timeout = setTimeout(() => this.cancelBackground(), 120000);
    try { await this.connected(context, address, () => {}, async () => { await this.syncConnected(address, () => {}); }, false); }
    finally { clearTimeout(timeout); this.background = false; this.occupied = false; }
  }
  private services: ble.GattService[] = [];
  async permission(context: common.UIAbilityContext): Promise<void> {
    const result = await abilityAccessCtrl.createAtManager().requestPermissionsFromUser(context, ['ohos.permission.ACCESS_BLUETOOTH']);
    if (result.authResults.some((value: number) => value !== 0)) throw new Error('需要蓝牙权限才能连接仪表，可在系统设置中开启');
  }
  async scan(context: common.UIAbilityContext, update: (items: ScanItem[]) => void): Promise<void> {
    this.close(); this.cancelled = false;
    await this.permission(context);
    if (this.cancelled) return;
    const found = new Map<string, ScanItem>();
    this.scanListener = (results: ble.ScanResult[]) => {
      results.forEach((result: ble.ScanResult) => found.set(result.deviceId, {
        address: result.deviceId.toUpperCase(), name: result.deviceName || 'BRZ 仪表', rssi: result.rssi
      }));
      update(Array.from(found.values()).sort((a: ScanItem, b: ScanItem) => b.rssi - a.rssi));
    };
    ble.on('BLEDeviceFind', this.scanListener);
    try {
      ble.startBLEScan([{ serviceUuid: INFO_SERVICE }], { interval: 0, dutyMode: ble.ScanDuty.SCAN_MODE_LOW_LATENCY });
      await new Promise<void>((resolve) => {
        const timer = setTimeout(() => { this.stopScanWait = undefined; resolve(); }, 30000);
        this.stopScanWait = () => { clearTimeout(timer); resolve(); };
      });
    } finally { this.stopScan(); }
  }
  finishScan(): void { this.stopScan(); }
  private stopScan(): void {
    if (this.stopScanWait) { this.stopScanWait(); this.stopScanWait = undefined; }
    if (this.scanListener) {
      try { ble.stopBLEScan(); } catch (_) {}
      try { ble.off('BLEDeviceFind', this.scanListener); } catch (_) {}
      this.scanListener = undefined;
    }
  }
  close(reason: string = '连接已取消'): void {
    this.cancelled = true; this.generation++; this.stopScan();
    if (this.disconnectWait) { this.disconnectWait(reason); this.disconnectWait = undefined; }
    const client = this.client; this.client = undefined; this.characteristics = []; this.services = []; this.sessionContext = undefined;
    if (client) {
      try { client.off('BLEConnectionStateChange'); } catch (_) {}
      try { client.disconnect(); } catch (_) {}
      try { client.close(); } catch (_) {}
    }
  }
  private bounded<T>(operation: Promise<T>, token: number, timeout: number = 25000): Promise<T> {
    return new Promise<T>((resolve, reject) => {
      const timer = setTimeout(() => {
        // A timed-out native operation may still be running. Invalidate the link
        // before optional read handlers can start another operation on it.
        if (token === this.generation) this.close('蓝牙操作超时，请靠近仪表后重试');
        reject(new Error('蓝牙操作超时，请靠近仪表后重试'));
      }, timeout);
      this.disconnectWait = (reason: string) => { clearTimeout(timer); reject(new Error(reason)); };
      operation.then((value: T) => {
        clearTimeout(timer);
        if (token !== this.generation) reject(new Error('连接已取消'));
        else resolve(value);
      }).catch((error: Error) => { clearTimeout(timer); reject(error); });
    }).finally(() => { if (token === this.generation) this.disconnectWait = undefined; });
  }
  async readOta(): Promise<Uint8Array> {
    await this.waitGatt();
    const service = this.services.find((s: ble.GattService) => s.serviceUuid.toLowerCase() === '00001ffb-0000-1000-8000-00805f9b34fb');
    const item = service?.characteristics.find((c: ble.BLECharacteristic) => c.characteristicUuid.toLowerCase() === characteristic(3));
    if (!item || !this.client) throw new Error('仪表不支持 Wi-Fi 升级');
    const result = await this.bounded(this.client.readCharacteristicValue(item), this.generation);
    this.lastGattAt = Date.now();
    return new Uint8Array(result.characteristicValue);
  }
  async startOta(): Promise<void> {
    await this.waitGatt();
    const service = this.services.find((s: ble.GattService) => s.serviceUuid.toLowerCase() === '00001ffb-0000-1000-8000-00805f9b34fb');
    const item = service?.characteristics.find((c: ble.BLECharacteristic) => c.characteristicUuid.toLowerCase() === characteristic(1));
    if (!item || !this.client) throw new Error('仪表不支持 Wi-Fi 升级');
    item.characteristicValue = Uint8Array.of(79, 84, 65, 49, 4).buffer as ArrayBuffer;
    await this.bounded(this.client.writeCharacteristicValue(item, ble.GattWriteType.WRITE), this.generation);
    this.lastGattAt = Date.now();
  }
  has(id: number): boolean { return this.characteristics.some((item: ble.BLECharacteristic) => item.characteristicUuid.toLowerCase() === characteristic(id)); }
  private find(id: number): ble.BLECharacteristic {
    const item = this.characteristics.find((value: ble.BLECharacteristic) => value.characteristicUuid.toLowerCase() === characteristic(id));
    if (!item || !this.client) throw new Error('仪表连接不可用或缺少必要特征');
    return item;
  }
  readable(id: number): boolean { return this.has(id) && this.find(id).properties?.read === true; }
  private async waitGatt(): Promise<void> {
    const token = this.generation;
    const remaining = this.lastGattAt + 400 - Date.now();
    if (remaining > 0) await new Promise<void>((resolve) => setTimeout(resolve,remaining));
    need(token === this.generation && !this.cancelled, '连接已取消');
  }
  async read(id: number): Promise<Uint8Array> {
    await this.waitGatt();
    const item = this.find(id); const client = this.client!;
    const result = await this.bounded(client.readCharacteristicValue(item), this.generation, 12000);
    this.lastGattAt = Date.now();
    return new Uint8Array(result.characteristicValue);
  }
  async write(id: number, bytes: Uint8Array): Promise<void> {
    // DATA has one in-flight write with an ATT acknowledgement per packet.
    if (id !== ART_ID || bytes[0] !== 2) await this.waitGatt();
    const item = this.find(id); const client = this.client!;
    item.characteristicValue = bytes.slice().buffer as ArrayBuffer;
    await this.bounded(client.writeCharacteristicValue(item, ble.GattWriteType.WRITE), this.generation, 12000);
    this.lastGattAt = Date.now();
  }
  requestHistory(): void {
    this.schedule.clockAt = 0;
    this.schedule.historyAt = 0;
    this.schedule.checkedRefuel = false;
    this.schedule.checkedInfo = false;
    this.schedule.attemptedProfile = null;
  }
  async syncCustomBaseline(address: string): Promise<string> {
    const generation = repository.customGeneration(address);
    if (!generation || generation === this.schedule.customGeneration) return '';
    this.schedule.customGeneration = generation;
    return syncCustom(address, this, repository);
  }
  async syncConnected(address: string, progress: (message: string) => void): Promise<SyncResult> {
    const schedule = this.schedule, previousClock = schedule.clockAt;
    const previousHistory = schedule.historyAt;
    const result = await synchronize(address, this, repository, progress, schedule, repository.vehicle());
    if (result.vehicle) await repository.cacheVehicle(result.vehicle);
    if (previousClock !== schedule.clockAt) {
      await repository.cacheDevice(address,{time_at:schedule.clockAt,time_verified:result.clockVerified});
    }
    if (this.has(11) && this.has(12) && this.has(13) && !repository.pendingRefuel(address) &&
      (!schedule.checkedRefuel || repository.showSinceRefuel(address))) {
      progress('正在同步加油区间');
      schedule.checkedRefuel = true;
      try { await syncRefuel(address, this, repository, repository); }
      catch (error) { result.warning += ' 加油历史保留原记录：' + (error as Error).message; }
    }
    if (!schedule.checkedInfo) {
      schedule.checkedInfo = true;
      try { await this.cacheGaugeInfo(address); }
      catch (_) { result.warning+=' 仪表设置或固件信息读取失败，已保存的历史与车辆数据不受影响。'; }
    } else if ([1,2,3,4].some((command: number) => repository.displayValue(address, command) !== undefined) &&
      this.has(this.settingsId())) {
      try { await this.syncDisplay(address, parseSettings(await this.readSettingsCached(address))); }
      catch (_) { result.warning += ' 显示设置等待仪表回读确认。'; }
    }
    if (result.vehicle && !repository.customGeneration(address)) await repository.ensureCustom(address, result.vehicle);
    try { const warning = await this.syncCustomBaseline(address); if (warning) result.warning += ' ' + warning; }
    catch (_) { result.warning += ' 自定义起点已在手机保存，等待下次连接确认。'; }
    const pendingNode = repository.pendingRefuel(address);
    if (pendingNode && (!pendingNode.issued || previousHistory !== schedule.historyAt)) {
      try { await mutateRefuel(address, this, repository, pendingNode.id === 0 ? 2 : pendingNode.discard ? 5 : 3, pendingNode.id); }
      catch (error) { result.warning += ' 加油区间操作等待确认：' + (error as Error).message; }
    }

    const pendingProfile=repository.pendingProfile();
    if (pendingProfile === null) schedule.attemptedProfile = null;
    else if (pendingProfile !== schedule.attemptedProfile && this.has(9) && this.has(this.settingsId())) {
      schedule.attemptedProfile = pendingProfile;
      try {
        await this.write(9,settingPacket(pendingProfile,true));
        await new Promise<void>((resolve)=>setTimeout(resolve,350));
        need(parseSettings(await this.readSettingsCached(address)).profile === pendingProfile, '车型回读不一致');
        await repository.confirmSetting(address, 'profile', pendingProfile);
        schedule.attemptedProfile = null;
      } catch (_) { result.warning += ' 车型设置等待确认，请手动同步或下次连接再试。'; }
    }
    if (this.has(10)) {
      try { await this.syncOdometer(address); }
      catch (error) { result.warning += ' 里程设置等待回读：' + (error as Error).message; }
    } else if (repository.pendingDisplay() !== null || repository.pendingMileage() !== null) {
      result.warning += ' 里程设置已保存在手机，请升级仪表固件后再同步。';
    }
    if (this.has(ART_ID)) {
      try { await this.syncCar(address); }
      catch (_) { /* Optional art can retry without invalidating saved history. */ }
    }
    return result;
  }
  private checkedArt: string = '';
  private async syncCar(address: string): Promise<void> {
    const context = this.sessionContext, token = this.generation;
    if (!context || repository.binding() !== address || repository.pendingProfile() !== null ||
      !GaugeLayout.decode(repository.cachedLayout(address))?.tpms) return;
    const model = findVehicleProfile(repository.selectedProfile())?.body;
    if (!model) return;
    const key = currentArtworkKey(context,model);
    if (key === this.checkedArt) return;
    const encoded = readArtwork(context,model,key);
    if (!encoded) return;
    this.checkedArt = '';
    const pixels = new util.Base64Helper().decodeSync(encoded);
    const ok = await syncArtwork(this, model, pixels, () => {
      try { this.client?.setBLEMtuSize(247); } catch (_) {}
    }, () => token === this.generation && !this.cancelled && repository.pendingProfile() === null);
    if (ok && token === this.generation) this.checkedArt = key;
  }
  private odometerGeneration: number = -1;
  private async syncOdometer(address: string): Promise<void> {
    // Commands 1 (display) and 2 (calibration) are independent on the gauge.
    const generation = this.generation, display = repository.pendingDisplay();
    if (display !== null) {
      await this.write(10, odometerPacket(display));
      await new Promise<void>((resolve) => setTimeout(resolve, 350));
      const observed = parseOdometer(await this.read(10));
      need(observed.enabled === display, '里程显示回读不一致，待下次重试');
      await repository.confirmSetting(address, 'display', display);
      this.odometerGeneration = generation;
    }
    const mileage = repository.pendingMileage();
    if (mileage !== null) {
      await this.write(10, odometerPacket(false, mileage));
      await new Promise<void>((resolve) => setTimeout(resolve, 350));
      const observed = parseOdometer(await this.read(10));
      need(observed.calibrated && Math.abs(observed.metres - mileage) <= 100, '里程校准回读不一致，待下次重试');
      await repository.confirmSetting(address, 'mileage', mileage);
      await repository.adoptOdometerDisplay(address, observed.enabled);
      this.odometerGeneration = generation;
    } else if (this.odometerGeneration !== generation) {
      const observed = parseOdometer(await this.read(10));
      await repository.adoptOdometerDisplay(address, observed.enabled);
      this.odometerGeneration = generation;
    }
  }
  settingsId(): number { return this.has(18) ? 18 : 7; }
  private async syncDisplay(address: string, settings: GaugeSettings): Promise<void> {
    const id = this.has(17) ? 17 : this.has(16) ? 16 : 0;
    for (const command of [1,3,4,2]) {
      const pending = repository.displayValue(address,command);
      if (command === 4 && id) {
        const layout = pending === undefined ? null : GaugeLayout.decode(pending);
        const expected = layout?.packet(id === 16);
        if (layout?.tpms && !(settings.flags & 64)) continue;
        if (layout && (layout.fourSlots && !(settings.flags & 8) || layout.threeGps && !(settings.flags & 32))) continue;
        if (pending !== undefined && !expected) continue;
        if (expected) {
          if (id === 16) await this.write(id, expected);
          else for (let i=0;i<8;i++) {
            const chunk = new Uint8Array(18);
            chunk.set([2,i]); chunk.set(expected.slice(16*i,16*i+16),2);
            await this.write(id,chunk);
          }
        }
        const bytes = await this.read(id);
        const actual = GaugeLayout.parse(bytes);
        if (!actual || expected && !expected.every((v: number,i: number) => bytes[i] === v)) throw new Error('等待仪表确认页面编排');
        await repository.confirmDisplay(address,command,pending,actual.encode());
      } else if (command !== 4 && pending !== undefined && this.has(8)) {
        const value = Number(pending);
        if (command !== 1 && settings.defaultOrientation === null) continue;
        if (command === 2 && value === GaugeLayout.TPMS_PAGE && !(settings.flags & 64)) continue;
        if (command === 2 && value > 8 && (!(settings.flags & 16) || value !== 85 && repository.displayValue(address,4) !== undefined)) continue;
        await this.write(8,command === 1 ? settingPacket(value) : bootSettingPacket(command,value));
        let confirmed = false;
        for (let i=0;i<4 && !confirmed;i++) {
          await new Promise<void>((resolve) => setTimeout(resolve,300));
          const actual = parseSettings(await this.readSettingsCached(address));
          confirmed = value === (command === 1 ? actual.brightness : command === 2 ? actual.defaultPage : actual.defaultOrientation);
        }
        if (!confirmed) throw new Error('等待仪表确认显示设置');
        await repository.confirmDisplay(address,command,pending);
      }
    }
  }
  async readSettingsCached(address:string):Promise<Uint8Array>{
    const bytes=await this.read(this.settingsId());parseSettings(bytes);
    await repository.cacheDevice(address,{gauge_settings_data:new util.Base64Helper().encodeToStringSync(bytes),gauge_settings_at:Date.now()});
    return bytes;
  }
  async cacheGaugeInfo(address:string):Promise<void>{
    try {
      if(this.has(this.settingsId())) await this.syncDisplay(address,parseSettings(await this.readSettingsCached(address)));
    } finally { if(this.has(1)) await this.readFirmwareVersion(address); }
  }
  async readFirmwareVersion(address:string):Promise<string>{
    const text=utf8Decode(await this.read(1)),info=parseFirmware(text);
    if (this.sessionContext) await firmwareVerification.observe(this.sessionContext, address, info.version);
    await repository.cacheDevice(address,{firmware_version:info.version,firmware_build:info.build||null,firmware_project:info.project,
      firmware_board:info.board,firmware_variant:info.variant,firmware_lcd:info.lcd,firmware_screen_w:info.w,firmware_screen_h:info.h,
      firmware_bpp:info.bpp,firmware_flash_mb:info.flash,firmware_ota_slots:info.slots,firmware_at:Date.now()});
    return info.version;
  }
  async sync(context: common.UIAbilityContext, address: string, progress: (message: string) => void): Promise<SyncResult> {
    return this.session(context, address, progress, async () => this.syncConnected(address, progress));
  }
  async session<T>(context: common.UIAbilityContext, address: string, progress: (message: string) => void, action: () => Promise<T>): Promise<T> {
    if (this.occupied) throw new Error('蓝牙任务正在结束，请稍后重试');
    this.occupied = true; try { return await this.connected(context, address, progress, action); } finally { this.occupied = false; }
  }
  private async connected<T>(context: common.Context, address: string, progress: (message: string) => void, action: () => Promise<T>, prompt: boolean = true): Promise<T> {
    this.close(); this.cancelled = false;
    if (prompt) await this.permission(context as common.UIAbilityContext);
    else need(abilityAccessCtrl.createAtManager().checkAccessTokenSync(context.applicationInfo.accessTokenId, 'ohos.permission.ACCESS_BLUETOOTH') === 0, '蓝牙权限未授权');
    if (this.cancelled) throw new Error('连接已取消');
    const token = this.generation;
    const client = ble.createGattClientDevice(address === repository.binding() ? repository.radioAddress() : address); this.client = client;
    try {
      progress('正在连接 ' + address);
      await this.bounded(new Promise<void>((resolve, reject) => {
        client.on('BLEConnectionStateChange', (event: ble.BLEConnectionChangeState) => {
          if (client !== this.client || token !== this.generation) return;
          if (event.state === constant.ProfileConnectionState.STATE_CONNECTED) resolve();
          if (event.state === constant.ProfileConnectionState.STATE_DISCONNECTED) {
            const reason = '仪表已断开，请检查是否被其他手机占用';
            reject(new Error(reason)); this.close(reason);
          }
        });
        client.connect();
      }), token);
      const services = await this.bounded(client.getServices(), token);
      this.services = services;
      const info = services.find((service: ble.GattService) => service.serviceUuid.toLowerCase() === INFO_SERVICE);
      if (!info) throw new Error('该设备不是兼容的 BRZ 仪表');
      this.characteristics = info.characteristics;
      need(this.has(2),'仪表授时特征未发现，请重新连接');
      this.lastGattAt = 0;
      this.schedule = new SyncSchedule();
      this.checkedArt = '';
      this.sessionContext = context;
      // GATT long reads are supported by the gauge. Do not block on optional MTU negotiation.
      return await action();
    } finally { this.close(); }
  }
}
export const bluetooth = new Bluetooth();
