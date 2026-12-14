import { common } from '@kit.AbilityKit';
import { BOOT_HEADER, BootClip, encodeBootClip } from '../core/BootClip';
import { need } from '../core/Garage';
import { FirmwareInfo, parseFirmware, sameHardware } from '../core/Gauge';
import { GaugeWifi } from './Firmware';
import { repository } from './Repository';

interface BootReply { ok: boolean; installed?: boolean; nextOffset?: number; }

function requireOverlay(info: FirmwareInfo): void {
  need(info.bootOverlay === 1 && typeof info.bootId === 'string' && /^[0-9A-F]{12}$/.test(info.bootId),
    '仪表暂不支持开机动画自定义，请先安装支持此功能的固件');
}

// The gauge releases BLE after the OTA control write. Discover only on the
// hotspot whose full SoftAP ID matches the manifest read over the bound BLE link.
export class BootUpload extends GaugeWifi {
  private payload: Uint8Array | null = null;
  private hash: string = '';

  private expectedSsid(): string {
    return 'OBD-Gauge-OTA-' + this.remote!.bootId!.slice(-4);
  }

  async prepare(context: common.UIAbilityContext, address: string, clip: BootClip | null,
    progress: (message: string) => void): Promise<string> {
    this.reset();
    const token = this.generation;
    if (clip) {
      this.payload = encodeBootClip(clip);
      this.hash = await repository.archive.sha256(this.payload);
    }
    need(token === this.generation && !!address && address === repository.binding(), '请先绑定目标仪表');
    return this.requestHotspot(context, address, progress, requireOverlay,
      async () => '热点  ' + this.expectedSsid() + '\n密码  88888888');
  }

  private async verifyGauge(): Promise<void> {
    need(!this.cancelled && !!this.remote && this.address === repository.binding(), '请重新连接已绑定的仪表');
    this.wifi = null;
    const info = parseFirmware(await this.call('/ota/info'));
    requireOverlay(info);
    need(this.remote!.bootId === info.bootId && this.remote!.version === info.version &&
      sameHardware(this.remote!, info), '连接的热点与蓝牙仪表不符');
    await this.discover(this.expectedSsid());
    need(this.address === repository.binding(), '仪表已切换，请重新连接');
  }

  private async install(path: string, data: ArrayBuffer, headers: Record<string, string>): Promise<void> {
    try {
      const reply = JSON.parse(await this.call(path, true, data, headers, 90000)) as BootReply;
      need(reply.ok === true && reply.installed === true, '未确认写入');
    } catch (_) {
      throw new Error('未收到仪表写入确认，请查看仪表重启后的画面再重试');
    } finally {
      // A missing final reply is ambiguous. Never replay a possible flash commit.
      this.reset();
    }
  }

  async upload(progress: (percent: number) => void): Promise<void> {
    const token = this.generation;
    await this.verifyGauge();
    need(token === this.generation, '上传已取消');
    const headers: Record<string, string> = { 'X-OTA-Token':this.wifi!.token, 'Content-Type':'application/octet-stream' };
    const bytes = this.payload;
    if (!bytes) {
      return this.install('/ota/bootmedia/default', new ArrayBuffer(0), headers);
    }
    headers['X-OTA-Manifest-Size'] = String(BOOT_HEADER);
    headers['X-OTA-SHA256'] = this.hash;
    headers['X-OTA-Size'] = String(bytes.length);
    for (let offset = 0; offset < bytes.length; offset += 16384) {
      need(token === this.generation && this.address === repository.binding(), '上传已取消或仪表已切换');
      const end = Math.min(offset + 16384, bytes.length);
      const data = bytes.slice(offset, end).buffer as ArrayBuffer;
      headers['X-Offset'] = String(offset);
      headers['X-Last'] = end === bytes.length ? '1' : '0';
      if (end === bytes.length) return this.install('/ota/bootmedia', data, headers);
      const reply = JSON.parse(await this.call('/ota/bootmedia', true, data, headers)) as BootReply;
      need(reply.ok === true && reply.nextOffset === end, '仪表确认的接收位置不符，请重试');
      progress(Math.floor(end * 100 / bytes.length));
    }
  }

  reset(): void {
    super.reset();
    this.payload = null;
    this.hash = '';
  }

  async cancel(): Promise<void> {
    try {
      if (this.remote) {
        await this.verifyGauge();
        await super.cancel();
      }
    } finally { this.reset(); }
  }
}
