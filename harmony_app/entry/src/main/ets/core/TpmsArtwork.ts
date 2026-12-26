import { crc32 } from './Archive';
import { GaugeTransport } from './Sync';

export const ART_ID = 0x13;
export function artworkKey(model: string, color: string, finish: string, trim: string): string {
  return ['top1', model, color, finish, trim].join('|');
}

// Receive capacity from the gauge, including when the MTU request is ignored.
// A write ACK only stages the final packet. Require a verified flash readback.
export async function syncArtwork(link: GaugeTransport, model: string, pixels: Uint8Array,
  requestMtu: () => void, current: () => boolean): Promise<boolean> {
  if (!link.has(ART_ID) || pixels.length !== 37456) return false;
  const body = model === 'ZC6' ? 1 : 2;
  const crc = crc32(pixels);
  let sent = false, negotiated = false;
  for (let attempts = 0; attempts < 10 && current(); ++attempts) {
    const status = await link.read(ART_ID);
    if (!current() || status.length !== 10 || status[0] !== 1 || status[1] !== body) return false;
    if (status[2] & 1) continue;
    const info = new DataView(status.buffer, status.byteOffset, status.byteLength);
    if ((status[2] & 2) && info.getUint32(4, true) === crc) return true;
    if (sent) return false;
    const capacity = Math.min(244, Math.max(20, info.getUint16(8, true)));
    if (capacity < 244 && !negotiated) {
      negotiated = true;
      requestMtu();
      continue;
    }
    const start = Uint8Array.of(1,body,0,0,0,0,0,0);
    const header = new DataView(start.buffer);
    header.setUint16(2,pixels.length,true);
    header.setUint32(4,crc,true);
    await link.write(ART_ID,start);
    for (let i = 0; i < pixels.length; i += capacity - 4) {
      if (!current()) return false;
      const packet = new Uint8Array(Math.min(capacity, pixels.length - i + 4));
      packet.set([2,body,i & 255,i >> 8]);
      packet.set(pixels.subarray(i,i+packet.length-4),4);
      await link.write(ART_ID,packet);
    }
    sent = true;
  }
  return false;
}
