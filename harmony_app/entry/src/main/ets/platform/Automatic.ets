import { drivingNotifications } from './DrivingNotifications';
import { common, wantAgent } from '@kit.AbilityKit';
import { backgroundTaskManager } from '@kit.BackgroundTasksKit';
import { bluetooth } from './Bluetooth';
import { repository } from './Repository';

interface ConnectedAction {
  address: string;
  run: () => Promise<void>;
  reject: (reason: Error) => void;
}

export class Automatic {
  running: boolean = false;
  suspended: boolean = false;
  foreground: boolean = true;
  backgroundHeld: boolean = false;
  status: string = '';
  private job: Promise<void> | null = null;
  private wake: (() => void) | null = null;
  private pending: ConnectedAction | null = null;
  // The loop owns GATT. A UI request can wake it but never preempt another read
  // or follow the connection onto a new gauge after a disconnect.
  onLink(address: string, action: () => Promise<void>): Promise<void> {
    return new Promise<void>((resolve, reject) => {
      if (!this.running || this.suspended || !bluetooth.isConnected() || repository.binding() !== address || this.pending) {
        reject(new Error('仪表未连接或操作正在进行，请稍后重试'));
        return;
      }
      this.pending = {
        address, reject,
        run: async () => {
          try { await action(); resolve(); } catch (error) { reject(error as Error); }
        }
      };
      if (this.wake) this.wake();
    });
  }
  syncNow(context: common.UIAbilityContext): void {
    if (this.running) {
      if (this.wake) {
        if (bluetooth.isConnected()) bluetooth.requestHistory();
        this.wake();
      }
    } else this.start(context);
  }
  private async pause(ms: number): Promise<void> {
    await new Promise<void>((resolve) => { const timer = setTimeout(() => { this.wake = null; resolve(); }, ms);
      this.wake = () => { clearTimeout(timer); this.wake = null; resolve(); }; });
  }
  async stop(): Promise<void> { this.running = false; if (this.wake) this.wake(); bluetooth.close(); if (this.job) await this.job; await drivingNotifications.clear(); }
  start(context: common.UIAbilityContext): void {
    if (this.suspended) return;
    if (this.job && !this.running) { this.job.then(() => { if (this.foreground) this.start(context); }); return; }
    if (this.running || !repository.automatic() || !repository.binding() || !repository.consent()) return;
    this.running = true;
    this.job = this.loop(context).finally(() => { this.running = false; this.job = null; });
  }
  private async loop(context: common.UIAbilityContext): Promise<void> {
    let failures = 0;
    while (this.running) {
      try {
        await bluetooth.session(context, repository.binding(), (s: string) => this.status = s, async () => {

          try {
            const agent = await wantAgent.getWantAgent({ wants: [{ bundleName: 'com.brz.gauge.garage', abilityName: 'EntryAbility' }],
              actionType: wantAgent.OperationType.START_ABILITY, requestCode: 1, actionFlags: [wantAgent.WantAgentFlags.UPDATE_PRESENT_FLAG] });
            await backgroundTaskManager.startBackgroundRunning(context, backgroundTaskManager.BackgroundMode.BLUETOOTH_INTERACTION, agent);
            this.backgroundHeld = true;
          } catch (_) { this.status = '系统未允许后台运行，保持前台可继续同步'; }
          while (this.running) {
            if (!bluetooth.isConnected()) throw new Error('仪表已断开');
            const pending = this.pending;
            if (pending) {
              if (pending.address !== repository.binding()) throw new Error('已切换仪表');
              this.pending = null;
              await pending.run();
            } else {
              const result = await bluetooth.syncConnected(repository.binding(), (s: string) => this.status = s);
              failures = 0;
              this.status = result.warning || '已连接 · 自动授时与行程同步正常';
            }
            if (!this.running) break;
            if (!bluetooth.isConnected()) throw new Error('仪表已断开');
            await drivingNotifications.update(context,true);
            if (this.running && !this.pending) await this.pause(this.foreground ? 15000 : 30000);
          }
        });
      } catch (error) { this.status = '连接中断：' + (error as Error).message; failures++; }
      finally {
        if (this.pending) {
          this.pending.reject(new Error('仪表已断开，未执行操作'));
          this.pending = null;
        }
        if (this.backgroundHeld) { try { await backgroundTaskManager.stopBackgroundRunning(context); } catch (_) {} this.backgroundHeld = false; }
      }
      if (this.running) await drivingNotifications.update(context,false);
      if (!this.running || !this.foreground && failures >= 3) break;
      this.status += ' · 等待重连'; await this.pause(this.foreground ? 10000 : 3000);
    }
  }
}
export const automatic = new Automatic();
