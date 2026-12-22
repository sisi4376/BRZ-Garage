import { common } from '@kit.AbilityKit';
import { webview } from '@kit.ArkWeb';
import { util } from '@kit.ArkTS';
import { VehicleArtwork } from './VehicleArtwork';
import { utf8Decode, utf8Encode } from '../core/Archive';
import { plateGlyphLeft } from '../core/PlateLayout';

interface GlyphLayer { path: string; cutout: boolean; }
interface GlyphTable { glyphs: Record<string, GlyphLayer[]>; }
interface VehiclePayload { model: string; color: string; finish: string; trim: Record<string,string>; plate: string; visible: boolean; plateUrl: string; stageHeight: number; lightStage: boolean; headerSpace: number; }
const compactHeight: number = 224;
class VehicleHost {
  onReady: () => void = () => {};
  onLoaded: () => void = () => {};
  onFailed: () => void = () => {};
  onExpand: (extra: number) => void = () => {};
  expand(extra: number): void { this.onExpand(extra); }
  ready(): void { this.onReady(); }
  loaded(): void { this.onLoaded(); }
  failed(): void { this.onFailed(); }
}
@Component
export struct Vehicle3D {
  @Prop @Watch('sendState') model: string = 'ZD8';
  @Prop @Watch('sendState') plate: string = '';
  @Prop @Watch('sendState') color: string = '#155dcc';
  @Prop @Watch('sendState') trimJson: string = '{}';
  @Prop @Watch('sendState') finish: string = 'gloss';
  @Prop @Watch('sendState') lightStage: boolean = false;
  @Prop @Watch('sendState') headerSpace: number = 0;
  @State private loaded: boolean = false;
  @State private failed: boolean = false;
  @State private mounted: boolean = true;
  @State private extra: number = 0;
  private ready: boolean = false;
  private timeout: number = -1;
  private controller: webview.WebviewController = new webview.WebviewController();
  private host: VehicleHost = new VehicleHost();
  private alive: boolean = false;
  private renderedPlate: string = '';
  private renderedUrl: string = '';
  aboutToAppear(): void {
    this.alive = true;
    this.host.onReady = () => { this.ready = true; this.sendState(); };
    this.host.onLoaded = () => { if (this.alive) { this.loaded = true; this.failed = false; clearTimeout(this.timeout); } };
    this.host.onFailed = () => { if (this.alive) this.failed = true; };
    this.host.onExpand = (extra: number) => {
      if (this.alive && this.ready && !this.failed && Number.isFinite(extra)) {
        this.extra = Math.round(Math.min(300, Math.max(0, extra)));
      }
    };
    this.timeout = setTimeout(() => { if (!this.loaded) this.failed = true; }, 45000);
  }
  aboutToDisappear(): void { this.alive = false; clearTimeout(this.timeout); this.run('window.BrzVehicle?.setActive(false)'); }
  private run(script: string): void { if (!this.ready) return; this.controller.runJavaScript(script).catch(() => { this.failed = true; }); }
  private async sendState(): Promise<void> {
    if (!this.ready || !this.alive) return;
    const context = this.getUIContext().getHostContext() as common.UIAbilityContext;
    const plate = this.plate;
    if (plate !== this.renderedPlate) {
      let url = '';
      if (plate) {
        try {
          const base = utf8Decode(await context.resourceManager.getRawFileContent('plate/base.svg'));
          const glyphs = (JSON.parse(utf8Decode(await context.resourceManager.getRawFileContent('plate/glyphs.json'))) as GlyphTable).glyphs;
          const chars = Array.from(plate.replace(/[·•.\s-]/g, ''));
          if (chars.length === 7 && chars.every((c: string) => glyphs[c] !== undefined)) {
            let paths = '';
            chars.forEach((c: string, i: number) => {
              glyphs[c].forEach((layer: GlyphLayer) => {
                paths += '<path transform="translate('+plateGlyphLeft(i)+',25)" fill="'+(layer.cutout?'#0052A8':'white')+'" d="'+layer.path+'"/>';
              });
            });
            const svg = base.replace('</svg>', paths + '</svg>');
            url = 'data:image/svg+xml;base64,' + new util.Base64Helper().encodeToStringSync(utf8Encode(svg));
          }
        } catch (_) {
          if (this.alive && plate === this.plate) this.failed = true;
          return;
        }
      }
      if (!this.alive || plate !== this.plate) return;
      this.renderedPlate = plate;
      this.renderedUrl = url;
    }
    const value: VehiclePayload = { model: this.model.toLowerCase(), color: this.color, finish: this.finish, trim: JSON.parse(this.trimJson) as Record<string,string>, plate, visible: !!this.renderedUrl, plateUrl: this.renderedUrl, stageHeight: compactHeight, lightStage: this.lightStage, headerSpace: this.headerSpace };
    this.run('window.BrzVehicle?.apply(' + JSON.stringify(value) + ')');
  }
  private intercept(url: string): WebResourceResponse {
    const response = new WebResourceResponse();
    response.setResponseCode(403); response.setReasonMessage('Blocked'); response.setResponseData('');
    const prefix = 'https://brz.local/vehicle-3d/';
    if (!url.startsWith(prefix)) return response;
    const name = url.substring(prefix.length).split('?')[0];
    if (!/^[a-zA-Z0-9_./-]+$/.test(name) || name.includes('..')) return response;
    response.setResponseIsReady(false);
    const context = this.getUIContext().getHostContext() as common.UIAbilityContext;
    context.resourceManager.getRawFileContent('vehicle-3d/'+name).then((bytes: Uint8Array) => {
      response.setResponseCode(200); response.setReasonMessage('OK');
      response.setResponseMimeType(name.endsWith('.html')?'text/html':name.endsWith('.js')||name.endsWith('.mjs')?'text/javascript':name.endsWith('.json')?'application/json':'application/octet-stream');
      response.setResponseEncoding('utf-8'); response.setResponseData(bytes.slice().buffer as ArrayBuffer); response.setResponseIsReady(true);
    }).catch(() => { response.setResponseCode(404); response.setReasonMessage('Not Found'); response.setResponseIsReady(true); });
    return response;
  }
  private retry(): void {
    this.extra = 0;
    this.failed = false; this.loaded = false; this.ready = false; this.mounted = false; clearTimeout(this.timeout);
    setTimeout(() => { if (this.alive) { this.controller = new webview.WebviewController(); this.mounted = true; this.timeout = setTimeout(() => { if (!this.loaded) this.failed = true; }, 45000); } }, 30);
  }
  build() {
    Column() {
      Stack() {
        if (!this.loaded || this.failed) { VehicleArtwork({ model: this.model, plate: this.plate }).margin({top:this.headerSpace}) }
        if (this.mounted) {
          Web({ src: 'https://brz.local/vehicle-3d/app.html', controller: this.controller })
            .javaScriptAccess(true).domStorageAccess(false).fileAccess(false).onlineImageAccess(false)
            .backgroundColor('#00000000').width('100%').height('100%').opacity(this.loaded&&!this.failed?1:0)
            .javaScriptProxy({ object: this.host, name: 'BrzHost', methodList: ['ready','loaded','failed','expand'], controller: this.controller })
            .onInterceptRequest((event) => this.intercept(event.request.getRequestUrl()))
            .onLoadIntercept((event) => event.data.getRequestUrl() !== 'https://brz.local/vehicle-3d/app.html')
            .onRenderExited(() => { this.failed = true; })
            .onVisibleAreaChange([0,1], (visible: boolean) => this.run('window.BrzVehicle?.setActive('+visible+')'))
        }
        if (!this.loaded || this.failed) { Text(this.failed?'3D 暂不可用 · 点击重试':'正在加载 3D 车辆…').fontSize(11).fontColor(this.lightStage?'#455365':'#CEDBEA').onClick(() => this.retry()) }
      }.width('100%').height(this.headerSpace + compactHeight + (this.loaded && !this.failed ? this.extra : 0))
    }.width('100%')
  }
}
