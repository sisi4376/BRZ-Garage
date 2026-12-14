import { common } from '@kit.AbilityKit';
import { util } from '@kit.ArkTS';
import { COLORS, INK, MUTED, soften } from '../core/AndroidPresentation';
import { BootClip, BootFraming } from '../core/BootClip';
import { readable } from '../core/Ui';
import { automatic } from '../platform/Automatic';
import { BootInput, BootItem, BootLibrary, BootPoster } from '../platform/BootLibrary';
import { BootUpload } from '../platform/BootUpload';

const accent = readable(COLORS[1]);

@Component
export struct BootGallery {
  @Prop bound: string;
  @Link locked: boolean;
  toTop: () => void = () => {};
  @State private items: BootItem[] = [];
  @State private selected: BootItem | null = null;
  @State private frame: string = '';
  @State private playing: boolean = false;
  @State private message: string = '';
  @State private busy: boolean = false;
  @State private importing: boolean = false;
  @State private hotspot: string = '';
  @State private restore: boolean = false;
  @State private percent: number = -1;
  @State private editing: boolean = false;
  @State private crop: BootFraming = new BootFraming();
  private input: BootInput | null = null;
  private poster: BootPoster | null = null;
  private canvas: CanvasRenderingContext2D = new CanvasRenderingContext2D(new RenderingContextSettings(true));
  private start: BootFraming = new BootFraming();
  private library: BootLibrary | null = null;
  private currentClip: BootClip | null = null;
  private upload: BootUpload = new BootUpload();
  private timer: number = -1;
  private alive: boolean = true;
  private cancelled: boolean = false;
  private context(): common.UIAbilityContext { return this.getUIContext().getHostContext() as common.UIAbilityContext; }

  aboutToAppear(): void {
    try {
      this.library = new BootLibrary(this.context().filesDir);
      this.items = this.library.list();
      if (this.items.length) this.select(this.items[0]);
    } catch (_) { this.message = '无法打开本机素材库，请检查可用存储空间'; }
  }

  aboutToDisappear(): void {
    this.alive = false;
    this.closeEditor();
    this.stopPreview();
    this.upload.reset();
    if (this.hotspot) automatic.suspended = false;
    this.locked = false;
  }

  private stopPreview(): void {
    clearTimeout(this.timer);
    this.playing = false;
    this.frame = this.selected?.cover || '';
  }

  private preview(): void {
    if (this.playing) { this.stopPreview(); return; }
    const clip = this.currentClip;
    if (!clip) return;
    const start = Date.now(), helper = new util.Base64Helper();
    this.playing = true;
    const tick = (): void => {
      const elapsed = Math.max(0, Date.now() - start);
      if (elapsed >= clip.duration) { this.stopPreview(); return; }
      const index = clip.still ? 0 : Math.floor(elapsed / 100);
      this.frame = 'data:image/jpeg;base64,' + helper.encodeToStringSync(clip.frames[index].slice());
      const next = clip.still ? clip.duration : Math.min(clip.duration, (index + 1) * 100);
      this.timer = setTimeout(tick, Math.max(1, next - elapsed));
    };
    tick();
  }

  private async select(item: BootItem): Promise<void> {
    if (!this.library || this.locked) return;
    this.stopPreview();
    this.selected = null;
    this.currentClip = null;
    this.frame = '';
    this.message = '';
    this.locked = true;
    try {
      this.currentClip = await this.library.read(item);
      this.selected = item;
      this.frame = item.cover;
    } catch (_) { this.message = '素材已损坏，请删除后重新导入'; }
    finally { this.locked = false; }
  }

  private async pick(video: boolean, saved?: BootClip): Promise<void> {
    const library = this.library;
    if (!library || this.locked) return;
    this.stopPreview();
    this.message = '';
    this.locked = true;
    try {
      const input = saved ? new BootInput('', video, saved) : await library.pick(video);
      if (!input || !this.alive) return;
      this.message = '正在读取画面…';
      const poster = await library.poster(input);
      if (!this.alive) { await poster.pixels.release(); return; }
      this.input = input;
      this.poster = poster;
      this.crop = new BootFraming();
      this.editing = true;
      this.toTop();
    } catch (e) { this.message = (e as Error).message || '无法读取素材，请重新选择'; }
    finally { this.locked = false; }
  }

  private closeEditor(): void {
    this.editing = false;
    this.input = null;
    this.poster?.pixels.release();
    this.poster = null;
    this.message = '';
  }

