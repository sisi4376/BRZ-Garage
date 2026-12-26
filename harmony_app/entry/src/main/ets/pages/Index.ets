import { ANGLE_LABELS, OVERVIEW_ANGLES, vehicleAngle } from '../core/VehicleAngles';
import { preferences } from '@kit.ArkData';
import { HarmonyUpdate, checkHarmonyUpdate } from '../platform/AppUpdate';
import { GaugePages } from '../components/GaugePages';
import { BootGallery } from '../components/BootGallery';
import { VehicleProfile, VEHICLE_PROFILES, findVehicleProfile } from '../core/VehicleProfile';
import { NotificationOptions, defaultNotificationOptions } from '../core/Notifications';
import { diagnostics } from '../platform/Diagnostics';
import { APP_VERSION } from '../core/AppVersion';
import { monthEnd } from '../core/Registration';
import { nextMaintenance, NextMaintenance, matches, customServices, serviceTitle } from '../core/Maintenance';
import { ledgerNotifications } from '../platform/LedgerNotifications';
import { drivingNotifications } from '../platform/DrivingNotifications';
import { vehicleDeadlines, deadlineTracks, DeadlineTrack, inspectionWindow } from '../core/Deadlines';
import { ledgerTabs, ledgerTabColorIndex, switchLedgerMode, ledgerHeading, ledgerMonthNet, ledgerRepair } from '../core/Ledger';
import { Registration, Deadline, registration, saveRegistration, initialInspectionDue, nextInspectionDue, annualInsuranceEnd, insuranceDeadlines } from '../core/Registration';
import { ledgerSection, heldAssets, assetLabel, disposeAsset, ledgerTotal, LedgerTotal } from '../core/Ledger';
import { assetEvent } from '../core/Models';
import { parseDay, vehicleDisplayName, savedPlate, homePlate, manualFuel, setManualFuel, gaugeFuel, normalizeCustomTripName, customTripTitle } from '../core/Garage';
import { validTripTime } from '../core/CurrentDriving';
import { partnerWake } from '../platform/PartnerWake';
import { Vehicle3D } from '../components/Vehicle3D';
import { mutateRefuel } from '../core/IntervalSync';
import { StatisticsCard } from '../components/StatisticsCard';
import { KeyboardAvoidMode } from '@kit.ArkUI';
import { readable, darken, preciseDuration, isLowFuel, ledgerSwipeTarget, sampleTimeText } from '../core/Ui';
import { CalendarHeatmap } from '../components/CalendarHeatmap';
import { homeMetrics } from '../core/Home';
import { NOTICES } from '../core/Notice';
import { VehicleArtwork } from '../components/VehicleArtwork';
import { PlateView } from '../components/PlateView';
import { util } from '@kit.ArkTS';
import { pasteboard } from '@kit.BasicServicesKit';
import { INK, MUTED, PAGE, COLORS, DAILY, DAILY_COLORS, soften, duration, hhmm, timeText, vehicleRows, drivingView, DrivingView, tripMonth, inconsistentTime, sum, inMonth, monthCosts, calendar, CalendarWeek, CalendarCell, MonthCost, dailyKind } from '../core/AndroidPresentation';
import { ReplicaChart } from '../components/ReplicaChart';
import { exportPlate } from '../platform/Artwork';
import { cryptoFramework } from '@kit.CryptoArchitectureKit';
import { automatic } from '../platform/Automatic';
import { firmware, CatalogEntry } from '../platform/Firmware';
import { Field, fields, applyEdit } from '../core/Editor';
import { Metric, effectiveFuel, dayText, fuelAverage, pref, putPref, need, numeric, mileage, rangeKm, rangeConsumption, monthlyCosts, fuelAnalysis, drivingDays, today, removeRow, resetCustom, customStats, plateText, expenseBreakdown, reconcileDeletedNode } from '../core/Garage';
import { maintenance, maintenanceItems, MaintenanceItem, recommended, resolvedMaintenance, servicesFor, SERVICES, Service } from '../core/Maintenance';
import { GaugeSettings, parseSettings, refuelPacket } from '../core/Gauge';

import { POLL_SIGNALS, pollStatus, recordDetails } from '../core/Presentation';
import { common } from '@kit.AbilityKit';
import { Vehicle, Row, Snapshot, ScanItem, emptySnapshot, cloneSnapshot, displayTripId, TABLES } from '../core/Models';
import { merge, forBoundGauge } from '../core/Transfer';
import { decodeArchive, encodeArchive } from '../core/Archive';
import { repository } from '../platform/Repository';
import { bluetooth } from '../platform/Bluetooth';
import { chooseExport, chooseImport, readFile, writeFile } from '../platform/ArchiveRuntime';

// ArkUI copies positional @Builder arguments. Read state inside Text/Toggle when it can change on this page.
type DisplayText = string | (() => string);
function resolveLabel(value: DisplayText): string {
  return typeof value === 'string' ? value : value();
}

@Entry
@Component
struct Index {
  @StorageLink('open_bookkeeping') private openBookkeeping: boolean = false;
  @StorageProp('garage_foreground') @Watch('foregroundChanged') private foreground: boolean = true;
  @State private quickStep: number = 1;
  @State private quickBluetooth: boolean = false;
  @State private quickAdapter: string = '';
  private insuranceInitialized: boolean = false;
  private ordinaryStart: string = '';
  private ordinaryDue: string = '';
  private insuranceDraftStart: string = '';
  private insuranceDraftDue: string = '';
  private insuranceAutoEnd: boolean = true;
  private insuranceLinked: boolean = false;
  private renewalDue: number | null = null;
  private renewalDevice: string = '';
  @State private ledgerMore: boolean = false;
  @State private dailyIncome: boolean = false;
  @State private maintenanceFilter: number = 0;
  @State private ledgerRevision: number = 0;
  @State private notificationEnabled: boolean = false;
  @State private waitingNotifications: boolean = true;
  @State private notificationOptions: NotificationOptions = defaultNotificationOptions();
  private ledgerReturn: number = 0;
  @State private refinedAccounting: boolean = false;
  @State private ledgerYear: string = today().substring(0,4);
  @State private ledgerMonth: string = today().substring(5,7);
  @State private ledgerPage: string = '';
  @State private assetRoot: string = '';
  @State private tab: number = 0;
  @State private zd8Trim: Record<string, string> = {};
  @State private zd8Angle: string = 'front';
  @State private zc6Angle: string = 'front';
  @State private zd8Default: string = 'front';
  @State private zc6Default: string = 'front';
  @State private lightStage: boolean = true;
  @State private zc6Trim: Record<string, string> = {};
  @State private appearanceTab: string = 'paint';
  @State private ready: boolean = false;
  @State private busy: boolean = false;
  @State private consent: boolean = false;
  @State private safetyAccepted: boolean = false;
  @State private copyrightAccepted: boolean = false;
  @State private status: string = '正在读取本机数据';
  @State private warning: string = '';
  @State private address: string = '';
  @State private bound: string = '';
  @State private scans: ScanItem[] = [];
  @State private snapshot: Snapshot = emptySnapshot();
  @State private incoming: Snapshot | null = null;
  @State private preferIncoming: boolean = true;
  @State private preview: string = '';
  @State private lastSync: string = '尚未同步';
  @State private sampleTime: string = '';
  @State private vehicleText: string = '';
  @State private driving: DrivingView = drivingView([], '', null, false);
  @State private visibleTrips: Row[] = [];
  @State private matchingTripCount: number = 0;
  @State private visibleRecords: Row[] = [];
  @State private tripLimit: number = 100;
  @State private recordLimit: number = 100;
  @State private recordKind: number = 0;
  @State private hasBackup: boolean = false;
  @State private backups: string[] = [];
  @State private editKind: string = '';
  @State private editFields: Field[] = [];
  @State private selected: Row | null = null;
  @State private selectedTable: string = '';
  @State private search: string = '';
  @State private month: string = today().substring(0, 7);
  @State private wakeEnabled: boolean = false;
  @State private automaticEnabled: boolean = false;
  @State private autoText: string = '';
  @State private settingsInput: string = '';
  @State private nameChoice: number = 0;
  private customChoices: string[] = ['不设置名称', '上次保养以来', '上次洗车以来', '上次长途以来', '自己输入'];
  private settingGauge: string = '';
  private resetGeneration: string = '';
  private resetSample: Vehicle | null = null;
  private resetAt: number = 0;
  @State private settingsKey: string = '';
  @State private draftProfile: number = 4;
  @State private draftBrightness: number | null = null;
  @State private draftThreshold: number | null = null;
  @State private showPoll: boolean = false;
  @State private appUpdate: HarmonyUpdate = {message:'',url:''};
  @State private gaugeSettings: GaugeSettings | null = null;
  @State private gaugeText: string = '';
  @State private firmwareSelected: boolean = false;
  @State private firmwareEntries: CatalogEntry[] = [];
  @State private firmwareText: string = '';
  @State private firmwarePackage: string = '';
  @State private firmwareVerification: string = '';
  @State private firmwareHistory: boolean = false;
  @State private firmwareProgress: number = -1;
  private firmwareCheckTimer: number = -1;
  @State private otaReady: boolean = false;
  @State private bootLocked: boolean = false;
  @State private statistics: boolean = false;
  private refreshTimer: number = -1;
  @State private plateInput: string = '';
  @State private platePreview: string = '';
  @State private plateMessage: string = '可输入空格或间隔点，生成时会自动规范化。';
  @State private route: string = '';
  @State private accountingSection: number = 0;
  @State private revisionMode: boolean = false;
  @State private refuelRevision: boolean = false;
  @State private customRevision: boolean = false;
  @State private calendarYear: number = new Date().getFullYear();
  @State private calendarDetail: string = '点击日期方格查看当天统计';
  @State private calendarWeeks: CalendarWeek[] = [];
  @State private timeOnly: boolean = false;
  @State private editorError: string = '';
  @State private selectedServices: string[] = [];
  @State private pendingServices: string[] = [];
  @State private choosingServices: boolean = false;
  @State private currentDetail: boolean = false;
  @State private liveConnected: boolean = false;
  private pageScroller: Scroller = new Scroller();
  private calendarScroller: Scroller = new Scroller();
  private parentRoutes: string[] = [];
  private scrollPositions: Record<string, number> = {};
  private recordTables: string[] = ['fuel', 'expenses', 'refuel', 'custom'];
  private recordNames: string[] = ['加油账本', '费用保养', '加油区间', '自定义行程'];

  aboutToAppear(): void { this.getUIContext().setKeyboardAvoidMode(KeyboardAvoidMode.RESIZE); try { this.getUIContext().getFont().registerFont({familyName:'GarageSans',familySrc:'file:///system/fonts/HarmonyOS_Sans_SC.ttf'}); } catch (_) {} this.run(async () => { await repository.open(this.context()); this.lightStage=this.loadLightStage(); this.loadAngles(); this.zd8Trim=this.loadTrim('ZD8'); this.zc6Trim=this.loadTrim('ZC6'); this.refresh(); this.ready = true; this.firmwareEntries = await firmware.catalog(this.context()); this.status = '本机数据已就绪'; }); this.refreshTimer = setInterval(() => this.refreshIfNeeded(), 2000); }
  aboutToDisappear(): void {
    clearInterval(this.refreshTimer); clearTimeout(this.firmwareCheckTimer);
    if (this.route === 'firmware') { firmware.reset(); this.otaReady = false; automatic.suspended = false; }
    if (!automatic.running) bluetooth.close();
  }
  private context(): common.UIAbilityContext { return this.getUIContext().getHostContext() as common.UIAbilityContext; }
  @State private exclusive: boolean = false;
  @State private displayTime: number = Date.now();
  private lastRevision: number = -1;
  private checking: boolean = false;
  private async refreshIfNeeded(): Promise<void> {
    this.autoText = automatic.status;
    if (!this.ready || this.busy || this.editKind || this.checking) return;
    // The notification settings sheet can close without a foreground event.
    if (this.foreground && this.route === 'quickStart' && this.quickStep === 2) this.refreshQuickPermissions();
    this.checking = true;
    try {
      await repository.reload();
      if (this.busy || this.editKind) return;
      if (this.tab === 0 && !this.route) this.displayTime = Date.now();
      if (this.openBookkeeping || this.lastRevision !== repository.revision()) this.refresh();
      else this.liveConnected = bluetooth.isConnected();
    } catch (_) { /* Retry on the next foreground refresh. */ }
    finally { this.checking = false; }
  }
  private run(action: () => Promise<void>): Promise<void> { return this.perform(true, action); }
  private localAction(action: () => Promise<void>): Promise<void> { return this.perform(false, action); }
  private async perform(exclusive: boolean, action: () => Promise<void>): Promise<void> {
    if (this.busy) return;
    this.busy = true;
    this.exclusive = exclusive;
    try {
      if (exclusive) {
        automatic.suspended = true;
        await automatic.stop();
      }
      await action();
      if (this.ready) ledgerNotifications.check(this.context()).catch((error: Error) => console.error(error.message));
    } catch (error) {
      this.status = (error as Error).message || '操作失败，请重试';
      this.editorError = this.status;
      this.getUIContext().getPromptAction().showToast({ message: this.status });
    } finally {
      this.busy = false;
      this.exclusive = false;
      if (exclusive) {
        automatic.suspended = this.otaReady;
        if (this.ready && !this.otaReady && automatic.foreground) automatic.start(this.context());
      }
    }
  }
  private refresh(): void {
    this.lastRevision = repository.revision();
    if(this.openBookkeeping && this.leaveFirmware()){this.tab=2;this.route='';this.openBookkeeping=false;}
    this.snapshot = repository.snapshot(); this.refinedAccounting=repository.refinedAccounting(); this.bound = repository.binding(); if (this.route !== 'binding') this.address = repository.radioAddress();
    this.wakeEnabled = partnerWake.registered(this.bound);
    this.automaticEnabled = repository.automatic();
    this.consent = repository.consent(); this.hasBackup = repository.backupPath().length > 0;
    if (this.consent && repository.quickStartStep() && this.route !== 'quickStart') {
      this.route = 'quickStart';
      this.draftProfile = this.profile();
      this.quickStep = repository.quickStartStep();
      if (this.quickStep === 2) this.refreshQuickPermissions();
    }
    this.lastSync = repository.lastSync() ? new Date(repository.lastSync()).toLocaleString() : '尚未同步';
    this.liveConnected = bluetooth.isConnected();
    if (this.route === 'firmware') this.refreshFirmwareVerification();
    const vehicle = repository.vehicle();
    if (this.route === 'trip' && this.currentDetail && vehicle) this.updateCurrentDetail(vehicle);
    if (vehicle) { this.vehicleText = '本次 ' + (vehicle.currentDistance / 1000).toFixed(1) + ' km · ' + Math.round(vehicle.currentDuration / 60) + ' 分钟 · ' + (vehicle.currentFuel / 1000).toFixed(2) + ' L\n油量 ' + (vehicle.fuelPercent === null ? '未知' : vehicle.fuelPercent.toFixed(1) + '%') + ' · 转速 ' + (vehicle.rpm ?? '未知') + ' · 车速 ' + (vehicle.speed ?? '未知'); this.sampleTime = timeText(repository.vehicleAt()/1000); }
    else { this.vehicleText = ''; this.sampleTime = ''; }
    const cached=this.snapshot.devices[this.gauge()];
    this.gaugeSettings=null;this.gaugeText='';
    if(cached){
      if(cached.gauge_settings_data){try{this.gaugeSettings=parseSettings(new util.Base64Helper().decodeSync(String(cached.gauge_settings_data)));}catch(_) {}}
      if(cached.firmware_version)this.gaugeText='固件 v'+cached.firmware_version+'\n'+(cached.firmware_board||'')+' · 上次读取 '+timeText(Number(cached.firmware_at)/1000);
    }
    this.driving = drivingView(this.snapshot.tables.trips, this.gauge(), vehicle, repository.currentTripSnapshotArchived());
    this.filterLists();
    const years = this.driving.years;
    if (years.length && !years.includes(this.calendarYear)) this.calendarYear = years[years.length-1];
    this.calendarWeeks = calendar(this.driving.vehicle, this.calendarYear);
    if (this.incoming) this.updatePreview();
  }
  private filterLists(): void {
    const matches = this.driving.list
      .filter((r: Row) => !this.search || this.tripDate(r).includes(this.search) || String(r.trip_id).includes(this.search) || String(r.device_id).includes(this.search));
    this.matchingTripCount = matches.length;
    this.visibleTrips = matches.slice(0, this.tripLimit);
    const table = this.recordTables[this.recordKind];
    this.visibleRecords = this.snapshot.tables[table].slice().sort((a: Row, b: Row) => Number(b.date_epoch_day ?? b.end_epoch_s) - Number(a.date_epoch_day ?? a.end_epoch_s)).slice(0, this.recordLimit);
  }
  private recordCount(): number { let count = 0; TABLES.forEach((name: string) => { count += this.snapshot.tables[name].length; }); return count; }
  private date(seconds: number): string { return seconds > 0 ? new Date(seconds * 1000).toLocaleString() : '时间未校准'; }
  private tripDate(row: Row): string { return validTripTime(row) ? this.date(Number(row.start_epoch_s)) : '未授时行程 · #' + displayTripId(Number(row.trip_id)); }
  private metric(row: Row): string { return (Number(row.distance_m) / 1000).toFixed(1) + ' km  ·  ' + Math.round(Number(row.duration_s) / 60) + ' 分钟  ·  ' + (Number(row.fuel_ml) / 1000).toFixed(2) + ' L'; }
  private recordTitle(row: Row): string {
    if (this.recordKind === 0) return new Date(Number(row.date_epoch_day) * 86400000).toISOString().substring(0, 10) + ' · 加油';
    if (this.recordKind === 1) return String(row.title || '费用记录');
    if (this.recordKind === 2) return '区间 #' + row.interval_id;
    return customTripTitle(String(row.name || ''));
  }
  private recordSummary(row: Row): string {
    if (this.recordKind === 0) return row.litres + ' L · 金额 ' + row.cost + ' · ' + row.odometer_km + ' km';
    if (this.recordKind === 1) return '金额 ' + row.amount + ' · ' + String(row.note || '');
    return this.metric(row);
  }
  private details(row: Row, table: string): void { this.selected = row; this.selectedTable = table; this.currentDetail = table === 'trips' && Number(row.trip_id) === 0; this.navigate('trip'); }
  private makeId(): string { return Array.from(cryptoFramework.createRandom().generateRandomSync(16).data).map((b: number) => b.toString(16).padStart(2, '0')).join(''); }
  private edit(table: string, row: Row | null): void {
    if(table==='expenses' && row && assetEvent(row)){this.viewAsset(row);return;}
    this.assetRoot=''; this.selected = row; this.selectedTable = table; this.editFields = fields(table, row); this.editKind = table; this.timeOnly=false; this.editorError = '';
    if (table === 'expenses') {
      this.renewalDue=null;this.renewalDevice='';this.choosingServices=false;
      this.setField('category', String(row?.category ?? (this.accountingSection === 1 ? 1 : 2)));
      if (row && row.category===1) this.setField('maintenance',String(resolvedMaintenance(row)));
      if (!row) { this.setField('title', this.accountingSection === 1 ? recommended(this.prefEnabled('odometer_display_'+this.gauge(),true)?mileage(this.snapshot,this.gauge())/1000:0,this.isAT()).join('、') : '其他'); this.setField('maintenance', String(resolvedMaintenance({title:this.fieldValue('title')})));  }
      const services=this.vehicleServices(),title=this.fieldValue('title');
      this.selectedServices=services.filter((s:Service)=>matches(title,s)).map((s:Service)=>s.action+s.title);
      this.editFields.push({key:'otherServices',label:'其他项目名称（可选）',value:customServices(title,services)});
    }
    if (!row && (table === 'fuel' || table === 'expenses' && this.fieldValue('category') === '1')) { if(this.prefEnabled('odometer_display_'+this.gauge(),true))this.setField('odometer', (mileage(this.snapshot, this.gauge()) / 1000).toFixed(table === 'fuel' ? 0 : 1)); else if(table==='fuel'&&this.rows('fuel').length)this.setField('odometer',String(Math.max(...this.rows('fuel').map((r:Row)=>Number(r.odometer_km))))); }
  }
  private editRegistration(completed:boolean=false):void {
    const r=registration(this.snapshot,this.gauge());this.selected=null;this.assetRoot='';this.editKind='registration';this.editorError='';
    this.editFields=[{key:'registered',label:'初次注册日期 YYYY-MM-DD',value:r?dayText(r.registeredDay):''},{key:'regular',label:'适用常规私家车规则',value:r?.regularPrivateCar===false?'0':'1'},{key:'due',label:'检验有效期止 YYYY-MM-DD',value:r?.inspectionDueDay!=null?dayText(r.inspectionDueDay):''},{key:'estimated',label:'预计日期',value:r?.estimated===false?'0':'1'},{key:'completed',label:'办结',value:completed?'1':'0'},{key:'previousDue',label:'原有效期',value:r?.inspectionDueDay!=null?String(r.inspectionDueDay):''}];if(completed){const next=r?nextInspectionDue(r):null;this.setField('due',next===null?'':dayText(next));this.setField('estimated','1');}
  }
  private advanceInspection():void {this.editRegistration(true);}
  private saveEdit(confirmed: boolean = false): void {
    if(this.editKind==='registration'){this.localAction(async()=>{const r:Registration={registeredDay:parseDay(this.fieldValue('registered')),regularPrivateCar:this.fieldValue('regular')==='1',inspectionDueDay:this.fieldValue('due')?parseDay(this.fieldValue('due')):null,estimated:this.fieldValue('estimated')==='1'};if(r.inspectionDueDay===null&&r.regularPrivateCar&&this.fieldValue('completed')!=='1')r.inspectionDueDay=initialInspectionDue(r.registeredDay);if(r.inspectionDueDay!==null)r.inspectionDueDay=monthEnd(r.inspectionDueDay);if(this.fieldValue('completed')==='1'){need(r.inspectionDueDay!==null,'请填写办结后的实际有效期');need(!this.fieldValue('previousDue')||r.inspectionDueDay!>Number(this.fieldValue('previousDue')),'办结后的有效期应晚于原有效期');}await repository.edit((s:Snapshot)=>saveRegistration(s,this.gauge(),r));this.ledgerRevision++;this.editKind='';this.refresh();});return;}

    if(this.editKind==='split'&&!confirmed){
      try { const copy=cloneSnapshot(this.snapshot); applyEdit(copy,'split',this.selected,this.editFields,this.makeId(),this.gauge());
        const children=copy.tables.trips.filter((r:Row)=>r.device_id===this.selected!.device_id && [-(Number(this.selected!.trip_id)*2+1),-(Number(this.selected!.trip_id)*2+2)].includes(Number(r.trip_id)));
        this.getUIContext().showAlertDialog({title:'确认拆分行程 #'+this.selected!.trip_id,message:children.map((r:Row)=>'#'+displayTripId(Number(r.trip_id))+'：'+this.metric(r)).join('\n')+'\n\n两段合计与原行程完全一致。拆分后不能自动还原，请确认。',primaryButton:{value:'返回修改',action:()=>{}},secondaryButton:{value:'确认拆分',action:()=>this.saveEdit(true)}});
      }catch(error){this.editorError=(error as Error).message;} return;
    }
    this.localAction(async () => {
    if(this.editKind==='expenses'){
      if(this.refinedAccounting&&this.fieldValue('ledger_kind')==='asset')need(this.fieldValue('item_name').trim().length>0,'请填写资产名称');
      if(!this.selected&&this.fieldValue('ledger_kind')==='insurance'&&!this.fieldValue('item_name').trim()){
        this.ledgerMore=true;need(false,'请选择交强险、商业险或填写其他险种');
      }
      if(this.fieldValue('category')==='1')this.setField('title',serviceTitle(this.selectedServices,this.fieldValue('otherServices'),this.fieldValue('ledger_kind')==='repair'));
    }
    const kind = this.editKind, old = this.selected, values = this.editFields, id = this.makeId(), gauge = kind==='expenses'&&this.renewalDevice?this.renewalDevice:this.gauge();
    await repository.edit((s: Snapshot) => { if(this.assetRoot) disposeAsset(s,this.assetRoot,id,parseDay(this.fieldValue('date')),numeric(this.fieldValue('amount'),'金额'),this.fieldValue('ledger_kind')==='asset_sale',this.fieldValue('note')); else applyEdit(s, kind, old, values, id, gauge, this.timeOnly?'time':'data'); });
    this.assetRoot='';
    if (kind === 'fuel' || kind === 'expenses') this.ledgerRevision++;
    this.editKind = ''; this.refresh(); if (kind === 'trips' && old) this.selected = this.snapshot.tables.trips.find((r: Row) => r.device_id === old.device_id && r.trip_id === old.trip_id) || null; else this.selected = null; if (kind === 'split') this.navigate(''); this.status = '记录已保存';
  }); }
  private confirmDelete(): void {
    if (!this.selected) return; const row = this.selected, table = this.selectedTable;
    this.getUIContext().showAlertDialog({ title: '删除记录', message: '将保存删除标记，避免再次同步时恢复。删除后可通过先前数据包恢复。',
      primaryButton: { value: '取消', action: () => {} }, secondaryButton: { value: '删除', action: () => this.localAction(async () => {
        await repository.edit((s: Snapshot) => removeRow(s, table, row)); if (table === 'expenses' || table === 'fuel') this.ledgerRevision++; this.selected = null; this.editKind = ''; if (this.route === 'trip') this.navigate(''); this.refresh(); this.status = '记录已删除';
      }) } });
  }
  private settingLabel(key: string): string {
    if (key === 'custom_reset') return '重置后的自定义行程名称';
    if (key === 'custom_trip_name') return '修改自定义行程名称';
    const keys = ['vehicle_display_name', 'custom_license_plate', 'tank', 'range_correction_factor', 'manual_fuel_percent', 'custom_trip_name'];
    const labels = ['车辆名称', '车牌', '油箱容积（L）', '油耗修正系数', '手动油量（%）', '自定义行程名称'];
    return labels[keys.indexOf(key)] || key;
  }
  private customTitle(): string {
    return customTripTitle(String(pref(this.snapshot,'custom_trip_name_'+this.gauge(),'')));
  }
  private setting(key: string, value: string): void {
    if (key === '里程校准' && !this.bound) { this.notice('请先绑定仪表，再校准里程'); return; }
    if (key === '里程校准') this.settingGauge = this.bound;
    if (key === 'custom_reset' || key === 'custom_trip_name') {
      this.settingGauge = this.gauge();
      if (!this.settingGauge) { this.notice('请先绑定仪表或导入仪表数据'); return; }
      const name = normalizeCustomTripName(value), preset = this.customChoices.indexOf(name);
      this.nameChoice = name === '' ? 0 : preset > 0 && preset < 4 ? preset : 4;
      this.settingsInput = this.nameChoice === 4 ? name : '';
      this.resetGeneration = repository.customGeneration(this.settingGauge);
    } else this.settingsInput = value;
    this.settingsKey = key;
    this.editorError = '';
  }
  private clearManualFuel(): void {
    this.localAction(async () => {
      await repository.edit((s: Snapshot) => setManualFuel(s, null, null));
      this.refresh();
      this.status = '已清除 App 油量估算';
    });
  }
  private saveSetting(): void {
    const key = this.settingsKey, input = this.settingsInput.trim(), gauge = this.gauge();
    const choice = this.nameChoice, sample = this.resetSample, at = this.resetAt, expected = this.resetGeneration;
    const name = choice === 4 ? normalizeCustomTripName(input) : choice === 0 ? '' : this.customChoices[choice];
    this.localAction(async () => {
    const isNumeric = ['里程校准', 'manual_fuel_percent', 'tank', 'range_correction_factor'].includes(key);
    const text = isNumeric ? input.replace(',', '.') : input;
    if (isNumeric) need(/^(?:\d+(?:\.\d*)?|\.\d+)$/.test(text), '请输入有效的非负数字');
    if (key === 'custom_reset' || key === 'custom_trip_name') {
      need(choice !== 4 || name !== '', '请输入名称，或选择“不设置名称”');
      need(gauge === this.settingGauge && gauge === this.gauge(), '当前仪表已切换，请重新打开');
    }
    if (key === 'custom_reset') {
      if (!sample) throw new Error('尚未收到车辆数据');
      await repository.archiveCustom(gauge, expected, sample, name, this.makeId(), at);
      this.settingsKey = '';
      this.resetSample = null;
      this.refresh();
      this.status = '自定义行程已归档并重置，等待仪表确认';
      if (this.bound === gauge && automatic.running && bluetooth.isConnected()) {
        try {
          await automatic.onLink(gauge, async () => {
            const warning = await bluetooth.syncCustomBaseline(gauge);
            this.status = warning || '当前起点已由仪表保存并确认';
          });
        } catch (_) { this.status = '自定义行程已在手机保存，下次连接时继续同步'; }
        this.refresh();
      }
      return;
    }
    if (key === '里程校准') {
      await repository.queueSetting('mileage', Math.round(numeric(text, '里程', 999999.9) * 1000), this.settingGauge);
      this.settingsKey = '';
      this.refresh();
      this.status = 'App 已校准，仪表校准已排队同步';
      return;
    }
    await repository.edit((s: Snapshot) => {
      if (key === 'custom_trip_name') {
        need(repository.customGeneration(gauge) === expected, '当前行程已重置，请重新打开');
        putPref(s, key + '_' + gauge, name);
      }
      else if (key === 'custom_license_plate') putPref(s, key, plateText(text).replace('·', ''));
      else if (key === 'tank') { need(numeric(text, '油箱容积', 150) >= 1, '油箱容积至少 1 L'); putPref(s, key, text); }
      else if (key === 'range_correction_factor') { need(numeric(text, '修正系数', 2) >= 0.5, '修正系数为 0.5 至 2'); putPref(s, key, text); }
      else if (key === 'manual_fuel_percent') setManualFuel(s, numeric(text, '油量百分比', 100), repository.vehicle());
      else if (key === 'vehicle_display_name') putPref(s, key, vehicleDisplayName(text));
      else throw new Error('无法保存未知设置');
    }); this.settingsKey = ''; this.refresh(); this.status = '设置已保存';
    if (key === 'manual_fuel_percent') this.navigate('', 0);
  }); }
  private readGauge(): void { this.run(async () => {
    await bluetooth.session(this.context(), this.bound, (text: string) => this.status = text, async () => {
      await bluetooth.cacheGaugeInfo(this.bound);
    });
    this.refresh();
    this.status = '仪表信息已读取';
  }); }
  private writeThreshold(value: number): void {
    const gauge = this.bound;
    this.localAction(async () => {
      need(!!gauge && !!this.gaugeSettings?.threshold && bluetooth.isConnected(), '仪表当前未连接，阈值没有修改');
      await automatic.onLink(gauge, async () => {
        await bluetooth.write(12, refuelPacket(4, value));
        await new Promise<void>((resolve) => setTimeout(resolve, 500));
        this.gaugeSettings = parseSettings(await bluetooth.readSettingsCached(gauge));
        need(this.gaugeSettings.threshold === value, '加油阈值回读不一致');
      });
      this.draftThreshold = null;
      this.refresh();
      this.getUIContext().getPromptAction().showToast({message:'已保存并回读确认'});
    });
  }
  private cancelPendingRefuel(): void {
    const gauge=this.gauge(), intent=repository.pendingRefuel(gauge);
    if (!intent) return;
    this.getUIContext().showAlertDialog({
      title:intent.issued?'停止等待仪表确认？':'取消排队的操作？',
      message:intent.issued?'只清除手机上的待确认状态，无法撤销仪表已执行的操作。请先核对加油记录，再决定是否重新操作。':'取消后，下次连接不会再发送这条请求。',
      primaryButton:{value:'返回',action:()=>{}},
      secondaryButton:{value:'确认',action:()=>this.localAction(async()=>{
        const cancel=async():Promise<void>=>{
          const current=repository.pendingRefuel(gauge);
          need(this.gauge()===gauge && JSON.stringify(current)===JSON.stringify(intent),'状态已更新，请核对当前记录');
          await repository.clearRefuel(gauge,intent.id);
        };
        if (automatic.running && bluetooth.isConnected()) await automatic.onLink(gauge,cancel);
        else await cancel();
        this.refresh();
      })}
    });
  }
  private refuelAction(command: number, id: number = 0): void {
    const gauge = this.gauge();
    if (repository.pendingRefuel(gauge)) {
      this.notice('已有加油区间操作等待确认，请先同步核对');
      return;
    }
    this.getUIContext().showAlertDialog({ title: command === 2 ? '手动重置上次加油以来？' : '修改加油区间', message: command === 2 ? '创建手动加油节点并重置当前区间。仪表离线时会先保存请求，下次连接时以仪表执行时刻为分界。' : command === 3 ? '连接后先核对仪表保留范围；更早的历史只在本机合并，仪表保留的节点同步删除并合并到下一段。' : '删除第一个节点以前的数据，不合并到下一段。连接后会先核对仪表保留范围。',
      primaryButton: { value: '取消', action: () => {} }, secondaryButton: { value: '确认', action: () => this.localAction(async () => {
        need(gauge === this.bound, '请先绑定这块仪表，连接后核对最新保留范围');
        const queue = async (): Promise<void> => {
          await repository.queueRefuel(gauge, { id, discard: command === 5, revision: -1, issued: false });
        };
        try {
          if (automatic.running && bluetooth.isConnected()) {
            await automatic.onLink(gauge, async () => {
              await queue();
              await mutateRefuel(gauge, bluetooth, repository, command, id);
            });
            this.status = '加油区间已更新';
          } else {
            await queue();
            this.status = '已排队，连接仪表后执行';
          }
          this.getUIContext().getPromptAction().showToast({message:this.status});
        } finally { this.selected = null; this.refresh(); }
      }) } });
  }
  private resetCustomTrip(): void {
    this.resetSample = repository.vehicle();
    if (!this.resetSample) { this.notice('尚未收到车辆数据'); return; }
    this.resetAt = repository.vehicleAt();
    this.setting('custom_reset', '');
  }

