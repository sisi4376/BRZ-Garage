import { common } from '@kit.AbilityKit';
import { preferences } from '@kit.ArkData';

interface Installation {
  target: string;
  actual: string;
}

// The upload acknowledgement only confirms receipt. Only a fresh BLE read from
// this gauge may complete the check, never a cached or imported device snapshot.
class FirmwareVerification {
  private async load(context: common.Context, address: string): Promise<Installation | null> {
    if (!address) return null;
    const store = await preferences.getPreferences(context,{name:'gauge-firmware-verification'});
    const raw = await store.get(address,'');
    if (typeof raw !== 'string' || !raw) return null;
    const value = JSON.parse(raw) as Installation;
    return value.target && typeof value.actual === 'string' ? value : null;
  }
  private async save(context: common.Context, address: string, value: Installation): Promise<void> {
    const store = await preferences.getPreferences(context,{name:'gauge-firmware-verification'});
    await store.put(address,JSON.stringify(value)); await store.flush();
  }
  async submitted(context: common.Context, address: string, target: string): Promise<void> {
    if (address) await this.save(context,address,{target,actual:''});
  }
  async observe(context: common.Context, address: string, actual: string): Promise<void> {
    try {
      const value = await this.load(context,address);
      if (value && !value.actual && actual) await this.save(context,address,{target:value.target,actual});
    } catch (_) { /* A failed status update must not block trip synchronisation. */ }
  }
  async describe(context: common.Context, address: string): Promise<string> {
    const value = await this.load(context,address);
    if (!value) return '';
    if (!value.actual) return '固件 v' + value.target + ' 已提交，等待重新连接仪表核对版本';
    if (value.actual === value.target) return '更新完成 · 仪表已回读确认 v' + value.actual;
    return '固件未生效或已回滚 · 目标 v' + value.target + '，仪表回读 v' + value.actual;
  }
}

export const firmwareVerification = new FirmwareVerification();