  private redraw(value: BootFraming): void {
    this.crop = value;
    this.poster?.draw(this.canvas, 234, value);
  }

  private change(old: BootFraming, zoom: number, dx: number = 0, dy: number = 0): void {
    if (this.poster) this.redraw(this.poster.bounds.adjust(old, zoom, dx, dy));
  }

  private minimum(): number { return (this.poster?.bounds.fit ?? 1) / 4; }

  private async save(): Promise<void> {
    if (!this.library || !this.input || this.locked) return;
    const input = this.input, framing = this.crop;
    this.closeEditor();
    this.locked = true;
    this.cancelled = false;
    this.importing = true;
    this.message = '';
    let item: BootItem | undefined;
    try {
      const path = await this.library.save(input, framing, (percent: number) => {
        if (!this.alive || this.cancelled) throw new Error('已取消导入');
        this.percent = percent;
        this.message = '正在转换为仪表画面  ' + percent + '%';
      });
      if (path) {
        this.items = this.library.list();
        item = this.items.find((entry: BootItem) => entry.path === path);
      }
    } catch (e) { this.message = (e as Error).message || '导入失败，请更换素材后重试'; }
    finally { this.locked = false; this.importing = false; this.percent = -1; }
    if (item) {
      await this.select(item);
      if (this.selected) { this.message = '已存入本机素材库，可预览后应用到仪表'; this.preview(); }
    }
  }

  private remove(item: BootItem): void {
    this.getUIContext().showAlertDialog({
      title:'删除本机素材？', message:'仪表上正在使用的画面会保留。',
      primaryButton:{ value:'取消', action:() => {} },
      secondaryButton:{ value:'删除', action:() => {
        if (!this.library || this.locked) return;
        try {
          this.library.remove(item);
          this.items = this.library.list();
          if (this.selected?.path === item.path) {
            this.selected = null; this.currentClip = null; this.stopPreview();
            if (this.items.length) this.select(this.items[0]);
          }
          this.message = '';
        } catch (_) { this.message = '未能删除素材，请重试'; }
      } }
    });
  }

  private confirm(restore: boolean): void {
    if (this.locked || !this.bound || (!restore && !this.currentClip)) return;
    const address = this.bound;
    this.getUIContext().showAlertDialog({
      title:restore ? '恢复仪表默认图片？' : '将选中画面应用到仪表？',
      message:'开启仪表热点后会暂停 OBD 采集和行程记录，写入完成后仪表自动重启。请先同步行程，停车后保持供电稳定。手机素材会保留。',
      primaryButton:{ value:'取消', action:() => {} },
      secondaryButton:{ value:'已停车，开启热点', action:() => {
        if (!this.locked && address === this.bound && (restore || this.currentClip)) this.prepare(restore);
      } }
    });
  }

  private async prepare(restore: boolean): Promise<void> {
    this.stopPreview();
    this.restore = restore;
    this.locked = true;
    this.busy = true;
    this.message = '正在检查仪表兼容性';
    automatic.suspended = true;
    try {
      await automatic.stop();
      this.hotspot = await this.upload.prepare(this.context(), this.bound, restore ? null : this.currentClip,
        (s: string) => this.message = s);
      this.message = '请在系统 Wi-Fi 中连接下方热点，保持连接并返回这里继续。';
    } catch (e) {
      this.upload.reset();
      this.message = (e as Error).message || '开启热点失败，请检查仪表连接';
      this.release();
    } finally { this.busy = false; }
  }

  private release(): void {
    this.locked = false;
    this.hotspot = '';
    automatic.suspended = false;
    if (this.alive && automatic.foreground) automatic.start(this.context());
  }

  private async send(): Promise<void> {
    if (this.busy || !this.hotspot) return;
    this.busy = true;
    this.message = '正在核对仪表';
    try {
      await this.upload.upload((value: number) => {
        this.percent = value;
        this.message = '正在上传  ' + value + '%，请保持供电和连接';
      });
      this.message = (this.restore ? '已恢复默认图片' : '仪表已确认写入') + '，重启后生效';
      this.release();
    } catch (e) {
      this.message = (e as Error).message || '上传中断，请检查热点连接后重试';
      if (!this.upload.remote) this.release();
    } finally { this.busy = false; this.percent = -1; }
  }