  private updatePreview(): boolean {
    if (!this.incoming) return false;
    try {
    const report = merge(this.snapshot, this.incoming, this.preferIncoming);
    this.preview = '新增 ' + report.added + ' · 更新 ' + report.updated + ' · 删除 ' + report.removed +
      ' · 保持 ' + report.unchanged + '\n记录冲突 ' + report.recordConflicts + ' 组 · 设置差异 ' + report.preferenceConflicts + ' 项 · 缓存差异 ' + report.cacheConflicts + ' 组\n差异处理：' + (this.preferIncoming ? '采用数据包内容' : '保留本机内容');
    return true;
    } catch (error) { this.incoming = null; this.preview = ''; this.status = (error as Error).message; return false; }
  }
  private sync(): void {
    this.localAction(async () => {
      need(this.consent && !!this.bound, '请先绑定自己的仪表');
      if (!repository.automatic()) {
        await repository.setAutomatic(true);
        this.getUIContext().getPromptAction().showToast({message:'已恢复自动连接'});
      }
      automatic.syncNow(this.context());
      this.refresh();
    });
  }
  private importPackage(): void {
    this.run(async () => {
      const path = await chooseImport(this.context()); if (!path) return;
      this.status = '正在校验数据包';
      const incoming = await decodeArchive(readFile(path), repository.archive);
      this.incoming = incoming; this.preferIncoming = true; if (this.updatePreview()) this.status = Object.keys(incoming.devices).length > 0 ?
        '校验通过，完整仪表缓存将随历史记录一并合并。' : '校验通过。旧版数据包不含仪表缓存，导入后需连接仪表更新首页。';
    });
  }
  private exportPackage(backup: boolean = false, backupPath: string = '', legacy: boolean = false): void {
    this.run(async () => {
      const bytes = backup ? readFile(backupPath || repository.backupPath()) : await encodeArchive(repository.snapshot(), repository.archive,legacy);
      await decodeArchive(bytes, repository.archive);
      const path = await chooseExport(this.context()); if (!path) { this.status='已取消导出'; return; }
      writeFile(path, bytes); this.status = backup ? '导入前备份已导出' : '数据包已导出，可在另一设备导入';
    });
  }

  private gauge(): string { return this.bound || this.snapshot.gauge; }
  private rows(table: string): Row[] { return vehicleRows(this.snapshot, table, this.gauge()); }
  private homeMileageLabel(): string {
    const live = this.driving.vehicle.find((row: Row) => row.trip_id === 0);
    const metres = mileage(this.snapshot,this.gauge()) + Number(live?.distance_m ?? 0);
    return Math.round(metres / 1000) + 'km' + (this.snapshot.preferences['odometer_calibration_m_'+this.gauge()]?.value != null ? '' : ' · 未校准');
  }

  private expenses(category: number): Row[] { return this.rows('expenses').filter((r: Row) => (category===1?ledgerSection(r)==='maintenance':r.category===category) && r.income !== 1 && dayText(Number(r.date_epoch_day)).startsWith(this.ledgerYear)); }
  private name(): string { return vehicleDisplayName(String(pref(this.snapshot, 'vehicle_display_name', ''))); }
  private profile(): number { return Number(pref(this.snapshot,'selected_vehicle_profile',4)); }
  private vehicleProfile(): VehicleProfile { return findVehicleProfile(this.profile()) ?? VEHICLE_PROFILES[0]; }
  private isAT(): boolean { return this.vehicleProfile().automatic; }
  private transmission(): string { return this.vehicleProfile().transmission; }
  private vehicleServices(): Service[] { return servicesFor(this.snapshot); }
  private model(): string { return this.vehicleProfile().body; }
  private prefEnabled(key: string, fallback: boolean = true): boolean { return Boolean(pref(this.snapshot, key, fallback)); }
  private pageKey(): string { if(!this.route&&this.tab===2)return this.ledgerScrollKey();return this.route || String(this.tab); }
  private refreshFirmwareVerification(): void {
    const bound = this.bound;
    firmware.verification(this.context()).then((text:string) => {
      if (this.route === 'firmware' && bound === this.bound) this.firmwareVerification = text;
    }).catch(() => {});
  }
  private checkFirmwareVersion(): void {
    clearTimeout(this.firmwareCheckTimer);
    const address = this.bound;
    this.run(async() => {
      const version = await bluetooth.session(this.context(),address,(text:string) => this.status=text,
        async() => bluetooth.readFirmwareVersion(address));
      this.refresh(); this.status = '已回读仪表固件 v' + version;
    });
  }
  private scheduleFirmwareCheck(): void {
    clearTimeout(this.firmwareCheckTimer);
    const address = this.bound;
    this.firmwareCheckTimer = setTimeout(() => {
      if (this.route === 'firmware' && this.bound === address && this.consent && !this.busy &&
        !this.firmwareSelected && !automatic.running && automatic.foreground) this.checkFirmwareVersion();
    },20000);
  }
  private prepareFirmware(): void {
    this.getUIContext().showAlertDialog({
      title: '确认已停车并开启更新热点？',
      message: this.firmwarePackage + '\n\n' + (firmware.selected?.rollback ? '旧版本会缺少部分新功能。' : '') +
        '仪表进入更新模式后会暂停 OBD 采集、行程记录和统计。请先同步行程，确认车辆停稳、供电稳定并保持应用在前台。',
      primaryButton:{value:'取消',action:()=>{}},
      secondaryButton:{value:'已停车，开启热点',action:()=>this.run(async()=>{
        this.otaReady = false; this.firmwareText = ''; this.firmwareProgress = -1;
        this.firmwareText = await firmware.prepare(this.context(),this.bound,(text:string) => this.status=text);
        this.otaReady = true;
      })}
    });
  }
  private leaveFirmware(): boolean {
    if (this.route === 'bootMedia' && this.bootLocked) { this.notice('请先完成或取消当前操作'); return false; }
    if (this.route !== 'firmware') return true;
    if (this.busy) { this.notice('正在操作仪表，请等待完成或先取消'); return false; }
    clearTimeout(this.firmwareCheckTimer); firmware.reset();
    this.otaReady = false; this.firmwareSelected = false;
    this.firmwarePackage = ''; this.firmwareText = ''; this.firmwareVerification = '';
    this.firmwareHistory = false; this.firmwareProgress = -1;
    automatic.suspended = false;
    if (this.ready && automatic.foreground) automatic.start(this.context());
    return true;
  }
  private navigate(route: string, tab: number = this.tab): void {
    if (route !== this.route && !this.leaveFirmware()) return;
    diagnostics.step('page.' + (route || String(tab)));
    if (route !== this.route) { this.refuelRevision = false; this.customRevision = false; }
    if (route && route !== this.route) this.parentRoutes.push(this.route); if (!route) this.parentRoutes = [];
    this.scrollPositions[this.pageKey()] = this.pageScroller.currentOffset().yOffset; this.route = route; this.tab = tab;
    if (route === 'firmware') this.refreshFirmwareVerification();
    const y = this.scrollPositions[this.pageKey()] || 0; setTimeout((): void => { this.pageScroller.scrollTo({xOffset:0,yOffset:y}); }, 30);
  }
  onBackPress(): boolean {
    if (this.route === 'quickStart') {
      if (this.busy) return true;
      if (this.quickStep === 2) { this.moveQuickStart(1); return true; }
      if (repository.quickStartStep()) return false;
    }
    if(this.choosingServices){this.choosingServices=false;return true;} if(this.showPoll){this.showPoll=false;return true;} if (this.editKind) { this.editKind = ''; return true; } if(this.settingsKey){this.settingsKey='';return true;} if(this.route){this.goBack();return true;} if(this.tab===2&&this.ledgerPage){this.ledgerGo('',this.ledgerPage==='statistics'?this.ledgerReturn:this.accountingSection);return true;} if(this.tab!==0){this.navigate('',0);return true;}return false; }
  private openRoute(route: string): void {
    if (route==='quickStart') {
      this.quickStep = 1;
      this.draftProfile = this.profile();
      this.scrollPositions[route] = 0;
    }
    if (route==='vehicle'||route==='gauge') {
      this.draftProfile=this.profile(); this.draftBrightness=null; this.draftThreshold=null;
    }
    if (route==='plate') {
      this.plateInput=savedPlate(this.snapshot); this.platePreview=this.plateInput;
      this.plateMessage='可输入空格或间隔点，生成时会自动规范化。';
    }
    this.navigate(route);
  }
  private togglePref(key: string, value: boolean): void {
    const address = this.bound;
    this.localAction(async () => {
      if (key.startsWith('odometer_display_')) await repository.queueSetting('display', value, address);
      else {
        need(!key.endsWith('_'), '请先绑定仪表或导入仪表数据');
        await repository.edit((s: Snapshot) => putPref(s, key, value));
      }
      this.refresh();
    });
  }
  private fieldValue(key: string): string { return this.editFields.find((f: Field) => f.key===key)?.value || ''; }
  private setField(key: string, value: string): void { this.editFields=this.editFields.map((f: Field):Field=>({key:f.key,label:f.label,value:f.key===key?value:f.value})); }
  private editorTitle(): string { if(this.editKind==='registration')return '车辆注册资料';if(this.assetRoot)return this.fieldValue('ledger_kind')==='asset_sale'?'出售资产':'移除资产'; if(this.timeOnly)return '修订行程时间'; if(this.editKind==='fuel')return this.selected?'编辑加油记录':'记录加油';if(this.editKind==='expenses')return (this.selected?'编辑':'记录')+(this.fieldValue('category')==='1'?(this.fieldValue('ledger_kind')==='repair'?'维修':'保养'):this.fieldValue('income')==='1'?'收入':'支出');if(this.editKind==='split')return '手动拆分这条行程';return '修订测试数据'; }
  private pickDate(): void { const d=new Date(this.fieldValue('date')+'T12:00:00'); this.getUIContext().showDatePickerDialog({selected:d,onDateAccept:(date:Date)=>{const value=date.getFullYear()+'-'+String(date.getMonth()+1).padStart(2,'0')+'-'+String(date.getDate()).padStart(2,'0');this.setField('date',value);if(this.insuranceLinked&&this.fieldValue('ledger_kind')==='insurance'){const start=this.renewalDue===null?parseDay(value):Math.max(parseDay(value),this.renewalDue+1);this.setField('start_epoch_day',dayText(start));if(this.insuranceAutoEnd)this.setField('due_epoch_day',dayText(annualInsuranceEnd(start)));}}}); }
  private currentMetrics(kind: string): number[] {
    const r=repository.refuelLive();return homeMetrics(this.snapshot,this.gauge(),repository.vehicle(),kind,r?[r.distance,r.duration,r.fuel]:[]);
  }
  private tripMetrics(row: Row): number[] { return [Number(row.distance_m),Number(row.duration_s),Number(row.fuel_ml)]; }
  private showCurrent(): void {
    const v=repository.vehicle();if (!v) { this.notice('连接仪表后可查看本次行程'); return; }
    this.updateCurrentDetail(v);
    this.selectedTable='trips'; this.currentDetail=true; this.navigate('trip');
  }
  private updateCurrentDetail(v: Vehicle): void {
    const start=v.currentStart>=1704067200&&v.currentStart<=4102444800?v.currentStart:
      v.epoch>=1704067200&&v.epoch<=4102444800?Math.max(0,v.epoch-v.currentDuration):0;
    const end=v.epoch>=start?v.epoch:0;
    this.selected={device_id:this.gauge(),trip_id:0,start_epoch_s:start,end_epoch_s:end,
      distance_m:v.currentDistance,duration_s:v.currentDuration,fuel_ml:v.currentFuel,
      avg_l100_x100:v.currentDistance?Math.round(v.currentFuel/v.currentDistance*10000):0,
      flags:start>0&&end>=start?1:0,max_speed_kmh:v.maxSpeed??null,max_rpm:v.maxRpm??null,
      max_accel_x100:v.maxAccel??null,max_decel_x100:v.maxDecel??null};
  }
  private fuelPercent():number|null{return effectiveFuel(this.snapshot,repository.vehicle());}
  private homeFuelLabel(): string {
    const fuel = this.fuelPercent();
    if (fuel === null) return '油量暂不可用';
    const projected = gaugeFuel(this.snapshot,repository.vehicle()) === null ? ' · App 估算' : '';
    const litres = (fuel * Number(pref(this.snapshot,'tank','50')) / 100).toFixed(1);
    const percent = '剩余 '+fuel.toFixed(0)+'%';
    return percent+projected+'\n约 '+litres+' L';
  }
  private homeClock(): string {
    const cache = this.snapshot.devices[this.gauge()];
    const at = Number(cache?.time_at ?? 0);
    return at ? '上次授时 '+sampleTimeText(at)+' · '+(cache.time_verified?'已回读校验':'仅写入确认（旧固件）') : '尚未收到成功授时记录';
  }
  private connectionLabel(): string {
    return this.liveConnected ? '● 仪表已连接' : !this.bound ? '○ 尚未绑定仪表' : this.automaticEnabled ? '○ 等待仪表连接' : '○ 仪表未连接';
  }
  private homeSyncStatus(): string {
    if (this.bound && !this.automaticEnabled) return '自动连接已暂停';
    if (!this.bound) return '首次使用，请绑定自己的仪表';
    if (!automatic.running && !this.liveConnected) return '当前离线 · 请在 APP设置 中检查后台运行权限';
    return this.autoText || (this.liveConnected?'仪表已连接':'等待仪表上电');
  }
  private monthLabel(row: Row): string { const d=dayText(Number(row.date_epoch_day));return d.substring(0,4)+'年'+Number(d.substring(5,7))+'月'; }
  private average(values: number[]): string { return values.length && values[0]>0?(values[2]/values[0]*100).toFixed(1)+' L/100km':'—'; }
  private notice(text: string): void { this.getUIContext().showAlertDialog({title:'提示',message:text,confirm:{value:'知道了',action:()=>{}}}); }
  private setModel(value: number): void { this.localAction(async()=>{await repository.queueSetting('profile',value,this.bound);this.refresh();this.status='车型已保存';}); }
  private openLink(url: string): void { this.localAction(async()=>this.context().startAbility({action:'ohos.want.action.viewData',uri:url})); }
  private automaticToggle(value: boolean): void { this.run(async()=>{if(value)need(!!this.bound&&this.consent,'请先绑定仪表');await repository.setAutomatic(value);this.refresh();}); }
  private cash(value: number): string { return '¥'+value.toFixed(2); }
  private previousYear():number{return this.driving.years.filter((y:number)=>y<this.calendarYear).pop()??this.calendarYear;}
  private nextYear():number{return this.driving.years.find((y:number)=>y>this.calendarYear)??this.calendarYear;}
  private setYear(value: number): void { this.calendarYear=value;this.calendarWeeks=calendar(this.driving.vehicle,value);this.calendarDetail='点击日期方格查看当天统计';setTimeout(():void=>{this.calendarScroller.scrollEdge(Edge.End);},50); }
  private costRows(): MonthCost[] { return monthCosts(this.snapshot,this.gauge(),true); }
  private currentMonthCost(): MonthCost { return this.costRows().find((m:MonthCost)=>m.label===today().substring(0,7)) || {label:today().substring(0,7),fuel:0,maintenance:0,daily:0,total:0}; }
  private annualCost(key: string): number { return this.costRows().filter((m:MonthCost)=>m.label.startsWith(today().substring(0,4))).reduce((n:number,m:MonthCost)=>n+(key==='fuel'?m.fuel:key==='maintenance'?m.maintenance:key==='daily'?m.daily:m.total),0); }

