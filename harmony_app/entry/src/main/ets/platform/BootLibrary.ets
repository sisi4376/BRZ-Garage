import { LengthMetricsUnit } from '@kit.ArkUI';
import { fileIo as fs, fileUri } from '@kit.CoreFileKit';
import { image } from '@kit.ImageKit';
import { photoAccessHelper } from '@kit.MediaLibraryKit';
import { media } from '@kit.MediaKit';
import { BOOT_FRAME_LIMIT, BOOT_HEADER, BOOT_LIMIT, BOOT_SIDE, BootBounds, BootFraming, BootClip, decodeBootClip,
  encodeBootClip, gifPlan, sampleCount, STILL_DURATION } from '../core/BootClip';
import { need } from '../core/Garage';
import { readFile, writeFile } from './ArchiveRuntime';
import { repository } from './Repository';

export interface BootItem {
  path: string;
  cover: string;
  label: string;
  date: string;
  hash: string;
}

type Progress = (percent: number) => void;

function scaledSize(width: number, height: number, zoom: number): image.Size {
  need(Number.isInteger(width) && Number.isInteger(height) && width > 0 && height > 0, '无法读取素材尺寸');
  const ratio = Math.min(1, BOOT_SIDE * Math.max(1, zoom) / Math.min(width, height), 2560 / Math.max(width, height));
  return { width: Math.max(1, Math.round(width * ratio)), height: Math.max(1, Math.round(height * ratio)) };
}

export class BootInput {
  uri: string;
  video: boolean;
  clip?: BootClip;
  constructor(uri: string, video: boolean, clip?: BootClip) {
    this.uri = uri;
    this.video = video;
    this.clip = clip;
  }
}

type Fetch = (sample: number) => Promise<image.PixelMap>;
type Reader<T> = (duration: number, still: boolean, fetch: Fetch, orientation: number) => Promise<T>;

export class BootPoster {
  pixels: image.PixelMap;
  size: image.Size;
  orientation: number;
  bounds: BootBounds;
  constructor(pixels: image.PixelMap, size: image.Size, orientation: number) {
    this.pixels = pixels;
    this.size = size;
    this.orientation = orientation;
    this.bounds = new BootBounds(size.width, size.height, orientation);
  }
  draw(canvas: CanvasRenderingContext2D | OffscreenCanvasRenderingContext2D, side: number, crop: BootFraming): void {
    const scale = side * crop.zoom / Math.min(this.size.width, this.size.height);
    const w = scale * this.size.width, h = scale * this.size.height;
    canvas.save();
    canvas.fillStyle = '#000000';
    canvas.fillRect(0, 0, side, side);
    canvas.translate(side * (.5 + crop.x), side * (.5 + crop.y));
    canvas.rotate([0, 0, 0, Math.PI, Math.PI, -Math.PI / 2, Math.PI / 2, Math.PI / 2, -Math.PI / 2][this.orientation]);
    if ([2, 4, 5, 7].includes(this.orientation)) canvas.scale(-1, 1);
    canvas.drawImage(this.pixels, -w / 2, -h / 2, w, h);
    canvas.restore();
  }
}

