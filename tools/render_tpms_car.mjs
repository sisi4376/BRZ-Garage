// Run from repository root with Node. Orthographic software render of the
// project's ZD8 model (GT Cars: Hyperspeed, CC BY 4.0, see NOTICE.md).
// The display only needs one indexed LVGL sprite, no mesh or runtime 3D engine.
import fs from 'node:fs';

const glb = fs.readFileSync('preview/vehicle-3d/models/zd8/vehicle.glb');
const end = 20 + glb.readUInt32LE(12);
const scene = JSON.parse(glb.subarray(20, end));
function read(id) {
    const a = scene.accessors[id], view = scene.bufferViews[a.bufferView];
    const start = glb.byteOffset + end + 8 + (view.byteOffset || 0) + (a.byteOffset || 0);
    if (a.componentType === 5125) return new Uint32Array(glb.buffer, start, a.count);
    if (a.componentType === 5126 && view.byteStride === 12)
        return new Float32Array(glb.buffer, start, a.count * 3);
    throw Error('Unexpected ZD8 mesh format');
}

const width = 132, height = 276, samples = 5;
const W = width * samples, H = height * samples;
const depth = new Float32Array(W * H), rgba = new Uint8ClampedArray(W * H * 4);
const gauss = x => Math.exp(-x * x);
function light(i, m, nx, ny, nz, x, y) {
    const a = Math.abs(nx), u = Math.abs(x / W - 0.5) * 2, v = y / H;
    const sky = Math.max(0, nz * .88 - nx * .28 - ny * .38);
    const strip = gauss((a - .32 + .12 * u) * 16) + .65 * gauss((a - .63) * 11);
    const rim = gauss((nz - .42) * 5);
    const spec = gauss((ny + .17 + u * .09) * 18) * .55 + .6 * strip + .2 * rim;
    const l = .36 + .6 * sky + .18 * (1 - v);
    let r, g, b;
    if (m === 18) {
        const q = l * (.72 + .3 * gauss((u - .47) * 6) + .21 * gauss((v - .54) * 8));
        r = 15 * q + 155 * spec; g = 91 * q + 132 * spec; b = 219 * q + 98 * spec;
    } else if (m === 28 || m === 30) {
        const q = 12 + 39 * u + 20 * sky + 35 * gauss((v - .34 - u * .15) * 24) + 32 * strip;
        r = q * .55; g = q * .8; b = q * 1.15;
    } else if ([6,7,9,10,11,14].includes(m) || (m === 8 && v > .5)) {
        r = 246; g = 26 + 68 * spec; b = 38 + 50 * spec;
    } else if (m === 5 || m === 8 || m === 3) {
        r = 190 * l + 112 * spec; g = r + 16; b = r + 48;
    } else {
        const k = 10 + 14 * sky + 32 * spec;
        r = k * .7; g = k * .84; b = k;
    }
    rgba[4*i] = r; rgba[4*i+1] = g; rgba[4*i+2] = b; rgba[4*i+3] = 255;
}

// Mesh coordinates in this GLB are already in a common, nose-up XY plane.
for (const mesh of scene.meshes) for (const p of mesh.primitives) {
    const v = read(p.attributes.POSITION), n = read(p.attributes.NORMAL), idx = read(p.indices);
    const scale = (H - 2 * samples) / 186;
    for (let i = 0; i < v.length; i += 3) {
        v[i] = (v[i] - 44.1) * scale + W / 2;
        v[i+1] = v[i+1] * scale + samples;
    }
    for (let j = 0; j < idx.length; j += 3) {
        const a = 3*idx[j], b = 3*idx[j+1], c = 3*idx[j+2];
        const x0 = v[a], y0 = v[a+1], x1 = v[b], y1 = v[b+1], x2 = v[c], y2 = v[c+1];
        const det = (x1-x0)*(y2-y0) - (y1-y0)*(x2-x0);
        if (Math.abs(det) < 1e-7) continue;
        const bottom = Math.min(H-1, Math.max(y0,y1,y2)), right = Math.min(W-1, Math.max(x0,x1,x2));
        const left = Math.max(0, Math.ceil(Math.min(x0,x1,x2)));
        for (let y = Math.max(0, Math.ceil(Math.min(y0,y1,y2))); y <= bottom; y++) {
            for (let x = left; x <= right; x++) {
                const u = ((x-x0)*(y2-y0) - (y-y0)*(x2-x0)) / det;
                const t = ((y-y0)*(x1-x0) - (x-x0)*(y1-y0)) / det;
                const w = 1-u-t;
                if (u < 0 || t < 0 || w < 0) continue;
                const z = w*v[a+2] + u*v[b+2] + t*v[c+2], i = y*W+x;
                if (z <= depth[i]) continue;
                // The model has coplanar inner and outer faces with opposite normals.
                const nz = w*n[a+2]+u*n[b+2]+t*n[c+2];
                if (nz <= 0) continue;
                depth[i] = z;
                light(i, p.material, w*n[a]+u*n[b]+t*n[c], w*n[a+1]+u*n[b+1]+t*n[c+1],
                      nz, x, y);
            }
        }
    }
}

// Downsample, then median-cut to a 255-colour palette plus transparent index 0.
const pixels = new Uint8Array(width * height);
const colors = [];
for (let i = 0; i < pixels.length; ++i) {
    const offset = (Math.floor(i / width) * W + i % width) * samples;
    const rgb = [0, 0, 0, i];
    let coverage = 0;
    for (let dy = 0; dy < samples; dy++) for (let dx = 0; dx < samples; dx++) {
        const k = (offset + W * dy + dx) * 4;
        if (rgba[k+3]) ++coverage;
        for (let c = 0; c < 3; ++c) rgb[c] += rgba[k+c] / (samples * samples);
    }
    if (coverage) colors.push(rgb);
}
const table = [0,0,0,0];
function quantize(group, count) {
    if (count === 1) {
        for (const color of group) pixels[color[3]] = table.length / 4;
        for (const c of [2,1,0]) table.push(Math.round(group.reduce((s,p) => s + p[c], 0) / group.length));
        table.push(255);
        return;
    }
    const range = [0,1,2].map(c => {
        const xs = group.map(p => p[c]);
        return Math.max(...xs) - Math.min(...xs);
    });
    const axis = range.indexOf(Math.max(...range));
    group.sort((a,b) => a[axis]-b[axis]);
    const mid = group.length >> 1;
    quantize(group.slice(0,mid), count >> 1);
    quantize(group.slice(mid), count - (count >> 1));
}
quantize(colors, 255);
const bytes = [...table, ...pixels];
let source = '// Generated by tools/render_tpms_car.mjs from Subaru BRZ (ZD8), GT Cars: Hyperspeed, CC BY 4.0. See NOTICE.md.\n';
source += '#include "lvgl.h"\nstatic const uint8_t data[] = {\n';
for (let i = 0; i < bytes.length; i += 32) source += '    ' + bytes.slice(i, i+32).join(',') + ',\n';
source += '};\nconst lv_img_dsc_t ui_img_tpms_car = {\n';
source += '    .header = {.cf = LV_IMG_CF_INDEXED_8BIT, .w = ' + width + ', .h = ' + height + '},\n';
source += '    .data_size = sizeof(data), .data = data,\n};\n';
fs.writeFileSync('main/export_path/images/ui_img_tpms_car.c', source);
