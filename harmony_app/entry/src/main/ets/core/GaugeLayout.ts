import { crc16 } from './Protocol';

const FACTORY_ITEMS = [0,1,2,0,2,3,4,1,0,8,0,2,8,5,6,4,7,10,11];
export const FACTORY_LAYOUT = '4,5,0,1,105,3,2,6,8,7/' + FACTORY_ITEMS.join(',');

function slot(page: number): number {
  return page < 9 || page === GaugeLayout.TPMS_PAGE ? page : 9 + (page >= 86 ? page - 86 : (page - 9) % 19);
}

export class GaugeLayout {
  static readonly TPMS_PAGE = 105;
  get tpms(): boolean { return this.pages.includes(GaugeLayout.TPMS_PAGE); }
  constructor(readonly pages: number[], readonly items: number[]) {}
  encode(): string { return this.pages.join(',') + '/' + this.items.join(','); }
  get fourSlots(): boolean { return this.pages.some((p: number) => p >= 86 && p < GaugeLayout.TPMS_PAGE); }
  get threeGps(): boolean {
    return this.items.some((v: number,i: number) => v === 13 && (i < 3 || i >= 10 && (i-10)%5 < 3));
  }
  private allowedGps(i: number): boolean {
    if (i < 10) return i < 3 || i === 7;
    const field = (i - 10) % 5, target = 9 + Math.floor((i - 10) / 5);
    return field !== 3 && this.pages.every((p: number) => slot(p) !== target ||
      (field === 4 ? p >= 28 && p <= 46 : p >= 9 && p <= 27));
  }
  static decode(value: string): GaugeLayout | null {
    if (value.length > 512) return null;
    const parts = value.split('/');
    if (parts.length !== 2 || !/^(\d+(,\d+)*)?$/.test(parts[0]) || !/^\d+(,\d+)*$/.test(parts[1])) return null;
    const pages = parts[0] === '' ? [] : parts[0].split(',').map(Number);
    let items = parts[1].split(',').map(Number);
    if (items.length === 19) {
      const expanded: number[] = items.slice(0,10).concat(new Array<number>(95).fill(0));
      for (let i=0;i<9;i++) expanded[10+Math.floor(i/3)*5+i%3]=items[10+i];
      items = expanded;
    }
    const result = new GaugeLayout(pages, items);
    if (pages.length > 20 || pages.some((p: number) => p > GaugeLayout.TPMS_PAGE || p === 85) ||
        new Set(pages.map(slot)).size !== pages.length || items.length !== 105 ||
        !items.every((v: number,i: number) => v <= 12 || v === 13 && result.allowedGps(i))) return null;
    return result;
  }
  packet(legacy: boolean): Uint8Array | null {
    const bytes = new Uint8Array(legacy ? 19 : 128);
    if (legacy) {
      if (!this.pages.length || this.pages.some((p: number) => p > 11) || this.items.includes(13)) return null;
      bytes[0]=1;
      for (let i=0;i<12;i++) bytes[1+(i>>1)] |= (this.pages[i] ?? 15) << ((i%2)*4);
      for (let i=0;i<19;i++) {
        const idx = i<10 ? i : 10+Math.floor((i-10)/3)*5+(i-10)%3;
        bytes[7+(i>>1)] |= this.items[idx] << ((i%2)*4);
      }
    } else {
      bytes[0]=2; bytes.fill(255,1,21); bytes.set(this.pages,1); bytes.set(this.items,21);
    }
    new DataView(bytes.buffer).setUint16(bytes.length-2,crc16(bytes,bytes.length-2),true);
    return bytes;
  }
  static parse(bytes: Uint8Array): GaugeLayout | null {
    const legacy = bytes.length === 19 && bytes[0] === 1;
    if (!legacy && !(bytes.length === 128 && bytes[0] === 2)) return null;
    const nibble = (offset: number, i: number): number => (bytes[offset+(i>>1)] >> ((i%2)*4)) & 15;
    const pages: number[]=[], items: number[]=[];
    for (let i=0;i<(legacy?12:20);i++) {
      const p = legacy ? nibble(1,i) : bytes[1+i];
      if (p === (legacy?15:255)) break;
      pages.push(p);
    }
    for (let i=0;i<(legacy?19:105);i++) items.push(legacy?nibble(7,i):bytes[21+i]);
    const layout = GaugeLayout.decode(pages.join(',')+'/'+items.join(','));
    const canonical = layout?.packet(legacy);
    return canonical && canonical.every((v: number,i: number) => bytes[i] === v) ? layout : null;
  }
}
