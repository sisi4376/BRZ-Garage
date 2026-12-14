import { notificationManager } from '@kit.NotificationKit';
import { common, wantAgent } from '@kit.AbilityKit';
import { preferences } from '@kit.ArkData';
import { repository } from './Repository';
import { effectiveFuel, rangeKm, pref, mileage } from '../core/Garage';
import { drivingHistory } from '../core/CurrentDriving';
import { Row } from '../core/Models';
import { isLowFuel } from '../core/Ui';

class DrivingNotifications {
  private last: string = '';
  private lastPublished: number = 0;
  private parkingVisible: boolean = false;
  async waitingEnabled(context: common.Context): Promise<boolean> {
    const store = await preferences.getPreferences(context,{name:'gauge-notifications'});
    return await store.get('waiting-enabled',true) !== false;
  }
  async setWaitingEnabled(context: common.Context, value: boolean): Promise<void> {
    const store = await preferences.getPreferences(context,{name:'gauge-notifications'});
    await store.put('waiting-enabled',value); await store.flush();
    if (!value && this.parkingVisible) await this.clear();
  }
  async clear(): Promise<void> {
    this.last = ''; this.parkingVisible = false;
    try { await notificationManager.cancel(86); } catch (_) {}
  }
  async update(context: common.Context, connected: boolean): Promise<void> {
    try {
      if (!repository.automatic() || !repository.consent() || !repository.binding()) { await this.clear(); return; }
      if (!connected && !await this.waitingEnabled(context)) { if (this.last) await this.clear(); return; }
      const device = repository.binding(), s = repository.snapshot(), v = repository.vehicle();
      const fuel = effectiveFuel(s,v);
      // Re-arm after refuelling even when the system has notifications disabled.
      if (connected && v && fuel !== null && !isLowFuel(fuel)) {
        const store = await preferences.getPreferences(context,{name:'gauge-notifications'});
        if (await store.get(device,false) === true) {
          await store.put(device,false); await store.flush();
          try { await notificationManager.cancel(87); } catch (_) {}
        }
      }
      if (!await notificationManager.isNotificationEnabled()) { this.last = ''; return; }
      const agent = await wantAgent.getWantAgent({wants:[{bundleName:'com.brz.gauge.garage',abilityName:'EntryAbility'}],
        actionType:wantAgent.OperationType.START_ABILITY,requestCode:86,actionFlags:[wantAgent.WantAgentFlags.UPDATE_PRESENT_FLAG]});
      if (connected && v && fuel !== null && isLowFuel(fuel)) {
        try {
          const store = await preferences.getPreferences(context,{name:'gauge-notifications'});
          if (await store.get(device,false) !== true) {
            await notificationManager.publish({id:87,slotType:1,wantAgent:agent,
              content:{contentType:0,normal:{title:'BRZ Garage · 低油量',text:'剩余油量约 '+fuel.toFixed(0)+'%，请及时加油'}}});
            await store.put(device,true); await store.flush();
          }
        } catch (_) { /* Retry an undelivered alert on the next sample. */ }
      }
      const range = rangeKm(s,device,v);
      const lines: string[] = [];
      if (Boolean(pref(s,'odometer_display_'+device,true))) {
        const trips = s.tables.trips.filter((r: Row) => r.device_id === device);
        const live = drivingHistory(trips,device,v,repository.currentTripSnapshotArchived()).find((r: Row) => r.trip_id === 0);
        const calibrated = s.preferences['odometer_calibration_m_'+device]?.value != null;
        lines.push(v || trips.length || calibrated ? Math.round((mileage(s,device)+Number(live?.distance_m ?? 0))/1000)+'km'+(calibrated?'':' · 未校准') : '里程暂无数据');
      }
      lines.push(range === null ? '剩余续航暂无数据' : '剩余续航约 '+range+'km');
      const driving = connected && v && (v.rpm ?? 0) > 0;
      const title = 'BRZ Garage · '+(driving?'驾驶状态':connected?'已连接':'停车中');
      let text = lines.join('，');
      if (driving && v) {
        const minutes = Math.floor(v.currentDuration/60);
        text = '驾驶中 '+Math.floor(minutes/60).toString().padStart(2,'0')+':'+(minutes%60).toString().padStart(2,'0')+'    已行驶 '+(v.currentDistance/1000).toFixed(1)+' km\n'+text;
      } else if (!connected) text += '\n仪表未连接 · 数据来自最近同步';
      if (this.last === title+text && Date.now()-this.lastPublished < 30000) return;
      await notificationManager.publish({id:86,slotType:2,
        wantAgent:agent,isAlertOnce:true,tapDismissed:false,content:{contentType:0,normal:{title,text}}});
      this.last = title+text; this.lastPublished = Date.now(); this.parkingVisible = !connected;
    } catch (_) { /* Notification settings do not interrupt the Bluetooth session. */ }
  }
}
export const drivingNotifications = new DrivingNotifications();
