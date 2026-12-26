import { Row, Vehicle } from './Models';
import { currentDrivingRecord } from './CurrentDriving';
import { parseMeta, parseTrip, controlPacket, timePacket, clockValue, parseVehicle } from './Protocol';

export interface GaugeTransport {
  has(id: number): boolean;
  readable(id: number): boolean;
  read(id: number): Promise<Uint8Array>;
  write(id: number, bytes: Uint8Array): Promise<void>;
}
export interface TripSink {
  cursor(gauge: string): number;
  commitTrips(gauge: string, rows: Row[], cursor: number, overflow?: boolean): Promise<void>;
}
export interface SyncResult { saved: number; clockVerified: boolean; warning: string; vehicle: Vehicle | null; }
// The schedule belongs to one GATT connection. A reopened link always verifies the
// clock and the phone's own durable cursor before displaying the first sample.
export class SyncSchedule {
  clockAt: number = 0;
  historyAt: number = 0;
  checkedRefuel: boolean = false;
  checkedInfo: boolean = false;
  attemptedProfile: number | null = null;
  customGeneration: string = '';
  clockDue(now: number): boolean {
    return !this.clockAt || now < this.clockAt || now - this.clockAt >= 600000;
  }
  historyDue(now: number): boolean {
    return this.clockDue(now) || !this.historyAt || now < this.historyAt || now - this.historyAt >= 60000;
  }
}

async function readHistory(gauge: string, transport: GaugeTransport, sink: TripSink, result: SyncResult,
  progress: (message: string) => void): Promise<void> {
  const meta = parseMeta(await transport.read(3));
  const localCursor = sink.cursor(gauge);
  let cursor = meta.version >= 3 ? localCursor : Math.max(localCursor, meta.lastAck);
  // Legacy queues report lost records directly. A rolling history is shared
  // across phones, so only a gap after this phone's known cursor proves loss.
  const overflow = meta.version < 3 ? meta.overflow : localCursor > 0 && meta.oldest > localCursor + 1;
  if (meta.version < 3) result.warning = '旧固件只能读取尚未确认的行程；更早记录请从旧手机导入。';
  if (meta.overflow || (meta.oldest > cursor + 1)) result.warning += ' 仪表历史可能已覆盖，请合并旧手机数据包补齐。';
  if (meta.newest < localCursor && (meta.version >= 3 || meta.pending > 0)) throw new Error('仪表行程编号已回退，请先导出备份并检查仪表是否重置');
  const rows: Row[] = [];
  if (meta.pending > 0 || meta.version >= 3) {
    while (cursor < meta.newest) {
      if (rows.length >= meta.capacity) throw new Error('仪表记录数量超过容量，未确认本次数据');
      await transport.write(4, controlPacket(1, cursor));
      const bytes = await transport.read(5);
      if (bytes.length !== meta.recordSize) throw new Error('行程记录与元数据版本不一致');
      const row = parseTrip(gauge, bytes);
      const id = Number(row.trip_id);
      if (id <= cursor || id > meta.newest) throw new Error('行程游标异常，未确认本次数据');
      if (id > cursor + 1) result.warning = '仪表中存在历史缺口，请合并旧手机数据包补齐。';
      rows.push(row); cursor = id; progress('已读取 ' + rows.length + ' 条行程，正在保存');
    }
  }
  // No ACK can be emitted until the database has durably accepted this exact cursor.
  await sink.commitTrips(gauge, rows, cursor, overflow);
  if (cursor > 0 && (rows.length > 0 || meta.lastAck < cursor)) await transport.write(4, controlPacket(2, cursor));
  result.saved += rows.length;
}

export async function synchronize(gauge: string, transport: GaugeTransport, sink: TripSink,
  progress: (message: string) => void, schedule: SyncSchedule = new SyncSchedule(),
  previous: Vehicle | null = null): Promise<SyncResult> {
  const result: SyncResult = { saved: 0, clockVerified: false, warning: '', vehicle: null };
  const now = Date.now(), history = schedule.historyDue(now);
  if (schedule.clockDue(now)) {
    progress('正在校准仪表时间');
    await transport.write(2, timePacket(Math.floor(now / 1000)));
    if (transport.readable(2)) {
      const epoch = clockValue(await transport.read(2));
      if (Math.abs(epoch - Date.now() / 1000) > 5) throw new Error('仪表时间回读校验失败');
      result.clockVerified = true;
    }
    schedule.clockAt = Date.now();
  }
  if (history) {
    await readHistory(gauge, transport, sink, result, progress);
    schedule.historyAt = Date.now();
  }
  if (transport.has(6)) {
    try { result.vehicle = parseVehicle(await transport.read(6)); }
    catch (error) { result.warning += ' 车辆快照读取失败，已保留上次数据。'; }
    // Do not wait another minute if the gauge just archived the current trip.
    if (result.vehicle && currentDrivingRecord(gauge, previous) && !currentDrivingRecord(gauge, result.vehicle)) {
      await readHistory(gauge, transport, sink, result, progress);
      schedule.historyAt = Date.now();
    }
  }
  result.warning = result.warning.trim();
  return result;
}
