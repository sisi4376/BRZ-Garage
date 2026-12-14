import { http } from '@kit.NetworkKit';
import { APP_VERSION } from '../core/AppVersion';

interface ReleaseAsset { name: string; browser_download_url: string; size: number; }
interface Release { draft: boolean; assets: ReleaseAsset[]; }
export interface HarmonyUpdate { message: string; url: string; }

function compare(a: string, b: string): number {
  const left = a.split('.').map(Number), right = b.split('.').map(Number);
  for (let i=0;i<3;i++) if (left[i] !== right[i]) return left[i]-right[i];
  return 0;
}
export function latestHap(releases: Release[], installed: string): HarmonyUpdate {
  let newest = '', url = '';
  for (const release of releases) {
    if (release.draft) continue;
    for (const asset of release.assets) {
      const match = /^BRZ-Garage-Harmony-(\d+\.\d+\.\d+)(?:-[A-Za-z0-9.-]+)?\.hap$/i.exec(asset.name);
      if (!match || /unsigned/i.test(asset.name) || asset.size <= 0 ||
          !/^https:\/\/github\.com\/sisi4376\/BRZ-Garage\/releases\/download\/[\w.-]+\/[\w.-]+\.hap$/.test(asset.browser_download_url) ||
          !asset.browser_download_url.endsWith('/'+asset.name)) continue;
      if (!newest || compare(match[1],newest)>0) { newest=match[1]; url=asset.browser_download_url; }
    }
  }
  if (!newest) return {message:'最近的发布中没有鸿蒙 HAP 安装包。',url:''};
  if (compare(newest,installed)<=0) return {message:'当前已是最新可用版本。',url:''};
  return {message:'可下载鸿蒙版 v'+newest,url};
}
export async function checkHarmonyUpdate(): Promise<HarmonyUpdate> {
  const request = http.createHttp();
  try {
    const response = await request.request('https://api.github.com/repos/sisi4376/BRZ-Garage/releases?per_page=10',{
      method:http.RequestMethod.GET,expectDataType:http.HttpDataType.STRING,
      header:{Accept:'application/vnd.github+json','User-Agent':'BRZ-Garage-Harmony'},connectTimeout:10000,readTimeout:20000});
    if (response.responseCode!==200 || typeof response.result!=='string' || response.result.length>2000000) throw new Error('无法读取发布信息，请稍后重试');
    return latestHap(JSON.parse(response.result) as Release[],APP_VERSION);
  } finally { request.destroy(); }
}
