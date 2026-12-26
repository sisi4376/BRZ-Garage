import { common } from '@kit.AbilityKit';
import { webview } from '@kit.ArkWeb';
import { GaugeLayout, FACTORY_LAYOUT } from '../core/GaugeLayout';
import { GaugeSettings } from '../core/Gauge';
import { repository } from '../platform/Repository';

import { currentArtworkKey, readArtwork } from '../platform/TpmsCache';
import { findVehicleProfile } from '../core/VehicleProfile';

class GaugePhone {
  context?: common.Context;
  tpmsArt(): string {
    const model = findVehicleProfile(repository.selectedProfile())?.body ?? 'ZD8';
    if (!this.context) return model;
    try { return readArtwork(this.context, model, currentArtworkKey(this.context, model)) || model; }
    catch (_) { return model; }
  }
  device: string = '';
  automatic: boolean = false;
  settings: () => GaugeSettings | null = () => null;
  close: () => void = () => {};
  failure: string = '';
  isAutomatic(): boolean { return this.automatic; }
  initial(): string {
    const saved = GaugeLayout.decode(repository.displayValue(this.device,4) ?? '') ??
      GaugeLayout.decode(repository.cachedLayout(this.device));
    if (saved) return saved.encode();
    const settings = this.settings();
    if (settings) {
      const v = settings.values;
      const fields = [v['温度页显示项目'],v['信息页显示项目'],v['指针项目'],v['图表项目']].join(',').replace(/ /g,'');
      const fallback = GaugeLayout.decode(FACTORY_LAYOUT)!;
      if (!(settings.flags & 64)) fallback.pages.splice(fallback.pages.indexOf(GaugeLayout.TPMS_PAGE), 1);
      const layout = GaugeLayout.decode(fallback.pages.join(',')+'/'+fields+','+fallback.items.slice(10).join(','));
      return (layout ?? fallback).encode();
    }
    return GaugeLayout.decode(FACTORY_LAYOUT)!.encode();
  }
  status(): string {
    if (this.failure) return this.failure;
    const pending = repository.displayValue(this.device,4);
    if (pending) {
      const layout = GaugeLayout.decode(pending), settings = this.settings();
      if (layout?.tpms && settings && !(settings.flags & 64)) return '已保存在手机 · 胎压胎温需新版固件';
      if (layout?.threeGps && settings && !(settings.flags & 32)) return '已保存在手机 · 三槽位 GPS 需新版固件';
      if (layout?.fourSlots && settings && !(settings.flags & 8)) return '已保存在手机 · 四槽位需新版固件';
      return '已保存在手机 · 待支持页面编排的仪表回读';
    }
    return repository.cachedLayout(this.device) ? '已读取仪表页面' : '初始编排 · 连接新版仪表后读取';
  }
  boot(): string {
    const settings = this.settings();
    return (repository.displayValue(this.device,2) ?? settings?.defaultPage ?? -1) + ',' +
      (repository.displayValue(this.device,3) ?? settings?.defaultOrientation ?? -1);
  }
  bootStatus(): string {
    const page = repository.displayValue(this.device,2), settings = this.settings();
    if (Number(page) === GaugeLayout.TPMS_PAGE && settings && !(settings.flags & 64)) return '已保存在手机 · 胎压胎温启动页需新版固件。';
    if (Number(page)>8 && settings && !(settings.flags & 16)) return '已保存在手机 · 此启动页需新版仪表固件。';
    if (settings && settings.defaultOrientation === null) return '请升级仪表固件以同步启动页和朝向。';
    return page !== undefined || repository.displayValue(this.device,3) !== undefined ? '已保存在手机 · 待仪表回读确认，下次上电生效。' : '';
  }
  private queue(command: number, value: string, startup: number = -1): void {
    this.failure = '';
    repository.queueDisplay(this.device, command, value, startup).catch((e: Error) => { this.failure = e.message; });
  }
  setBoot(command: number, value: number): void {
    if (!Number.isInteger(value)) return;
    if (command === 2 && (value === 85 || GaugeLayout.decode(this.initial())?.pages.includes(value)) ||
        command === 3 && value >= 0 && value <= 3) this.queue(command,String(value));
  }
  save(value: string, startup: number): void {
    const layout = GaugeLayout.decode(value);
    if (layout) this.queue(4,layout.encode(),startup === 85 || layout.pages.includes(startup) ? startup : -1);
  }
  back(): void { this.close(); }
}

@Component
export struct GaugePages {
  device: string = '';
  automatic: boolean = false;
  settings: () => GaugeSettings | null = () => null;
  onBack: () => void = () => {};
  private host: GaugePhone = new GaugePhone();
  private controller: webview.WebviewController = new webview.WebviewController();
  aboutToAppear(): void {
    this.host.context = this.getUIContext().getHostContext() as common.UIAbilityContext;
    this.host.device = this.device;
    this.host.automatic = this.automatic;
    this.host.settings = this.settings;
    this.host.close = this.onBack;
  }
  private intercept(url: string): WebResourceResponse {
    const response = new WebResourceResponse();
    response.setResponseCode(403); response.setReasonMessage('Blocked'); response.setResponseData('');
    const prefix = 'https://brz.local/gauge-pages/';
    if (!url.startsWith(prefix)) return response;
    const name = url.substring(prefix.length);
    if (!/^(index\.html|pages\.(js|css)|[a-z0-9-]+\.png)$/.test(name)) return response;
    const context = this.getUIContext().getHostContext() as common.UIAbilityContext;
    response.setResponseIsReady(false);
    context.resourceManager.getRawFileContent('gauge-pages/'+name).then((bytes: Uint8Array) => {
      response.setResponseCode(200); response.setReasonMessage('OK');
      response.setResponseMimeType(name.endsWith('.png')?'image/png':name.endsWith('.js')?'text/javascript':name.endsWith('.css')?'text/css':'text/html');
      response.setResponseEncoding('utf-8');
      response.setResponseData(bytes.slice().buffer as ArrayBuffer);
      response.setResponseIsReady(true);
    }).catch(() => { response.setResponseCode(404); response.setReasonMessage('Not Found'); response.setResponseIsReady(true); });
    return response;
  }
  build() {
    Web({src:'https://brz.local/gauge-pages/index.html', controller:this.controller})
      .width('100%').height('100%').javaScriptAccess(true).fileAccess(false).domStorageAccess(false)
      .javaScriptProxy({object:this.host,name:'GaugePhone',methodList:['tpmsArt','isAutomatic','initial','status','boot','bootStatus','setBoot','save','back'],controller:this.controller})
      .onInterceptRequest((event) => this.intercept(event.request.getRequestUrl()))
      .onLoadIntercept((event) => event.data.getRequestUrl() !== 'https://brz.local/gauge-pages/index.html')
  }
}
