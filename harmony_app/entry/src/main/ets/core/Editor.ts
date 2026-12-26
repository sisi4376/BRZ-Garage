import { monthEnd } from './Registration';
import { assetEvent } from './Models';
import { LEDGER_DEFAULTS } from './Transfer';
import { Row, Snapshot } from './Models';
import { need, numeric, parseDay, dayText, today, upsert, splitTrip } from './Garage';
export interface Field { key: string; label: string; value: string; }
export function localTime(epoch: number): string { const d = new Date(epoch * 1000); return new Date(d.getTime() - d.getTimezoneOffset() * 60000).toISOString().substring(0, 19); }
export function epoch(text: string): number { const n = Date.parse(text); need(Number.isFinite(n), '日期时间无效'); return Math.floor(n / 1000); }
export function fields(table: string, row: Row | null): Field[] {
  const r: Row = row || {}; const out: Field[] = [];
  const add = (key: string, label: string, value: string): void => { out.push({ key, label, value }); };
  if (table === 'fuel' || table === 'expenses') add('date', '日期 YYYY-MM-DD', r.date_epoch_day === undefined ? today() : dayText(Number(r.date_epoch_day)));
  if (table === 'fuel') {
    add('odometer', '里程表 km', String(r.odometer_km ?? '')); add('litres', '加油量 L', String(r.litres ?? '')); add('cost', '金额 元', String(r.cost ?? ''));
    add('full', '是否加满（1 是 / 0 否）', String(r.full_tank ?? 1)); add('draft', '草稿（1 是 / 0 否）', String(r.draft ?? 0));
  } else if (table === 'expenses') {
    add('category', '类别（1 保养 / 2 日常）', String(r.category ?? 2)); add('title', '项目名称（保养可填 更换发动机油 等）', String(r.title ?? ''));
    add('amount', '金额 元', String(r.amount ?? '')); add('odometer', '里程 km（可留空）', r.odometer_km === null ? '' : String(r.odometer_km ?? ''));
    add('maintenance', '保养分类（1 A保 / 2 B保 / 3 轮胎 / 4 维修；可空）', r.maintenance_type === null ? '' : String(r.maintenance_type ?? '')); add('note', '备注', String(r.note ?? ''));
    ['ledger_kind','income','party','item_name','asset_ref'].forEach((key: string) => add(key,key,String(r[key] ?? (key === 'income' ? 0 : ''))));
    ['start_epoch_day','due_epoch_day'].forEach((key: string) => add(key,key,r[key] == null ? '' : dayText(Number(r[key]))));
  } else {
    if (table === 'custom') add('name', '自定义区间名称', String(r.name ?? ''));
    if (table === 'trips' || table === 'custom') { add('start', '开始时间 YYYY-MM-DDTHH:mm:ss', localTime(Number(r.start_epoch_s || Date.now() / 1000))); add('end', '结束时间 YYYY-MM-DDTHH:mm:ss', localTime(Number(r.end_epoch_s || Date.now() / 1000))); }
    if (table === 'split') {
      const end = (Number(r.flags) & 1) ? Number(r.end_epoch_s) : Math.floor(Date.now()/1000);
      const start = (Number(r.flags) & 1) ? Number(r.start_epoch_s) : end - Number(r.duration_s);
      const middle = start + Math.max(1, Math.floor((end-start)/2));
      add('firstStart','第一段开始',localTime(start)); add('firstEnd','第一段结束',localTime(middle));
      add('secondStart','第二段开始',localTime(middle)); add('secondEnd','第二段结束',localTime(end));
    }
    add('distance', (table === 'split' ? '第一段' : '') + '距离 km', String(Number(r.distance_m || 0) / (table === 'split' ? 2000 : 1000)));
    if (table === 'refuel') {
      // Keep enough precision to recover whole seconds when the user only edits mileage.
      add('duration', '驾驶时长（分钟）', String(Number((Number(r.duration_s || 0) / 60).toFixed(4))));
    } else add('duration', (table === 'split' ? '第一段' : '') + '驾驶时长（秒）', String(Math.floor(Number(r.duration_s || 0) / (table === 'split' ? 2 : 1))));
    add('fuel', (table === 'split' ? '第一段' : '') + '耗油 L', String(Number(r.fuel_ml || 0) / (table === 'split' ? 2000 : 1000)));
    if (table === 'trips') {
      const average = Number(r.avg_l100_x100);
      add('average', '平均油耗（L/100km，留空则自动计算）', average >= 0 && average <= 10000 ? (average / 100).toFixed(2) : '');
      add('speed', '最高速度（km/h，旧记录可留空）', String(r.max_speed_kmh ?? ''));
      add('rpm', '最高转速（rpm，旧记录可留空）', String(r.max_rpm ?? ''));
      add('accel', '最大加速（m/s²，旧记录可留空）', r.max_accel_x100 == null ? '' : (Number(r.max_accel_x100) / 100).toFixed(2));
      add('decel', '最大减速（m/s²，旧记录可留空）', r.max_decel_x100 == null ? '' : (Number(r.max_decel_x100) / 100).toFixed(2));
    }
  } return out;
}
export function applyEdit(s: Snapshot, table: string, old: Row | null, values: Field[], id: string, gauge: string, mode: string = 'all'): void {
  need(!(table==='expenses' && old!==null && assetEvent(old)), '资产历史不可覆盖，请查看原记录或撤销并删除');
  const v: Record<string, string> = {}; values.forEach((f: Field) => v[f.key] = f.value.trim());
  const number = (key: string, label: string, max: number = 1e12): number => numeric(v[key].replace(',', '.'), label, max);
  let row: Row;
  if (table === 'fuel') {
    need(['0', '1'].includes(v.full) && ['0', '1'].includes(v.draft), '加满和草稿请填 0 或 1');
    const litres = v.litres === '' ? 0 : number('litres', '加油量', 1000); const draft = v.litres === '' || litres <= 0 || v.cost === '';
    row = { transfer_id: old?.transfer_id ?? id, date_epoch_day: parseDay(v.date), odometer_km: number('odometer', '里程'), litres,
      cost: v.cost === '' ? 0 : number('cost', '金额'), full_tank: Number(v.full), draft: draft ? 1 : 0 };
  } else if (table === 'expenses') {
    need(v.category === '1' || v.category === '2', '类别请填 1 或 2'); need(v.title.length > 0, '请输入项目名称');
    need(v.maintenance === '' || ['1', '2', '3', '4'].includes(v.maintenance), '保养分类请填 1 至 4');
    row = { ...LEDGER_DEFAULTS, ...old, transfer_id: old?.transfer_id ?? id, device_id: old?.device_id ?? (gauge || 'local'), date_epoch_day: parseDay(v.date), category: Number(v.category),
      title: v.title, amount: number('amount', '金额'), odometer_km: v.odometer === '' ? null : number('odometer', '里程'), note: v.note,
      maintenance_type: v.category === '1' && v.maintenance !== '' ? Number(v.maintenance) : null };
    ['ledger_kind','party','item_name','asset_ref'].forEach((key: string) => { if(v[key] !== undefined) row[key] = v[key]; });
    if(v.income !== undefined) { need(['0','1'].includes(v.income),'收支类型无效'); row.income = Number(v.income); }
    ['start_epoch_day','due_epoch_day'].forEach((key: string) => { if(v[key] !== undefined) row[key] = v[key] ? parseDay(v[key]) : null; });
    need(row.start_epoch_day == null || row.due_epoch_day == null || Number(row.due_epoch_day) >= Number(row.start_epoch_day), '终止日期不能早于开始日期');
    if(row.ledger_kind === 'inspection'){need(row.start_epoch_day==null||Number(row.start_epoch_day)<=parseDay(today()),'初次注册日期不能在未来');need(row.item_name!=='常规私家车检验'||row.start_epoch_day!=null,'请填写初次注册日期');if(row.due_epoch_day!=null)row.due_epoch_day=monthEnd(Number(row.due_epoch_day));}
    if(row.ledger_kind === 'insurance' && !old) need(String(row.item_name).length > 0, '请填写险种');

  } else {
    if (table === 'trips' && mode === 'time') {
      need(old !== null, '未选择行程');
      const start = epoch(v.start), end = epoch(v.end);
      need(start >= 1704067200 && end >= start && end <= 4102444800, '起止时间无效');
      need(end - start + 59 >= Number(old!.duration_s), '起止时间跨度不能短于驾驶时长');
      upsert(s, 'trips', { ...old!, start_epoch_s: start, end_epoch_s: end, time_revised: 1, flags: Number(old!.flags) | 1 });
      return;
    }
    const trip = table === 'trips';
    const km = number('distance', '距离', trip ? 10000 : 50000), litres = number('fuel', '耗油', trip ? 1000 : 5000);
    const distance = Math.round(km * 1000), fuel = Math.round(litres * 1000);
    const duration = table === 'refuel' ? Math.round(number('duration', '驾驶时长', 525600) * 60) :
      number('duration', '驾驶时长', trip ? 604800 : 31536000);
    need(Number.isInteger(duration), '驾驶时长请填整数秒');
    if (table === 'split') { need(old !== null, '未选择行程'); splitTrip(s, old!, epoch(v.firstEnd), distance, duration, fuel, [epoch(v.firstStart),epoch(v.firstEnd),epoch(v.secondStart),epoch(v.secondEnd)]); return; }
    if (table === 'trips') { need(old !== null, '未选择行程');
      need(duration > 0, '驾驶时长应为 1 至 604800 秒');
      const average = v.average ? number('average', '平均油耗', 100) : km > 0 ? litres / km * 100 : 0;
      need(average <= 100, '平均油耗应为 0 至 100 L/100km');
      const speed = v.speed ? number('speed', '最高速度', 500) : null;
      const rpm = v.rpm ? number('rpm', '最高转速', 20000) : null;
      need((speed === null || Number.isInteger(speed)) && (rpm === null || Number.isInteger(rpm)), '最高速度与最高转速请填整数');
      const accel = v.accel ? Math.round(number('accel', '最大加速', 30) * 100) : null;
      const decel = v.decel ? Number(v.decel.replace(',', '.')) : null;
      need(decel === null || Number.isFinite(decel) && decel >= -30 && decel <= 0, '减速度应为 -30 至 0');
      const result: Row = { ...old!, distance_m: distance, duration_s: duration, fuel_ml: fuel,
        data_revised: 1, avg_l100_x100: Math.round(average * 100), max_speed_kmh: speed, max_rpm: rpm,
        max_accel_x100: accel, max_decel_x100: decel === null ? null : Math.round(decel * 100) };
      if (mode !== 'data') {
        const start = epoch(v.start), end = epoch(v.end);
        need(start > 0 && end >= start && duration <= end - start, '起止时间或驾驶时长无效');
        if (start !== old!.start_epoch_s || end !== old!.end_epoch_s) result.time_revised = 1;
        result.start_epoch_s = start; result.end_epoch_s = end; result.flags = Number(old!.flags) | 1;
      }
      upsert(s, 'trips', result); return; }
    if (table === 'refuel') { need(old !== null, '未选择区间'); row = { ...old!, distance_m: distance, duration_s: duration, fuel_ml: fuel, data_revised: 1 }; }
    else { const start = epoch(v.start), end = epoch(v.end); need(end >= start && duration <= end - start, '起止时间或驾驶时长无效');
      row = { ...old, transfer_id: old?.transfer_id ?? id, device_id: old?.device_id ?? gauge, name: Array.from(v.name).slice(0, 8).join(''), start_epoch_s: start, end_epoch_s: end, distance_m: distance, duration_s: duration, fuel_ml: fuel }; }
  }
  upsert(s, table, row);
}
