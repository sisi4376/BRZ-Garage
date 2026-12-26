import { common } from '@kit.AbilityKit';
import { http } from '@kit.NetworkKit';
import { utf8Decode } from '../core/Archive';
import { FirmwareInfo, parseFirmware, sameHardware, compareVersion } from '../core/Gauge';
import { need } from '../core/Garage';
import { DeviceState } from '../core/Models';
import { repository } from './Repository';
import { bluetooth } from './Bluetooth';
import { firmwareVerification } from './FirmwareVerification';
interface FileInfo { path: string; size: number; sha256: string; }
interface FirmwareFiles { firmware: FileInfo; }
interface PackageManifest { files: FirmwareFiles; }
export interface CatalogEntry { id: string; label: string; manifest: string; rollback: boolean; }
interface Catalog { packages: CatalogEntry[]; }
interface WifiInfo { state: string; message: string; ssid: string; password: string; ip: string; token: string; port: number; }
interface UploadStatus { state: string; received: number; expected: number; }
interface UploadReply { ok: boolean; nextOffset: number; }

export class GaugeWifi {
  wifi: WifiInfo | null = null;
  remote: FirmwareInfo | null = null;
  protected cancelled: boolean = false;
  protected generation: number = 0;
  protected address: string = '';
  private request: http.HttpRequest | null = null;
  protected async requestHotspot(context: common.UIAbilityContext, address: string, progress: (s: string) => void,
    assess: (info: FirmwareInfo) => void, started: (token: number) => Promise<string>): Promise<string> {
    this.wifi = null;
    this.cancelled = false; this.address = address; const token = ++this.generation;
    return bluetooth.session(context, address, progress, async () => {
      this.remote = parseFirmware(utf8Decode(await bluetooth.read(1))); assess(this.remote!);
      need(token === this.generation, '准备已取消');
      await bluetooth.startOta();
      need(token === this.generation, '准备已取消');
      return started(token);
    });
  }
  protected acceptWifi(wifi: WifiInfo): void {
    need(wifi.ip === '192.168.4.1' && wifi.port >= 1 && wifi.port <= 65535 && /^OBD-Gauge-OTA-/.test(wifi.ssid) && wifi.password.length >= 8 && !!wifi.token, '仪表热点信息无效'); this.wifi = wifi;
  }
  protected async discover(expectedSsid: string = ''): Promise<void> {
    const info = JSON.parse(await this.call('/ota/discover')) as WifiInfo;
    need(!expectedSsid || info.ssid === expectedSsid, '请连接已绑定仪表对应的热点');
    this.acceptWifi(info);
  }
  protected async call(path: string, post: boolean = false, data?: ArrayBuffer, headers: Record<string, string> = {}, timeout: number = 45000): Promise<string> {
    need(!this.cancelled || path === '/ota/cancel', '上传已取消');
    const token = this.generation;
    const request = http.createHttp(); this.request = request;
    const base = this.wifi ? 'http://' + this.wifi.ip + ':' + this.wifi.port : 'http://192.168.4.1';
    try {
      const reply = await request.request(base + path, { method: post ? http.RequestMethod.POST : http.RequestMethod.GET,
        header: headers, extraData: data, expectDataType: http.HttpDataType.STRING, connectTimeout: 12000, readTimeout: timeout, usingCache: false });
      need(token === this.generation, '上传已取消');
      need(reply.responseCode === 200, '仪表 HTTP 错误 ' + reply.responseCode); return reply.result as string;
    } finally { if (this.request === request) { this.request = null; request.destroy(); } }
  }
  reset(): void {
    this.generation++; this.cancelled = true;
    const request = this.request; this.request = null;
    this.wifi = null; this.remote = null;
    this.address = '';
    if (request) { try { request.destroy(); } catch (_) {} }
  }
  async cancel(): Promise<void> {
    this.generation++; this.cancelled = true;
    const request = this.request; this.request = null;
    if (request) { try { request.destroy(); } catch (_) {} }
    if (this.wifi) {
      const wifi = this.wifi;
      try { await this.call('/ota/cancel', true, new ArrayBuffer(0), { 'X-OTA-Token': wifi.token }); }
      finally { if (this.wifi === wifi) this.wifi = null; }
    }
  }
}