// Preview and encoded frames use the same transform and opaque black matte.
async function convert(duration: number, still: boolean, progress: Progress,
  fetch: Fetch, orientation: number, crop: BootFraming): Promise<BootClip> {
  const count = still ? 1 : sampleCount(duration);
  let remaining = BOOT_LIMIT - BOOT_HEADER;
  const frames: Uint8Array[] = [];
  const canvas = new OffscreenCanvasRenderingContext2D(BOOT_SIDE, BOOT_SIDE, new RenderingContextSettings(true), LengthMetricsUnit.PX);
  const packer = image.createImagePacker();
  try {
    for (let i = 0; i < count; i++) {
      progress(Math.floor(100 * i / count));
      const maxFrame = Math.min(BOOT_FRAME_LIMIT, Math.floor(remaining / (count - i)) - 4);
      const source = await fetch(i);
      try {
        const size = (await source.getImageInfo()).size;
        new BootPoster(source, size, orientation).draw(canvas, BOOT_SIDE, crop);
        const square = canvas.getPixelMap(0, 0, BOOT_SIDE, BOOT_SIDE);
        try {
          for (const quality of [still ? 93 : 82, 68, 52, 36, 22, 10]) {
            const jpeg = await packer.packing(square, { format:'image/jpeg', quality, bufferSize:524288 });
            if (jpeg.byteLength <= maxFrame) {
              remaining -= 4 + jpeg.byteLength;
              frames.push(new Uint8Array(jpeg));
              break;
            }
          }
          need(frames.length > i, '画面过于复杂，请缩短素材后重试');
        } finally { await square.release(); }
      } finally { await source.release(); }
    }
    progress(100);
    return { duration, still, frames };
  } finally { await packer.release(); }
}

async function readVideo<T>(uri: string, zoom: number, read: Reader<T>): Promise<T> {
  const input = await fs.open(uri, fs.OpenMode.READ_ONLY);
  let meta: media.AVMetadata;
  try {
    const extractor = await media.createAVMetadataExtractor();
    try {
      extractor.fdSrc = { fd:input.fd };
      meta = await extractor.fetchMetadata();
    } finally { await extractor.release(); }
  } finally { await fs.close(input); }
  const duration = Number(meta.duration);
  sampleCount(duration);
  const size = scaledSize(Number(meta.videoWidth), Number(meta.videoHeight), zoom);
  // A new descriptor avoids sharing the metadata extractor's file offset.
  const file = await fs.open(uri, fs.OpenMode.READ_ONLY);
  try {
    const generator = await media.createAVImageGenerator();
    try {
      generator.fdSrc = { fd:file.fd };
      return await read(duration, false, (i: number) =>
        generator.fetchFrameByTime(i * 100000, media.AVImageQueryOptions.AV_IMAGE_QUERY_CLOSEST,
          { width:size.width, height:size.height }), 1);
    } finally { await generator.release(); }
  } finally { await fs.close(file); }
}

async function readImage<T>(uri: string, zoom: number, read: Reader<T>): Promise<T> {
  const file = await fs.open(uri, fs.OpenMode.READ_ONLY);
  try {
    const source = image.createImageSource(file.fd);
    try {
      const info = await source.getImageInfo();
      const desiredSize = scaledSize(info.size.width, info.size.height, zoom);
      if (info.mimeType === 'image/gif' || info.mimeType === 'image/webp') {
        need(info.size.width * info.size.height <= 8388608, '动图分辨率过大，请先缩小');
        const count = await source.getFrameCount();
        if (count > 1 || info.mimeType === 'image/gif') {
          const delays = await source.getDelayTimeList();
          need(delays.length === count, '动画帧时长不完整');
          if (count > 1 || delays[0] > 0) {
            const plan = gifPlan(delays);
            return await read(plan.duration, false, (i: number) =>
              source.createPixelMap({ index:plan.indices[i], desiredSize }), 1);
          }
        }
      }
      const tag = await source.getImageProperty(image.PropertyKey.ORIENTATION).catch(() => '');
      const orientation = ['', 'Top-left', 'Top-right', 'Bottom-right', 'Bottom-left',
        'Left-top', 'Right-top', 'Right-bottom', 'Left-bottom'].indexOf(tag);
      return await read(STILL_DURATION, true, () => source.createPixelMap({ desiredSize }),
        Math.max(1, orientation));
    } finally { await source.release(); }
  } finally { await fs.close(file); }
}

// Only the converted package and its cover live in the app's private directory.
// The file name holds the gallery metadata, so listing never loads the clips.
export class BootLibrary {
  private folder: string;
  constructor(filesDir: string) {
    this.folder = filesDir + '/boot-clips';
    if (!fs.accessSync(this.folder)) fs.mkdirSync(this.folder);
  }

