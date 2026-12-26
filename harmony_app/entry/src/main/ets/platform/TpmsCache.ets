import { fileIo as fs } from '@kit.CoreFileKit';
import { preferences } from '@kit.ArkData';
import { common } from '@kit.AbilityKit';
import { artworkKey } from '../core/TpmsArtwork';
import { repository } from './Repository';

export function currentArtworkKey(context: common.Context, model: string): string {
  const trim = preferences.getPreferencesSync(context, { name: 'vehicle_trim' });
  return artworkKey(model, repository.paint(model, 'color', '#155dcc'),
    repository.paint(model, 'finish', 'gloss'), String(trim.getSync(model,'{}')));
}
function filename(context: common.Context, model: string): string {
  return context.filesDir + (model === 'ZC6' ? '/zc6.top' : '/zd8.top');
}
export function readArtwork(context: common.Context, model: string, key: string): string {
  try {
    const path = filename(context, model);
    if (fs.statSync(path).size > 56000) return '';
    const content = fs.readTextSync(path);
    const data = content.substring(key.length + 1);
    if (content.startsWith(key + '\n') && data.length === 49944 && /^[A-Za-z0-9+/]+==$/.test(data)) return data;
  } catch (_) {}
  return '';
}
export function saveArtwork(context: common.Context, model: string, key: string, data: string): void {
  if (data.length !== 49944 || !/^[A-Za-z0-9+/]+==$/.test(data)) return;
  const path = filename(context, model);
  const temp = path + '.tmp';
  try {
    const file = fs.openSync(temp, fs.OpenMode.CREATE | fs.OpenMode.WRITE_ONLY | fs.OpenMode.TRUNC);
    try { fs.writeSync(file.fd, key + '\n' + data); }
    finally { fs.closeSync(file); }
    fs.renameSync(temp, path);
  } catch (_) {
    try { fs.unlinkSync(temp); } catch (_) {}
  }
}