  private iconSource(name: string): Resource {
    if(name==='vehicle')return $r('app.media.nav_vehicle');
    if(name==='trip')return $r('app.media.nav_trip');
    if(name==='accounting')return $r('app.media.nav_accounting');
    if(name==='settings')return $r('app.media.nav_settings');
    if(name==='fuel')return $r('app.media.nav_fuel');
    if(name==='gauge')return $r('app.media.nav_gauge');
    if(name==='plate')return $r('app.media.nav_plate');
    if(name==='display')return $r('app.media.nav_display');
    if(name==='bluetooth')return $r('app.media.nav_bluetooth');
    if(name==='autostart')return $r('app.media.nav_autostart');
    if(name==='update')return $r('app.media.nav_update');
    if(name==='legacy')return $r('app.media.nav_legacy');
    if(name==='legal')return $r('app.media.nav_legal');
    if(name==='feedback')return $r('app.media.nav_feedback');
    if(name==='mileage')return $r('app.media.nav_mileage');
    if(name==='firmware')return $r('app.media.nav_firmware');
    return $r('app.media.nav_vehicle');
  }
  @Builder private icon(name: string, color: string, size: number = 24) { Image($rawfile('icons/'+name+'-'+color.substring(1).toUpperCase()+'.svg')).width(size).height(size) }
  @Builder private title(text: DisplayText, subtitle: DisplayText) {
    Column({space:5}) { Text(resolveLabel(text)).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(30).lineHeight(42).minFontSize(23).maxFontSize(30).heightAdaptivePolicy(TextHeightAdaptivePolicy.MIN_FONT_SIZE_FIRST).fontWeight(FontWeight.Medium).fontColor(INK).maxLines(1).textOverflow({overflow:TextOverflow.Ellipsis}); Text(resolveLabel(subtitle)).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor(MUTED).lineHeight(17) }.width('100%').alignItems(HorizontalAlign.Start)
  }
  @Builder private sectionTitle(text: DisplayText) { Text(resolveLabel(text)).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(13).fontWeight(FontWeight.Medium).fontColor(MUTED).width('100%') }
  @Builder private note(text: DisplayText) { Text(resolveLabel(text)).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(11).fontColor(MUTED).lineHeight(17).width('100%').margin({top:9}) }
  @Builder private action(label: DisplayText, color: string, callback: () => void, filled: boolean = false, enabled: () => boolean = () => true) {
    Text(resolveLabel(label)).fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(enabled()?(filled?'#FFFFFF':readable(color)):'#616B79').textAlign(TextAlign.Center).width('100%').constraintSize({minHeight:44}).padding({left:13,right:13,top:10,bottom:10}).backgroundColor(enabled()?(filled?readable(color):soften(color)):'#E9EDF2').borderRadius(14).enabled(!this.busy&&enabled()).accessibilityText(resolveLabel(label)+(enabled()?'':'，暂不可用')).onClick(callback)
  }
  @Builder private primaryAction(label: DisplayText, color: string, callback: () => void) {
    Text(resolveLabel(label)).fontFamily('GarageSans').fontSize(15).fontWeight(FontWeight.Medium).fontColor('#FFFFFF').textAlign(TextAlign.Center).width('100%').constraintSize({minHeight:52}).padding({left:18,right:18,top:14,bottom:14}).backgroundColor(readable(color)).borderRadius(17).enabled(!this.busy).onClick(callback)
  }
  private backLabel(fallback: string): string {
    const parent = this.parentRoutes[this.parentRoutes.length-1];
    if (parent === 'vehicle') return '返回车辆设置';
    if (parent === 'gauge') return '返回仪表设置';
    if (parent === 'tripSettings') return '返回行程设置';
    if (parent === 'appSettings') return '返回APP设置';
    if (parent === 'background') return '返回后台运行检查';
    return fallback;
  }
  @Builder private back(label: string = '返回设置', color: string = COLORS[3]) {
    Text('‹  '+this.backLabel(label)).fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(readable(color)).textAlign(TextAlign.Center).width('100%').constraintSize({minHeight:38}).padding({left:13,right:13,top:8,bottom:8}).backgroundColor(soften(color)).borderRadius(13).margin({bottom:16}).onClick(()=>{this.goBack();})
  }
  @Builder private metricBox(title: DisplayText,value: DisplayText,color: string=INK,hint: DisplayText='') {
    Column() { Text(resolveLabel(title)).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(11).fontWeight(FontWeight.Medium).fontColor(MUTED).width('100%'); Text(resolveLabel(value)).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(20).minFontSize(12).maxFontSize(20).maxLines(resolveLabel(value).includes('\n') ? 2 : 1).heightAdaptivePolicy(TextHeightAdaptivePolicy.MIN_FONT_SIZE_FIRST).fontColor(readable(color)).fontWeight(FontWeight.Medium).width('100%').margin({top:5}); if(resolveLabel(hint)){Text(resolveLabel(hint)).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(10).fontColor(MUTED).width('100%').margin({top:3})} }.padding({left:14,right:14,top:13,bottom:13}).width('100%').alignItems(HorizontalAlign.Start).backgroundColor('#F7F8FB').borderRadius(15)
  }
  @Builder private metricPair(a: DisplayText,av: DisplayText,b: DisplayText,bv: DisplayText,color: string=COLORS[0],hintA: DisplayText='',hintB: DisplayText='',rightColor: string=INK) {
    Row({space:10}) { Column(){this.metricBox(a,av,color,hintA)}.layoutWeight(1); Column(){this.metricBox(b,bv,rightColor,hintB)}.layoutWeight(1) }.width('100%').alignItems(VerticalAlign.Top).margin({top:10})
  }
  @Builder private miniMetric(title: DisplayText,value: DisplayText,hint: DisplayText,color:string) {
    Column() {
      Text(resolveLabel(title)).fontFamily('GarageSans').fontSize(10).fontWeight(FontWeight.Medium).fontColor(MUTED).maxLines(1).width('100%').textAlign(TextAlign.Center)
      Text(resolveLabel(value)).fontFamily('GarageSans').fontSize(13).minFontSize(9).maxFontSize(13).heightAdaptivePolicy(TextHeightAdaptivePolicy.MIN_FONT_SIZE_FIRST).maxLines(1).fontWeight(FontWeight.Medium).fontColor(readable(color)).width('100%').textAlign(TextAlign.Center).margin({top:4})
      Text(resolveLabel(hint)||' ').fontFamily('GarageSans').fontSize(9).minFontSize(8).maxFontSize(9).heightAdaptivePolicy(TextHeightAdaptivePolicy.MIN_FONT_SIZE_FIRST).fontColor(MUTED).maxLines(1).width('100%').textAlign(TextAlign.Center).margin({top:2})
    }.width('100%').padding({left:6,right:6,top:9,bottom:9}).backgroundColor('#F7F8FB').borderRadius(12)
  }
  @Builder private listRow(icon:string,title: DisplayText,detail: DisplayText,color:string,callback:()=>void,value: DisplayText='') {
    Row() {
      Row(){this.icon(icon,color,24)}.width(38).height(38).justifyContent(FlexAlign.Center).backgroundColor(soften(color)).borderRadius(12).margin({right:12})
      Column({space:4}){Text(resolveLabel(title)).fontFamily('GarageSans').fontSize(14).fontWeight(FontWeight.Medium).fontColor(INK).width('100%');Text(resolveLabel(detail)).fontFamily('GarageSans').fontSize(11).fontColor(MUTED).lineHeight(16).width('100%')}.layoutWeight(1).alignItems(HorizontalAlign.Start)
      if(resolveLabel(value)){Text(resolveLabel(value)).fontFamily('GarageSans').fontSize(11).fontWeight(FontWeight.Medium).fontColor(readable(color)).textAlign(TextAlign.End).constraintSize({maxWidth:85}).margin({left:8})}
      Text('›').fontFamily('GarageSans').fontSize(22).fontColor('#687486').width(22).textAlign(TextAlign.Center).margin({left:4})
    }.width('100%').constraintSize({minHeight:68}).padding({left:14,right:14,top:8,bottom:8}).enabled(!this.busy).accessibilityText(resolveLabel(title)+'，'+resolveLabel(detail)+(resolveLabel(value)?'，'+value:'')).onClick(callback)
  }
  @Builder private switchRow(icon:string,title: DisplayText,detail: DisplayText,color:string,value:() => boolean,callback:(v:boolean)=>void,available:()=>boolean=()=>true) {
    Row() {
      Row(){this.icon(icon,color,24)}.width(38).height(38).justifyContent(FlexAlign.Center).backgroundColor(soften(color)).borderRadius(12).margin({right:12})
      Column({space:4}){Text(resolveLabel(title)).fontFamily('GarageSans').fontSize(14).fontWeight(FontWeight.Medium).fontColor(INK).width('100%');if(resolveLabel(detail)){Text(resolveLabel(detail)).fontFamily('GarageSans').fontSize(11).fontColor(MUTED).lineHeight(16).width('100%')}}.layoutWeight(1).alignItems(HorizontalAlign.Start)
      Toggle({type:ToggleType.Switch,isOn:value()}).width(48).height(36).margin({left:8}).selectedColor(color).switchPointColor('#FFFFFF').enabled(!this.busy && available()).accessibilityText(resolveLabel(title)).onChange(callback)
    }.width('100%').constraintSize({minHeight:68}).padding({left:14,right:14,top:8,bottom:8})
  }
  @Builder private divider(){Divider().color('#E9EDF2').margin({left:64,right:14})}
  @Builder private readRow(name: DisplayText,value: DisplayText,color:string=INK){
    Row(){Text(resolveLabel(name)).fontFamily('GarageSans').fontSize(13).fontWeight(FontWeight.Medium).fontColor(INK).layoutWeight(1);Text(resolveLabel(value)||'等待仪表数据').fontFamily('GarageSans').fontSize(12).fontColor(resolveLabel(value)?color:MUTED).textAlign(TextAlign.End).constraintSize({maxWidth:'62%'}).margin({left:14})}.width('100%').constraintSize({minHeight:52}).padding({top:8,bottom:8})
    Divider().color('#ECEFF4')
  }
  private lightHome():boolean {
    return this.lightStage && this.prefEnabled('show_3d_vehicle');
  }
  private stageColor(dark:string,light:string):string {
    return this.lightHome() ? light : dark;
  }
  private vehicleInset():number {
    return this.lightHome() ? 22 : 0;
  }
  private vehicleHeaderSpace(preview:boolean):number {
    if(preview || !this.lightHome())return 0;
    return this.prefEnabled('odometer_display_'+this.gauge(),true)?120:94;
  }
  @Builder private vehicleArtwork(preview:boolean=false){
    Column(){
    if(this.prefEnabled('show_3d_vehicle')){
      Vehicle3D({model:this.model(),stageHeight:188,
          angle:this.currentAngle(),defaultAngle:this.defaultAngle(),
          onAngleChanged:(model:string,angle:string)=>this.selectAngle(model,angle),plate:homePlate(this.snapshot),color:this.paintValue('color'),finish:this.paintValue('finish'),trimJson:JSON.stringify(this.trimData()),lightStage:this.lightStage,headerSpace:this.vehicleHeaderSpace(preview)})
    }else{VehicleArtwork({model:this.model(),plate:homePlate(this.snapshot)})}
    }.width('calc(100% + '+(2*this.vehicleInset())+'vp)')
      .margin({left:-this.vehicleInset(),right:-this.vehicleInset(),
        top:preview?0:2-this.vehicleHeaderSpace(preview),bottom:preview?0:this.prefEnabled('show_3d_vehicle')?8:1})
  }
  @Builder private hero(icon:string,title: DisplayText,subtitle: DisplayText,status: DisplayText,color:string,overview:boolean=false) {
    Row({space:14}) {
      Row(){this.icon(icon,'#FFFFFF',32)}.width(overview?54:52).height(overview?54:52).justifyContent(FlexAlign.Center).backgroundColor('#2AFFFFFF').borderRadius(overview?16:15)
      Column(){
        Text(resolveLabel(title)).fontFamily('GarageSans').fontSize(18).fontWeight(FontWeight.Medium).fontColor('#FFFFFF').width('100%')
        Text(resolveLabel(subtitle)).fontFamily('GarageSans').fontSize(11).fontColor('#E1E0F6').lineHeight(16).width('100%').margin({top:overview?6:5})
        Text(resolveLabel(status)).fontFamily('GarageSans').fontSize(overview?11:10).fontWeight(FontWeight.Medium).fontColor('#FFFFFF').padding(overview?0:{left:9,right:9,top:5,bottom:5}).backgroundColor(overview?'#00000000':'#23FFFFFF').borderRadius(11).margin({top:7})
      }.alignItems(HorizontalAlign.Start).layoutWeight(1)
    }.width('100%').padding({left:18,right:overview?14:18,top:17,bottom:17}).linearGradient({angle:90,colors:[[overview?color:readable(color),0],[overview?'#6D529F':darken(readable(color)),1]]}).borderRadius(overview?24:22).margin({top:overview?18:12}).shadow({radius:2,color:'#16000000',offsetY:1})
  }
  @Builder private vehicleHeader() {
    Row({space:10}) {
      Text(this.name()).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(30).lineHeight(42).minFontSize(20).maxFontSize(30)
        .heightAdaptivePolicy(TextHeightAdaptivePolicy.MIN_FONT_SIZE_FIRST).fontWeight(FontWeight.Medium).fontColor(INK)
        .maxLines(1).textOverflow({overflow:TextOverflow.Ellipsis}).layoutWeight(1)
      Text(this.liveConnected?'●  仪表已连接':'○  仪表离线').fontFamily('GarageSans').fontSize(11)
        .fontColor(this.liveConnected?'#137250':'#516072').padding({left:11,right:11,top:6,bottom:6})
        .backgroundColor(this.liveConnected?'#DEF1E8':'#E6EAF0').borderRadius(16)
    }.width('100%').zIndex(1)
    Text('SUBARU  /  '+this.model()+' · '+this.transmission()).fontFamily('GarageSans').fontSize(12)
      .fontColor(MUTED).lineHeight(17).width('100%').margin({top:5}).zIndex(1)
  }
  @Builder private rangeCaption() {
    if(this.lightHome()){
      Row({space:8}){
        Text(this.homeCaption()).fontFamily('GarageSans').fontSize(11).fontColor(MUTED).layoutWeight(1)
        Text('续航说明  ›').fontFamily('GarageSans').fontSize(11).fontColor('#425E76').fontWeight(FontWeight.Medium)
      }.width('100%').constraintSize({minHeight:40}).onClick(()=>{
        const basis=this.rangeBasis();
        this.getUIContext().showAlertDialog({title:'续航说明',message:basis+'\n\n续航仅为估计结果，请合理规划加油。',confirm:{value:'知道了',action:()=>{}}});
      })
    }else{
      Text(this.homeCaption()).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(10)
        .fontColor('#AEBDD0').width('100%').margin({top:9})
    }
  }
  @Builder private home() {
    this.vehicleHeader()
    if(this.prefEnabled('odometer_display_'+this.gauge(),true)){Text(this.homeMileageLabel()).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(13).fontWeight(FontWeight.Medium).fontColor(INK).width('100%').margin({top:9}).zIndex(1)}
    Column() {
      this.vehicleArtwork()
      Row(){Column({space:1}){Text('预估剩余续航').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(11).fontColor(this.stageColor('#AEBDD0',MUTED));Text((rangeKm(this.snapshot,this.gauge(),repository.vehicle())??'—')+' km').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(42).minFontSize(24).maxFontSize(42).maxLines(1).heightAdaptivePolicy(TextHeightAdaptivePolicy.MIN_FONT_SIZE_FIRST).fontWeight(FontWeight.Medium).fontColor(isLowFuel(this.fuelPercent())?this.stageColor('#FFD166','#9F5300'):this.stageColor('#FFFFFF',INK))}.alignItems(HorizontalAlign.Start).layoutWeight(1);Text(this.homeFuelLabel()).margin({left:10}).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).textAlign(TextAlign.End).constraintSize({maxWidth:'47%'}).fontColor(this.stageColor('#D1DDEA','#455365'))}.width('100%').alignItems(VerticalAlign.Bottom)
      Progress({value:this.fuelPercent()||0,total:100,type:ProgressType.Linear}).visibility(this.fuelPercent()===null?Visibility.Hidden:Visibility.Visible).color(COLORS[0]).backgroundColor(this.stageColor('#3C4C60','#DEE3EA')).width('100%').height(6).style({strokeWidth:4}).margin({top:10})
      this.rangeCaption()
    }.width('100%').padding({left:this.lightHome()?0:18,right:this.lightHome()?0:18,top:this.lightHome()?0:14,bottom:17}).linearGradient({angle:135,colors:[[this.stageColor('#253246',PAGE),0],[this.stageColor('#0F1520',PAGE),1]]}).borderRadius(24).margin({top:this.lightHome()?8:17})
    StatisticsCard({flat:this.lightHome(),title:'本次行程 · 仪表统计',color:COLORS[0],values:this.currentMetrics('current'),target:'current',onOpen:(target:string)=>{if(target==='current')this.showCurrent();else if(target)this.navigate(target);}})
    StatisticsCard({flat:this.lightHome(),title:'累计驾驶 · 自仪表开始记录',color:COLORS[3],values:this.currentMetrics('total'),onOpen:(target:string)=>{if(target==='current')this.showCurrent();else if(target)this.navigate(target);}})
    if(this.prefEnabled('show_since_refuel_'+this.gauge(),false)){StatisticsCard({flat:this.lightHome(),title:'上次加油以来 · 仪表自动判断',color:COLORS[1],values:this.currentMetrics('refuel'),target:'refuel',onOpen:(target:string)=>{if(target==='current')this.showCurrent();else if(target)this.navigate(target);}})}
    if(this.prefEnabled('show_custom_trip_'+this.gauge(),false)){StatisticsCard({flat:this.lightHome(),title:this.customTitle(),color:COLORS[2],values:this.currentMetrics('custom'),target:'custom',onOpen:(target:string)=>{if(target==='current')this.showCurrent();else if(target)this.navigate(target);}})}
    if(this.lightHome()){Divider().strokeWidth(0.5).color('#DAE0E8')}
    Row({space:12}){Row().width(10).height(10).borderRadius(5).backgroundColor(this.liveConnected?'#28B978':'#AEB7C3');Column({space:4}){Text(this.homeSyncStatus()).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(13).fontWeight(FontWeight.Medium).fontColor(INK);Text(this.homeClock()).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(10).fontColor(MUTED)}.layoutWeight(1).alignItems(HorizontalAlign.Start);Text(this.bound?'立即同步':'绑定仪表').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(11).fontColor(INK).fontWeight(FontWeight.Medium).constraintSize({minHeight:38}).padding({left:12,right:12,top:8,bottom:8}).backgroundColor('#E9EDF2').borderRadius(12).enabled(!this.busy).onClick(()=>{if(this.bound)this.sync();else this.navigate('binding',3);})}.width('100%').padding({left:this.lightHome()?0:16,right:this.lightHome()?0:12,top:this.lightHome()?18:14,bottom:14})
      .backgroundColor(this.stageColor('#FFFFFF','#00000000')).borderRadius(22).shadow({radius:2,color:this.stageColor('#12000000','#00000000'),offsetY:1}).margin({top:this.lightHome()?0:10})
  }
  private tripStatus(r:Row):string{return Number(r.trip_id)===0?(this.liveConnected?'进行中':'未归档 · 缓存'):Number(r.trip_id)<0?'手动拆分':inconsistentTime(r)?'待核实':r.data_revised===1?'测试数据':r.time_revised===1?'已修订':validTripTime(r)?'已同步':'时间未知';}
  private tripStatusColor(r:Row):string{return this.tripStatus(r)==='已修订'?COLORS[1]:['待核实','测试数据','时间未知'].includes(this.tripStatus(r))?'#B56F23':COLORS[0];}
  private tripTimeLabel(r:Row):string{if(Number(r.trip_id)===0)return validTripTime(r)?timeText(Number(r.start_epoch_s))+' 开始 · '+(this.liveConnected?'随仪表更新':'等待连接后更新'):'开始时间未知 · 连接授时后更新';if(!validTripTime(r))return '升级前记录或本次行程未完成手机授时';const d=new Date(Number(r.start_epoch_s)*1000),start=timeText(Number(r.start_epoch_s)),end=timeText(Number(r.end_epoch_s));return start.substring(0,10).replace(/-/g,'.')+' 星期'+['日','一','二','三','四','五','六'][d.getDay()]+' · '+start.substring(11)+' → '+(start.substring(0,10)===end.substring(0,10)?end.substring(11):end.substring(5));}
  @Builder private tripStripMetric(title:string,value:string,color:string,size:number){Column({space:3}){Text(title).fontFamily('GarageSans').fontSize(10).fontWeight(FontWeight.Medium).fontColor(MUTED);Text(value).fontFamily('GarageSans').fontSize(size).minFontSize(12).maxFontSize(size).heightAdaptivePolicy(TextHeightAdaptivePolicy.MIN_FONT_SIZE_FIRST).maxLines(1).fontWeight(FontWeight.Medium).fontColor(readable(color))}.width('100%').alignItems(HorizontalAlign.Start)}
  @Builder private history() {
    Row(){Column(){this.title('驾驶足迹','按每日里程回看驾驶节奏 · 数据仅保存在本机')}.layoutWeight(1);Text(this.revisionMode?'完成修订':'修订记录').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor(this.revisionMode?'#FFFFFF':COLORS[1]).constraintSize({minHeight:40}).textAlign(TextAlign.Center).padding({left:14,right:14,top:9,bottom:9}).margin({left:10}).backgroundColor(this.revisionMode?COLORS[1]:soften(COLORS[1])).borderRadius(14).onClick(()=>this.revisionMode=!this.revisionMode)}.width('100%')
    if (this.prefEnabled('overflow_'+this.gauge(),false)) {
      Text('仪表曾发生队列溢出，部分旧行程可能缺失。').fontFamily('GarageSans').fontSize(13).fontColor(readable(COLORS[1])).width('100%').margin({top:12})
    }
    Text(this.snapshot.tables.trips.length+' 次已归档 · '+this.driving.complete+' 次时间完整'+(this.driving.vehicle.some((r:Row)=>Number(r.trip_id)===0)?(this.liveConnected?' · 1 次当前驾驶':' · 1 次未归档缓存'):'')+' · 记录仅保存在本机').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor(MUTED).width('100%').margin({top:7})
    Column(){this.sectionTitle('驾驶总览');this.metricPair('累计里程',() => (this.driving.totals.distance/1000).toFixed(1)+' km','驾驶日',() => this.driving.totals.days+' 天');this.metricPair('行程记录',() => this.driving.vehicle.length+' 次','驾驶时长',() => preciseDuration(this.driving.totals.duration),INK);this.metricPair('平均每次行程',() => this.driving.vehicle.length?(this.driving.totals.distance/1000/this.driving.vehicle.length).toFixed(1)+' km':'—','总平均油耗',() => this.average([this.driving.totals.distance,this.driving.totals.duration,this.driving.totals.fuel]),COLORS[0],'',() => '累计消耗 '+(this.driving.totals.fuel/1000).toFixed(2)+' L',COLORS[0])}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    Column(){
      this.sectionTitle('驾驶日历')
      Row(){Text('‹').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(22).fontColor(this.previousYear()===this.calendarYear?'#616B79':readable(COLORS[0])).textAlign(TextAlign.Center).width(48).height(40).backgroundColor(this.previousYear()===this.calendarYear?'#F4F6F9':soften(COLORS[0])).borderRadius(14).enabled(this.previousYear()!==this.calendarYear).onClick(()=>this.setYear(this.previousYear()));Text(this.calendarYear+' 年').layoutWeight(1).textAlign(TextAlign.Center).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(16).fontWeight(FontWeight.Medium);Text('›').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(22).fontColor(this.nextYear()===this.calendarYear?'#616B79':readable(COLORS[0])).textAlign(TextAlign.Center).width(48).height(40).backgroundColor(this.nextYear()===this.calendarYear?'#F4F6F9':soften(COLORS[0])).borderRadius(14).enabled(this.nextYear()!==this.calendarYear).onClick(()=>this.setYear(this.nextYear()))}.width('100%').margin({top:7})
      Row() {
        Stack({alignContent:Alignment.TopStart}) {
          ForEach(['一','三','五','日'],(label:string,index:number)=>{
            Text(label).fontFamily('GarageSans').fontSize(10).lineHeight(12).fontColor(MUTED)
              .position({x:2,y:20+index*30})
          })
        }.width(22).height(133)
        Scroll(this.calendarScroller) {
          CalendarHeatmap({weeks:this.calendarWeeks,onSelect:(detail:string)=>{this.calendarDetail=detail;}})
        }.layoutWeight(1).height(133).scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
          .onAppear(()=>{setTimeout(():void=>{this.calendarScroller.scrollEdge(Edge.End);},100);})
      }.width('100%').margin({top:9})
      Row({space:5}){Text('0km').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(11).fontColor(MUTED);ForEach(['#E8ECF1','#D5EEF6','#8AD2E5','#45A6C9','#196894'],(c:string)=>{Rect().width(13).height(13).radius(3).fill(c)});Text('100km+').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(11).fontColor(readable(COLORS[0]))}.width('100%').justifyContent(FlexAlign.End).accessibilityText('每日里程颜色图例，从零公里到一百公里以上')
      Text(this.calendarDetail).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor(MUTED).width('100%').padding(12).backgroundColor('#F7F8FB').borderRadius(13).margin({top:6})
      this.note('包含当前驾驶，随仪表快照更新；按开始日期统计，时间未知的行程仅计入总览。')
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    Text('历史驾驶记录').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(19).fontWeight(FontWeight.Medium).fontColor(INK).width('100%').margin({top:22});this.note('点击记录卡查看里程、油耗与驾驶表现')
    ForEach(this.visibleTrips,(r:Row,index:number)=>{
      Column(){
        if(index===0||tripMonth(r)!==tripMonth(this.visibleTrips[index-1])){Text((tripMonth(r)==='时间未知'?'时间未知':tripMonth(r).replace('-','年')+'月')+' · '+this.driving.months[tripMonth(r)]+' 次行程').fontFamily('GarageSans').fontSize(13).fontWeight(FontWeight.Medium).fontColor(readable(COLORS[0])).width('100%').padding({left:11,right:11,top:8,bottom:8}).backgroundColor('#EEF1F5').margin({bottom:12})}
        Row({space:12}){
          Column(){Text(validTripTime(r)?Number(timeText(Number(r.start_epoch_s)).substring(5,7))+'月':'时间').fontFamily('GarageSans').fontSize(10).fontColor(readable(COLORS[0]));Text(validTripTime(r)?String(Number(timeText(Number(r.start_epoch_s)).substring(8,10))):'?').fontFamily('GarageSans').fontSize(21).fontColor(readable(COLORS[0])).fontWeight(FontWeight.Medium)}.width(52).height(58).justifyContent(FlexAlign.Center).padding(5).backgroundColor('#E9F4F8').borderRadius(14)
          Column({space:5}){Row(){Text(Number(r.trip_id)===0?'本次驾驶':'行程 #'+displayTripId(Number(r.trip_id))).fontFamily('GarageSans').fontSize(15).fontWeight(FontWeight.Medium).fontColor(INK).layoutWeight(1).maxLines(1).textOverflow({overflow:TextOverflow.Ellipsis});Text(this.tripStatus(r)).fontFamily('GarageSans').fontSize(10).fontWeight(FontWeight.Medium).fontColor(readable(this.tripStatusColor(r))).padding({left:9,right:9,top:4,bottom:4}).constraintSize({minHeight:26}).backgroundColor(soften(this.tripStatusColor(r))).borderRadius(12)}.width('100%');Text(this.tripTimeLabel(r)).fontFamily('GarageSans').fontSize(12).fontColor(MUTED).maxLines(2).width('100%')}.layoutWeight(1).alignItems(HorizontalAlign.Start)
          Text('›').fontFamily('GarageSans').fontSize(24).fontColor('#687486').width(24).textAlign(TextAlign.End)
        }.width('100%')
        Row({space:8}){Column(){this.tripStripMetric('行程里程',(Number(r.distance_m)/1000).toFixed(1)+' km',COLORS[0],17)}.layoutWeight(1);Column(){this.tripStripMetric('驾驶时长',hhmm(Number(r.duration_s)),INK,16)}.layoutWeight(1);Column(){this.tripStripMetric('平均油耗',(Number(r.avg_l100_x100)/100).toFixed(1)+' L/100km',INK,16)}.layoutWeight(1)}.width('100%').padding({left:12,right:12,top:10,bottom:10}).backgroundColor('#F7F8FB').borderRadius(15).margin({top:12})
        Text('消耗燃油 '+(Number(r.fuel_ml)/1000).toFixed(2)+' L'+(Number(r.duration_s)>0?' · 平均 '+(Number(r.distance_m)/Number(r.duration_s)*3.6).toFixed(1)+' km/h':'')).fontFamily('GarageSans').fontSize(11).fontColor(MUTED).width('100%').margin({top:10})
        if(this.revisionMode&&Number(r.trip_id)!==0){Row({space:8}){Blank();Text('修改时间').fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(readable(COLORS[0])).height(40).constraintSize({minWidth:92}).textAlign(TextAlign.Center).padding({left:14,right:14}).backgroundColor('#E9F4F8').borderRadius(13).onClick(()=>{this.edit('trips',r);this.timeOnly=true;});Text('删除').fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor('#B3261E').height(40).constraintSize({minWidth:72}).textAlign(TextAlign.Center).padding({left:14,right:14}).backgroundColor('#FCEBF0').borderRadius(13).onClick(()=>{this.selected=r;this.selectedTable='trips';this.confirmDelete();})}.width('100%').margin({top:12})}
      }.padding(14).width('100%').backgroundColor('#FFFFFF').borderRadius(18).shadow({radius:2,color:'#12000000',offsetY:1}).margin({bottom:10}).onClick(()=>this.details(r,'trips'))
    },(r:Row,index:number)=>JSON.stringify(r)+'|'+this.liveConnected+'|'+index+'|'+this.driving.months[tripMonth(r)]+'|'+this.revisionMode)
    if(!this.visibleTrips.length){Text('还没有同步行程\n仪表连接后会自动保存到手机').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(15).fontColor(MUTED).textAlign(TextAlign.Center).padding(34).width('100%').backgroundColor('#FFFFFF').borderRadius(18).shadow({radius:2,color:'#12000000',offsetY:1})}
    if(this.visibleTrips.length<this.matchingTripCount){this.action('加载更多',COLORS[0],()=>{this.tripLimit+=100;this.filterLists();})}
  }

  private ledgerHistory(): Row[] { return this.snapshot.tables.expenses.filter((r:Row)=>!this.gauge()||r.device_id===this.gauge()||r.device_id==='local').slice().sort((a:Row,b:Row)=>Number(b.date_epoch_day)-Number(a.date_epoch_day)); }
  private ledgerYears(): string[] { return Array.from(new Set(this.ledgerHistory().concat(this.rows('fuel')).map((r:Row)=>dayText(Number(r.date_epoch_day)).substring(0,4)).concat([today().substring(0,4),this.ledgerYear]))).sort().reverse(); }
  private ledgerSummary(annual:boolean): LedgerTotal { return ledgerTotal(this.rows('fuel'),this.ledgerHistory(),this.ledgerYear+(annual?'':'-'+this.ledgerMonth),this.refinedAccounting); }
  private ledgerRecords(section:string): Row[] { return this.rows('expenses').filter((r:Row)=>dayText(Number(r.date_epoch_day)).startsWith(this.ledgerYear)&&ledgerSection(r)===section); }
  private ledgerEdit(section:string,row:Row|null=null): void {
    this.ledgerMore=this.refinedAccounting||['insurance','inspection'].includes(section);
    this.edit('expenses',row);
    if(row&&section==='maintenance'){
      this.setField('category','1');this.setField('maintenance',String(resolvedMaintenance(row)));
      if(ledgerRepair(row))this.setField('ledger_kind','repair');
      return;
    }
    if(!row){
      this.setField('category','2');this.setField('maintenance','');this.setField('odometer','');
      this.setField('title',section==='income'?'他人付款':section==='insurance'?'保险':section==='inspection'?'年审':section==='paperwork'?'证件手续':section==='asset'?'配件用品':'停车');
      this.setField('income',section==='income'?'1':'0');
    }
    this.setField('ledger_kind',section);
    if(section==='insurance'){
      if(!row)this.setField('start_epoch_day',this.fieldValue('date'));
      if(this.fieldValue('start_epoch_day')&&!this.fieldValue('due_epoch_day'))this.setField('due_epoch_day',dayText(annualInsuranceEnd(parseDay(this.fieldValue('start_epoch_day')))));
    }
    if(section==='inspection'){
      const profile=registration(this.snapshot,this.gauge());
      if(profile&&!this.fieldValue('start_epoch_day'))this.setField('start_epoch_day',dayText(profile.registeredDay));
      if(profile&&profile.inspectionDueDay!==null&&!this.fieldValue('due_epoch_day'))this.setField('due_epoch_day',dayText(profile.inspectionDueDay));
    }
    this.insuranceInitialized=section==='insurance';
    this.ordinaryStart=this.insuranceInitialized?'':this.fieldValue('start_epoch_day');
    this.ordinaryDue=this.insuranceInitialized?'':this.fieldValue('due_epoch_day');
    this.insuranceDraftStart=this.insuranceInitialized?this.fieldValue('start_epoch_day'):'';
    this.insuranceDraftDue=this.insuranceInitialized?this.fieldValue('due_epoch_day'):'';
    this.insuranceLinked=!row&&this.insuranceInitialized;
    this.insuranceAutoEnd=this.insuranceInitialized&&(!row||row.due_epoch_day==null||row.start_epoch_day!=null&&Number(row.due_epoch_day)===annualInsuranceEnd(Number(row.start_epoch_day)));
  }
  private ledgerTitleChanged(title:string):void {
    const wasInsurance=this.fieldValue('ledger_kind')==='insurance';this.setField('title',title);
    if(this.fieldValue('income')==='1'){this.setField('ledger_kind','income');return;}
    const kind=title==='保险'?'insurance':title==='年审'?'inspection':title==='证件手续'? 'paperwork':['配件用品','车辆配件'].includes(title)?'asset':'daily';
    if(wasInsurance&&kind!=='insurance'){this.insuranceDraftStart=this.fieldValue('start_epoch_day');this.insuranceDraftDue=this.fieldValue('due_epoch_day');this.setField('start_epoch_day',this.ordinaryStart);this.setField('due_epoch_day',this.ordinaryDue);}
    if(!wasInsurance&&kind==='insurance'){
      this.ordinaryStart=this.fieldValue('start_epoch_day');this.ordinaryDue=this.fieldValue('due_epoch_day');this.ledgerMore=true;
      if(!this.insuranceInitialized){this.insuranceDraftStart=this.ordinaryStart||this.fieldValue('date');this.insuranceDraftDue=this.ordinaryDue||dayText(annualInsuranceEnd(parseDay(this.insuranceDraftStart)));this.insuranceInitialized=true;this.insuranceAutoEnd=true;this.insuranceLinked=!this.selected&&!this.ordinaryStart;}
      this.setField('start_epoch_day',this.insuranceDraftStart);this.setField('due_epoch_day',this.insuranceDraftDue);
    }
    this.setField('ledger_kind',kind);
  }
  private editMaintenance(repair:boolean):void {
    this.edit('expenses',null);
    this.setField('category','1');this.setField('ledger_kind',repair?'repair':'maintenance');
    if(repair){this.setField('maintenance','4');this.setField('title','');this.setField('otherServices','');this.selectedServices=[];}
  }
  private assetExit(root:Row,sale:boolean):void { this.ledgerEdit(sale?'asset_sale':'asset_retire');this.assetRoot=String(root.transfer_id);this.setField('title',sale?'配件出售':'资产移除');this.setField('amount',sale?'':'0');this.setField('item_name',assetLabel(root)); }
  private viewAsset(row:Row):void {
    const cancelled=this.ledgerHistory().some((r:Row)=>r.ledger_kind==='asset_cancel'&&r.asset_ref===row.transfer_id);
    this.getUIContext().showAlertDialog({title:assetLabel(row),message:dayText(Number(row.date_epoch_day))+' · '+row.title+' · '+this.cash(Number(row.amount))+'\n'+String(row.note||'')+'\n'+(cancelled?'该事件已在旧版撤销。':'正常出售或移除保留历史；撤销并删除会删除选中的记录。'),primaryButton:{value:'关闭',action:()=>{}},secondaryButton:{value:row.ledger_kind==='asset_cancel'?'查看原记录':'撤销并删除',action:()=>{if(row.ledger_kind==='asset_cancel'){const root=this.ledgerHistory().find((r:Row)=>r.transfer_id===row.asset_ref);if(root)this.viewAsset(root);}else{this.selected=row;this.selectedTable='expenses';this.confirmDelete();}}}});
  }
  private ledgerScrollKey():string {
    const income=this.refinedAccounting&&this.accountingSection===3&&!this.ledgerPage&&this.dailyIncome;
    return 'ledger|'+this.refinedAccounting+'|'+this.accountingSection+'|'+this.ledgerPage+'|'+income;
  }
  private restoreLedgerScroll():void {
    setTimeout(():void=>this.pageScroller.scrollTo({xOffset:0,yOffset:this.scrollPositions[this.ledgerScrollKey()]||0}),0);
  }
  private ledgerGo(page:string,section:number=this.accountingSection,income:boolean=this.dailyIncome):void {
    this.scrollPositions[this.ledgerScrollKey()]=this.pageScroller.currentOffset().yOffset;
    if(page==='statistics')this.ledgerReturn=this.accountingSection;
    this.ledgerPage=page;this.accountingSection=section;this.dailyIncome=income;
    this.restoreLedgerScroll();
  }
  private switchLedger():void {
    this.localAction(async()=>{
      this.scrollPositions[this.ledgerScrollKey()]=this.pageScroller.currentOffset().yOffset;
      const next=switchLedgerMode(this.accountingSection,this.ledgerPage,this.dailyIncome,this.refinedAccounting);
      const back=switchLedgerMode(this.ledgerReturn,'',false,this.refinedAccounting);
      await repository.setRefinedAccounting(!this.refinedAccounting);
      this.ledgerReturn=back.section;
      this.refinedAccounting=repository.refinedAccounting();
      this.accountingSection=next.section;this.ledgerPage=next.page;this.dailyIncome=next.income;
      this.restoreLedgerScroll();
    });
  }
  private ledgerMonthLabel(records:Row[],month:string):string {const rows=records.filter((r:Row)=>dayText(Number(r.date_epoch_day)).startsWith(month));return rows.some((r:Row)=>assetEvent(r))?'有效净支出 '+this.cash(ledgerMonthNet(rows,this.ledgerHistory(),month)):rows.some((r:Row)=>r.income===1)&&rows.some((r:Row)=>r.income!==1)?'净支出 '+this.cash(ledgerMonthNet(rows,this.ledgerHistory(),month)):this.cash(sum(rows,'amount'));}
  private ledgerSubhead(r:Row):string {
    const detail=[r.odometer_km==null?'':Number(r.odometer_km).toFixed(1)+' km',String(r.note||'')].filter((v:string)=>!!v.trim()).join('  ·  ');
    return [String(r.item_name||''),String(r.party||''),detail].filter((v:string)=>!!v.trim()).join(' · ');
  }
  private expenseIcon(title:string):number {return title==='年审'?6:dailyKind(title);}
  private ledgerColor(r:Row):string {return r.category===1?COLORS[1]:DAILY_COLORS[this.expenseIcon(String(r.title))];}
  @Builder private ledgerList(title:string,records:Row[],emptyMessage:string='还没有记录',held:boolean=false) {
    Column(){
      this.sectionTitle(title)
      ForEach(records,(r:Row,i:number)=>{
        if(i===0||this.monthLabel(r)!==this.monthLabel(records[i-1])){
          Row(){
            Text(this.monthLabel(r)).fontFamily('GarageSans').fontSize(13).fontWeight(FontWeight.Medium).fontColor(readable(COLORS[r.category===1?1:2]))
            Divider().layoutWeight(1).color('#E0E4EB').margin({left:10,right:10})
            Text(records.filter((x:Row)=>this.monthLabel(x)===this.monthLabel(r)).length+' 笔 · '+this.ledgerMonthLabel(records,dayText(Number(r.date_epoch_day)).substring(0,7))).fontFamily('GarageSans').fontSize(10).fontColor(MUTED).fontWeight(FontWeight.Medium)
          }.width('100%').padding({left:2,right:2,top:6,bottom:3}).margin({top:i===0?9:14})
        }
        Row(){
          this.dateBadge(r,this.ledgerColor(r))
          Column({space:4}){
            Row({space:7}){
              Image($rawfile('icons/expense-'+(r.category===1?4:this.expenseIcon(String(r.title)))+'.svg')).width(18).height(18).fillColor(this.ledgerColor(r))
              Text(ledgerHeading(r,this.ledgerHistory())).fontFamily('GarageSans').fontSize(14).fontWeight(FontWeight.Medium).fontColor(INK).layoutWeight(1)
            }.width('100%')
            if(r.category===1){Text(String(r.title)).fontFamily('GarageSans').fontSize(12).fontColor(MUTED).lineHeight(17)}
            if(this.ledgerSubhead(r)){Text(this.ledgerSubhead(r)).fontFamily('GarageSans').fontSize(11).fontColor(MUTED).lineHeight(16)}
          }.layoutWeight(1).alignItems(HorizontalAlign.Start).margin({left:12,right:10})
          Column({space:2}){
            Text((r.income===1?'+':'')+this.cash(Number(r.amount))).fontFamily('GarageSans').fontSize(15).fontWeight(FontWeight.Medium).fontColor(readable(this.ledgerColor(r)))
            Text('›').fontFamily('GarageSans').fontSize(22).fontColor('#A8AFBA')
          }.alignItems(HorizontalAlign.End)
        }.width('100%').padding(12).backgroundColor('#F7F8FB').borderRadius(16).margin({top:9}).onClick(()=>held?this.chooseAsset(r):assetEvent(r)?this.viewAsset(r):this.ledgerEdit(ledgerSection(r),r))
      })
      if(!records.length){this.empty(emptyMessage,'点击上方按钮添加第一条记录')}
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
  }
  private chooseAsset(row:Row):void {this.getUIContext().showActionSheet({title:assetLabel(row),message:'选择资产操作',sheets:[{title:'查看登记',action:()=>this.viewAsset(row)},{title:'出售（记录收入）',action:()=>this.assetExit(row,true)},{title:'移除（不产生收入）',action:()=>this.assetExit(row,false)}]});}
  @Builder private assetsSection(){
    Row(){this.primaryAction('＋  登记资产',COLORS[3],()=>this.ledgerEdit('asset'))}.width('100%').margin({top:14})
    Column(){
      this.sectionTitle('资产概览')
      this.metricPair('当前持有',() => heldAssets(this.ledgerHistory()).length+' 件','登记成本',() => this.cash(sum(heldAssets(this.ledgerHistory()),'amount')),COLORS[3],'','',COLORS[1])
      Text('当前清单跨年份展示；历史按上方年份筛选。登记成本不代表当前市值。').fontFamily('GarageSans').fontSize(11).fontColor(MUTED).width('100%').margin({top:6})
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
    this.ledgerList('持有清单',heldAssets(this.ledgerHistory()),'暂无持有资产',true)
    this.ledgerList(this.ledgerYear+' 年资产全部历史',this.ledgerHistory().filter((r:Row)=>assetEvent(r)&&dayText(Number(r.date_epoch_day)).startsWith(this.ledgerYear)),'该年暂无资产记录')
  }
  @Builder private ledgerOverview(){
    Row({space:10}){
      ForEach([false,true],(annual:boolean)=>{
        this.ledgerPeriodCard(annual,this.ledgerSummary(annual))
      })
    }.width('100%').margin({top:6})
    this.heldAssetSummary(heldAssets(this.ledgerHistory()))
  }
  @Builder private ledgerPeriodCard(annual:boolean,summary:LedgerTotal){
    Column(){
      Text((annual?this.ledgerYear+' 年':Number(this.ledgerMonth)+' 月')+'账本  ›').fontFamily('GarageSans').fontSize(12).fontColor(readable(COLORS[3]))
      this.ledgerMetric('支出',summary.total,readable(COLORS[1]))
      this.ledgerMetric('收入',summary.income,readable(COLORS[2]))
      this.ledgerMetric('净支出',summary.net,INK)
      this.ledgerMetric('非固资净支出',summary.nonAssetNet,INK)
    }.layoutWeight(1).alignItems(HorizontalAlign.Start).padding({left:10,right:10,top:8,bottom:8}).backgroundColor('#FFFFFF').borderRadius(18).onClick(()=>this.ledgerGo('statistics'))
  }
  @Builder private ledgerMetric(title:string,value:number,color:string){
    Row(){
      Text(title).fontFamily('GarageSans').fontSize(11).fontColor(MUTED).layoutWeight(1)
      Text(this.cash(value)).fontFamily('GarageSans').fontSize(13).fontWeight(FontWeight.Medium).fontColor(color)
    }.width('100%').margin({top:2})
  }
  @Builder private heldAssetSummary(held:Row[]){
    Row({space:12}){
      Text('固定资产').fontFamily('GarageSans').fontSize(13).fontWeight(FontWeight.Medium).fontColor(INK).layoutWeight(1)
      Text('数目：'+held.length).fontFamily('GarageSans').fontSize(12).fontColor(MUTED)
      Text('价值：'+this.cash(sum(held,'amount'))).fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(INK)
    }.width('100%').padding({left:12,right:12,top:9,bottom:9}).backgroundColor('#FFFFFF').borderRadius(18).margin({top:5})
  }
  private ledgerVisibleMonths():MonthCost[]{
    const months=this.rows('fuel').concat(this.rows('expenses')).map((r:Row)=>dayText(Number(r.date_epoch_day)).substring(0,7)).sort();
    if(!months.length)return [];
    const last=months[months.length-1]>today().substring(0,7)?months[months.length-1]:today().substring(0,7);
    return this.ledgerMonths().filter((m:MonthCost)=>m.label>=months[0]&&m.label<=last);
  }
  private ledgerMonths():MonthCost[]{
    const fuel=this.rows('fuel'),expenses=this.ledgerHistory();
    return [0,1,2,3,4,5,6,7,8,9,10,11].map((i:number):MonthCost=>{
      const label=this.ledgerYear+'-'+String(i+1).padStart(2,'0'),t=ledgerTotal(fuel,expenses,label,this.refinedAccounting);
      return {label,fuel:t.fuel,maintenance:t.fixed,daily:t.daily,assets:t.assets,income:t.income,total:t.total};
    });
  }
  private basicDailyNames():string[]{return ['停车','通行','车辆洗护','维修','配件用品','保险','年审','证件手续','违章','其他'];}
  private sliceColor(i:number,income:boolean):string {return !income&&!this.refinedAccounting?[...DAILY_COLORS.slice(0,6),DAILY_COLORS[6],...DAILY_COLORS.slice(6)][i]:[COLORS[2],COLORS[0],COLORS[1],COLORS[3],'#D38B40','#7B9357','#857AA2'][i%7];}
  private categoryTitle(r:Row):string {return r.title==='车辆配件'?'配件用品':this.basicDailyNames().includes(String(r.title))?String(r.title):'其他';}
  private ledgerSlices(income:boolean):Metric[] {
    const rows=this.dailyLedgerRows(income),basic=!income&&!this.refinedAccounting;
    const names=income?Array.from(new Set(['他人付款','报销','补贴','保险赔付','配件出售','其他收入'].concat(rows.map((r:Row)=>String(r.title))))):this.refinedAccounting?Array.from(new Set(rows.map((r:Row)=>String(r.title)))):this.basicDailyNames();
    return names.map((name:string):Metric=>{
      const group=rows.filter((r:Row)=>(basic?this.categoryTitle(r):r.title)===name);
      return {label:name,value:sum(group,'amount'),detail:group.length+' 笔'};
    });
  }
  private dailyLedgerRows(income:boolean):Row[]{return this.rows('expenses').filter((r:Row)=>dayText(Number(r.date_epoch_day)).startsWith(this.ledgerYear)&&(income?r.income===1:r.income!==1&&!['asset_sale','asset_retire'].includes(String(r.ledger_kind))&&(this.refinedAccounting?!['maintenance','insurance','inspection','paperwork','asset'].includes(ledgerSection(r)):ledgerSection(r)!=='maintenance')));}
  @Builder private dailyBreakdown(income:boolean){
    this.dailyChart(income,this.ledgerSlices(income),sum(this.dailyLedgerRows(income),'amount'))
  }
  @Builder private dailyChart(income:boolean,slices:Metric[],total:number){
    Column(){
      this.sectionTitle(() => this.ledgerYear+' 年'+(income?'收入构成':this.refinedAccounting?'日常支出构成':'小类花费'))
      ReplicaChart({kind:'daily',points:slices,centerLabel:income?'年度收入':'年度日常',sliceColors:slices.map((m:Metric,i:number)=>this.sliceColor(i,income))}).margin({top:income||this.refinedAccounting?8:6})
      ForEach(slices,(m:Metric,i:number)=>{
        if(!income&&!this.refinedAccounting){
          Row(){
            Image($rawfile('icons/expense-'+this.expenseIcon(m.label)+'.svg')).width(20).height(20).margin({right:8}).fillColor(this.sliceColor(i,false))
            Text(m.label+'  ·  '+m.detail).fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(INK).layoutWeight(1)
            Text(this.cash(m.value)+'  ·  '+(total>0?Math.round(m.value/total*100):0)+'%').fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(readable(this.sliceColor(i,false)))
          }.width('100%').margin({top:i===0?7:11})
          Progress({value:m.value,total:total||1,type:ProgressType.Linear}).color(this.sliceColor(i,false)).backgroundColor('#E8ECF1').width('100%').margin({top:3})
        }else if(m.value>0){
          Row(){
            Text('● '+m.label).fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(readable(this.sliceColor(i,income))).layoutWeight(1)
            Text(this.cash(m.value)+' · '+(total>0?Math.round(m.value/total*100):0)+'%').fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(INK)
          }.width('100%').margin({top:9})
        }
      })
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
  }
  @Builder private dailyLedger(){
    if(this.refinedAccounting){
      Row(){
        ForEach(['支出','收入'],(name:string,i:number)=>{
          Text(name).fontFamily('GarageSans').fontSize(13).fontWeight(FontWeight.Medium).fontColor(this.dailyIncome===(i===1)?'#FFFFFF':MUTED).layoutWeight(1).height(42).textAlign(TextAlign.Center).backgroundColor(this.dailyIncome===(i===1)?readable(COLORS[2]):'#00000000').borderRadius(14).onClick(()=>this.ledgerGo('',3,i===1))
        })
      }.width('100%').padding(4).backgroundColor('#E8EBF1').borderRadius(18).margin({top:14})
      Row(){this.primaryAction(() => this.dailyIncome?'＋  记录收入':'＋  记录支出',COLORS[2],()=>this.ledgerEdit(this.dailyIncome?'income':'daily'))}.width('100%').margin({top:12})
      this.dailyBreakdown(this.dailyIncome)
      this.ledgerList(this.dailyIncome?'收入记录':'日常支出',this.dailyLedgerRows(this.dailyIncome))
    }else{
      Row(){this.primaryAction('＋  记录日常花费',COLORS[2],()=>this.ledgerEdit('daily'))}.width('100%').margin({top:16})
      Row(){this.action('收入记录 ›',COLORS[2],()=>this.ledgerGo('income'))}.width('100%').margin({top:8})
      Row(){this.action('资产清单与完整历史 ›',COLORS[3],()=>this.ledgerGo('assets'))}.width('100%').margin({top:6})
      Column(){
        this.sectionTitle(() => Number(this.ledgerMonth)+' 月概览')
        this.metricPair(() => Number(this.ledgerMonth)+' 月日常花费',() => this.cash(sum(inMonth(this.dailyLedgerRows(false),this.ledgerYear+'-'+this.ledgerMonth),'amount')),() => this.ledgerYear+' 年日常花费',() => this.cash(sum(this.dailyLedgerRows(false),'amount')),COLORS[2],'',() => this.dailyLedgerRows(false).length+' 笔记录')
        Text('停车、通行、车辆洗护、配件用品、保险、证件手续、年审、违章及其他；维修统一在保养/维修中记录。').fontFamily('GarageSans').fontSize(12).fontColor(MUTED).width('100%').margin({top:7})
      }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
      this.dailyBreakdown(false)
      this.ledgerList('最近记录',this.dailyLedgerRows(false),'还没有日常花费记录')
    }
  }
  private statisticsLabels():string[] {
    return this.refinedAccounting?['加油','固定开销','日常','资产']:['加油','保养/维修','日常'];
  }
  @Builder private statisticsOverview(month:LedgerTotal,year:LedgerTotal) {
    Column(){
      Text(Number(this.ledgerMonth)+' 月净支出').fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor('#E0E1F6')
      Text(this.cash(month.net)).fontFamily('GarageSans').fontSize(31).fontWeight(FontWeight.Medium).fontColor('#FFFFFF').margin({top:6})
      Text(this.ledgerYear+' 年净支出  '+this.cash(year.net)).fontFamily('GarageSans').fontSize(14).fontWeight(FontWeight.Medium).fontColor('#EFECFA').margin({top:8})
      Text(Number(this.ledgerMonth)+' 月支出 '+this.cash(month.total)+' · 收入 '+this.cash(month.income)).fontFamily('GarageSans').fontSize(11).fontColor('#FFFFFF').margin({top:6})
      Text('全年支出 '+this.cash(year.total)+' · 收入 '+this.cash(year.income)).fontFamily('GarageSans').fontSize(11).fontColor('#D3D0ED').margin({top:5})
    }.padding({left:20,right:20,top:18,bottom:19}).width('100%').alignItems(HorizontalAlign.Start).linearGradient({angle:90,colors:[['#5258A4',0],['#6D529F',1]]}).borderRadius(22).margin({top:16})
  }
  private statisticsCategories(year:LedgerTotal):Metric[] {
    const amounts=[year.fuel,year.fixed,year.daily,year.assets];
    return this.statisticsLabels().map((name:string,i:number):Metric=>({
      label:name,value:amounts[i],detail:(year.total>0?Math.round(amounts[i]/year.total*100):0)+'%'
    }));
  }
  @Builder private statisticsBreakdown(year:LedgerTotal) {
    Column(){
      this.sectionTitle(() => this.ledgerYear+' 年分类构成')
      ForEach(this.statisticsCategories(year),(m:Metric,i:number)=>{
        Row(){
          Text('●  '+m.label).fontFamily('GarageSans').fontSize(13).fontWeight(FontWeight.Medium).fontColor(readable(COLORS[i])).layoutWeight(1)
          Text(this.cash(m.value)+'  ·  '+m.detail).fontFamily('GarageSans').fontSize(13).fontWeight(FontWeight.Medium).fontColor(INK)
        }.width('100%').margin({top:12})
        Progress({value:m.value,total:year.total||1,type:ProgressType.Linear}).color(COLORS[i]).backgroundColor('#E8ECF1').width('100%').margin({top:4})
      })
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
  }
  @Builder private statisticsMonths(months:MonthCost[]) {
    Column(){
      this.sectionTitle('全部月度明细')
      if(!months.length){this.empty('还没有记账记录','添加记录后会从首个记账月份开始统计')}
      ForEach(months,(m:MonthCost,index:number)=>{
        Column({space:9}){
          Row(){
            Text(m.label.substring(0,4)+'年'+Number(m.label.substring(5))+'月').fontFamily('GarageSans').fontSize(14).fontWeight(FontWeight.Medium).fontColor(index===0?readable(COLORS[3]):INK).layoutWeight(1)
            Text('合计  '+this.cash(m.total)).fontFamily('GarageSans').fontSize(14).fontWeight(FontWeight.Medium).fontColor(index===0?readable(COLORS[3]):INK)
          }.width('100%')
          Row(){
            ForEach(this.statisticsLabels(),(name:string,i:number)=>{
              Column({space:3}){
                Text('● '+name).fontFamily('GarageSans').fontSize(10).fontWeight(FontWeight.Medium).fontColor(readable(COLORS[i]))
                Text(this.cash([m.fuel,m.maintenance,m.daily,m.assets||0][i])).fontFamily('GarageSans').fontSize(12).minFontSize(8).maxFontSize(12).maxLines(1).fontWeight(FontWeight.Medium).fontColor(INK)
              }.layoutWeight(1)
            })
          }.width('100%')
          Text('收入 '+this.cash(m.income||0)+' · 净支出 '+this.cash(m.total-(m.income||0))).fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(INK).width('100%')
        }.width('100%').padding({left:13,right:13,top:12,bottom:12}).backgroundColor(index===0?soften(COLORS[3]):'#F7F8FB').borderRadius(15).margin({top:index===0?10:8})
      })
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
  }
  @Builder private ledgerStatistics(){
    this.statisticsOverview(this.ledgerSummary(false),this.ledgerSummary(true))
    Column(){
      this.sectionTitle('月度支出构成')
      ReplicaChart({kind:'cost',months:this.ledgerMonths()}).margin({top:10})
      Row({space:18}){
        ForEach(this.statisticsLabels(),(name:string,i:number)=>{
          Text('●  '+name).fontFamily('GarageSans').fontSize(11).fontWeight(FontWeight.Medium).fontColor(readable(COLORS[i]))
        })
      }.width('100%').justifyContent(FlexAlign.Center).margin({top:6})
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
    this.statisticsBreakdown(this.ledgerSummary(true))
    this.statisticsMonths(this.ledgerVisibleMonths().reverse())
  }
  private fixedNames():string[]{return ['保养/维修','保险','年审','证件手续'];}
  private fixedKeys():string[]{return ['maintenance','insurance','inspection','paperwork'];}
  @Builder private fixedLedger(){
    Column(){this.sectionTitle('固定开销');Text(this.ledgerYear+' 年累计  '+this.cash(this.ledgerSummary(true).fixed)).fontFamily('GarageSans').fontSize(22).fontWeight(FontWeight.Medium).fontColor(INK).width('100%').width('100%').margin({top:8})}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
    ForEach([0,2],(start:number)=>{Row({space:10}){ForEach([start,start+1],(i:number)=>{Column(){Text(this.fixedNames()[i]+'  ›').fontFamily('GarageSans').fontSize(14).fontWeight(FontWeight.Medium).fontColor(readable([COLORS[1],COLORS[3],COLORS[0],COLORS[2]][i]));Text(this.cash(sum(this.ledgerRecords(this.fixedKeys()[i]),'amount'))).fontFamily('GarageSans').fontSize(17).fontWeight(FontWeight.Medium).fontColor(INK).margin({top:5});Text(this.ledgerYear+' 年 · '+this.ledgerRecords(this.fixedKeys()[i]).length+' 笔').fontFamily('GarageSans').fontSize(11).fontColor(MUTED).margin({top:4})}.layoutWeight(1).alignItems(HorizontalAlign.Start).padding({left:13,right:13,top:10,bottom:10}).backgroundColor('#FFFFFF').borderRadius(20).onClick(()=>this.ledgerGo(this.fixedKeys()[i]))})}.width('100%').margin({top:7})})
    this.deadlineSection(true)
    this.ledgerList('最近记录',this.rows('expenses').filter((r:Row)=>this.fixedKeys().includes(ledgerSection(r))&&dayText(Number(r.date_epoch_day)).startsWith(this.ledgerYear)).slice(0,8),'还没有固定开销')
  }
  private renewLedger(t:DeadlineTrack):void {
    if(t.profile){this.advanceInspection();return;}
    const record=this.ledgerHistory().find((r:Row)=>r.transfer_id===t.record.transfer_id)||t.record;
    this.ledgerEdit(ledgerSection(record));
    this.renewalDue=record.due_epoch_day==null?null:Number(record.due_epoch_day);
    this.renewalDevice=String(record.device_id||'');
    this.setField('item_name',String(record.item_name||''));this.setField('party',String(record.party||''));
    if(ledgerSection(record)==='insurance'){
      const date=parseDay(this.fieldValue('date')),start=this.renewalDue===null?date:Math.max(date,this.renewalDue+1);
      this.insuranceLinked=start===date;
      this.setField('start_epoch_day',dayText(start));this.setField('due_epoch_day',dayText(annualInsuranceEnd(start)));
    }else if(record.item_name==='常规私家车检验'&&record.start_epoch_day!=null&&!this.fieldValue('start_epoch_day')){
      this.setField('start_epoch_day',dayText(Number(record.start_epoch_day)));
    }
  }
  private visibleDeadlines(compact:boolean):DeadlineTrack[] {
    return vehicleDeadlines(this.snapshot,this.gauge()).filter((t:DeadlineTrack)=>compact||ledgerSection(t.record)===this.ledgerPage);
  }
  private deadlineColor(track:DeadlineTrack):string {
    if(track.due===null)return MUTED;
    const left=track.due-parseDay(today());
    return left<0?'#C6304B':left<=30?'#E08426':COLORS[2];
  }
  private deadlineProgress(track:DeadlineTrack):number {
    const start=track.record.start_epoch_day;
    if(ledgerSection(track.record)==='inspection'||start==null||track.due===null||track.due<=Number(start))return -1;
    return Math.max(0,Math.min(1,(parseDay(today())-Number(start))/(track.due-Number(start))));
  }
  private openDeadline(track:DeadlineTrack):void {
    if(track.profile){this.editRegistration();return;}
    const original=this.ledgerHistory().find((r:Row)=>r.transfer_id===track.record.transfer_id);
    if(original)this.ledgerEdit(ledgerSection(original),original);
  }
  @Builder private deadlineSection(compact:boolean=false){
    Column(){
      this.sectionTitle(compact?'待办与到期':'到期跟踪')
      if(!this.visibleDeadlines(compact).length){
        Text('尚未设置 · 可记录费用为 0 的办理事项并设置下次日期').fontFamily('GarageSans').fontSize(12).fontColor(MUTED).width('100%').margin({top:9})
      }
      ForEach(this.visibleDeadlines(compact),(t:DeadlineTrack)=>{
        Column(){
          Text((ledgerSection(t.record)==='insurance'?'保险':'年审')+(t.record.item_name?' · '+String(t.record.item_name):'')).fontFamily('GarageSans').fontSize(14).fontWeight(FontWeight.Medium).fontColor(INK)
          Text(t.status).fontFamily('GarageSans').fontSize(22).fontWeight(FontWeight.Medium).fontColor(readable(this.deadlineColor(t))).margin({top:6})
          if(t.due!==null){
            Text((ledgerSection(t.record)==='insurance'?'本保单保障到期 ':'检验 / 办理有效期止 ')+dayText(t.due)).fontFamily('GarageSans').fontSize(12).fontColor(MUTED).margin({top:6})
          }
          if(t.detail){Text(t.detail).fontFamily('GarageSans').fontSize(11).fontColor(MUTED).lineHeight(17).margin({top:6})}
          if(this.deadlineProgress(t)>=0){
            Progress({value:this.deadlineProgress(t),total:1,type:ProgressType.Linear}).color(this.deadlineColor(t)).width('100%').margin({top:8})
          }
          Row(){this.action(ledgerSection(t.record)==='insurance'?'记录续保':'已办结 · 更新有效期',COLORS[0],()=>this.renewLedger(t))}.width('100%').margin({top:8})
        }.alignItems(HorizontalAlign.Start).padding({left:14,right:14,top:12,bottom:12}).width('100%').backgroundColor(soften(this.deadlineColor(t))).borderRadius(15).margin({top:10}).onClick(()=>this.openDeadline(t))
      })
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
  }
  @Builder private fixedDetail(){
    Row(){this.primaryAction(() => '＋  记录'+this.fixedNames()[this.fixedKeys().indexOf(this.ledgerPage)],COLORS[1],()=>this.ledgerEdit(this.ledgerPage))}.width('100%').margin({top:14})
    Column(){
      this.sectionTitle(() => this.fixedNames()[this.fixedKeys().indexOf(this.ledgerPage)])
      Text(this.ledgerYear+' 年支出  '+this.cash(sum(this.ledgerRecords(this.ledgerPage),'amount'))).fontFamily('GarageSans').fontSize(22).fontWeight(FontWeight.Medium).fontColor(INK).width('100%').margin({top:8})
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
    if(this.ledgerPage==='inspection'){
      Column(){
        this.listRow('vehicle','初次注册日期',() => registration(this.snapshot,this.gauge())?this.registrationDate(false):'设置后自动估计年审时间',COLORS[0],()=>this.editRegistration())
      }.width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
    }
    if(this.ledgerPage==='insurance'||this.ledgerPage==='inspection'){this.deadlineSection()}
    this.ledgerList('历史记录',this.ledgerRecords(this.ledgerPage))
  }
  private ledgerDescription():string {
    if(!this.ledgerPage)return '轻扫或点击切换栏目 · 数据仅保存在本机';
    if(this.ledgerPage==='assets')return '持有清单与完整历史';
    if(this.ledgerPage==='income')return '收入分类与历史明细';
    return this.ledgerPage==='statistics'?'月度趋势与分类明细':'费用记录与车辆事项';
  }
  // The cards and lists receive calculated totals and arrays by value. Rebuild them together
  // on a period, filter or data change, without resetting the scroller on every BLE refresh.
  private ledgerContentKey(): string {
    return this.ledgerScrollKey() + '|' + this.ledgerYear + '-' + this.ledgerMonth + '|' +
      this.maintenanceFilter + '|' + this.ledgerRevision + '|' + this.gauge() + '|' +
      this.snapshot.tables.trips.length + '|' + this.snapshot.tables.expenses.length + '|' + this.snapshot.tables.fuel.length;
  }
  @Builder private accounting() {
    if(this.ledgerPage){
      Text('‹  返回用车记账').fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(readable(this.ledgerPage==='income'?COLORS[2]:COLORS[3])).textAlign(TextAlign.Center).width('100%').constraintSize({minHeight:40}).padding({left:14,right:14,top:9,bottom:9}).backgroundColor(soften(this.ledgerPage==='income'?COLORS[2]:COLORS[3])).borderRadius(14).margin({bottom:16}).onClick(()=>this.ledgerGo('',this.ledgerPage==='statistics'?this.ledgerReturn:this.accountingSection))
    }
    Row({space:8}){
      Text(this.ledgerPage==='statistics'?'账本统计':this.ledgerPage==='income'?'收入记录':this.ledgerPage==='assets'?'资产 / 配件':this.fixedKeys().includes(this.ledgerPage)?this.fixedNames()[this.fixedKeys().indexOf(this.ledgerPage)]:'用车记账').fontFamily('GarageSans').fontSize(30).lineHeight(42).minFontSize(23).maxFontSize(30).heightAdaptivePolicy(TextHeightAdaptivePolicy.MIN_FONT_SIZE_FIRST).fontWeight(FontWeight.Medium).fontColor(INK).maxLines(1).textOverflow({overflow:TextOverflow.Ellipsis}).layoutWeight(1)
      Text(this.refinedAccounting?'精细版 ▾':'精简版 ▾').fontSize(12).fontWeight(FontWeight.Medium).fontColor(COLORS[3]).padding({left:12,right:12,top:10,bottom:10}).backgroundColor(soften(COLORS[3])).borderRadius(13).enabled(!this.busy).accessibilityText('切换精简版或精细版').onClick(()=>this.switchLedger())
    }.width('100%')
    Text(this.ledgerDescription()).fontFamily('GarageSans').lineHeight(17).fontSize(12).fontColor(MUTED).width('100%').margin({top:5})
    Row({space:8}){
      Text(this.ledgerYear+' 年 ▾').fontSize(12).fontWeight(FontWeight.Medium).fontColor(COLORS[3]).padding({left:12,right:12,top:8,bottom:8}).constraintSize({minHeight:36}).backgroundColor(soften(COLORS[3])).borderRadius(12).onClick(()=>this.getUIContext().showActionSheet({title:'选择账本年份',message:'',sheets:this.ledgerYears().map((year:string):SheetInfo=>({title:year+' 年',action:()=>{this.ledgerYear=year;}}))}))
      Text(Number(this.ledgerMonth)+' 月 ▾').fontSize(12).fontWeight(FontWeight.Medium).fontColor(COLORS[3]).padding({left:12,right:12,top:8,bottom:8}).constraintSize({minHeight:36}).backgroundColor(soften(COLORS[3])).borderRadius(12).onClick(()=>this.getUIContext().showActionSheet({title:'选择账本月份',message:'',sheets:[1,2,3,4,5,6,7,8,9,10,11,12].map((month:number):SheetInfo=>({title:month+' 月',action:()=>{this.ledgerMonth=String(month).padStart(2,'0');}}))}))
    }.width('100%').margin({top:8})
    ForEach([this.ledgerContentKey()], (key:string) => {
      this.ledgerContent()
    }, (key:string) => key)
  }
  @Builder private ledgerContent() {
    if(this.ledgerPage){
      if(this.ledgerPage==='assets'){this.assetsSection()}else if(this.ledgerPage==='statistics'){this.ledgerStatistics()}
      else if(this.ledgerPage==='maintenance'){this.maintenanceSection()}
      else if(this.ledgerPage==='income'){
        Row(){this.primaryAction('＋  记录收入',COLORS[2],()=>this.ledgerEdit('income'))}.width('100%').margin({top:10})
        this.dailyBreakdown(true)
        this.ledgerList(this.ledgerYear+' 年收入记录',this.dailyLedgerRows(true),'该年还没有收入记录')
      }else{this.fixedDetail()}
    }else{
      if(this.refinedAccounting){this.ledgerOverview()}
      Row({space:2}){ForEach(ledgerTabs(this.refinedAccounting),(name:string,i:number)=>{Text(name).fontFamily('GarageSans').fontSize(13).fontWeight(this.accountingSection===i?FontWeight.Medium:FontWeight.Normal).fontColor(this.accountingSection===i?'#FFFFFF':MUTED).height(42).layoutWeight(1).textAlign(TextAlign.Center).backgroundColor(this.accountingSection===i?COLORS[ledgerTabColorIndex(i,this.refinedAccounting)]:'#00000000').borderRadius(14).onClick(()=>{if(i!==this.accountingSection)this.ledgerGo('',i);})})}.width('100%').padding(4).backgroundColor('#E8EBF1').borderRadius(18).margin({top:14})
      Row({space:5}){ForEach([0,1,2,3],(i:number)=>{Rect().width(this.accountingSection===i?20:6).height(4).radius(3).fill(this.accountingSection===i?COLORS[ledgerTabColorIndex(i,this.refinedAccounting)]:'#D3D8E1')})}.width('100%').justifyContent(FlexAlign.Center).margin({top:8})
      Column(){if(this.accountingSection===(this.refinedAccounting?2:0)){this.fuelSection()}
      else if(this.accountingSection===1){if(this.refinedAccounting){this.fixedLedger()}else{this.maintenanceSection()}}
      else if(this.refinedAccounting&&this.accountingSection===0){this.assetsSection()}
      else if(!this.refinedAccounting&&this.accountingSection===3){this.ledgerStatistics()}
      else{this.dailyLedger()}}.width('100%')
    }
  }
  @Builder private fuelSection() {
    Row(){this.primaryAction('＋  记录一次加油',COLORS[0],()=>this.edit('fuel',null))}.width('100%').margin({top:16})
    Column(){this.sectionTitle('加油概览');this.metricPair(() => Number(this.ledgerMonth)+' 月花费',() => this.cash(sum(inMonth(this.rows('fuel'),this.ledgerYear+'-'+this.ledgerMonth),'cost')),() => Number(this.ledgerMonth)+' 月加油',() => sum(inMonth(this.rows('fuel'),this.ledgerYear+'-'+this.ledgerMonth).filter((r:Row)=>!r.draft),'litres').toFixed(2)+' L',COLORS[0],() => inMonth(this.rows('fuel'),this.ledgerYear+'-'+this.ledgerMonth).length+' 条记录',() => inMonth(this.rows('fuel'),this.ledgerYear+'-'+this.ledgerMonth).some((r:Row)=>r.draft===1)?'含暂存记录':'已计入口径');this.metricPair('累计花费',() => this.cash(sum(this.rows('fuel'),'cost')),'累计加油',() => sum(this.rows('fuel').filter((r:Row)=>!r.draft),'litres').toFixed(2)+' L',INK);
      Column({space:4}){Text('历史平均油耗').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(11).fontColor(readable(COLORS[0]));Text(fuelAverage(this.rows('fuel'))===null?'等待有效区间':fuelAverage(this.rows('fuel'))!.toFixed(2)+' L/100km').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(23).fontWeight(FontWeight.Medium).fontColor(fuelAverage(this.rows('fuel'))===null?MUTED:readable(COLORS[0]));if(fuelAverage(this.rows('fuel'))!==null){Text(this.measuredFuel()).fontFamily('GarageSans').fontSize(11).fontColor(MUTED).width('100%')}}.width('100%').padding({left:15,right:15,top:13,bottom:13}).alignItems(HorizontalAlign.Start).backgroundColor(soften(COLORS[0])).borderRadius(15).margin({top:10})
      this.note('第一次加满只建立里程基准，不计算油耗。从第二次开始，本次加油量视为此前区间的消耗量；未满时同时累计油量和里程，到下一次加满再合并计算。最新一条若已加满，也正常计入历史油耗。')
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    Column(){this.sectionTitle('平均油耗变化 · 蓝色虚线为历史均值');ReplicaChart({points:fuelAnalysis(this.rows('fuel')),average:fuelAverage(this.rows('fuel'))||0}).margin({top:10})}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    Column(){this.sectionTitle('加油记录');ForEach(inMonth(this.rows('fuel'),this.ledgerYear),(r:Row,i:number)=>{
      if(i===0||this.monthLabel(r)!==this.monthLabel(inMonth(this.rows('fuel'),this.ledgerYear)[i-1])){this.monthDivider(r,inMonth(this.rows('fuel'),this.ledgerYear),'cost',COLORS[0])}
      Row({space:12}){
        this.dateBadge(r,COLORS[0])
        Column({space:4}){Text(r.draft?'暂存，不参与统计':r.full_tank?'已加满':'未加满 · 等待合并').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(13).fontWeight(FontWeight.Medium).fontColor(INK);Text(Number(r.odometer_km).toFixed(1)+' km · '+(Number(r.litres)>0?Number(r.litres).toFixed(2)+' L':'加油量未填')).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(11).fontColor(MUTED);if(this.fuelInterval(r)){Text(this.fuelInterval(r)).fontFamily('GarageSans').fontSize(11).fontColor(readable(COLORS[0]))}}.layoutWeight(1).alignItems(HorizontalAlign.Start)
        Column({space:2}){Text(r.draft===1&&Number(r.cost)<=0?'花费未填':this.cash(Number(r.cost))).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).fontWeight(FontWeight.Medium).fontColor(readable(COLORS[0]));Text('›').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(22).fontColor('#687486')}.alignItems(HorizontalAlign.End)
      }.width('100%').padding(12).backgroundColor('#F7F8FB').borderRadius(16).margin({top:9}).onClick(()=>this.edit('fuel',r))
    });if(!inMonth(this.rows('fuel'),this.ledgerYear).length){this.empty('还没有加油记录','点击上方按钮，录入第一次加油')}}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    this.note('加油记录保存在手机本机，不写入仪表，也不会影响主页使用仪表 lifetime 数据计算的续航。')
  }
  @Builder private empty(title:string,detail:string){Column(){Text('—').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(28).fontColor('#C4CAD4');Text(title).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(15).fontColor(INK).textAlign(TextAlign.Center).margin({top:8});Text(detail).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(11).fontColor(MUTED).textAlign(TextAlign.Center).margin({top:5})}.width('100%').padding({left:18,right:18,top:26,bottom:24}).margin({top:5})}
  @Builder private dateBadge(row:Row,color:string){Column({space:1}){Text(Number(dayText(Number(row.date_epoch_day)).substring(5,7))+'月').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(10).fontColor(readable(color));Text(String(Number(dayText(Number(row.date_epoch_day)).substring(8,10)))).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(19).fontWeight(FontWeight.Medium).fontColor(readable(color))}.width(50).padding({top:7,bottom:7}).backgroundColor(soften(color)).borderRadius(13)}
  @Builder private monthDivider(row:Row,rows:Row[],key:string,color:string){
    Row(){Text(this.monthLabel(row)).fontFamily('GarageSans').fontSize(13).fontWeight(FontWeight.Medium).fontColor(readable(color));Divider().layoutWeight(1).color('#E0E4EB').margin({left:10,right:10});Text(rows.filter((r:Row)=>this.monthLabel(r)===this.monthLabel(row)).length+' 笔 · '+this.cash(sum(rows.filter((r:Row)=>this.monthLabel(r)===this.monthLabel(row)),key))).fontFamily('GarageSans').fontSize(10).fontColor(MUTED).fontWeight(FontWeight.Medium)}.width('100%').padding({left:2,right:2,top:6,bottom:3}).margin({top:9})
  }
  private fuelInterval(row:Row):string {const point=fuelAnalysis(this.rows('fuel')).find((p:Metric)=>p.recordId===String(row.transfer_id));return point?'区间油耗 '+point.value.toFixed(2)+' L/100km':'';}
  private measuredFuel():string {
    let litres=0,distance=0;fuelAnalysis(this.rows('fuel')).forEach((point:Metric)=>{const pair=point.detail.split('|');litres+=Number(pair[0]);distance+=Number(pair[1]);});
    return '统计用油 '+litres.toFixed(2)+' L · 统计里程 '+distance.toFixed(1)+' km';
  }
  private trackingItems(tires:boolean):MaintenanceItem[] {
    return maintenanceItems(this.snapshot,this.gauge()).filter((m:MaintenanceItem)=>(m.title==='轮胎')===tires);
  }
  private maintenanceHeading(tires:boolean,items:MaintenanceItem[]):string {
    if(tires){
      const used=items[0]?.usedKm;
      return used!=null&&used>=0?'本轮胎已行驶 '+used.toFixed(0)+' km':'本轮胎已行驶里程待补充';
    }
    const overdue=items.filter((m:MaintenanceItem)=>m.priority===0).length,soon=items.filter((m:MaintenanceItem)=>m.priority===1).length;
    const dates=items.map((m:MaintenanceItem)=>m.detail.match(/预计 (\d{4}-\d{2}-\d{2})/)?.[1]||'').filter((d:string)=>!!d).sort();
    return overdue?overdue+' 项已到或超期':soon?soon+' 项即将到期':dates.length?'下次保养：'+dates[0]:'下次保养时间待补充';
  }
  @Builder private maintenanceTracking(title:string,tires:boolean,items:MaintenanceItem[]){
    Column(){
      this.sectionTitle(title)
      Text(this.maintenanceHeading(tires,items)).fontFamily('GarageSans').fontSize(18).fontWeight(FontWeight.Medium).fontColor(items.some((m:MaintenanceItem)=>m.priority<2)?readable(COLORS[1]):INK).width('100%').margin({top:9})
      if(tires&&items.some((m:MaintenanceItem)=>m.priority<2)){
        Text(items[0].priority===0?'轮胎更换已到或超期':'轮胎更换即将到期').fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(readable(COLORS[1])).width('100%').margin({top:5})
      }
      if(items.some((m:MaintenanceItem)=>m.priority===2)){
        Text(items.filter((m:MaintenanceItem)=>m.priority===2).length+' 项缺里程').fontFamily('GarageSans').fontSize(12).fontColor(MUTED).width('100%').margin({top:5})
      }
      ForEach(items,(m:MaintenanceItem)=>{
        Column(){
          Row(){
            Column({space:3}){
              Text(m.title).fontFamily('GarageSans').fontSize(14).fontWeight(FontWeight.Medium).fontColor(INK)
              Text(m.subtitle).fontFamily('GarageSans').fontSize(10).fontColor(MUTED)
            }.alignItems(HorizontalAlign.Start).layoutWeight(1)
            Text(m.badge).fontFamily('GarageSans').fontSize(10).fontWeight(FontWeight.Medium).fontColor(readable(m.color)).padding({left:9,right:9,top:5,bottom:5}).backgroundColor(soften(m.color)).borderRadius(11)
          }.width('100%')
          Text(m.timing).fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(readable(m.color)).width('100%').margin({top:8})
          if(m.detail){Text(m.detail).fontFamily('GarageSans').fontSize(10).fontColor(MUTED).width('100%').margin({top:4})}
          if(m.progress>=0){Progress({value:m.progress,total:1,type:ProgressType.Linear}).color(m.color).backgroundColor('#E2E7ED').width('100%').margin({top:7})}
        }.width('100%').padding({left:13,right:13,top:12,bottom:12}).backgroundColor('#F7F8FB').borderRadius(15).margin({top:9})
      })
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
  }
  @Builder private maintenanceDue(next:NextMaintenance){
    Column(){
      Text('距离下次保养').fontFamily('GarageSans').fontSize(14).fontWeight(FontWeight.Medium).fontColor(INK)
      Text(next.distance).fontFamily('GarageSans').fontSize(29).fontWeight(FontWeight.Medium).fontColor(readable(next.color)).margin({top:10})
      Text('/  '+next.time).fontFamily('GarageSans').fontSize(25).fontWeight(FontWeight.Medium).fontColor(readable(next.color)).margin({top:3})
      Text('里程或时间，以先到者为准').fontFamily('GarageSans').fontSize(12).fontColor(MUTED).margin({top:8})
      Text(next.detail).fontFamily('GarageSans').fontSize(11).fontColor(MUTED).lineHeight(17).margin({top:6})
    }.padding(20).alignItems(HorizontalAlign.Start).width('100%').backgroundColor(soften(next.color)).borderRadius(22).margin({top:16})
  }
  @Builder private maintenanceSection(){
    this.maintenanceDue(nextMaintenance(this.snapshot,this.gauge()))
    Row(){this.primaryAction('＋  记录保养',COLORS[1],()=>this.editMaintenance(false))}.width('100%').margin({top:16})
    Row(){this.action('＋  记录维修',COLORS[1],()=>this.editMaintenance(true))}.width('100%').margin({top:8})
    Column(){
      this.sectionTitle('保养/维修概览')
      this.metricPair(() => this.ledgerYear+' 年保养/维修花费',() => this.cash(sum(this.expenses(1),'amount')),'累计保养记录',() => this.rows('expenses').filter((r:Row)=>ledgerSection(r)==='maintenance').length+' 笔',COLORS[1])
      Text('保养 '+this.cash(sum(this.expenses(1).filter((r:Row)=>!ledgerRepair(r)),'amount'))+'   ·   维修 '+this.cash(sum(this.expenses(1).filter((r:Row)=>ledgerRepair(r)),'amount'))).fontFamily('GarageSans').fontSize(12).fontColor(MUTED).width('100%').margin({top:8})
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    this.maintenanceTracking('保养项目跟踪',false,this.trackingItems(false))
    this.maintenanceTracking('轮胎寿命',true,this.trackingItems(true))
    Row(){
      this.action(() => '筛选：'+['全部','保养','维修'][this.maintenanceFilter],COLORS[1],()=>this.getUIContext().showActionSheet({title:'历史记录',message:'',sheets:['全部','保养','维修'].map((name:string,i:number):SheetInfo=>({title:name,action:()=>{this.maintenanceFilter=i;}}))}))
    }.width('100%').margin({top:12})
    this.ledgerList('保养/维修历史',this.expenses(1).filter((r:Row)=>this.maintenanceFilter===0||ledgerRepair(r)===(this.maintenanceFilter===2)))
  }
  @Builder private dailySection(){
    Row(){this.primaryAction('＋  记录日常花费',COLORS[2],()=>this.edit('expenses',null))}.width('100%').margin({top:16})
    Column(){this.sectionTitle('本月概览');this.metricPair('本月日常花费',() => this.cash(sum(inMonth(this.expenses(2),today().substring(0,7)),'amount')),today().substring(0,4)+' 年日常花费',() => this.cash(sum(inMonth(this.expenses(2),today().substring(0,4)),'amount')),COLORS[2]);this.note('从停车、通行、车辆洗护、维修、配件用品、保险、证件手续、违章或其他中选择分类。')}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    Column(){this.sectionTitle(today().substring(0,4)+' 年小类花费');ReplicaChart({kind:'daily',points:this.dailySlices()}).margin({top:6});ForEach(DAILY,(name:string,i:number)=>{Row(){Image($rawfile('icons/expense-'+i+'.svg')).width(20).height(20).margin({right:8});Text(name+' · '+inMonth(this.expenses(2),today().substring(0,4)).filter((r:Row)=>dailyKind(String(r.title))===i).length+' 笔').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor(INK).layoutWeight(1);Text(this.cash(sum(inMonth(this.expenses(2),today().substring(0,4)).filter((r:Row)=>dailyKind(String(r.title))===i),'amount'))+' · '+Math.round(sum(inMonth(this.expenses(2),today().substring(0,4)).filter((r:Row)=>dailyKind(String(r.title))===i),'amount')/Math.max(1,sum(inMonth(this.expenses(2),today().substring(0,4)),'amount'))*100)+'%').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor(readable(DAILY_COLORS[i]))}.width('100%').margin({top:11});Progress({value:sum(inMonth(this.expenses(2),today().substring(0,4)).filter((r:Row)=>dailyKind(String(r.title))===i),'amount'),total:Math.max(1,sum(inMonth(this.expenses(2),today().substring(0,4)),'amount')),type:ProgressType.Linear}).width('100%').color(DAILY_COLORS[i]).backgroundColor('#E8ECF1').margin({top:3})})}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    this.expenseList('最近记录',2)
  }
  private expenseNote(row:Row,category:number):string {const parts:string[]=[];if(row.odometer_km!==null&&row.odometer_km!==undefined)parts.push(Number(row.odometer_km).toFixed(1)+' km');if(row.note)parts.push(String(row.note));return parts.join(' · ')||(category===1?'未填写备注':'未填写详细');}
  @Builder private expenseList(title:string,category:number){
    Column(){this.sectionTitle(title);ForEach(this.expenses(category),(r:Row,i:number)=>{if(i===0||this.monthLabel(r)!==this.monthLabel(this.expenses(category)[i-1])){this.monthDivider(r,this.expenses(category),'amount',COLORS[category===1?1:2])}
      Row({space:12}){this.dateBadge(r,category===1?COLORS[1]:DAILY_COLORS[dailyKind(String(r.title))]);Column({space:4}){Row({space:7}){Image($rawfile('icons/expense-'+(category===1?4:dailyKind(String(r.title)))+'.svg')).width(18).height(18);Text(category===1?['A保','B保','轮胎更换','其他维修'][resolvedMaintenance(r)-1]:String(r.title)).fontFamily('GarageSans').fontSize(14).fontWeight(FontWeight.Medium).fontColor(INK).layoutWeight(1)}.width('100%');if(category===1){Text(String(r.title)).fontFamily('GarageSans').fontSize(12).fontColor(MUTED).lineHeight(17)}Text(this.expenseNote(r,category)).fontFamily('GarageSans').fontSize(11).fontColor(MUTED).lineHeight(16)}.alignItems(HorizontalAlign.Start).layoutWeight(1);Column(){Text(this.cash(Number(r.amount))).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).fontWeight(FontWeight.Medium).fontColor(readable(category===1?COLORS[1]:DAILY_COLORS[dailyKind(String(r.title))]));Text('›').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(22).fontColor('#687486')}.alignItems(HorizontalAlign.End)}.padding(12).width('100%').backgroundColor('#F7F8FB').borderRadius(16).margin({top:9}).onClick(()=>this.edit('expenses',r))
    },(r:Row)=>String(r.transfer_id));if(!this.expenses(category).length){this.empty(category===1?'还没有保养记录':'还没有日常花费记录','点击上方按钮添加记录')}}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
  }
  @Builder private accountingStats(){
    Column({space:6}){Text('本月总开销').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor('#E0E1F6');Text(this.cash(this.currentMonthCost().total)).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(31).fontWeight(FontWeight.Medium).fontColor('#FFFFFF');Text(today().substring(0,4)+' 年累计  '+this.cash(this.annualCost('total'))).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).fontColor('#EFECFA');Text('加油、保养与日常花费统一统计').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(10).fontColor('#D3D0ED')}.width('100%').alignItems(HorizontalAlign.Start).padding(20).linearGradient({angle:90,colors:[['#5258A4',0],['#6D529F',1]]}).borderRadius(22).margin({top:16})
    Column(){this.sectionTitle('月度趋势');ReplicaChart({kind:'cost',months:this.costRows().slice(-12)});Row({space:18}){ForEach(['加油','保养','日常'],(n:string,i:number)=>{Text('●  '+n).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(11).fontColor(readable(COLORS[i]))})}.width('100%').justifyContent(FlexAlign.Center)}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    Column(){this.sectionTitle(today().substring(0,4)+' 年分类构成');ForEach(['加油','保养','日常'],(n:string,i:number)=>{Row(){Text('●  '+n).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(13).fontColor(readable(COLORS[i])).layoutWeight(1);Text(this.cash(this.annualCost(['fuel','maintenance','daily'][i]))+' · '+Math.round(this.annualCost(['fuel','maintenance','daily'][i])/Math.max(1,this.annualCost('total'))*100)+'%').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(13).fontColor(INK)}.width('100%').margin({top:12});Progress({value:this.annualCost(['fuel','maintenance','daily'][i]),total:Math.max(1,this.annualCost('total')),type:ProgressType.Linear}).width('100%').color(COLORS[i]).margin({top:4})})}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    Column(){this.sectionTitle('全部月度明细');if(!monthCosts(this.snapshot,this.gauge()).length){this.empty('还没有记账记录','添加记录后会从首个记账月份开始统计')}ForEach(monthCosts(this.snapshot,this.gauge()).reverse(),(m:MonthCost,index:number)=>{Column({space:9}){Row(){Text(m.label.replace('-','年')+'月').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).layoutWeight(1);Text('合计  '+this.cash(m.total)).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14)}.width('100%');Row(){ForEach(['加油','保养','日常'],(n:string,i:number)=>{Column({space:3}){Text('● '+n).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(10).fontColor(readable(COLORS[i]));Text(this.cash([m.fuel,m.maintenance,m.daily][i])).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor(INK)}.layoutWeight(1)})}.width('100%')}.width('100%').padding(13).backgroundColor(index===0?soften(COLORS[3]):'#F7F8FB').borderRadius(15).margin({top:index===0?10:8})})}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
  }

  private openLedgerNotifications():void {this.localAction(async()=>{this.notificationEnabled=await ledgerNotifications.enabled();this.notificationOptions=await ledgerNotifications.options(this.context());this.waitingNotifications=await drivingNotifications.waitingEnabled(this.context());this.navigate('ledgerNotifications');});}
  private setNotificationOption(key:string,value:boolean):void {this.localAction(async()=>{await ledgerNotifications.setOption(this.context(),key,value);this.notificationOptions=await ledgerNotifications.options(this.context());});}
  @Builder private ledgerNotificationPage(){
    this.back();this.title('通知管理','管理系统通知权限与用车到期提醒');this.hero('accounting','通知管理','年审 · 保险 · 保养','按需开启，关闭后停止发送对应通知',COLORS[1]);
    Column(){
      this.listRow('settings','系统通知设置',() => this.notificationEnabled?'已允许通知 · 管理通知权限、声音与显示方式':'系统通知已关闭 · 点击前往开启',COLORS[3],()=>this.localAction(async()=>{await ledgerNotifications.permission(this.context());this.notificationEnabled=await ledgerNotifications.enabled();}))
      this.divider()
      this.switchRow('bluetooth','等待仪表上电','仅影响本机停车通知，保留驾驶和低油量提醒',COLORS[0],() => this.waitingNotifications,(v:boolean)=>this.localAction(async()=>{await drivingNotifications.setWaitingEnabled(this.context(),v);this.waitingNotifications=v;}))
      this.divider()
      this.switchRow('accounting','年审提醒','办理窗口及年审到期提醒',COLORS[3],() => this.notificationOptions.inspection,(v:boolean)=>this.setNotificationOption('inspection',v))
      this.switchRow('accounting','保险提醒','保险续保及到期提醒',COLORS[3],() => this.notificationOptions.insurance,(v:boolean)=>this.setNotificationOption('insurance',v))
      this.switchRow('accounting','保养提醒','按保养记录计算的到期提醒',COLORS[3],() => this.notificationOptions.maintenance,(v:boolean)=>this.setNotificationOption('maintenance',v))
      this.note('分项开关控制对应提醒是否发送；接收通知还需在系统设置中允许通知。')
    }.padding(20).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
    Column(){
      this.sectionTitle('提醒规则')
      this.note('到期前30、7、3天及当天在通知栏提醒。记录续保或完成保养后，根据新周期更新提醒。')
      this.note('年审按车辆注册资料估计，并可用实际检验有效期校准。后台送达时间受系统通知与省电设置影响。')
    }.padding(20).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
  }

  private trimData(): Record<string, string> {
    return this.model()==='ZD8'?this.zd8Trim:this.zc6Trim;
  }
  private copyTrim(): Record<string,string> {
    const data=this.trimData();
    const copy: Record<string,string> = {};
    for(const key of Object.keys(data))copy[key]=data[key];
    return copy;
  }
  private loadAngles(): void {
    try {
      const store=preferences.getPreferencesSync(this.context(),{name:'vehicle_trim'});
      this.zd8Default=vehicleAngle(String(store.getSync('ZD8_default_angle','front')));
      this.zc6Default=vehicleAngle(String(store.getSync('ZC6_default_angle','front')));
      this.zd8Angle=this.zd8Default;
      this.zc6Angle=this.zc6Default;
    } catch (_) { console.warn('无法读取车辆默认角度'); }
  }
  private defaultAngle():string { return this.model()==='ZC6'?this.zc6Default:this.zd8Default; }
  private currentAngle():string { return this.model()==='ZC6'?this.zc6Angle:this.zd8Angle; }
  private selectAngle(model:string,angle:string):void {
    if(model!==this.model())return;
    if(model==='ZC6') this.zc6Angle=vehicleAngle(angle);
    else this.zd8Angle=vehicleAngle(angle);
  }
  private chooseVehicleAngle():void {
    const model=this.model();
    this.getUIContext().showActionSheet({title:'选择角度',message:'',
      sheets:OVERVIEW_ANGLES.map((key:string):SheetInfo=>({
        title:(this.currentAngle()===key?'✓  ':'')+ANGLE_LABELS[key],
        action:()=>this.selectAngle(model,key)
      }))});
  }
  private saveVehicleAngle():void {
    const model=this.model(),angle=this.currentAngle();
    this.localAction(async()=>{
      const store=preferences.getPreferencesSync(this.context(),{name:'vehicle_trim'});
      store.putSync(model+'_default_angle',angle);
      await store.flush();
      if(model==='ZC6') this.zc6Default=angle;
      else this.zd8Default=angle;
      this.notice('已设置默认角度 · '+ANGLE_LABELS[angle]);
    });
  }
  @Builder private angleControls(){
    Row({space:10}){
      Text('角度 · '+ANGLE_LABELS[this.currentAngle()]+'  ▾').fontSize(13).fontWeight(FontWeight.Medium)
        .fontColor(readable(COLORS[0])).textAlign(TextAlign.Center).height(44).layoutWeight(1)
        .backgroundColor(soften(COLORS[0])).borderRadius(14).onClick(()=>this.chooseVehicleAngle())
      Text('设置为默认角度').fontSize(13).fontWeight(FontWeight.Medium)
        .fontColor('#FFFFFF').textAlign(TextAlign.Center).height(44).layoutWeight(1)
        .backgroundColor(COLORS[0]).borderRadius(14).onClick(()=>this.saveVehicleAngle())
    }.width('100%').margin({top:10})
    Text('默认角度 · '+ANGLE_LABELS[this.defaultAngle()]+'　双击模型可回到默认角度')
      .fontSize(11).fontColor(MUTED).textAlign(TextAlign.Center).width('100%').margin({top:7})
  }
  private loadLightStage():boolean {
    try {
      return preferences.getPreferencesSync(this.context(),{name:'vehicle_trim'}).getSync('light_stage',true)===true;
    } catch (_) { return true; }
  }
  private setLightStage(light:boolean):void {
    this.lightStage=light;
    try {
      const store=preferences.getPreferencesSync(this.context(),{name:'vehicle_trim'});
      store.putSync('light_stage',light);
      store.flush().catch(()=>{this.status='车辆展示背景未能保存';});
    } catch (_) { this.status='车辆展示背景未能保存'; }
  }
  private loadTrim(model:string): Record<string, string> {
    try {
      const store=preferences.getPreferencesSync(this.context(),{name:'vehicle_trim'});
      const data=JSON.parse(String(store.getSync(model,'{}'))) as Record<string,string>;
      if(data && typeof data==='object' && !Array.isArray(data))return data;
    } catch (_) { console.warn('无法读取车辆外饰'); }
    return {};
  }
  private saveTrim(data:Record<string,string>):void {
    const model=this.model();
    if(model==='ZD8')this.zd8Trim=data;
    else this.zc6Trim=data;
    try {
      const store=preferences.getPreferencesSync(this.context(),{name:'vehicle_trim'});
      store.putSync(model,JSON.stringify(data));
      store.flush().catch(()=>{this.status='车辆外饰未能保存';});
    } catch (_) { this.status='车辆外饰未能保存'; }
  }
  private toggleTrim(key:string,enabled:boolean,off:string,on:string):void {
    const data=this.copyTrim();
    if(!enabled)data[key+'Saved']=this.paintValue(key);
    data[key]=enabled?(data[key+'Saved']||on):off;
    this.saveTrim(data);
  }
  private trimPreset(index:number):void {
    const data=this.copyTrim();
    data['mirror']=index===0?'body':'black';
    data['fin']=data['mirror'];
    data['front']=index===0?'off':'on';
    data['rear']=data['front'];
    data['wheel']=index===2?'black':'stock';
    this.saveTrim(data);
  }
  private paintValue(key:string):string {
    if(key==='tab')return this.appearanceTab;
    if(key==='edition'){
      const selected=this.trimData()['edition'];
      if(this.model()==='ZD8')return selected==='cn26yellow'?selected:'stock';
      return ['cn13','cn15','cn17s','cn17rs','cn17yellow','cn20rs'].includes(selected)?selected:'cn13';
    }
    if(key!=='color'&&key!=='finish'){
      return this.trimData()[key]||(key==='mirror'||key==='fin'?'body':(key==='wheel'||key==='caliper')?'stock':'off');
    }
    return String(pref(this.snapshot,'appearance.'+this.model()+'_'+key,key==='color'?'#155dcc':'gloss'));
  }
  private setPaint(key:string,value:string):void {
    if(key==='tab'){this.appearanceTab=value;return;}
    if(key==='preset'){this.trimPreset(Number(value));return;}
    if(key!=='color'&&key!=='finish'){
      const data=this.copyTrim();
      data[key]=value;
      this.saveTrim(data);
      return;
    }
    const field='appearance.'+this.model()+'_'+key;
    this.localAction(async()=>{
      await repository.edit((s:Snapshot)=>putPref(s,field,value));
      this.refresh();
    });
  }
  @Builder private vehicle3DRow(){
    this.listRow('display','3D 车辆','展示背景、车漆与外饰配件',COLORS[0],()=>{this.appearanceTab='paint';this.openRoute('vehicle3D');},
      ()=>this.prefEnabled('show_3d_vehicle')?'已开启':'已关闭')
  }
  @Builder private paintChoice(key:string,title:string,value:string){
    Row({space:5}){
      if(key==='color'||key==='caliper'){Row().width(17).height(17).borderRadius(9).backgroundColor(value).border({width:1,color:'#24162B44'})}
      Text(title).fontSize(13).minFontSize(10).maxFontSize(13).maxLines(2).textAlign(TextAlign.Center).fontWeight(FontWeight.Medium).fontColor(this.paintValue(key)===value?readable(COLORS[0]):INK)
    }.height(50).layoutWeight(1).justifyContent(FlexAlign.Center).borderRadius(13)
      .backgroundColor(this.paintValue(key)===value?soften(COLORS[0]):'#F5F7FA')
      .border({width:1,color:this.paintValue(key)===value?COLORS[0]:'#00000000'})
      .accessibilityText(title+(this.paintValue(key)===value?'，已选中':'')).onClick(()=>this.setPaint(key,value))
  }
  @Builder private trimShade(key:string){
    this.sectionTitle(key==='mirror'?'镜壳颜色':'天线颜色')
    Row({space:6}){
      if(key==='fin'){this.paintChoice(key,'随车身','body')}
      this.paintChoice(key,'亮黑','black')
      this.paintChoice(key,'冰银','silver')
      this.paintChoice(key,'樱桃红','red')
    }.width('100%').padding({bottom:12})
  }
  private yellowEdition(): boolean {
    return this.paintValue('edition')===(this.model()==='ZD8'?'cn26yellow':'cn17yellow');
  }
  @Builder private trimSettings(){
    if(this.appearanceTab==='exterior'){
      Column(){
        this.switchRow('vehicle','卡钳改色','前后轮同步，关闭后恢复默认颜色',COLORS[0],()=>this.paintValue('caliper')!=='stock',
          (v:boolean)=>this.toggleTrim('caliper',v,'stock','#f2af17'))
        if(this.paintValue('caliper')!=='stock'){
          this.sectionTitle('卡钳颜色')
          Row({space:6}){
            this.paintChoice('caliper','赛道红','#bc1513')
            this.paintChoice('caliper','明黄','#f2af17')
            this.paintChoice('caliper','橙色','#ed6017')
          }.width('100%').padding({bottom:6})
          Row({space:6}){
            this.paintChoice('caliper','竞速蓝','#165cc7')
            this.paintChoice('caliper','钛银','#a4adb6')
            this.paintChoice('caliper','炭黑','#25292f')
          }.width('100%').padding({bottom:12})
        }
        if(this.yellowEdition()){
          this.listRow('vehicle','黑色镜壳与鲨鱼鳍',this.model()==='ZD8'?'锋芒限量版':'黄色特装版',COLORS[0],()=>this.setPaint('tab','sti'),'切换版本')
        }else{
          this.switchRow('vehicle','改色后视镜壳',this.model()==='ZD8'?'拆下后随车身颜色':'关闭后随版本',COLORS[0],()=>this.paintValue('mirror')!=='body',
            (v:boolean)=>this.toggleTrim('mirror',v,'body','black'))
          if(this.paintValue('mirror')!=='body'){this.trimShade('mirror')}
        }
        if(this.model()==='ZD8'&&!this.yellowEdition()){
          this.switchRow('vehicle','鲨鱼鳍天线','拆下后保留平整车顶',COLORS[0],()=>this.paintValue('fin')!=='off',
            (v:boolean)=>this.toggleTrim('fin',v,'off','body'))
          if(this.paintValue('fin')!=='off'){this.trimShade('fin')}
        }
      }.width('100%').padding({left:12,right:12}).backgroundColor('#FFFFFF').borderRadius(22).margin({top:12})
    }else if(this.model()==='ZC6'){
      Column({space:8}){
        Text('中国大陆 · ZC6').fontSize(15).fontColor(INK).fontWeight(FontWeight.Medium)
        Row({space:6}){
          this.paintChoice('edition','2013 款','cn13')
          this.paintChoice('edition','2015 款','cn15')
        }.width('100%')
        Row({space:6}){
          this.paintChoice('edition','2017 type-S','cn17s')
          this.paintChoice('edition','2017 type-RS','cn17rs')
        }.width('100%')
        Row({space:6}){
          this.paintChoice('edition','2017 黄色特装版','cn17yellow')
          this.paintChoice('edition','2020 type-RS','cn20rs')
        }.width('100%')
      }.alignItems(HorizontalAlign.Start).width('100%').padding(14).backgroundColor('#FFFFFF').borderRadius(22).margin({top:12})
    }else{
      Column({space:8}){
        Text('中国大陆 · ZD8').fontSize(15).fontColor(INK).fontWeight(FontWeight.Medium)
        Row({space:6}){
          this.paintChoice('edition','自选外观','stock')
          this.paintChoice('edition','锋芒限量版','cn26yellow')
        }.width('100%')
      }.alignItems(HorizontalAlign.Start).width('100%').padding(14).backgroundColor('#FFFFFF').borderRadius(22).margin({top:12})
      if(this.yellowEdition()){
        Column(){
          this.listRow('vehicle','2026 STI Sport · 锋芒限量版','竞速黄 · 黑色 18 英寸轮毂 · 黑色 BRZ 尾标',COLORS[0],()=>this.setPaint('tab','paint'),'车漆')
        }.width('100%').padding({left:12,right:12}).backgroundColor('#FFFFFF').borderRadius(22).margin({top:12})
      }else{
        Column(){
          this.switchRow('vehicle','前格栅 STI 标识','安装在前格栅一侧',COLORS[0],()=>this.paintValue('front')==='on',
            (v:boolean)=>this.setPaint('front',v?'on':'off'))
          this.switchRow('vehicle','车尾 STI 标识','拆下后恢复 SUBARU 字标',COLORS[0],()=>this.paintValue('rear')==='on',
            (v:boolean)=>this.setPaint('rear',v?'on':'off'))
          this.switchRow('vehicle','type RS 轮毂','18 英寸 · 15 辐，拆下后恢复原车轮毂',COLORS[0],()=>this.paintValue('wheel')!=='stock',
            (v:boolean)=>this.toggleTrim('wheel',v,'stock','black'))
          if(this.paintValue('wheel')!=='stock'){
            this.sectionTitle('轮毂颜色')
            Row({space:6}){
              this.paintChoice('wheel','亮黑','black')
              this.paintChoice('wheel','枪灰','gunmetal')
              this.paintChoice('wheel','银色','silver')
            }.width('100%').padding({bottom:12})
          }
        }.width('100%').padding({left:12,right:12}).backgroundColor('#FFFFFF').borderRadius(22).margin({top:12})
      }
    }
    if(this.model()==='ZD8'&&!this.yellowEdition()){
      Column({space:8}){
        Text('快速搭配 · 保留车漆和卡钳颜色').fontSize(13).fontColor(MUTED)
        Row({space:6}){
          this.paintChoice('preset','原车','0')
          this.paintChoice('preset','STI Sport','1')
          this.paintChoice('preset','type RS','2')
        }.width('100%')
      }.alignItems(HorizontalAlign.Start).width('100%').padding(14).backgroundColor('#FFFFFF').borderRadius(22).margin({top:12})
    }
  }
  @Builder private vehicle3DSettings(){
    this.back('返回车辆设置',COLORS[0])
    this.title('3D 车辆','Subaru BRZ '+this.model()+' · 按车型保存外观')
    Column(){
      this.switchRow('display','显示 3D 车辆','关闭后首页显示 2D 车辆图片',COLORS[0],() => this.prefEnabled('show_3d_vehicle'),(v:boolean)=>this.togglePref('show_3d_vehicle',v))
      if(this.prefEnabled('show_3d_vehicle')){
        this.divider()
        this.switchRow('vehicle','明亮背景','与 App 页面使用相同底色',COLORS[0],()=>this.lightStage,(v:boolean)=>this.setLightStage(v))
      }
    }.width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:12})
    if(this.prefEnabled('show_3d_vehicle')){
      Column(){this.vehicleArtwork(true)}.width('100%').padding({left:this.lightStage?0:18,right:this.lightStage?0:18,top:8,bottom:8}).backgroundColor(this.lightStage?PAGE:'#182334').borderRadius(22).margin({top:12})
      this.angleControls()
    }
    Row({space:6}){
      this.paintChoice('tab','车漆','paint')
      this.paintChoice('tab','外饰','exterior')
      this.paintChoice('tab','版本','sti')
    }.width('100%').margin({top:12})
    if(this.appearanceTab==='paint'){
      Column({space:8}){
        if(this.yellowEdition()){
          this.listRow('vehicle',this.model()==='ZD8'?'锋芒限量版':'黄色特装版',this.model()==='ZD8'?'竞速黄 · STI Sport':'专属亮黄色车漆',COLORS[0],()=>this.setPaint('tab','sti'),'切换版本')
        }else{
          Text('车身颜色').fontSize(15).fontColor(INK).fontWeight(FontWeight.Medium)
          Row({space:6}){
            this.paintChoice('color','拉力蓝','#155dcc')
            this.paintChoice('color','珍珠白','#e7e9e8')
            this.paintChoice('color','烈焰红','#b91930')
          }.width('100%')
          Row({space:6}){
            this.paintChoice('color','石墨灰','#565d66')
            this.paintChoice('color','曜石黑','#141a22')
            this.paintChoice('color','冰银','#a4b1bf')
          }.width('100%')
          Row(){this.paintChoice('color',this.model()==='ZD8'?'竞速黄':'亮黄色',this.model()==='ZD8'?'#ffd442':'#ffd025')}.width('100%')
        }
        Text('漆面质感').fontSize(15).fontColor(INK).fontWeight(FontWeight.Medium).margin({top:8})
        Row({space:6}){
          this.paintChoice('finish','亮面','gloss')
          this.paintChoice('finish','哑光','satin')
        }.width('100%')
      }.alignItems(HorizontalAlign.Start).width('100%').padding(14).backgroundColor('#FFFFFF').borderRadius(22).margin({top:12})
    }else{
      this.trimSettings()
    }
    Column(){
      this.listRow('vehicle','模型来源与许可','Subaru BRZ '+this.model()+' · CC BY 4.0',COLORS[0],()=>this.getUIContext().showAlertDialog({title:'3D 模型署名',message:'Subaru BRZ ZD8 / ZC6\nMona x Supercars / GT Cars: Hyperspeed\nhttps://sketchfab.com/Car2022\nCC BY 4.0\nhttps://creativecommons.org/licenses/by/4.0/\n修改：清理辅助几何、合并 GLB、替换车漆、添加前后车牌与可拆装外饰。\nThree.js 0.160.1 · MIT\n原始许可与模型来源随应用内置。',confirm:{value:'关闭',action:()=>{}}}))
    }.width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:12})
  }
  @Builder private settings(){
    this.title('设置','BRZ Garage · v'+APP_VERSION)
    Column(){
      this.listRow('vehicle','车辆设置','车型、名称、车牌、3D 车辆、里程与续航',COLORS[0],()=>this.openRoute('vehicle'))
      this.divider()
      this.listRow('gauge','仪表设置','仪表绑定、页面、亮度与固件更新',COLORS[1],()=>this.openRoute('gauge'))
      this.divider()
      this.listRow('trip','行程设置','首页行程卡片、自定义行程与历史',COLORS[2],()=>this.openRoute('tripSettings'))
      this.divider()
      this.listRow('settings','APP设置','自动连接、更新、通知、数据迁移与后台检查',COLORS[3],()=>this.openRoute('appSettings'))
    }.width('100%').padding({top:3,bottom:3}).backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:12})
    Column(){
      this.listRow('feedback','问题反馈','报告异常、提出建议并附带脱敏诊断信息',COLORS[3],()=>this.openRoute('feedback'))
      this.divider()
      this.listRow('legal','使用须知与版权','安全、数据权限、开源许可与非官方声明',COLORS[3],()=>this.openRoute('legal'))
    }.width('100%').padding({top:3,bottom:3}).backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:12})
  }
  @Builder private tripSettings(){
    this.back()
    this.title('行程设置','首页显示与自定义行程')
    Column(){
      this.switchRow('fuel','显示上次加油以来','首页行程卡片',COLORS[2],() => this.prefEnabled('show_since_refuel_'+this.gauge(),false),(v:boolean)=>this.togglePref('show_since_refuel_'+this.gauge(),v))
      this.divider()
      this.switchRow('trip','显示自定义行程','首页行程卡片',COLORS[2],() => this.prefEnabled('show_custom_trip_'+this.gauge(),false),(v:boolean)=>this.togglePref('show_custom_trip_'+this.gauge(),v))
      this.divider()
      this.listRow('trip','自定义行程名称',() => this.customTitle(),COLORS[2],()=>this.setting('custom_trip_name',String(pref(this.snapshot,'custom_trip_name_'+this.gauge(),''))))
      this.divider()
      this.listRow('trip','自定义行程与历史','查看、归档或重置当前区间',COLORS[2],()=>this.openRoute('custom'))
    }.width('100%').padding({top:3,bottom:3}).backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:12})
  }
  @Builder private appSettings(){
    this.back()
    this.title('APP设置','连接、更新、通知与数据管理')
    Column(){
      this.switchRow('autostart','开机自启 / 自动连接','打开 App 后恢复连接，连接期间保持后台同步',COLORS[0],() => this.automaticEnabled,(v:boolean)=>this.automaticToggle(v))
      this.divider()
      this.listRow('bluetooth','系统级 BLE 唤醒',() => !this.bound?'尚未绑定仪表':this.wakeEnabled?'已关联仪表 · 支持后台唤醒':partnerWake.supported()?'点击配置仪表后台唤醒':'当前系统使用蓝牙长时任务',COLORS[0],()=>this.openRoute('background'))
    }.width('100%').padding({top:3,bottom:3}).backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:12})
    Column(){
      this.listRow('vehicle','快速开始','Quick Start · 选择车型与检查权限',COLORS[0],()=>this.openRoute('quickStart'))
      this.divider()
      this.listRow('update','APP更新',() => this.appUpdate.url ? this.appUpdate.message : '当前 v' + APP_VERSION + ' · 查看版本与下载安装',COLORS[3],()=>this.openRoute('appUpdate'))
      this.divider()
      this.listRow('accounting','通知管理','系统通知设置与年审、保险、保养提醒',COLORS[1],()=>this.openLedgerNotifications())
      this.divider()
      this.listRow('legacy','数据迁移','导出完整数据包，或导入并合并旧设备记录',COLORS[3],()=>this.openRoute('transfer'))
      this.divider()
      this.listRow('health','后台运行检查','检查系统权限、蓝牙长时任务和唤醒记录',COLORS[3],()=>this.openRoute('background'))
    }.width('100%').padding({top:3,bottom:3}).backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:12})
  }
  private dailySlices():Metric[]{return DAILY.map((name:string,i:number):Metric=>({label:name,value:sum(inMonth(this.expenses(2),today().substring(0,4)).filter((r:Row)=>dailyKind(String(r.title))===i),'amount'),detail:''}));}
  private fuelFreshness():string {
    const at=Number(this.snapshot.devices[this.gauge()]?.last_fuel_at||0),age=this.displayTime-at;const freshness=at>0?(age>=0&&age<=20000?'已更新 · ':'未更新 · 上次更新 ')+sampleTimeText(at):'未更新 · 尚未收到油量';
    return gaugeFuel(this.snapshot,repository.vehicle())===null&&manualFuel(this.snapshot)!==null?'按手动校准油量和累计耗油估算':repository.vehicle()?freshness:'尚未收到车辆数据 · 需要配套新版仪表固件';
  }
  private rangeBasis():string {
    const consumption=rangeConsumption(this.snapshot,this.gauge(),repository.vehicle());const rawFactor=Number(pref(this.snapshot,'range_correction_factor','1.06')),factor=rawFactor>=.5&&rawFactor<=2?rawFactor:1.06;const source=this.sourceLabel()+(consumption!==null&&consumption>0?' '+consumption.toFixed(2)+' L/100km'+(String(pref(this.snapshot,'range_consumption_source','gauge_history'))==='fuel_records'?'':'，续航计算 ×'+factor.toFixed(2)):'暂无有效样本');
    return '按 '+Number(pref(this.snapshot,'tank','50')).toFixed(0)+' L油箱 · '+source;
  }
  private homeCaption():string {
    return this.fuelFreshness()+'\n续航仅为估计结果，请合理规划加油。'+(this.lightHome()?'':'\n'+this.rangeBasis());
  }
  private sourceLabel():string {return ['最近五次驾驶','仪表历史油耗','加油记录平均油耗'][Math.max(0,['recent_five','gauge_history','fuel_records'].indexOf(String(pref(this.snapshot,'range_consumption_source','gauge_history'))))];}
  private registrationDate(due: boolean): string {
    const value=registration(this.snapshot,this.gauge());
    const day=due?value?.inspectionDueDay:value?.registeredDay;
    return day===undefined||day===null?(due?'待计算 / 核对':'未填写'):dayText(day);
  }
  private registrationTrack(): DeadlineTrack | undefined { const gauge=this.gauge()||'local',value=registration(this.snapshot,gauge);if(!value)return undefined;const profiles:Record<string,Registration>={};profiles[gauge]=value;return deadlineTracks([],profiles)[0]; }
  @Builder private registrationCard(){
    Column({space:8}){
      this.sectionTitle('车辆注册登记与年检')
      this.readRow('初次注册日期',() => this.registrationDate(false))
      this.readRow('检验有效期止',() => this.registrationDate(true))
      if(registration(this.snapshot,this.gauge())){
        Text(this.registrationTrack()?.status||'待补充到期日期').fontSize(20).fontWeight(FontWeight.Medium).fontColor(COLORS[0]).width('100%')
        Text(this.registrationTrack()?.detail||'请核对检验有效期').fontSize(11).fontColor(MUTED).width('100%')
        this.action('本次已办结 · 计算下一有效期',COLORS[0],()=>this.editRegistration(true))
      }
      this.action(() => registration(this.snapshot,this.gauge())?'编辑注册资料 / 校准有效期':'填写车辆注册信息',COLORS[0],()=>this.editRegistration())
      this.note('初次填写按注册日期计算预计周期，保存后保持该期到期日；办结后再推进。实际有效期可按交管12123校准。')
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
  }
  @Builder private vehicleSettings(){
    this.back();this.title('车辆设置','车辆资料、里程与续航');this.hero('vehicle',() => this.name(),() => 'Subaru BRZ '+this.model()+' '+this.transmission()+' · '+(mileage(this.snapshot,this.gauge())/1000).toFixed(0)+' km',() => this.connectionLabel(),COLORS[0])
    Column(){this.listRow('vehicle','首页车辆名称','最多 9 个字符，仅保存在手机本地',COLORS[0],()=>this.setting('vehicle_display_name',this.name()),() => this.name());this.divider();this.listRow('plate','首页车牌','生成并安装自定义车牌图案',COLORS[0],()=>this.openRoute('plate'));this.divider();this.vehicle3DRow()}.width('100%').padding({top:3,bottom:3}).backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:12})
    Column(){
      this.switchRow('display','显示车辆里程','同步到仪表设备信息页和 App 首页',COLORS[3],() => this.prefEnabled('odometer_display_'+this.gauge(),true),(v:boolean)=>{this.togglePref('odometer_display_'+this.gauge(),v);})
      this.divider()
      this.listRow('mileage','手动里程校准',() => '当前估算 '+(mileage(this.snapshot,this.gauge())/1000).toFixed(1)+' km',COLORS[3],()=>this.setting('里程校准',(mileage(this.snapshot,this.gauge())/1000).toFixed(1)))
    }.width('100%').padding({top:3,bottom:3}).backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:12})
    this.registrationCard()
    Column(){this.sectionTitle('车型设置');ForEach(VEHICLE_PROFILES,(vehicle:VehicleProfile)=>{Row(){Radio({value:vehicle.title,group:'vehicle'}).checked(this.draftProfile===vehicle.index).radioStyle({checkedBackgroundColor:COLORS[0]}).onChange((checked:boolean)=>{if(checked)this.draftProfile=vehicle.index;});Text(vehicle.title).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).fontColor(INK)}.width('100%').height(46)});this.note('车型可离线保存。自动挡需固件 4.1.0 或更新版本；关闭挡位显示，基础数据和油耗待实车验证。');this.primaryAction('保存并同步车型',COLORS[0],()=>this.setModel(this.draftProfile))}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    Column(){
      this.sectionTitle('自动加油识别')
      this.readRow('识别阈值',() => this.gaugeSettings?.threshold?(this.draftThreshold??this.gaugeSettings.threshold/1000)+' L':'等待支持此设置的仪表固件')
      Slider({value:this.draftThreshold??(this.gaugeSettings?.threshold||10000)/1000,min:5,max:20,step:1})
        .enabled(this.liveConnected&&!!this.bound&&!!this.gaugeSettings?.threshold&&!this.busy)
        .onChange((value:number)=>{this.draftThreshold=value;})
      this.action('应用加油识别阈值',COLORS[0],
        ()=>this.writeThreshold((this.draftThreshold??(this.gaugeSettings?.threshold||10000)/1000)*1000),
        true,()=>this.liveConnected&&!!this.bound&&!!this.gaugeSettings?.threshold)
      if (!this.liveConnected) {
        this.action(this.bound?'立即连接 / 同步':'绑定仪表',COLORS[0],()=>{if(this.bound)this.sync();else this.openRoute('binding');})
      }
      this.note('仪表连续多次确认油位升幅达到阈值后，会建立新重置点。阈值需连接支持该功能的仪表后调整。')
    }.width('100%').padding({left:20,right:20,top:18,bottom:18}).backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
    Column(){this.sectionTitle('油箱与续航');this.readRow('油箱容量',() => pref(this.snapshot,'tank','50')+' L',COLORS[0]);this.readRow('油耗来源',() => this.sourceLabel());this.action('调整油箱容量',COLORS[0],()=>this.setting('tank',String(pref(this.snapshot,'tank','50'))));Text('续航估算油耗来源').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor(MUTED).width('100%').margin({top:14});ForEach(['最近五次驾驶','仪表历史油耗','加油记录平均油耗'],(name:string,i:number)=>{Row(){Radio({value:name,group:'range'}).checked(pref(this.snapshot,'range_consumption_source','gauge_history')===['recent_five','gauge_history','fuel_records'][i]).radioStyle({checkedBackgroundColor:COLORS[0]}).onChange((checked:boolean)=>{if(checked)this.localAction(async()=>{await repository.edit((s:Snapshot)=>putPref(s,'range_consumption_source',['recent_five','gauge_history','fuel_records'][i]));this.refresh();});});Text(name).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).fontColor(INK)}.width('100%').height(46)});if(pref(this.snapshot,'range_consumption_source','gauge_history')!=='fuel_records'){this.readRow('续航修正系数',() => String(pref(this.snapshot,'range_correction_factor','1.06')));this.action('调整续航修正系数',COLORS[0],()=>this.setting('range_correction_factor',String(pref(this.snapshot,'range_correction_factor','1.06'))))}this.manualFuelControls()}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
  }
  private bindGauge(): void {
    const radio = this.address.trim().toUpperCase(), stored = this.gauge();
    const bind = (identity: string): void => {
      this.run(async () => {
        need(this.consent,'请先启用蓝牙功能');
        need(/^[0-9A-F]{2}(:[0-9A-F]{2}){5}$/.test(radio), '请输入有效的仪表蓝牙地址');
        if (this.bound && repository.radioAddress() !== radio && partnerWake.registered(this.bound)) await partnerWake.disable();
        await repository.bind(radio,identity);
        this.refresh(); this.status='已绑定仪表'; this.goBack();
      });
    };
    if (stored && stored !== radio && repository.radioAddress() !== radio) {
      this.getUIContext().showAlertDialog({title:'这是历史记录中的同一块仪表吗？',
        message:'原记录使用 '+stored+'，当前蓝牙地址为 '+radio+'。同一仪表可继续使用原记录和同步进度。',
        primaryButton:{value:'另一块仪表',action:()=>bind(radio)},
        secondaryButton:{value:'同一块仪表',action:()=>bind(stored)}});
    } else bind(stored && repository.radioAddress() === radio ? stored : radio);
  }
  @Builder private bindingPage(){
    this.back();this.title('我的仪表','选择或重新绑定 SkyGauge')
    Column(){this.switchRow('gauge','系统发现仪表后自动同步',partnerWake.supported()?'由鸿蒙系统发现已配对仪表并唤醒同步':'需要 HarmonyOS 6.1 或更高版本',COLORS[0],() => this.wakeEnabled,(v:boolean)=>this.run(async()=>{if(v)await partnerWake.enable(this.context(),this.bound);else await partnerWake.disable();this.refresh();}))}.width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
    Column({space:12}){Text(this.bound?'当前仪表 '+repository.radioAddress():'尚未绑定仪表').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).fontColor(INK).width('100%');if(!this.consent){this.note('蓝牙用于查找和连接仪表、授时及同步车辆数据。');this.action('了解并启用蓝牙功能',COLORS[0],()=>this.run(async()=>{await repository.agree();this.refresh();}))}
      this.action('扫描仪表',COLORS[0],()=>this.run(async()=>{need(this.consent,'请先启用蓝牙功能');this.scans=[];this.status='保持仪表上电，扫描最长 30 秒';await bluetooth.scan(this.context(),(items:ScanItem[])=>this.scans=items);this.status=this.scans.length?'请选择仪表':'未发现仪表，请检查仪表供电';}),true)
      ForEach(this.scans,(item:ScanItem)=>{
        Row({space:10}){
          this.icon('gauge',COLORS[0],24)
          Column({space:4}){
            Text(item.name).fontSize(14).fontWeight(FontWeight.Medium).fontColor(INK)
            Text(item.address+' · '+item.rssi+' dBm').fontSize(11).fontColor(MUTED)
          }.alignItems(HorizontalAlign.Start).layoutWeight(1)
          Text(this.address===item.address?'已选择':'选择').fontSize(13).fontColor(readable(COLORS[0]))
        }.width('100%').constraintSize({minHeight:60}).padding(12).borderRadius(12)
        .backgroundColor(this.address===item.address?soften(COLORS[0]):'#F7F8FB')
        .onClick(()=>{this.address=item.address;bluetooth.finishScan();})
      },(item:ScanItem)=>item.address+'|'+item.rssi+'|'+item.name)
      TextInput({text:this.address,placeholder:'手动输入仪表地址'}).fontFamily('GarageSans').placeholderFont({size:15,family:'GarageSans'}).placeholderColor('#616B79').fontSize(15).fontColor(INK).height(52).backgroundColor('#F7F8FB').borderRadius(13).maxLength(17).onChange((v:string)=>this.address=v.toUpperCase());this.note('保存绑定后自动连接仪表，可在应用设置中关闭。');this.action('保存绑定',COLORS[0],()=>this.bindGauge())
      if(this.bound){this.action('解除绑定',COLORS[1],()=>this.getUIContext().showAlertDialog({title:'解除仪表绑定？',message:'本机保存的历史记录会保留。',primaryButton:{value:'取消',action:()=>{}},secondaryButton:{value:'解除',action:()=>this.run(async()=>{await partnerWake.disable();await repository.unbind();this.refresh();})}}))}
      this.note(() => this.status)
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
  }
  private firmwareLabel(): string {
    const version = this.snapshot.devices[this.gauge()]?.firmware_version;
    return version ? 'v' + version : '';
  }
  private firmwareSummary(): string {
    if (this.firmwareVerification) return this.firmwareVerification;
    return this.firmwareLabel() ? '仪表 ' + this.firmwareLabel() + ' · 查看更新与回滚' : '等待连接仪表后读取版本';
  }
  private settingsStatus(): string {
    if (!this.bound) return '尚未绑定仪表。绑定并连接后自动填入实际值。';
    if (!this.gaugeSettings) return '等待仪表设置数据。请保持仪表上电并等待自动连接。';
    const at = Number(this.snapshot.devices[this.gauge()]?.gauge_settings_at || 0);
    return '已读取仪表设置' + (at ? ' · ' + sampleTimeText(at) : '') + ' · 协议 v' + this.gaugeSettings.values.version;
  }
  private displayBrightness(): number {
    return this.draftBrightness ?? Number(repository.displayValue(this.gauge(),1) ?? this.gaugeSettings?.brightness ?? 100);
  }
  @Builder private gaugePage(){
    this.back()
    this.title('仪表设置','页面、亮度与设备参数')
    this.hero('gauge','SkyGauge',() => this.firmwareLabel() ? '固件 ' + this.firmwareLabel() : '等待读取固件版本',
      () => this.liveConnected?'● 当前已连接':'○ 当前未连接',COLORS[1])
    Column(){
      this.listRow('gauge','我的仪表',() => this.bound?this.bound+' · 点击更换或重新绑定':'尚未绑定',COLORS[1],()=>this.openRoute('binding'))
      this.divider()
      this.listRow('firmware','仪表固件更新',() => this.firmwareSummary(),COLORS[1],()=>this.openRoute('firmware'))
    }.width('100%').padding({top:3,bottom:3}).backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:12})
    Column(){
      this.sectionTitle('基本信息')
      this.readRow('仪表固件', () => this.firmwareLabel(), COLORS[1])
      this.note(() => this.settingsStatus())
      if (!this.bound) {
        this.action('绑定仪表',COLORS[1],()=>this.openRoute('binding'))
      } else if (!this.liveConnected && !this.automaticEnabled) {
        this.action('连接并读取仪表信息',COLORS[1],()=>this.readGauge())
      }
    }.width('100%').padding({left:20,right:20,top:18,bottom:18}).backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
    Column(){
      this.listRow('display','仪表页面设置','表盘编排、默认启动页和仪表朝向',COLORS[1],()=>this.navigate('gaugePages'))
      this.divider()
      this.listRow('autostart','开机动画自定义','视频、GIF、图片与默认画面',COLORS[1],()=>this.navigate('bootMedia'))
    }.width('100%').padding({top:3,bottom:3}).backgroundColor('#FFFFFF').borderRadius(22).margin({top:12})
    ForEach(['基本设置','提醒设置','图表报警阈值','联动与启动'],(group:string)=>{
      Column(){
        this.sectionTitle(group)
        ForEach(this.gaugeRows(group),(row:Field)=>{this.readRow(row.label,row.value)},(row:Field)=>row.key+'|'+row.value)
        if(group==='基本设置'){
          Text('日间亮度').fontFamily('GarageSans').fontSize(12).fontColor(MUTED).width('100%').margin({top:12})
          Text(this.displayBrightness()+'%').fontFamily('GarageSans').fontSize(16).fontWeight(FontWeight.Medium)
            .width('100%').fontColor(this.gaugeSettings||this.draftBrightness!==null?INK:MUTED).margin({top:5})
          Slider({value:this.displayBrightness(),min:10,max:100,step:1}).selectedColor(COLORS[1])
            .enabled(!this.busy).onChange((v:number)=>{this.draftBrightness=v;})
          this.primaryAction('保存日间亮度',COLORS[1],()=>this.saveBrightness(this.displayBrightness()))
          this.note('车型与自动加油识别阈值已归入车辆设置。')
        }
      }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
    })
  }
  private saveBrightness(value: number): void {
    repository.queueDisplay(this.gauge(),1,String(value)).then(() => {
      this.draftBrightness = null;
      this.refresh();
      this.getUIContext().getPromptAction().showToast({message:this.liveConnected?'已保存到手机 · 待仪表回读确认':'已保存到手机，连接仪表后应用'});
    }).catch((e: Error) => this.getUIContext().getPromptAction().showToast({message:e.message}));
  }
  private gaugeRows(group:string):Field[]{
    const names: string[] = group==='基本设置'?['OBD 协议','ELM327 名称','ELM327 MAC','主题']:group==='提醒设置'?['转速黄线','转速闪烁','多表联动闪烁','刹车温度提醒','机油压力提醒']:group==='页面显示'?['温度页项目 1','温度页项目 2','温度页项目 3','信息页项目 1','信息页项目 2','信息页项目 3','信息页项目 4','信息页项目 5','指针页数据','图表页数据']:group==='图表报警阈值'?['CLT 水温','IAT 进气温度','OIL 机油温度','LOD 发动机负荷','TPS 节气门','RPM 转速','SPD 车速','BAT 电压','OIP 机油压力','BKT 刹车温度','BST 增压压力','AFR 空燃比']:['仪表角色','仪表位置','联动开机动画','启动画面','RaceChrono 服务','主表 MAC','行程合并间隔'];
    const v=this.gaugeSettings?.values;return names.map((name:string,i:number):Field=>({key:name,label:name,value:v?this.gaugeValue(group,i,v):''}));
  }
  private gaugeValue(group:string,i:number,v:Row):string{
    const items=['CLT 水温','IAT 进气温度','OIL 机油温度','LOD 发动机负荷','TPS 节气门','RPM 转速','SPD 车速','BAT 电压','OIP 机油压力','BKT 刹车温度','BST 增压压力','AFR 空燃比'];
    if(group==='基本设置'){const keys=['协议','OBD 名称','OBD 地址','主题'];const n=Number(v[keys[i]]);return i===0?['自动','SAE J1850 PWM','SAE J1850 VPW','ISO 9141-2','ISO 14230-4 KWP（慢）','ISO 14230-4 KWP（快）','CAN 11bit / 500k','CAN 29bit / 500k','CAN 11bit / 250k','CAN 29bit / 250k'][n]||String(n):i===3?['DEFAULT','AMBER','OCEAN'][n]||String(n):String(v[keys[i]]||'未设置');}
    if(group==='提醒设置'){const values=[String(v['转速报警'])+' rpm',v['转速报警动画']?'开启':'关闭',v['联动报警']?'开启':'关闭',v['刹车温度报警']+' °C',(Number(v['机油压力报警×10'])/10).toFixed(1)+' bar'];return values[i];}
    if(group==='页面显示'){const n=i<3?Number(String(v['温度页显示项目']).split(',')[i]):i<8?Number(String(v['信息页显示项目']).split(',')[i-3]):Number(v[i===8?'指针项目':'图表项目']);return items[n]||String(n);}
    if(group==='图表报警阈值'){const raw=Number(String(v['图表报警值']).split(',')[i]);return raw===32767?'关闭':i<=2?raw+' °C':i<=4?raw+'%':i===5?raw+' rpm':i===6?raw+' km/h':i===7?(raw/1000).toFixed(1)+' V':i===8||i===10?(raw/10).toFixed(1)+' bar':i===9?(raw/10).toFixed(1)+' °C':(raw/100).toFixed(1);}
    return [ ['MASTER','SLAVE','STANDALONE'][Number(v['设备角色'])], '第 '+v['设备位置']+' 表', ['关闭','RACE','VIDEO'][Number(v['开机动画'])],['默认图片','自定义图片','自定义动画'][Number(v['启动模式'])],v['RaceChrono']?'开启':'关闭',String(v['主机地址']),v['行程合并分钟']+' 分钟'+((Number(this.gaugeSettings?.flags)&2)!==0?'（固件锁定）':'')][i]||'—';
  }

  private detailedTime(seconds:number):string {const d=new Date(seconds*1000);return timeText(seconds).substring(0,10)+'\n'+[d.getHours(),d.getMinutes(),d.getSeconds()].map((v:number)=>String(v).padStart(2,'0')).join(':');}
  @Builder private tripDetail(){
    this.back(this.currentDetail&&this.tab===0?'返回首页':'返回驾驶足迹',COLORS[0]);this.title('行程详情',() => this.selected?(this.currentDetail?(this.liveConnected?'正在进行 · 数据来自仪表实时快照':'未归档缓存 · 等待连接后更新'):timeText(Number(this.selected.start_epoch_s)))+(this.currentDetail?'':' · #'+displayTripId(Number(this.selected.trip_id))):'')
    if(this.selected){
      this.hero('trip',() => this.currentDetail?'本次行程':'行程 #'+displayTripId(Number(this.selected?.trip_id)),() => (this.selected && validTripTime(this.selected))?timeText(Number(this.selected?.start_epoch_s)):'时间信息尚不完整',() => (Number(this.selected?.distance_m)/1000).toFixed(1)+' km · '+preciseDuration(Number(this.selected?.duration_s)),COLORS[0])
      if(!this.currentDetail){Row({space:8}){Column(){this.action('修订测试数据',COLORS[1],()=>this.edit('trips',this.selected))}.layoutWeight(1);if(Number(this.selected.trip_id)>0){Column(){this.action('手动拆分这条行程',COLORS[0],()=>this.edit('split',this.selected))}.layoutWeight(1)}}.width('100%').margin({top:8})}
      if(!this.currentDetail&&this.selected.data_revised===1){Text(Number(this.selected.trip_id)<0?'由行程 #'+Math.floor((-Number(this.selected.trip_id)-1)/2)+' 手动拆分 · 不会写回仪表':'测试数据已手动修订 · 不会写回仪表').fontFamily('GarageSans').fontSize(11).fontWeight(FontWeight.Medium).fontColor(readable(COLORS[1])).textAlign(TextAlign.Center).width('100%').padding({left:12,right:12,top:9,bottom:9}).backgroundColor(soften(COLORS[1])).borderRadius(13).margin({top:10})}
      StatisticsCard({title:this.currentDetail?'本次行程 · 实时快照':'行程概览',color:COLORS[0],values:this.tripMetrics(this.selected),target:'',note:'平均时速 '+(Number(this.selected.duration_s)>0?(Number(this.selected.distance_m)/Number(this.selected.duration_s)*3.6).toFixed(1)+' km/h':'旧记录未采集'),onOpen:(target:string)=>{if(target==='current')this.showCurrent();else if(target)this.navigate(target);}})
      Column(){this.sectionTitle('速度与转速');this.metricPair('最高速度',() => this.selected?.max_speed_kmh==null?'旧记录未采集':this.selected?.max_speed_kmh+' km/h','最高转速',() => this.selected?.max_rpm==null?'旧记录未采集':this.selected?.max_rpm+' rpm');this.note(() => this.selected?.max_speed_kmh!=null||this.selected?.max_rpm!=null?'极值由仪表在行程中实时统计。':'该行程来自旧版记录，仪表当时尚未采集速度与转速极值。')}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
      Column(){this.sectionTitle('燃油表现');this.metricPair('平均油耗',() => (Number(this.selected?.avg_l100_x100)/100).toFixed(1)+' L/100km','消耗燃油',() => (Number(this.selected?.fuel_ml)/1000).toFixed(2)+' L')}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
      Column(){this.sectionTitle('时间记录');if(this.selected && validTripTime(this.selected)){this.metricBox('开始',() => this.detailedTime(Number(this.selected?.start_epoch_s)));Column(){this.metricBox('结束',() => this.detailedTime(Number(this.selected?.end_epoch_s)))}.width('100%').margin({top:8});if(this.selected?.time_revised===1){this.note('时间由用户手动修订')}else if(inconsistentTime(this.selected)){this.note('时间跨度与驾驶时长不一致，请核实')}}else{this.note('升级前记录或该次行程未完成手机授时，因此没有可靠的开始/结束时间。')}if(this.currentDetail){this.note('本次行程结束后，最终记录会同步到驾驶足迹。')}}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    }
  }
  private refuelMileage(row:Row):string {
    const tenths = Number(row.odometer_x10_km);
    return (Number(row.flags) & 1) && tenths > 0 && tenths < 0xFFFFFFFF ? Math.floor(tenths/10)+'km' : '';
  }
  @Builder private intervalPage(kind:string){
    this.back('返回首页',COLORS[kind==='refuel'?1:2]);this.title(() => kind==='refuel'?'上次加油以来':this.customTitle(),kind==='refuel'?'按当前识别阈值连续确认并独立记录':'可独立重置并保留历史区间')
    this.hero(kind==='refuel'?'fuel':'trip',() => kind==='refuel'?'上次加油以来':this.customTitle(),kind==='refuel'?'由仪表自动识别或手动重置':'独立统计，可命名与归档',() => this.currentMetrics(kind).length?(this.currentMetrics(kind)[0]/1000).toFixed(1)+' km · '+preciseDuration(this.currentMetrics(kind)[1]):'等待仪表数据',COLORS[kind==='refuel'?1:2])
    StatisticsCard({title:kind==='refuel'?'当前 · 上次重置以来':'当前 · '+this.customTitle(),color:COLORS[kind==='refuel'?1:2],values:this.currentMetrics(kind),target:'',note:kind==='custom'?(Number(pref(this.snapshot,'custom_reset_at_'+this.gauge(),0))>0?'开始于 '+timeText(Number(pref(this.snapshot,'custom_reset_at_'+this.gauge(),0))/1000):'等待起始时间'):(Number(repository.refuelLive()?.start||0)>0?'开始于 '+timeText(Number(repository.refuelLive()?.start)):'等待起始时间'),onOpen:(target:string)=>{if(target==='current')this.showCurrent();else if(target)this.navigate(target);}})
    Row(){this.action(() => (kind==='refuel'?this.refuelRevision:this.customRevision)?'完成修订':'修订记录',COLORS[kind==='refuel'?1:2],()=>{if(kind==='refuel')this.refuelRevision=!this.refuelRevision;else this.customRevision=!this.customRevision;})}.width('100%').margin({top:12})
    if(kind==='refuel'?this.refuelRevision:this.customRevision){
      Row({space:8}){
        if(kind==='custom'){Column(){this.action('修改名称',COLORS[2],()=>this.setting('custom_trip_name',String(pref(this.snapshot,'custom_trip_name_'+this.gauge(),''))))}.layoutWeight(1)}
        Column(){this.action(kind==='refuel'?'手动重置':'重置并归档',COLORS[kind==='refuel'?1:2],()=>{if(kind==='refuel')this.refuelAction(2);else this.resetCustomTrip();},true)}.layoutWeight(1)
      }.width('100%').margin({top:12})
    }
    if(kind==='refuel'&&repository.pendingRefuel(this.gauge())){
      this.note(() => repository.pendingRefuel(this.gauge())?.issued?'请求已发送，正在核对仪表记录，未重复执行。':
        repository.pendingRefuel(this.gauge())?.id===0?'手动重置请求已保存，等待连接仪表确认结果':'节点删除请求已保存，等待连接仪表核对范围并确认结果')
      if(this.refuelRevision){
        this.action(() => repository.pendingRefuel(this.gauge())?.issued?'停止等待确认':'取消排队的操作',COLORS[1],()=>this.cancelPendingRefuel())
      }
    }
    if(kind==='custom'){this.note(() => repository.customStatus(this.gauge())==='confirmed'?'当前起点已由仪表保存并确认':repository.customStatus(this.gauge())==='legacy_sent'?'当前起点已发送，旧固件不支持保存确认':'手机起点已保存，等待连接仪表确认')}
    this.note(kind==='refuel'?'仪表连续多次确认油位升幅达到阈值后，会建立新重置点。可在“设置 → 车辆设置”中调整阈值。这里的记录与手动加油记录完全独立。':'重置时会先把当前区间保存到下方历史，再从仪表当前累计值开始新的区间；自定义名称不会发送到仪表。')
    if(kind==='refuel'&&this.refuelRevision&&this.rows(kind).length){Row(){this.action('删除第一个节点以前的数据',COLORS[1],()=>this.refuelAction(5,Math.min(...this.rows(kind).map((r:Row)=>Number(r.interval_id)))))}.margin({top:10}).width('100%')}
    Text(kind==='refuel'?'历次加油以来':'历次自定义行程').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(19).fontWeight(FontWeight.Medium).fontColor(INK).width('100%').margin({top:22});this.note(kind==='refuel'?'每个加油节点之间的独立统计':'已完成并归档的自定义统计区间')
    ForEach(this.rows(kind),(r:Row,i:number)=>{StatisticsCard({title:kind==='refuel'?((Number(r.flags)&2)?'手动重置':'自动识别加油'+(Number(r.detected_added_ml)>0?' · 约 +'+(Number(r.detected_added_ml)/1000).toFixed(1)+' L':'')):customTripTitle(String(r.name||'')),color:COLORS[kind==='refuel'?1:2],values:this.tripMetrics(r),target:'',trailingText:kind==='refuel'?this.refuelMileage(r):'',note:timeText(Number(r.start_epoch_s))+'\n至 '+timeText(Number(r.end_epoch_s)),onOpen:(target:string)=>{if(target==='current')this.showCurrent();else if(target)this.navigate(target);}});if(kind==='refuel'){if(this.refuelRevision){this.action('修订测试数据',COLORS[1],()=>this.edit('refuel',r))}if(this.refuelRevision){this.action(i===0?'删除最近加油节点':'删除此加油节点',COLORS[1],()=>this.refuelAction(3,Number(r.interval_id)))}}},(r:Row)=>JSON.stringify(r))
    if(!this.rows(kind).length){this.note(kind==='refuel'?'暂无已完成的加油以来区间':'暂无已完成的自定义行程')}
  }
  @Builder private transferPage(){
    this.back();this.title('数据迁移','切换设备前先同步、导出，再在新设备导入')
    Text('包含九类历史记录与删除标记、全部可迁移车辆参数、车牌与外观、每块仪表的首页快照、剩余油量基线、当前加油区间、仪表设置、固件与授时缓存。系统权限、蓝牙配对与待执行仪表命令需要在新手机重新设置。').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).lineHeight(22).fontColor(INK).margin({top:16})
    Column({space:12}){this.action('导出完整数据包',COLORS[3],()=>this.exportPackage(),true);this.action('导出 v7 兼容包（不含页面编排）',COLORS[3],()=>this.exportPackage(false,'',true));this.action('导入并合并数据包',COLORS[3],()=>this.importPackage());this.action('导入前备份',COLORS[3],()=>{this.backups=repository.backupPaths();this.navigate('backups');});if(this.incoming){if(this.bound && this.incoming.gauge && this.incoming.gauge !== this.bound){this.action('这是同一块仪表 · 关联到已绑定地址',COLORS[3],()=>{try{this.incoming=forBoundGauge(this.incoming!,this.bound);this.updatePreview();}catch(e){this.notice((e as Error).message);}})}Text('来源仪表：'+(this.incoming.gauge||'未绑定')+'\n导出时间：'+timeText(this.incoming.createdAt/1000)+' · 仪表缓存 '+Object.keys(this.incoming.devices).length+' 份').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor(MUTED);this.switchRow('legacy','冲突时采用数据包','关闭时保留本机',COLORS[3],() => this.preferIncoming,(v:boolean)=>{this.preferIncoming=v;this.updatePreview();});Text(this.preview).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).fontColor(readable(COLORS[3]));this.action('确认合并',COLORS[3],()=>this.run(async()=>{if(!this.incoming)return;await repository.importData(this.incoming,this.preferIncoming);this.incoming=null;this.refresh();this.status='历史记录、车辆配置与仪表缓存已合并。重新绑定同一仪表后会继续核对并补齐新数据。';}),true);this.action('取消',MUTED,()=>this.incoming=null)}this.note('含仪表页面编排的完整数据包使用 v8；旧版接收端请选择 v7 兼容导出。可导入 v1–v8 数据包。');this.note('导入前会自动保留本机数据包。冲突可选择以数据包为准或保留本机；不会仅因数据包缺少某条记录就删除本机记录。拆分行程、加油历史版本、资产处置及校准起点发生冲突时，按整组处理。');this.note('操作期间暂时断开手机与仪表的数据连接，完成后恢复。仪表继续自行记录。已被覆盖且未导出的记录无法补回。');Text(this.status).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).fontColor(INK).width('100%')}.width('100%').margin({top:20})
  }
  private goBack():void { if (!this.leaveFirmware()) return; this.refuelRevision=false;this.customRevision=false;this.scrollPositions[this.pageKey()]=this.pageScroller.currentOffset().yOffset;const parent=this.parentRoutes.pop()||'';this.route=parent;const y=this.scrollPositions[this.pageKey()]||0;setTimeout(():void=>{this.pageScroller.scrollTo({xOffset:0,yOffset:y});},30); }
  private generatePlate(): void {
    this.localAction(async () => {
      const display = plateText(this.plateInput), compact = display.replace('·', '');
      await repository.edit((s:Snapshot) => putPref(s, 'custom_license_plate', compact));
      this.plateInput = compact;
      this.platePreview = compact;
      this.refresh();
      this.plateMessage = '已按小型汽车号牌规则生成 '+display;
    });
  }
  @Builder private platePage(){
    this.back('返回车辆设置',COLORS[0]);this.title('自定义车牌','小型燃油汽车 · GA 36-2018');this.hero('plate','首页车牌','生成、预览并安装到当前车型','仅保存在本机',COLORS[0])
    Column(){this.sectionTitle('号牌预览');PlateView({value:this.platePreview}).id('plate-preview').margin({top:14});this.note('按 440 mm × 140 mm 版面、45 mm × 90 mm 字符槽位绘制；“·”为号牌版面间隔符。')}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    Column(){this.sectionTitle('输入完整车牌号');TextInput({text:this.plateInput,placeholder:'例如：粤B12345'}).placeholderFont({size:22,family:'GarageSans'}).placeholderColor('#616B79').fontColor(INK).maxLength(12).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(22).height(52).backgroundColor('#F5F7FA').borderRadius(12).margin({top:12}).onChange((v:string)=>{this.plateInput=v;this.plateMessage='可输入空格或间隔点，生成时会自动规范化。';});this.note(() => this.plateMessage);Row({space:12}){Column(){this.action('生成预览',COLORS[0],()=>this.generatePlate(),true)}.layoutWeight(1);Column(){this.action('复制号码',COLORS[0],()=>this.localAction(async()=>{need(!!this.platePreview,'请先生成预览');await pasteboard.getSystemPasteboard().setData(pasteboard.createData(pasteboard.MIMETYPE_TEXT_PLAIN,this.platePreview.replace('·','')));this.status='车牌号码已复制';}),false,()=>!!this.platePreview)}.layoutWeight(1)}.width('100%').margin({top:12})}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    Column(){this.sectionTitle('当前支持的规则');Text('• 首位：31 个省、自治区、直辖市简称之一\n• 第二位：发牌机关英文字母代号 A～Z\n• 序号：必须为 5 位数字或英文字母，字母不超过 2 位\n• 序号中的英文字母 I、O 不使用').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(13).fontColor(INK).lineHeight(22).width('100%').margin({top:10});this.note('此工具只生成小型燃油汽车蓝牌的屏幕示意，不生成新能源汽车、摩托车、警用、使领馆或临时号牌。')}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
    Column(){this.sectionTitle('首页车辆');this.switchRow('plate','将此车牌安装在首页车辆示意图上','',COLORS[0],() => !!homePlate(this.snapshot),(v:boolean)=>this.togglePref('show_custom_license_plate',v),()=>!!this.platePreview);this.action('导出 PNG',COLORS[0],()=>this.localAction(async()=>{need(!!this.platePreview,'请先生成预览');await exportPlate(this.context());this.status='车牌图片已导出';}),false,()=>!!this.platePreview);this.note('仅用于界面展示和本项目内测试，不可作为正式号牌制作依据。')}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
  }
  @Builder private backupPage(){
    this.back('返回数据迁移');this.title('导入前备份','可以导出备份，或按相同规则再次合并')
    if(!this.backups.length){this.note('暂无导入前备份。首次导入时会自动创建。')}
    ForEach(this.backups,(path:string)=>{Column({space:12}){Text(timeText(Number(path.substring(path.lastIndexOf('/')+1).split('-')[2])/1000)).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(16).fontColor(INK).width('100%');this.note('合并备份不会清除之后新增的记录。');this.action('导出备份',COLORS[3],()=>this.exportPackage(true,path));this.action('合并此备份',COLORS[0],()=>this.localAction(async()=>{this.incoming=await decodeArchive(readFile(path),repository.archive);this.preferIncoming=false;if(this.updatePreview()){this.goBack();this.status='校验通过，请核对合并预览';}}))}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})})
  }
  @Builder private pollPage(){
    Scroll(){Column({space:12}){
      this.action('返回修订测试数据',COLORS[0],()=>this.showPoll=false)
      this.title('OBD 轮询自检',() => '行程 #'+displayTripId(Number(this.selected!.trip_id))+' · 随行程同步的采集记录')
      this.note(() => !(Number(this.selected!.poll_requested)&0x80000000)?'这条行程没有自检记录。旧固件或升级前的行程不会补记为失败。':Number(this.selected!.trip_id)<0?'此记录继承原始完整行程的自检结果，无法按拆分时刻细分。':'标记表示本行程采集期间至少收到一次可解析的响应；不代表始终在线或数值始终准确。')
      ForEach(POLL_SIGNALS,(name:string,i:number)=>{
        Column(){this.sectionTitle(name);Text(pollStatus(this.selected!,i)).fontSize(14).fontColor(readable(pollStatus(this.selected!,i)==='已收到响应'?COLORS[0]:pollStatus(this.selected!,i).startsWith('已请求')?COLORS[1]:MUTED))}.alignItems(HorizontalAlign.Start).width('100%').padding(16).backgroundColor('#FFFFFF').borderRadius(18)
      })
      this.note('未请求可能是车型不适用、支持检查未通过或行程太短；未收到响应不等于车辆不支持。挡位响应仅证明 A4 有返回，不保证能识别具体挡数。自检不会额外探测车辆。')
    }.alignItems(HorizontalAlign.Start).padding(20).width('100%')}.width('100%').height('100%').backgroundColor(PAGE)
  }
  @Builder private appUpdatePage(){
    this.back();this.title('App 更新','版本信息与下载安装');this.hero('update','BRZ Garage','当前版本 v' + APP_VERSION + '','鸿蒙原生版',COLORS[3]);Column({space:12}){this.sectionTitle('应用更新');Text('当前使用本机授权的私有调试签名。新版本使用同签名安装包覆盖安装，保留本机数据。').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(13).fontColor(INK).lineHeight(21);this.action('检查更新',COLORS[3],()=>this.localAction(async()=>{this.appUpdate=await checkHarmonyUpdate();}))
      if(this.appUpdate.message){this.note(() => this.appUpdate.message)}
      if(this.appUpdate.url){this.action('下载鸿蒙安装包',COLORS[3],()=>this.openLink(this.appUpdate.url))}
      this.action('查看发布版本',COLORS[3],()=>this.openLink('https://github.com/sisi4376/BRZ-Garage/releases'));this.note('Android APK 不能更新此鸿蒙应用。')}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
  }
  private openAppPermissions(): void {
    this.localAction(async () => {
      const context = this.context();
      await context.startAbility({
        bundleName:'com.huawei.hmos.settings',
        abilityName:'com.huawei.hmos.settings.MainAbility',
        uri:'application_info_entry',
        parameters:{settingsParamBundleName:context.abilityInfo.bundleName}
      });
    });
  }
  private foregroundChanged(): void {
    if (this.foreground && this.route === 'quickStart' && this.quickStep === 2) this.refreshQuickPermissions();
  }
  private refreshQuickPermissions(): void {
    this.quickBluetooth = bluetooth.permissionGranted(this.context());
    this.quickAdapter = this.quickBluetooth ? bluetooth.adapterState() : '';
    ledgerNotifications.enabled().then((allowed:boolean) => { this.notificationEnabled = allowed; })
      .catch(() => { this.notificationEnabled = false; });
  }
  private draftVehicle(): VehicleProfile {
    return findVehicleProfile(this.draftProfile) ?? VEHICLE_PROFILES[0];
  }
  private chooseVehicle(body: string, automatic: boolean): void {
    const model = VEHICLE_PROFILES.find((v: VehicleProfile) => v.body === body && v.automatic === automatic);
    if (model) this.draftProfile = model.index;
  }
  private moveQuickStart(step: number, saveVehicle: boolean = false): void {
    this.localAction(async () => {
      const firstUse = repository.quickStartStep() !== 0;
      if (saveVehicle && (this.draftProfile !== this.profile() || !this.snapshot.preferences.selected_vehicle_profile)) {
        await repository.queueSetting('profile', this.draftProfile, this.bound);
      }
      if (firstUse) await repository.setQuickStartStep(step);
      this.refresh();
      if (!step) {
        if (firstUse) this.navigate('', 0);
        else this.goBack();
        return;
      }
      this.quickStep = step;
      this.pageScroller.scrollTo({xOffset:0,yOffset:0});
      if (step === 1) this.draftProfile = this.profile();
      else this.refreshQuickPermissions();
    });
  }
  @Builder private quickOption(label: string, selected: () => boolean, choose: () => void, image?: Resource) {
    Column() {
      if (image) { Image(image).width('100%').height(102).objectFit(ImageFit.Contain) }
      Text((selected()?'✓  ':'')+label).fontFamily('GarageSans').fontSize(14).fontWeight(FontWeight.Medium)
        .fontColor(selected()?readable(COLORS[3]):INK).textAlign(TextAlign.Center)
    }.layoutWeight(1).constraintSize({minHeight:54}).justifyContent(FlexAlign.Center)
      .padding({top:12,bottom:12,left:6,right:6}).borderRadius(18)
      .backgroundColor(selected()?soften(COLORS[3]):'#FFFFFF')
      .border({width:2,color:selected()?COLORS[3]:'#00000000'})
      .accessibilityText(label+(selected()?'，已选择':'')).enabled(!this.busy).onClick(choose)
  }
  @Builder private quickStartPage() {
    if (this.quickStep === 1) {
      if (!repository.quickStartStep()) { this.back() }
      this.title('选择你的 BRZ','QUICK START    1 / 2    ·    车型设置')
      Column({space:10}) {
        this.sectionTitle('车身代际')
        Row({space:10}) {
          this.quickOption('第二代 ZD8',()=>this.draftVehicle().body==='ZD8',
            ()=>this.chooseVehicle('ZD8',this.draftVehicle().automatic),$r('app.media.brz_zd8_hero'))
          this.quickOption('第一代 ZC6',()=>this.draftVehicle().body==='ZC6',
            ()=>this.chooseVehicle('ZC6',this.draftVehicle().automatic),$r('app.media.brz_zc6_hero'))
        }.width('100%')
      }.width('100%').margin({top:22})
      Column({space:10}) {
        this.sectionTitle('变速箱')
        Row({space:10}) {
          this.quickOption('手动挡 6MT',()=>!this.draftVehicle().automatic,()=>this.chooseVehicle(this.draftVehicle().body,false))
          this.quickOption('自动挡 6AT',()=>this.draftVehicle().automatic,()=>this.chooseVehicle(this.draftVehicle().body,true))
        }.width('100%')
        this.note('车型会影响首页车辆和保养项目。保存后，连接仪表时会同步车型。自动挡需仪表固件 4.1.0 或更新版本。')
        this.primaryAction(()=>'保存 '+this.draftVehicle().body+' '+this.draftVehicle().transmission+' 并继续',COLORS[3],()=>this.moveQuickStart(2,true))
        this.action('暂不更改车型，先设置权限',COLORS[3],()=>this.moveQuickStart(2))
      }.width('100%').margin({top:22})
    } else {
      this.title('开启应用权限',()=>'QUICK START    2 / 2    ·    '+this.vehicleProfile().title)
      this.hero('health',()=>'已开启 '+(Number(this.quickBluetooth)+Number(this.notificationEnabled))+' / 2 项',
        ()=>this.quickBluetooth&&this.notificationEnabled?'权限已开启，请再检查后台设置。':'点击未开启的项目，按系统提示允许。',
        ()=>this.quickBluetooth?'系统蓝牙'+this.quickAdapter:'连接仪表需要蓝牙权限',COLORS[3])
      Column() {
        this.listRow('bluetooth','蓝牙权限','发现并连接仪表',COLORS[3],()=>{
          if (this.quickBluetooth) this.openAppPermissions();
          else this.localAction(async()=>{
            try { await bluetooth.permission(this.context()); } finally { this.refreshQuickPermissions(); }
          });
        },()=>this.quickBluetooth?'已开启':'去开启')
        this.divider()
        this.listRow('accounting','通知','显示连接状态、停车和用车提醒',COLORS[3],()=>this.localAction(async()=>{
          try { await ledgerNotifications.permission(this.context()); } finally { this.refreshQuickPermissions(); }
        }),()=>this.notificationEnabled?'已开启':'去开启')
        this.divider()
        this.listRow('settings','应用权限与后台设置','检查后台运行限制，或手动补开权限',COLORS[0],()=>this.openAppPermissions(),'去检查')
      }.width('100%').padding({top:3,bottom:3}).backgroundColor('#FFFFFF').borderRadius(22).margin({top:12})
      Column({space:12}) {
        this.note('打开手机蓝牙后，在「仪表设置 → 我的仪表」绑定设备。支持系统设备唤醒的手机可在绑定后开启后台唤醒。未开启的权限可在「APP设置 → 快速开始」补开。')
        this.primaryAction(()=>repository.quickStartStep()?'完成并进入车库':'完成并返回设置',COLORS[3],()=>this.moveQuickStart(0))
        this.action('上一步 · 车型设置',COLORS[3],()=>this.moveQuickStart(1))
      }.width('100%').margin({top:12})
    }
  }
  @Builder private backgroundPage(){
    this.back();this.title('后台运行检查','系统权限、唤醒状态与自动连接诊断')
    Column({space:12}){
      this.switchRow('autostart','自动连接','连接期间申请蓝牙长时任务',COLORS[0],() => this.automaticEnabled,(v:boolean)=>this.automaticToggle(v))
      this.sectionTitle('后台运行检查')
      this.readRow('蓝牙权限',() => bluetooth.permissionGranted(this.context())?'已允许':'未授权')
      this.readRow('系统蓝牙',() => bluetooth.adapterState())
      this.readRow('绑定仪表',() => this.bound?repository.radioAddress():'未绑定')
      this.readRow('系统设备唤醒',() => partnerWake.supported()?(this.wakeEnabled?'已注册':'未注册'):'当前系统不支持')
      this.readRow('蓝牙长时任务',() => automatic.backgroundHeld?'运行中':'未运行')
      this.readRow('连接状态',() => this.autoText || (this.liveConnected?'已连接':'未连接'))
      this.note('已连接时使用蓝牙长时任务同步。支持系统设备发现的手机可在“我的仪表”中配对并开启后台唤醒。')
      this.action('我的仪表',COLORS[0],()=>this.openRoute('binding'))
      this.action('通知管理',COLORS[0],()=>this.openLedgerNotifications())
      this.action('打开应用权限与后台设置',COLORS[0],()=>this.openAppPermissions())
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})
  }
  private feedbackDiagnostics(): string {
    const cache=this.snapshot.devices[this.gauge()];
    return 'BRZ Garage 鸿蒙 v'+APP_VERSION+'\n仪表连接：'+(this.liveConnected?'已连接':'未连接')+
      '\n同步服务：'+(automatic.running?'运行中':'未运行')+'\n自动连接：'+(this.automaticEnabled?'已开启':'已关闭')+
      '\n仪表固件：'+String(cache?.firmware_version||'未读取')+'\n\n'+diagnostics.summary();
  }
  private feedbackTemplate(): string {
    return '### 问题描述\n请简要说明遇到的问题或建议。\n\n### 复现步骤\n1. 请填写第一步\n2. 请填写第二步\n3. 请填写出现问题的操作\n\n### 期望结果\n请填写期望结果\n\n### 实际结果\n请填写实际结果\n\n### 附件\n如方便，请补充截图或录屏；提交前请遮挡车牌、蓝牙地址等个人信息。\n\n### 诊断信息\n'+this.feedbackDiagnostics();
  }
  private copyFeedback(): void { this.localAction(async()=>{await pasteboard.getSystemPasteboard().setData(pasteboard.createData(pasteboard.MIMETYPE_TEXT_PLAIN,this.feedbackTemplate()));this.status='反馈模板已复制，可粘贴到 GitHub 或其他沟通渠道';}); }
  private openFeedback(): void { this.localAction(async()=>{
    try { await this.context().startAbility({action:'ohos.want.action.viewData',uri:'https://github.com/sisi4376/BRZ-Garage/issues/new?title='+encodeURIComponent('[问题反馈] 请简要描述问题')+'&body='+encodeURIComponent(this.feedbackTemplate())}); }
    catch (_) { await pasteboard.getSystemPasteboard().setData(pasteboard.createData(pasteboard.MIMETYPE_TEXT_PLAIN,this.feedbackTemplate()));this.notice('无法打开浏览器，反馈模板已经复制，可稍后粘贴到 GitHub Issues。'); }
  }); }
  @Builder private feedbackPage(){
    this.back();this.title('问题反馈','报告异常、提出建议或补充兼容性信息')
    this.hero('feedback','帮助我们改进','通过 GitHub Issues 跟踪处理进度','提交前可检查和修改全部内容',COLORS[3])
    Column({space:8}){
      this.sectionTitle('怎样反馈更容易定位')
      Text('请尽量写明发生场景、复现步骤、期望结果和实际结果；界面或显示问题可附截图，连接问题可说明仪表是否上电及手机系统版本。').fontSize(13).fontWeight(FontWeight.Medium).fontColor(INK).width('100%')
      this.note('反馈入口会打开外部 GitHub 页面，需要网络和 GitHub 账号。点击按钮不会直接提交，仍可在网页中检查和删除预填内容。')
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
    Column({space:8}){
      this.sectionTitle('脱敏诊断信息')
      Text(this.feedbackDiagnostics()).fontFamily('monospace').fontSize(12).fontColor(INK).width('100%').padding(12).backgroundColor('#F7F8FB').borderRadius(13).copyOption(CopyOptions.LocalDevice)
      this.note('本地记录最近一次 ArkTS 未处理异常的代码位置与页面步骤；不记录异常消息、行程或完整蓝牙地址，不会自动上传。复现后重新打开本页，复制反馈模板即可。')
    }.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({top:14})
    Column({space:8}){this.primaryAction('在 GitHub 提交问题',COLORS[3],()=>this.openFeedback());this.action('复制反馈模板',COLORS[3],()=>this.copyFeedback())}.width('100%').margin({top:14})
    this.note('如果问题涉及安全、隐私或不适合公开的信息，请不要在公开 Issue 中填写敏感数据。')
  }
  @Builder private noticeCheck(label:string, checked:()=>boolean, change:(value:boolean)=>void) {
    Row({space:8}){
      Checkbox().select(checked()).selectedColor(readable(COLORS[3])).onChange(change).accessibilityText(label)
      Text(label).fontFamily('GarageSans').fontSize(13).fontColor(INK).layoutWeight(1).onClick(()=>change(!checked()))
    }.width('100%').padding({top:8,bottom:8})
  }
  @Builder private legalPage(){
    if(this.consent){this.back()}
    this.title(() => this.consent?'使用须知与版权':'知情同意与版权声明',() => this.consent?'安全边界、数据权限、开源许可与非官方声明':'首次使用前请完整阅读，确认后才会请求系统权限')
    this.hero('legal',() => this.consent?'BRZ Garage 使用说明':'开始使用 BRZ Garage','测试版车辆辅助工具 · 本地优先',() => this.consent?'● 已确认第 1 版须知':'○ 尚未确认',COLORS[3])
    ForEach(['安全与功能边界','本地数据与系统权限','版权与开源许可','非官方声明','确认说明'],(title:string,i:number)=>{Column(){this.sectionTitle(title);Text(NOTICES[i]).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(13).fontColor(INK).lineHeight(21).width('100%').margin({top:10})}.padding({left:20,right:20,top:18,bottom:18}).width('100%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1}).margin({top:14})})
    Column({space:10}){
    Row({space:8}){
      Column(){this.action('项目源码',COLORS[3],()=>this.openLink('https://github.com/sisi4376/BRZ-Garage'))}.layoutWeight(1)
      Column(){this.action('GPLv3 许可',COLORS[3],()=>this.openLink('https://github.com/sisi4376/BRZ-Garage/blob/main/LICENSE'))}.layoutWeight(1)
    }.width('100%')
    this.action('查看完整 NOTICE',COLORS[3],()=>this.openLink('https://github.com/sisi4376/BRZ-Garage/blob/main/NOTICE.md'));
    if(!this.consent){
      Column(){
        this.sectionTitle('请分别确认')
        this.noticeCheck('我已阅读并理解，并同意 App 按上述方式在本地处理数据',()=>this.safetyAccepted,(v:boolean)=>this.safetyAccepted=v)
        this.noticeCheck('我已阅读版权归属、GPLv3 开源许可和非官方声明',()=>this.copyrightAccepted,(v:boolean)=>this.copyrightAccepted=v)
        this.note('勾选版权项仅表示已阅读相关声明；运行本软件本身不以接受 GPLv3 为前提。')
      }.padding(20).width('100%').backgroundColor('#FFFFFF').borderRadius(22)
      this.action('同意并继续',COLORS[0],()=>this.run(async()=>{
        need(this.safetyAccepted&&this.copyrightAccepted,'请分别确认安全数据说明与版权许可说明');
        await repository.agree();
        this.pageScroller.scrollTo({ xOffset:0, yOffset:0 });
        this.refresh();
      }),true,()=>this.safetyAccepted&&this.copyrightAccepted);
      this.action('不同意并退出',MUTED,()=>this.getUIContext().showAlertDialog({title:'不同意并退出？',message:'退出后可重新打开 App 阅读使用须知。',primaryButton:{value:'继续阅读',action:()=>{}},secondaryButton:{value:'退出',action:()=>{this.context().terminateSelf();}}}))
    }
    else{
      this.note(() => repository.noticeAcceptedAt()?'已于 '+new Date(repository.noticeAcceptedAt()).toLocaleDateString()+' 确认第 1 版使用须知。':'当前版本的使用须知已确认。')
      this.action('撤回确认并停止使用',COLORS[1],()=>this.getUIContext().showAlertDialog({title:'撤回确认？',message:'停止自动连接与同步；本机已有数据会保留。',primaryButton:{value:'取消',action:()=>{}},secondaryButton:{value:'撤回',action:()=>this.run(async()=>{await repository.revoke();await partnerWake.disable();this.safetyAccepted=false;this.copyrightAccepted=false;this.refresh();this.navigate('');})}}))
    }
    }.width('100%').margin({top:16})
  }
  @Builder private manualFuelControls() {
    Column({space:10}) {
      this.readRow('手动油量',() => manualFuel(this.snapshot) === null ? '未设置' : String(manualFuel(this.snapshot))+'%')
      this.note('车辆未提供油量时，App 会按校准时的剩余油量和此后消耗的燃油估算。优先使用仪表上报的油量。')
      if (manualFuel(this.snapshot) === null) {
        this.action('设置当前剩余油量', COLORS[0], () => this.setting('manual_fuel_percent', ''))
      } else {
        this.action('重新校准当前剩余油量', COLORS[0], () => this.setting('manual_fuel_percent', String(manualFuel(this.snapshot))))
        this.action('清除 App 油量估算', COLORS[1], () => this.clearManualFuel())
      }
    }.width('100%').margin({top:12})
  }
  @Builder private firmwarePage(){
    this.back();this.title('仪表固件更新','版本检查、安全 OTA 与历史版本回滚');this.hero('firmware','SkyGauge',() => this.gaugeText||'等待读取固件版本',() => this.connectionLabel(),COLORS[1])
    Column({ space: 12 }) {
      this.sectionTitle('仪表固件升级与回滚')
      Text(firmware.assessment(this.snapshot.devices[this.gauge()])).fontFamily('GarageSans').fontSize(15).fontColor(INK).width('100%')
      if(this.firmwareVerification){this.note(() => this.firmwareVerification)}
      if(this.firmwareProgress>=0){
        Progress({value:this.firmwareProgress,total:100,type:ProgressType.Linear}).color(COLORS[1]).backgroundColor('#E8ECF1').width('100%')
      }
      this.action('扫描是否需要更新',COLORS[1],()=>this.getUIContext().showAlertDialog({
        title:'确认已停车',message:'请在车辆停稳后检查仪表版本。检查过程中不会自动进入升级模式。',
        primaryButton:{value:'取消',action:()=>{}},secondaryButton:{value:'已停车，开始检查',action:()=>this.checkFirmwareVersion()}
      }),false,()=>!!this.bound&&this.consent&&!this.otaReady)
      Text('停车并保持仪表供电。选择固件后校验文件，通过蓝牙开启热点，再到系统 Wi-Fi 连接仪表热点。上传前会再次核对硬件。').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(13).fontColor(INK).lineHeight(22)
      ForEach(this.firmwareEntries, (entry: CatalogEntry) => {
        if(!entry.rollback||this.firmwareHistory){
          this.action(entry.rollback?entry.label:'选择最新固件',COLORS[1],()=>this.run(async()=>{
            this.otaReady=false;this.firmwareSelected=false;this.firmwareText='';this.firmwarePackage='';this.firmwareProgress=-1;
            this.firmwarePackage=await firmware.select(this.context(),entry);this.firmwareSelected=true;this.firmwareHistory=false;
          }))
        }
      }, (entry: CatalogEntry) => entry.id)
      this.action(() => this.firmwareHistory?'收起历史版本':'选择历史版本回滚',COLORS[1],()=>this.firmwareHistory=!this.firmwareHistory)
      if(this.firmwarePackage){this.note(() => this.firmwarePackage)}
      if(this.firmwareText){Text(this.firmwareText).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(13).fontColor(INK).lineHeight(22).width('100%')}
      this.action('开启仪表更新热点',COLORS[1],()=>this.prepareFirmware(),false,()=>!!this.bound&&this.consent&&this.firmwareSelected&&!this.otaReady)
      this.action('已连接热点，恢复会话',COLORS[1],()=>this.run(async()=>{this.otaReady=false;this.firmwareText='';this.firmwareText=await firmware.recover();this.otaReady=true;}),false,()=>this.firmwareSelected)
      this.action('确认上传所选固件',COLORS[1],()=>this.getUIContext().showAlertDialog({
        title: firmware.selected?.rollback ? '确认回滚仪表固件' : '确认刷写仪表',
        message: this.firmwarePackage + '\n\n' + (firmware.selected?.rollback ? '回滚会暂时失去新功能，无法恢复已删除的数据。\n' : '') +
          '升级期间将暂停采集和行程记录。请先完成同步，确认车辆停稳、供电稳定并已连接仪表更新热点，保持应用在前台。断电或断开连接可能导致升级失败。',
        primaryButton: { value: '取消', action: () => {} }, secondaryButton: { value: '开始上传', action: () => this.run(async () => {
          try {
            this.firmwareProgress = 0;
            const pending = await firmware.upload((text: string) => this.status = text,this.context(),(value:number) => this.firmwareProgress=value);
            this.firmwareProgress = 100;
            this.firmwareText = pending ? '' : this.status;
            if (pending) { this.refreshFirmwareVerification(); this.scheduleFirmwareCheck(); }
            this.firmwareSelected = false; this.firmwarePackage = ''; firmware.reset();
          } catch (error) { this.firmwareProgress = -1; this.firmwareText = '请重新连接仪表热点恢复会话，或连接蓝牙核对仪表版本'; throw error as Error; }
          finally { this.otaReady = false; }
        }) }
      }),true,()=>this.otaReady&&this.firmwareSelected)
      this.action('退出升级模式',COLORS[3],()=>this.run(async()=>{
        try { await firmware.cancel(); this.status='已退出升级模式'; }
        finally { this.otaReady=false; this.firmwareText=''; }
      }),false,()=>firmware.wifi!==null)
    }.padding(20).width('100%').backgroundColor('#FFFFFF').borderRadius(22).margin({ top: 16 })

  }

  @Builder private inputField(key:string,label:string,numeric:boolean=false){
    Text(label).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor(MUTED).fontWeight(FontWeight.Medium).width('100%').margin({top:12,bottom:6})
    TextInput({text:this.fieldValue(key),placeholder:label}).type(numeric?InputType.NUMBER_DECIMAL:InputType.Normal).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').placeholderFont({size:15,family:'GarageSans'}).placeholderColor('#616B79').fontSize(15).fontColor(INK).height(52).backgroundColor('#F7F8FB').borderRadius(13).border({width:1,color:'#DADFE7'}).padding({left:14,right:14,top:11,bottom:11}).onChange((v:string)=>this.setField(key,v))
  }
  private pickTimeField(key:string,datePart:boolean):void {
    const selected=new Date(this.fieldValue(key));
    if(datePart)this.getUIContext().showDatePickerDialog({selected,onDateAccept:(d:Date)=>{selected.setFullYear(d.getFullYear(),d.getMonth(),d.getDate());this.setField(key,this.localDateTime(selected));}});
    else this.getUIContext().showTimePickerDialog({selected,useMilitaryTime:true,onAccept:(v:TimePickerResult)=>{selected.setHours(v.hour??0,v.minute??0,0,0);this.setField(key,this.localDateTime(selected));}});
  }
  private localDateTime(d:Date):string{return new Date(d.getTime()-d.getTimezoneOffset()*60000).toISOString().substring(0,19);}
  @Builder private dateTimeField(key:string,label:string){
    Text(label).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).fontColor(INK).fontWeight(FontWeight.Medium).width('100%').margin({top:16})
    Row({space:10}){Column(){this.action(() => this.fieldValue(key).substring(0,10),COLORS[0],()=>this.pickTimeField(key,true))}.layoutWeight(1);Column(){this.action(() => this.fieldValue(key).substring(11,16),COLORS[0],()=>this.pickTimeField(key,false))}.layoutWeight(1)}.width('100%')
  }
  private datePicked(key:string,value:string):void {
    this.setField(key,value);
    if(key==='due'){
      if(value)this.setField(key,dayText(monthEnd(parseDay(value))));
      this.setField('estimated',value?'0':'1');
    }
    if(key==='registered'&&this.fieldValue('regular')==='1'&&this.fieldValue('completed')!=='1'){
      if(value)this.setField('due',dayText(initialInspectionDue(parseDay(value))));
      else if(this.fieldValue('estimated')==='1')this.setField('due','');
      this.setField('estimated','1');
    }
    if(key==='start_epoch_day'&&this.fieldValue('ledger_kind')==='insurance'){
      this.insuranceLinked=false;
      if(this.insuranceAutoEnd)this.setField('due_epoch_day',value?dayText(annualInsuranceEnd(parseDay(value))):'');
    }
    if(key==='due_epoch_day')this.insuranceAutoEnd=false;
  }
  @Builder private optionalDay(key:string,title:string){
    Text(title).fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(MUTED).width('100%').margin({top:10,bottom:4})
    this.action(() => this.fieldValue(key)||'未设置',COLORS[0],()=>this.getUIContext().showDatePickerDialog({selected:new Date((this.fieldValue(key)||this.fieldValue('date')||today())+'T12:00:00'),onDateAccept:(date:Date)=>{this.datePicked(key,date.getFullYear()+'-'+String(date.getMonth()+1).padStart(2,'0')+'-'+String(date.getDate()).padStart(2,'0')); }}))
    Row(){this.action('清除日期',MUTED,()=>this.datePicked(key,''))}.width('100%').margin({top:2})
  }
  private maintenanceSelection():string {
    const titles=this.vehicleServices().filter((s:Service)=>this.selectedServices.includes(s.action+s.title)).map((s:Service)=>s.title);
    if(!titles.length)return '选择保养项目';
    return titles.slice(0,2).join('、')+(titles.length>2?' 等 '+titles.length+' 项':'');
  }
  @Builder private servicePicker(){
    Text('本次完成了哪些项目？').fontFamily('GarageSans').fontSize(20).fontWeight(FontWeight.Medium).fontColor(INK).width('100%').padding({left:22,right:22,top:20,bottom:12})
    Scroll(){
      Column(){
        ForEach(this.vehicleServices(),(service:Service)=>{
          Row({space:8}){
            Checkbox({name:service.title,group:'maintenance'}).select(this.pendingServices.includes(service.action+service.title)).selectedColor(COLORS[1]).onChange((v:boolean)=>{
              const name=service.action+service.title;
              this.pendingServices=v?this.pendingServices.concat(name):this.pendingServices.filter((n:string)=>n!==name);
            })
            Text(service.action+' · '+service.title).fontFamily('GarageSans').fontSize(14).fontColor(INK).layoutWeight(1)
          }.width('100%').constraintSize({minHeight:46})
        })
      }.padding({left:20,right:20}).width('100%')
    }.width('100%').layoutWeight(1).align(Alignment.Top)
    Row({space:10}){
      Column(){this.action('取消',MUTED,()=>{this.choosingServices=false;})}.layoutWeight(1)
      Column(){this.action('完成',COLORS[1],()=>{
        this.selectedServices=this.vehicleServices().map((s:Service)=>s.action+s.title).filter((n:string)=>this.pendingServices.includes(n));
        this.choosingServices=false;
      },true)}.layoutWeight(1)
    }.width('100%').padding(14)
  }
  @Builder private maintenanceForm(){
    this.inputField('odometer','当时车辆里程（km；用于推荐项目和里程提醒）',true)
    Text('记录类型（列表标题）').fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(MUTED).width('100%').margin({top:10,bottom:4})
    Select([{value:'A保'},{value:'B保'},{value:'轮胎更换'},{value:'其他维修'}]).selected(Math.max(0,Number(this.fieldValue('maintenance')||1)-1)).value(['A保','B保','轮胎更换','其他维修'][Math.max(0,Number(this.fieldValue('maintenance')||1)-1)]).font({size:15,family:'GarageSans'}).optionFont({size:15,family:'GarageSans'}).fontColor(INK).optionFontColor(INK).width('100%').height(52).onSelect((i:number)=>this.setField('maintenance',String(i+1)))
    Text('保养项目（可多选）').fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(MUTED).width('100%').margin({top:10,bottom:4})
    this.action(() => this.maintenanceSelection(),COLORS[1],()=>{this.pendingServices=this.selectedServices.slice();this.choosingServices=true;})
    Row(){this.action('快捷：仅记录轮胎更换',COLORS[1],()=>{this.selectedServices=['更换轮胎'];this.setField('maintenance','3');})}.width('100%').margin({top:5})
    Row(){this.action('按填写里程推荐项目',COLORS[1],()=>{try{this.selectedServices=recommended(numeric(this.fieldValue('odometer'),'里程'),this.isAT());this.editorError='';}catch(error){this.editorError=(error as Error).message;}})}.width('100%').margin({top:5})
    this.inputField('otherServices','其他项目名称（可选）')
    this.inputField('item_name',this.fieldValue('ledger_kind')==='repair'?'维修内容':'项目补充说明（可选）')
    this.inputField('party','门店（可选）')
    this.inputField('amount','金额（元，可填 0）',true)
    this.inputField('note','备注（可选）')
  }
  private lockedLedgerTitle():boolean {
    return this.refinedAccounting&&['insurance','inspection','paperwork','asset'].includes(this.fieldValue('ledger_kind'))||
      !!this.selected&&['insurance','inspection','paperwork','asset'].includes(ledgerSection(this.selected));
  }
  private ledgerChoices():string[] {
    const current=this.fieldValue('title');
    if(this.lockedLedgerTitle())return [current];
    const kinds=this.fieldValue('income')==='1'?['他人付款','报销','补贴','保险赔付','配件出售','其他收入']:this.refinedAccounting?['停车','通行','车辆洗护','违章','其他']:['停车','通行','车辆洗护','违章','其他','保险','年审','证件手续','配件用品'];
    return this.selected&&!kinds.includes(String(this.selected.title))?kinds.concat([String(this.selected.title)]):kinds;
  }
  private calculateInsuranceEnd():void {
    const start=this.fieldValue('start_epoch_day')||this.fieldValue('date');
    this.insuranceAutoEnd=true;this.setField('start_epoch_day',start);
    this.setField('due_epoch_day',dayText(annualInsuranceEnd(parseDay(start))));
  }
  private suggestInspectionDue():void {
    try{
      need(this.fieldValue('item_name')==='常规私家车检验'&&!!this.fieldValue('start_epoch_day'),'先确认适用常规规则并填写初次注册日期，特殊周期请手填');
      const next=nextInspectionDue({registeredDay:parseDay(this.fieldValue('start_epoch_day')),regularPrivateCar:true,inspectionDueDay:this.renewalDue,estimated:true});
      need(next!==null,'周期不符合常规规则，请核对有效期后手填');this.setField('due_epoch_day',dayText(next!));this.editorError='';
    }catch(error){this.editorError=(error as Error).message;}
  }
  @Builder private ledgerForm(){
    Text(this.fieldValue('income')==='1'?'收入分类':'支出分类').fontFamily('GarageSans').fontSize(12).fontWeight(FontWeight.Medium).fontColor(MUTED).width('100%').margin({top:10,bottom:4})
    Select(this.ledgerChoices().map((n:string):SelectOption=>({value:n}))).selected(this.ledgerChoices().indexOf(this.fieldValue('title'))).value(this.fieldValue('title')).enabled(!this.lockedLedgerTitle()).width('100%').height(52).font({size:15,family:'GarageSans'}).optionFont({size:15,family:'GarageSans'}).fontColor(INK).optionFontColor(INK).onSelect((i:number,value:string)=>this.ledgerTitleChanged(value))
    this.inputField('amount','金额（元，可填 0）',true)
    this.inputField('note','备注（可选）')
    if(this.refinedAccounting&&this.fieldValue('ledger_kind')==='asset'){
      this.inputField('item_name','资产名称')
    }else if(this.fieldValue('income')!=='1'&&(!this.refinedAccounting||this.fieldValue('ledger_kind')!=='daily')){
      Row(){this.action('更多信息 · 名称、门店与到期日期',COLORS[0],()=>this.ledgerMore=!this.ledgerMore)}.width('100%').margin({top:10})
      if(this.ledgerMore){
        this.inputField('item_name','项目名称 / 险种 / 配件名称（可选）')
        if(this.fieldValue('ledger_kind')==='insurance'){
          this.note('提前续保预填上一保单到期次日，已过期时从本次日期预填。付款日期与实际起保日期可分别修改，交强险、商业险独立追踪。')
          Row(){this.action('交强险',COLORS[0],()=>this.setField('item_name','交强险'))}.width('100%').margin({top:4})
          Row(){this.action('商业险',COLORS[0],()=>this.setField('item_name','商业险'))}.width('100%').margin({top:4})
        }
        this.inputField('party','门店 / 保险公司 / 收付款对象（可选）')
        if(this.fieldValue('ledger_kind')==='inspection'){
          this.optionalDay('start_epoch_day','初次注册日期（从车辆信息读取，可核对）')
          this.optionalDay('due_epoch_day','检验有效期止（选该月任一天，按月末追踪）')
          if(this.renewalDue!==null){
            Row(){this.action('按已办结周期填入下次日期参考值',COLORS[0],()=>this.suggestInspectionDue())}.width('100%').margin({top:4})
          }
          this.note('车辆注册资料中已有有效期时优先使用车辆资料，记录费用不代表已完成年检。')
        }
        if(this.fieldValue('ledger_kind')==='insurance'){
          this.optionalDay('start_epoch_day','投保 / 保障开始日期（提前续保填实际生效日）')
          this.optionalDay('due_epoch_day','本保单保障终止日期（自动预填，可按保单修改）')
          Row(){this.action('按开始日期自动计算一年期终止日',COLORS[0],()=>this.calculateInsuranceEnd())}.width('100%').margin({top:4})
          this.note('终止日默认按开始日加1个日历年再减1天。短期、特殊保单请直接修改终止日期，具体起止时刻以保单为准。')
        }
      }
    }
  }
  @Builder private editorForm(){
    if(this.editKind==='fuel'||this.editKind==='expenses'){
      Text(this.assetRoot?'处置日期':this.editKind==='expenses'&&this.fieldValue('category')!=='1'?'记账日期':'日期').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor(MUTED).width('100%').margin({top:10,bottom:4});this.action(() => this.fieldValue('date'),INK,()=>this.pickDate())
    }
    if(this.editKind==='registration'){
      this.optionalDay('registered','初次注册日期')
      Toggle({type:ToggleType.Switch,isOn:this.fieldValue('regular')==='1'}).onChange((v:boolean)=>this.setField('regular',v?'1':'0'));this.note('适用常规私家车规则；特殊车辆请手动填写实际有效期。')
      this.action('计算预计检验有效期',COLORS[0],()=>{try{need(this.fieldValue('regular')==='1','特殊车辆请手动填写');this.setField('due',dayText(initialInspectionDue(parseDay(this.fieldValue('registered')))));this.setField('estimated','1');}catch(error){this.editorError=(error as Error).message;}})
      this.optionalDay('due','检验有效期止');this.action('已按交管12123核对日期',COLORS[0],()=>this.setField('estimated','0'));this.note(() => this.fieldValue('estimated')==='1'?'按规则预计，假定往期已办结，请核对实际日期。':'以核对后的实际有效期跟踪。')
    }else if(this.editKind==='fuel'){
      this.inputField('odometer','车辆里程（km）',true);this.inputField('litres','加油量（L，可暂不填写）',true);this.inputField('cost','花费（元，可暂不填写）',true)
      Row({space:8}){Checkbox({name:'notFull',group:'fuel'}).select(this.fieldValue('full')==='0').selectedColor(COLORS[0]).onChange((v:boolean)=>this.setField('full',v?'0':'1'));Text('未满（本次只记录，等下次加满后再计算区间油耗）').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(13).fontColor(INK).layoutWeight(1)}.width('100%').margin({top:10})
    }else if(this.editKind==='expenses'){
      if(this.assetRoot){
        Text(this.fieldValue('item_name')).fontFamily('GarageSans').fontSize(18).fontWeight(FontWeight.Medium).fontColor(INK).width('100%').margin({top:6})
        if(this.fieldValue('ledger_kind')==='asset_sale'){this.inputField('amount','出售收入（元，可填 0）',true)}
        this.inputField('note','备注（可选）')
      }else if(this.fieldValue('category')==='1'){this.maintenanceForm()}
      else{this.ledgerForm()}
    }else{
      if(this.editKind==='trips'&&!this.timeOnly&&this.selected){this.action('查看 OBD 轮询自检结果',COLORS[0],()=>this.showPoll=true)}
      this.note(() => this.editKind==='split'?'拆分后两段合计保持原行程的里程、时长与耗油；原记录保存删除标记。':'数据仅在手机端修订，不会写回仪表。')
      if(this.editKind==='split'){
        this.inputField('distance','第一段里程（km）',true);this.inputField('duration','第一段驾驶时长（秒）',true);this.inputField('fuel','第一段消耗燃油（L）',true)
        this.dateTimeField('firstStart','第一段开始');this.dateTimeField('firstEnd','第一段结束');this.dateTimeField('secondStart','第二段开始');this.dateTimeField('secondEnd','第二段结束')
      }else if(this.timeOnly){this.dateTimeField('start','开始');this.dateTimeField('end','结束')}
      else if (this.editKind==='trips') {
        this.inputField('distance','行程里程（km，0～10000）',true)
        this.inputField('duration','驾驶时长（秒，1～604800）',true)
        this.inputField('fuel','消耗燃油（L，0～1000）',true)
        this.inputField('average','平均油耗（L/100km，留空则自动计算）',true)
        this.inputField('speed','最高速度（km/h，旧记录可留空）',true)
        this.inputField('rpm','最高转速（rpm，旧记录可留空）',true)
        this.inputField('accel','最大加速（m/s²，旧记录可留空）',true)
        this.inputField('decel','最大减速（m/s²，旧记录可留空）')
      } else if (this.editKind==='refuel') {
        this.inputField('distance','区间里程（km）',true)
        this.inputField('duration','驾驶时长（分钟）',true)
        this.inputField('fuel','消耗燃油（L）',true)
      } else { ForEach(this.editFields,(field: Field)=>{this.inputField(field.key,field.label)}) }
    }
  }
  @Builder private editorOverlay(){
    Column(){
      if(this.choosingServices){this.servicePicker()}else{
      Text(this.editorTitle()).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(20).fontWeight(FontWeight.Medium).fontColor(INK).width('100%').padding({left:22,right:22,top:20,bottom:12})
      Scroll(){Column(){this.editorForm();if(this.editorError){Text(this.editorError).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor(readable(COLORS[1])).width('100%').padding(8)}}.width('100%').padding({left:22,right:22,bottom:16})}.width('100%').layoutWeight(1).align(Alignment.Top)
      Row({space:12}){if(this.selected&&(this.editKind==='fuel'||this.editKind==='expenses')){Text('删除').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).fontColor(readable(COLORS[1])).padding(12).onClick(()=>this.confirmDelete())}Blank();Text('取消').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).fontColor(MUTED).padding(12).onClick(()=>{this.editKind='';this.editorError='';});Text(this.editKind==='split'?'确定拆分':'保存').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(14).fontColor(readable(COLORS[0])).padding(12).enabled(!this.busy).onClick(()=>this.saveEdit())}.width('100%').padding({left:14,right:14,bottom:12})
      }
    }.width('90%').constraintSize({maxWidth:520}).height('80%').backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1})
  }
  @Builder private settingOverlay(){
    Scroll() {
      Column({space:12}) {
        Text(this.settingLabel(this.settingsKey)).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(20).fontWeight(FontWeight.Medium).fontColor(INK).width('100%')
        if (this.settingsKey === 'custom_reset' || this.settingsKey === 'custom_trip_name') {
          this.note(() => this.settingsKey === 'custom_reset' ? '确认后归档当前区间。新行程从最近一次收到的车辆累计值（'+timeText(this.resetAt/1000)+'）开始，离线时该时间可能早于现在。' : '名称仅保存在手机，不会同步到仪表。')
          Column() {
            ForEach(this.customChoices, (label: string, i: number) => {
              Row() {
                Radio({value:label, group:'custom_name'}).checked(this.nameChoice === i).radioStyle({checkedBackgroundColor:COLORS[2]}).onChange((on:boolean) => { if (on) this.nameChoice = i; })
                Text(label).fontFamily('GarageSans').fontSize(15).fontColor(INK).layoutWeight(1)
              }.width('100%').height(44).onClick(() => { this.nameChoice = i; })
            })
          }.width('100%')
        } else if (this.settingsKey === 'vehicle_display_name') {
          this.note('最多 9 个字符，留空可恢复默认车辆名称。')
        } else if (this.settingsKey === '里程校准') {
          this.note('请输入车辆当前里程（km）。保存后先更新 App，再在连接仪表时同步并回读校准值。')
        } else if (this.settingsKey === 'manual_fuel_percent') {
          this.note('请输入 0 至 100 之间的百分比，例如半箱油填 50。')
        }
        if ((this.settingsKey !== 'custom_reset' && this.settingsKey !== 'custom_trip_name') || this.nameChoice === 4) {
          TextInput({text:this.settingsInput,placeholder:this.settingsKey.startsWith('custom_') && this.settingsKey !== 'custom_license_plate' ? '最多 8 个字符' : '请输入'})
            .placeholderFont({size:15,family:'GarageSans'}).placeholderColor('#616B79').fontColor(INK).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(15).height(52).backgroundColor('#F7F8FB').borderRadius(13)
            .onChange((v:string) => { this.settingsInput = v; this.editorError = ''; })
        }
        if (this.editorError) { Text(this.editorError).fontFamily('GarageSans').fontSize(12).fontColor(readable(COLORS[1])) }
        Row({space:16}) {
          Blank()
          Text('取消').fontFamily('GarageSans').fontSize(14).fontColor(MUTED).padding(12).enabled(!this.busy).onClick(() => { this.settingsKey=''; })
          Text(this.settingsKey === 'custom_reset' ? '重置' : '保存').fontFamily('GarageSans').fontSize(14).fontColor(readable(COLORS[0])).padding(12).enabled(!this.busy).onClick(() => this.saveSetting())
        }.width('100%')
      }.width('100%').padding(22)
    }.width('90%').constraintSize({maxWidth:500,maxHeight:'86%'}).backgroundColor('#FFFFFF').borderRadius(22).shadow({radius:2,color:'#12000000',offsetY:1})
  }
  @Builder private content(){
    if(!this.ready){Column({space:12}){LoadingProgress().width(32).height(32);Text('正在读取本机数据').fontFamily('GarageSans').fontSize(14).fontColor(MUTED)}.width('100%').padding(32)}else if(!this.consent){this.legalPage()}
    else if(this.route==='quickStart'){this.quickStartPage()}
    else if(this.route==='trip'){this.tripDetail()}
    else if(this.route==='custom'||this.route==='refuel'){this.intervalPage(this.route)}
    else if(this.route==='vehicle3D'){this.vehicle3DSettings()}
    else if(this.route==='vehicle'){this.vehicleSettings()}
    else if(this.route==='binding'){this.bindingPage()}
    else if(this.route==='gauge'){this.gaugePage()}
    else if(this.route==='bootMedia'){
      this.back('返回仪表设置')
      this.title('开机动画自定义','从本机素材库选择一段开机画面')
      BootGallery({bound:this.bound,locked:$bootLocked,toTop:():void=>this.pageScroller.scrollTo({xOffset:0,yOffset:0})})
    }
    else if(this.route==='transfer'){this.transferPage()}
    else if(this.route==='backups'){this.backupPage()}
    else if(this.route==='plate'){this.platePage()}
    else if(this.route==='appUpdate'){this.appUpdatePage()}
    else if(this.route==='firmware'){this.firmwarePage()}
    else if(this.route==='background'){this.backgroundPage()}
    else if(this.route==='ledgerNotifications'){this.ledgerNotificationPage()}
    else if(this.route==='feedback'){this.feedbackPage()}
    else if(this.route==='legal'){this.legalPage()}
    else if(this.route==='tripSettings'){this.tripSettings()}
    else if(this.route==='appSettings'){this.appSettings()}
    else if(this.tab===0){this.home()}
    else if(this.tab===1){this.history()}
    else if(this.tab===2){this.accounting()}
    else{this.settings()}
  }
  build(){
    Stack({alignContent:Alignment.Center}){
      Column(){
        if(this.route==='gaugePages'){
          GaugePages({device:this.gauge(),automatic:this.isAT(),settings:()=>this.gaugeSettings,onBack:()=>this.goBack()})
        } else {
        Scroll(this.pageScroller){Column(){this.content()}.width('100%').constraintSize({maxWidth:760}).padding({left:22,right:22,top:22,bottom:24}).alignItems(HorizontalAlign.Start)}.align(Alignment.Top).width('100%').layoutWeight(1).scrollBar(BarState.Off)
          .parallelGesture(PanGesture({direction:PanDirection.Horizontal,distance:80}).onActionEnd((event:GestureEvent)=>{
            if (this.route || this.tab !== 2 || this.ledgerPage || this.busy || this.editKind) return;
            const next = ledgerSwipeTarget(this.accountingSection,event.offsetX,event.offsetY,event.velocityX);
            if (next !== this.accountingSection) this.ledgerGo('',next);
          }))
        }
        if(this.busy&&this.exclusive){Row({space:10}){LoadingProgress().width(18).height(18);Text(this.status).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(11).fontColor(MUTED).layoutWeight(1);Text('取消').fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(12).fontColor(readable(COLORS[1])).onClick(()=>{automatic.stop();bluetooth.close();if(this.route==='firmware'){this.otaReady=false;this.firmwareText='';firmware.cancel().catch(()=>this.notice('请检查仪表是否已退出升级模式'));}})}.width('100%').padding(10).backgroundColor('#FFFFFF')}
        if(!this.route&&this.consent){Row(){ForEach(['车辆','行程','记账','设置'].map((entry:string)=>this.tab+'|'+entry),(name:string,i:number)=>{Column({space:2}){Row(){this.icon(['vehicle','trip','accounting','settings'][i],this.tab===i?[COLORS[0],COLORS[3],COLORS[2],COLORS[1]][i]:MUTED,24)}.width(50).height(30).justifyContent(FlexAlign.Center).backgroundColor(this.tab===i?soften([COLORS[0],COLORS[3],COLORS[2],COLORS[1]][i]):'#00000000').borderRadius(15);Text(name.split('|')[1]).fontFamily('GarageSans, HarmonyOS Sans SC, sans-serif').fontSize(11).fontColor(this.tab===i?[COLORS[0],COLORS[3],COLORS[2],COLORS[1]][i]:MUTED).fontWeight(this.tab===i?FontWeight.Medium:FontWeight.Normal)}.layoutWeight(1).constraintSize({minHeight:58}).padding({top:4,bottom:3}).justifyContent(FlexAlign.Center).onClick(()=>{this.selected=null;this.navigate('',i);this.filterLists();})},(name:string)=>name)}.width('100%').padding({left:12,right:12,top:6,bottom:10}).backgroundColor('#FFFFFF').shadow({radius:4,color:'#0A000000',offsetY:-1})}
      }.width('100%').height('100%').backgroundColor(PAGE)
      if(this.showPoll && this.selected){this.pollPage()}else if(this.editKind||this.settingsKey){Column().width('100%').height('100%').backgroundColor('#66000000');if(this.editKind){this.editorOverlay()}else{this.settingOverlay()}}
    }.width('100%').height('100%')
  }
}
