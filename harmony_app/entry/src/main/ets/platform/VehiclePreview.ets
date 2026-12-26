import { fileIo as fs } from '@kit.CoreFileKit';
import { utf8Encode } from '../core/Archive';

// Each model and stage has one replaceable frame in the app's private cache.
// Include the exact appearance in the file so a different plate can never flash on load.
function previewFile(dir: string, model: string, stage: number): string {
  return dir + '/vehicle-' + (model === 'ZC6' ? 'zc6' : 'zd8') + '-' + Math.round(stage) + '.preview';
}
function validPng(encoded: string): boolean {
  return encoded.length <= 4000000 && encoded.startsWith('iVBORw0KGgo') && encoded.length % 4 === 0;
}
export async function readPreview(dir: string, model: string, stage: number, key: string): Promise<string> {
  try {
    const path = previewFile(dir, model, stage);
    if ((await fs.stat(path)).size > 4020000) return '';
    const data = await fs.readText(path);
    if (!data.startsWith(key + '\n')) return '';
    const png = data.substring(key.length + 1);
    return validPng(png) ? 'data:image/png;base64,' + png : '';
  } catch (_) { return ''; }
}
export async function writePreview(dir: string, model: string, stage: number, key: string, png: string): Promise<void> {
  if (!key || !validPng(png)) return;
  const path = previewFile(dir, model, stage);
  const temp = path + '.' + Date.now() + '-' + Math.floor(Math.random() * 100000);
  try {
    const file = await fs.open(temp, fs.OpenMode.CREATE | fs.OpenMode.WRITE_ONLY | fs.OpenMode.TRUNC);
    try {
      const content = utf8Encode(key + '\n' + png);
      if (await fs.write(file.fd, content.buffer as ArrayBuffer) !== content.length) throw new Error('Incomplete vehicle preview');
    } finally { await fs.close(file); }
    await fs.rename(temp, path);
  } catch (_) {
    try { await fs.unlink(temp); } catch (_) {}
  }
}