  private async cancel(): Promise<void> {
    if (this.busy) return;
    this.busy = true;
    try { await this.upload.cancel(); this.message = '已退出上传'; }
    catch (_) { this.message = '已结束手机端操作，请检查仪表是否已退出热点模式'; }
    finally { this.busy = false; this.release(); }
  }

  @Builder private itemRow(item: BootItem) {
    Row({space:12}) {
      Row({space:12}) {
        Image(item.cover).width(50).height(50).borderRadius(25).clip(true).backgroundColor('#101722')
        Column({space:4}) {
          Text(item.label).fontSize(15).fontColor(INK).fontWeight(FontWeight.Medium)
          Text(item.date).fontSize(11).fontColor(MUTED)
        }.alignItems(HorizontalAlign.Start).layoutWeight(1)
        if (this.selected?.path === item.path) { Text('已选').fontSize(12).fontColor(accent) }
      }.layoutWeight(1).enabled(!this.locked).onClick(() => { this.toTop(); this.select(item); })
      Text('删除').fontColor('#B33A4C').fontSize(13).height(44).width(44).textAlign(TextAlign.Center)
        .enabled(!this.locked).onClick(() => this.remove(item))
    }.width('100%').padding({top:8,bottom:8})
  }

  @Builder private framingEditor() {
    Column({space:12}) {
      Text('调整圆屏取景').fontSize(20).fontWeight(FontWeight.Medium).fontColor(INK)
      Canvas(this.canvas).width(234).height(234).borderRadius(117).clip(true).backgroundColor('#000000')
        .onReady(() => this.redraw(this.crop))
        .gesture(GestureGroup(GestureMode.Exclusive,
          PinchGesture({ fingers:2 })
            .onActionStart(() => { this.start = this.crop; })
            .onActionUpdate((e: GestureEvent) => {
              const z = Math.min(8, Math.max(this.minimum(), this.start.zoom * e.scale));
              const shift = 1 - z / this.start.zoom;
              this.change(this.start, z, (e.pinchCenterX / 234 - .5) * shift, (e.pinchCenterY / 234 - .5) * shift);
            }),
          PanGesture({ fingers:1, direction:PanDirection.All })
            .onActionStart(() => { this.start = this.crop; })
            .onActionUpdate((e: GestureEvent) => {
              this.change(this.start, this.start.zoom, e.offsetX / 234, e.offsetY / 234);
            })
        ))
      Text('缩放  ' + Math.round(this.crop.zoom * 100) + '%').fontSize(15).fontColor(INK)
      Slider({min:0, max:1000, step:1,
        value:Math.log(this.crop.zoom / this.minimum()) * 1000 / Math.log(8 / this.minimum())})
        .width('100%').selectedColor(accent).onChange((n: number) => {
          this.change(this.crop, this.minimum() * Math.pow(8 / this.minimum(), n / 1000));
        })
      Row({space:8}) {
        Button('完整显示').layoutWeight(1).backgroundColor(soften(COLORS[1])).fontSize(14).fontColor(accent)
          .onClick(() => this.redraw(new BootFraming(this.poster?.bounds.fit ?? 1)))
        Button('居中铺满').layoutWeight(1).backgroundColor(soften(COLORS[1])).fontSize(14).fontColor(accent)
          .onClick(() => this.redraw(new BootFraming()))
      }.width('100%')
      Text('拖动画面移动位置，双指或滑杆缩放。留空区域显示黑色，整段使用同一取景。')
        .fontSize(13).lineHeight(20).fontColor(MUTED).width('100%')
      if (this.input?.clip) {
        Text('要找回已裁掉的部分，请重新导入原文件。').fontSize(13).fontColor(MUTED)
      }
      Row({space:10}) {
        Button('取消').layoutWeight(1).fontSize(15).backgroundColor('#F2F4F8').fontColor(INK)
          .onClick(() => this.closeEditor())
        Button(this.input?.clip ? '另存为' : '保存素材').layoutWeight(2).fontSize(15).backgroundColor(accent)
          .onClick(() => this.save())
      }.width('100%')
    }.width('100%').padding(18).backgroundColor('#FFFFFF').borderRadius(22).margin({top:16})
  }

  build() {
    if (this.editing) {
      this.framingEditor()
    } else {
      this.gallery()
    }
  }