  list(): BootItem[] {
    const items: BootItem[] = [];
    for (const name of fs.listFileSync(this.folder).sort().reverse()) {
      const match = /^(\d{13})-(video|gif|still)-(\d{1,5})-([a-f0-9]{64})\.brzj$/.exec(name);
      if (!match) continue;
      const path = this.folder + '/' + name;
      const kind = match[2] === 'still' ? '图片' : match[2] === 'gif' ? '动图' : '视频';
      items.push({ path, cover:fileUri.getUriFromPath(path + '.jpg'), hash:match[4],
        label:kind + '  ·  ' + Number(match[3]) / 1000 + ' 秒', date:new Date(Number(match[1])).toLocaleString() });
    }
    return items;
  }

  async pick(video: boolean): Promise<BootInput | null> {
    const options = new photoAccessHelper.PhotoSelectOptions();
    options.MIMEType = video ? photoAccessHelper.PhotoViewMIMETypes.VIDEO_TYPE : photoAccessHelper.PhotoViewMIMETypes.IMAGE_TYPE;
    options.maxSelectNumber = 1;
    const selected = await new photoAccessHelper.PhotoViewPicker().select(options);
    return selected.photoUris.length ? new BootInput(selected.photoUris[0], video) : null;
  }

  private async withSource<T>(input: BootInput, zoom: number, read: Reader<T>): Promise<T> {
    const clip = input.clip;
    if (!clip) {
      if (input.video) return readVideo<T>(input.uri, zoom, read);
      return readImage<T>(input.uri, zoom, read);
    }
    return read(clip.duration, clip.still, async (index: number) => {
      const source = image.createImageSource(clip.frames[index].slice().buffer as ArrayBuffer);
      try { return await source.createPixelMap(); }
      finally { await source.release(); }
    }, 1);
  }

  async poster(input: BootInput): Promise<BootPoster> {
    return this.withSource<BootPoster>(input, 2, async (duration: number, still: boolean, fetch: Fetch, orientation: number) => {
      const pixels = await fetch(still ? 0 : Math.floor(duration / 200));
      try { return new BootPoster(pixels, (await pixels.getImageInfo()).size, orientation); }
      catch (e) { await pixels.release(); throw e as Error; }
    });
  }

  async save(input: BootInput, crop: BootFraming, progress: Progress): Promise<string> {
    const clip = await this.withSource<BootClip>(input, crop.zoom, (duration: number, still: boolean, fetch: Fetch, orientation: number) =>
      convert(duration, still, progress, fetch, orientation, crop));
    const bytes = encodeBootClip(clip);
    const hash = await repository.archive.sha256(bytes);
    const existing = this.list().find((item: BootItem) => item.hash === hash);
    if (existing) return existing.path;
    const kind = input.video ? 'video' : clip.still ? 'still' : 'gif';
    const path = this.folder + '/' + Date.now() + '-' + kind + '-' + clip.duration + '-' + hash + '.brzj';
    progress(100);
    try {
      writeFile(path + '.tmp', bytes);
      writeFile(path + '.jpg', clip.frames[0]);
      fs.renameSync(path + '.tmp', path);
    } catch (e) {
      if (fs.accessSync(path + '.tmp')) fs.unlinkSync(path + '.tmp');
      if (fs.accessSync(path + '.jpg')) fs.unlinkSync(path + '.jpg');
      throw e as Error;
    }
    return path;
  }

  async read(item: BootItem): Promise<BootClip> {
    need(fs.statSync(item.path).size <= BOOT_LIMIT, '素材已损坏，请删除后重新导入');
    const bytes = readFile(item.path);
    need(await repository.archive.sha256(bytes) === item.hash, '素材已损坏，请删除后重新导入');
    return decodeBootClip(bytes);
  }

  remove(item: BootItem): void {
    fs.unlinkSync(item.path);
    if (fs.accessSync(item.path + '.jpg')) fs.unlinkSync(item.path + '.jpg');
  }
}
