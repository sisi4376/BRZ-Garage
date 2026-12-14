import { need } from './Garage';

export const BOOT_SIDE = 320;
export const BOOT_HEADER = 20;
export const BOOT_LIMIT = 2621440;
export const BOOT_FRAME_LIMIT = 131072;
export const STILL_DURATION = 2000;

// Positions are measured in display diameters after rotation, independent of phone density.
export class BootFraming {
  zoom: number;
  x: number;
  y: number;
  constructor(zoom: number = 1, x: number = 0, y: number = 0) {
    this.zoom = zoom;
    this.x = x;
    this.y = y;
  }
}

export class BootBounds {
  width: number;
  height: number;
  fit: number;
  constructor(width: number, height: number, orientation: number = 1) {
    need(width > 0 && height > 0, '无法读取素材尺寸');
    const side = Math.min(width, height);
    this.width = (orientation >= 5 ? height : width) / side;
    this.height = (orientation >= 5 ? width : height) / side;
    this.fit = 1 / Math.hypot(this.width, this.height);
  }
  adjust(old: BootFraming, zoom: number, dx: number = 0, dy: number = 0): BootFraming {
    const z = Math.max(this.fit / 4, Math.min(8, zoom));
    const w = z * this.width / 2, h = z * this.height / 2;
    const mx = Math.max(.45, w), my = Math.max(.45, h);
    const x = Math.min(mx, Math.max(-mx, old.x * z / old.zoom + dx));
    const y = Math.min(my, Math.max(-my, old.y * z / old.zoom + dy));
    const d = Math.hypot(Math.max(0, Math.abs(x) - w), Math.max(0, Math.abs(y) - h));
    const factor = Math.max(1, d / .44);
    return new BootFraming(z, x / factor, y / factor);
  }
}

export interface BootClip {
  still: boolean;
  duration: number;
  frames: Uint8Array[];
}

export function sampleCount(duration: number): number {
  need(Number.isInteger(duration) && duration > 0, '无法读取素材时长');
  need(duration <= 10000, '请先将视频或 GIF 裁剪至 10 秒以内');
  return Math.ceil(duration / 100);
}

export interface GifPlan { duration: number; indices: number[]; }

// Sample a single loop on the same timeline used by the gauge. Preserve variable delays.
export function gifPlan(delays: number[]): GifPlan {
  const ends: number[] = [];
  let duration = 0;
  for (const delay of delays) {
    need(Number.isInteger(delay) && delay >= 0, 'GIF 帧时长无效');
    duration += delay || 100;
    ends.push(duration);
  }
  const count = sampleCount(duration);
  const indices: number[] = [];
  let i = 0;
  for (let sample = 0; sample < count; sample++) {
    while (sample * 100 >= ends[i]) i++;
    indices.push(i);
  }
  return { duration, indices };
}

function checkJpeg(bytes: Uint8Array): void {
  const n = bytes.length;
  need(n >= 16 && n <= BOOT_FRAME_LIMIT && bytes[0] === 255 && bytes[1] === 216 &&
    bytes[n - 2] === 255 && bytes[n - 1] === 217, '开机画面帧损坏或过大');
  const view = new DataView(bytes.buffer, bytes.byteOffset, n);
  for (let i = 2; i + 4 <= n && bytes[i] === 255;) {
    const type = bytes[i + 1], size = view.getUint16(i + 2);
    if (size < 2 || i + 2 + size > n || type === 218) break;
    if (type === 192 && size >= 8 && bytes[i + 4] === 8 &&
      view.getUint16(i + 5) === BOOT_SIDE && view.getUint16(i + 7) === BOOT_SIDE) return;
    i += 2 + size;
  }
  throw new Error('开机画面需要 320 × 320 的基线 JPEG');
}

function checkCount(still: boolean, duration: number, count: number): void {
  need(still ? duration === STILL_DURATION && count === 1 : count === sampleCount(duration), '开机画面时长或帧数无效');
}

export function encodeBootClip(clip: BootClip): Uint8Array {
  checkCount(clip.still, clip.duration, clip.frames.length);
  let size = BOOT_HEADER;
  for (const frame of clip.frames) {
    checkJpeg(frame);
    size += 4 + frame.length;
  }
  need(size <= BOOT_LIMIT, '开机画面超过仪表容量');
  const bytes = new Uint8Array(size), view = new DataView(bytes.buffer);
  bytes.set([66, 82, 90, 74]); // BRZJ
  view.setUint32(4, clip.still ? 1 : 2, true);
  view.setUint32(8, clip.duration, true);
  view.setUint32(12, clip.frames.length, true);
  view.setUint32(16, BOOT_SIDE, true);
  let offset = BOOT_HEADER;
  for (const frame of clip.frames) {
    view.setUint32(offset, frame.length, true);
    bytes.set(frame, offset + 4);
    offset += 4 + frame.length;
  }
  return bytes;
}

export function decodeBootClip(bytes: Uint8Array): BootClip {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.length);
  need(bytes.length >= BOOT_HEADER && bytes.length <= BOOT_LIMIT && view.getUint32(0) === 0x42525a4a &&
    view.getUint32(16, true) === BOOT_SIDE, '开机画面格式不支持');
  const kind = view.getUint32(4, true), duration = view.getUint32(8, true), count = view.getUint32(12, true);
  need(kind === 1 || kind === 2, '开机画面类型无效');
  checkCount(kind === 1, duration, count);
  const frames: Uint8Array[] = [];
  let offset = BOOT_HEADER;
  for (let i = 0; i < count; i++) {
    need(offset + 4 <= bytes.length, '开机画面不完整');
    const end = offset + 4 + view.getUint32(offset, true);
    need(end <= bytes.length, '开机画面不完整');
    const frame = bytes.subarray(offset + 4, end);
    checkJpeg(frame);
    frames.push(frame);
    offset = end;
  }
  need(offset === bytes.length, '开机画面长度不符');
  return { still: kind === 1, duration, frames };
}