  @Builder private gallery() {
    Column({space:14}) {
      Column({space:12}) {
        Stack() {
          if (this.frame && !(this.restore && this.hotspot)) {
            Image(this.frame).width(180).height(180).objectFit(ImageFit.Cover)
          } else {
            Text(this.restore && this.hotspot ? '恢复默认图片' : '圆屏预览').fontSize(15).fontColor('#B9C5D6')
          }
        }.width(180).height(180).backgroundColor('#090F18').borderRadius(90).clip(true)
          .border({width:2,color:'#3E4A5C'}).enabled(!this.locked).onClick(() => this.preview())
        if (this.selected && !(this.restore && this.hotspot)) {
          Text(this.selected.label + (this.playing ? '    停止预览' : '    播放预览')).fontColor('#FFFFFF').fontSize(14)
            .height(40).enabled(!this.locked).onClick(() => this.preview())
        }
        if (!this.hotspot && !this.busy) {
          if (this.selected && this.currentClip) {
            Button('调整取景 · 另存为').fontSize(14).width('100%').backgroundColor('#3D4B62')
              .enabled(!this.locked).onClick(() => {
                if (this.currentClip) this.pick(this.selected?.label.startsWith('视频') ?? false, this.currentClip);
              })
          }
          Row({space:10}) {
            Button('导入视频').layoutWeight(1).fontSize(14).backgroundColor(accent).onClick(() => this.pick(true))
            Button('图片 / GIF').layoutWeight(1).fontSize(14).backgroundColor('#3D4B62').onClick(() => this.pick(false))
          }.width('100%').enabled(!this.locked)
          Text('视频和 GIF 最长 10 秒，图片显示 2 秒。导入后可缩放、拖动取景，静音播放。\n播放时仪表在后台连接并采集数据。轻触仪表可跳过，否则播完才显示读数和告警。')
            .fontSize(12).fontColor('#C9D4E5').lineHeight(18).width('100%')
        }
      }.width('100%').padding(18).linearGradient({angle:135,colors:[['#253246',0],['#0F1520',1]]}).borderRadius(22)
      Column({space:12}) {
        if (this.message) { Text(this.message).fontSize(14).lineHeight(21).fontColor(INK).width('100%') }
        if (this.percent >= 0) {
          Progress({value:this.percent,total:100,type:ProgressType.Linear}).width('100%').color(accent)
        }
        if (this.importing) {
          Button('取消导入').fontColor(accent).backgroundColor(soften(COLORS[1])).onClick(() => { this.cancelled = true; })
        } else if (this.hotspot) {
          Text(this.hotspot).fontSize(15).fontColor(INK).lineHeight(23).width('100%').copyOption(CopyOptions.InApp)
          Button(this.restore ? '已连接，恢复默认图片' : '已连接，上传选中画面').width('100%')
            .fontSize(15).backgroundColor(accent).enabled(!this.busy).onClick(() => this.send())
          Button('结束上传').width('100%').fontSize(14).fontColor(accent).backgroundColor(soften(COLORS[1]))
            .enabled(!this.busy).onClick(() => this.cancel())
        } else if (!this.busy) {
          Button('应用到仪表').width('100%').fontSize(15).backgroundColor(accent)
            .enabled(!this.locked && !!this.selected && !!this.bound).onClick(() => this.confirm(false))
          Button('恢复默认图片').width('100%').fontSize(14).fontColor(accent).backgroundColor(soften(COLORS[1]))
            .enabled(!this.locked && !!this.bound).onClick(() => this.confirm(true))
          Text(this.bound ? '仅停车后写入。仪表保留当前画面，其他备选保存在本机。' : '可离线导入和预览，应用或恢复前请先绑定仪表。')
            .fontSize(12).lineHeight(18).fontColor(MUTED).width('100%')
        }
        if (this.busy) { LoadingProgress().width(24).height(24) }
      }.width('100%').padding(18).backgroundColor('#FFFFFF').borderRadius(22)
      Column({space:8}) {
        Text('本机素材库  ·  ' + this.items.length).fontSize(18).fontWeight(FontWeight.Medium).fontColor(INK).width('100%')
        if (!this.items.length) { Text('导入后可在这里预览和切换画面。').fontSize(13).fontColor(MUTED).width('100%') }
        ForEach(this.items, (item: BootItem) => { this.itemRow(item) }, (item: BootItem) => item.path)
      }.width('100%').padding(18).backgroundColor('#FFFFFF').borderRadius(22)
    }.width('100%').margin({top:16})
  }
}