export class Firmware extends GaugeWifi {
  private latest: FirmwareInfo | null = null;
  selected: CatalogEntry | null = null;
  target: FirmwareInfo | null = null;
  private file: FileInfo | null = null;
  private bytes: Uint8Array = new Uint8Array(0);
  async catalog(context: common.UIAbilityContext): Promise<CatalogEntry[]> {
    const text = utf8Decode(await context.resourceManager.getRawFileContent('firmware/catalog.json'));
    const entries = (JSON.parse(text) as Catalog).packages;
    const entry = entries.find((value: CatalogEntry) => !value.rollback);
    this.latest = null;
    if (entry) {
      try { this.latest = parseFirmware(utf8Decode(await context.resourceManager.getRawFileContent(entry.manifest))); }
      catch (_) { /* Other packages can still be selected if this manifest is unavailable. */ }
    }
    return entries;
  }
  assessment(device: DeviceState | undefined): string {
    const latest = this.latest;
    if (!latest) return '内置固件清单不可用';
    const title = 'App 内置 v' + latest.version + ' · ';
    if (!device || !device.firmware_version || !device.firmware_board) return title + '请连接仪表读取版本';
    const info: FirmwareInfo = { version:String(device.firmware_version),project:String(device.firmware_project),
      board:String(device.firmware_board),variant:String(device.firmware_variant),lcd:String(device.firmware_lcd),
      w:Number(device.firmware_screen_w),h:Number(device.firmware_screen_h),bpp:Number(device.firmware_bpp),
      flash:Number(device.firmware_flash_mb),slots:Number(device.firmware_ota_slots) };
    if (!sameHardware(info,latest)) return title + '已记录的仪表硬件或分区与固件不匹配';
    const delta = compareVersion(latest.version,info.version);
    return title + (delta > 0 ? '发现新固件' : delta === 0 ? '仪表已是当前版本' : '仪表版本高于内置固件');
  }
  async select(context: common.UIAbilityContext, entry: CatalogEntry): Promise<string> {
    this.reset();
    const token = this.generation;
    const text = utf8Decode(await context.resourceManager.getRawFileContent(entry.manifest));
    const manifest = JSON.parse(text) as PackageManifest, info = manifest.files.firmware;
    const path = entry.manifest.substring(0, entry.manifest.lastIndexOf('/') + 1) + info.path;
    need(!info.path.includes('..') && info.size > 0 && info.size <= 0x300000, '固件清单大小或路径无效');
    const bytes = await context.resourceManager.getRawFileContent(path);
    need(bytes.length === info.size && bytes[0] === 0xe9 && await repository.archive.sha256(bytes) === info.sha256.toLowerCase(), '固件长度或 SHA-256 校验失败');
    need(token === this.generation, '已取消选择固件');
    this.target = parseFirmware(text); this.file = info; this.bytes = bytes; this.selected = entry;
    return entry.label + ' · v' + this.target.version + ' · ' + bytes.length + ' 字节 · SHA-256 校验通过';
  }
  async prepare(context: common.UIAbilityContext, address: string, progress: (s: string) => void): Promise<string> {
    need(this.selected !== null, '请先选择固件');
    return this.requestHotspot(context, address, progress, (info: FirmwareInfo) => this.assess(info), async (token: number) => {
      for (let i = 0; i < 8; i++) {
        await new Promise<void>((resolve) => setTimeout(resolve, 600));
        const info = JSON.parse(utf8Decode(await bluetooth.readOta()).replace(/\0+$/, '')) as WifiInfo;
        need(token === this.generation, '准备已取消');
        if (info.state.includes('error') && info.message === 'trip checkpoint failed') {
          throw new Error('仪表未确认行程保存，已取消更新。请保持供电，待同步完成后重试。');
        }
        if (info.state === 'wifi-ready') { this.acceptWifi(info); return '请到系统 Wi-Fi 连接 ' + info.ssid + '，密码 ' + info.password + '。返回后点击上传。'; }
      } throw new Error('热点尚未就绪；若已出现 OBD-Gauge-OTA 热点，可连接后恢复会话');
    });
  }
  private assess(remote: FirmwareInfo): void {
    need(!!this.target && !!this.selected && sameHardware(remote, this.target!), '硬件、屏幕或分区不匹配，禁止刷写');
    const delta = compareVersion(this.target!.version, remote.version);
    need(this.selected!.rollback ? delta < 0 : delta > 0, this.selected!.rollback ? '回滚包必须低于当前版本' : '当前已是相同或更高版本');
  }
  async recover(): Promise<string> {
    need(this.selected !== null, '请先选择固件');
    this.cancelled = false; this.generation++; this.wifi = null; this.address = repository.binding();
    await this.discover();
    return '已恢复更新会话：' + this.wifi!.ssid;
  }
  async verification(context: common.Context): Promise<string> {
    return firmwareVerification.describe(context,repository.binding());
  }
  async upload(progress: (s: string) => void, context: common.Context, percent?: (value: number) => void): Promise<boolean> {
    need(this.wifi !== null && this.file !== null && this.selected !== null, '请先选择固件并连接仪表热点');
    this.cancelled = false; const token = ++this.generation;
    this.assess(parseFirmware(await this.call('/ota/info')));
    const headers: Record<string, string> = { 'Content-Type': 'application/octet-stream', 'X-OTA-Token': this.wifi!.token,
      'X-OTA-SHA256': this.file!.sha256, 'X-OTA-Size': String(this.bytes.length) };
    let offset = await this.resume(); let failures = 0;
    while (offset < this.bytes.length) {
      need(!this.cancelled && token === this.generation, '上传已取消'); const end = Math.min(offset + 16384 - offset % 16384, this.bytes.length);
      try {
        headers['X-Offset'] = String(offset); headers['X-Last'] = end === this.bytes.length ? '1' : '0';
        const reply = JSON.parse(await this.call('/ota/firmware', true, this.bytes.slice(offset, end).buffer as ArrayBuffer, headers)) as UploadReply;
        need(reply.ok === true, '仪表没有确认接收固件');
        const next = end === this.bytes.length ? end : reply.nextOffset;
        need(Number.isInteger(next) && next > offset && next <= end, '仪表确认偏移异常'); offset = next; failures = 0;
        const value = Math.floor(offset / this.bytes.length * 100);
        if (percent) percent(value);
        progress('固件上传 ' + value + '%');
      } catch (error) {
        if (this.cancelled || token !== this.generation || ++failures > 3) throw error as Error;
        progress('连接中断，正在检查续传位置'); await new Promise<void>((resolve) => setTimeout(resolve, 1500));
        need(token === this.generation, '上传已取消'); offset = await this.resume();
      }
    }
    need(!this.cancelled && token === this.generation, '上传已取消');
    this.wifi = null;
    const target = this.target!.version;
    try {
      await firmwareVerification.submitted(context,this.address,target);
      progress(this.address ? '固件 v' + target + ' 已提交，等待重新连接仪表核对版本' : '固件已提交，请绑定仪表并核对版本 v' + target);
      return !!this.address;
    } catch (_) { progress('固件已提交，未能保存验证状态，请手动核对版本 v' + target); return false; }
  }
  private async resume(): Promise<number> {
    const status = JSON.parse(await this.call('/ota/status', false, undefined, { 'X-OTA-Token': this.wifi!.token })) as UploadStatus;
    need(Number.isInteger(status.received) && status.received >= 0 && status.received <= this.bytes.length &&
      (status.expected === 0 || status.expected === this.bytes.length) && !(status.state === 'error' && (status.received !== 0 || status.expected !== 0)), '续传状态与固件不一致');
    need(status.received < this.bytes.length || status.state === 'done', '仪表尚未确认安装，请等待重启后核对版本');
    return status.received;
  }
  reset(): void {
    super.reset();
    this.selected = null; this.target = null; this.file = null; this.bytes = new Uint8Array(0);
  }
}
export const firmware = new Firmware();
