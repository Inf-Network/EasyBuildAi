import { crc32, deflateSync } from "node:zlib";
import { worldBlock, type Position, type View } from "./preview.js";

const minus = (a: Position, b: Position): Position => [a[0] - b[0], a[1] - b[1], a[2] - b[2]];
const unit = (a: Position): Position => a.map(v => v / Math.hypot(...a)) as Position;
const cross = (a: Position, b: Position): Position => [a[1]*b[2]-a[2]*b[1], a[2]*b[0]-a[0]*b[2], a[0]*b[1]-a[1]*b[0]];
const materials: Record<string, Position> = {
    air: [0,0,0], stone: [130,134,137], dirt: [127,90,66], grass_block: [97,142,72], water: [63,114,190],
    sand: [222,205,157], gold_block: [245,199,60], oak_planks: [162,128,78], bricks: [149,86,75],
    white: [223,225,218], orange: [226,125,47], magenta: [169,74,151], light_blue: [98,169,205],
    yellow: [230,192,45], lime: [128,170,45], pink: [225,134,160], gray: [82,86,89], light_gray: [155,157,148],
    cyan: [63,143,153], purple: [121,72,160], blue: [70,86,158], brown: [116,79,58], green: [90,120,59],
    red: [165,67,59], black: [47,48,52],
};
function color(state: string): Position {
    const name = state.split("[", 1)[0].replace(/^minecraft:/, "");
    if (materials[name]) return materials[name];
    const dye = name.replace(/_(wool|concrete(_powder)?|terracotta|stained_glass(_pane)?)$/, "");
    if (materials[dye]) return materials[dye];
    if (name.endsWith("_leaves")) return [91,134,64];
    if (name.endsWith("_log")) return [119,91,57];
    let hash = 0;
    for (const c of name) hash = Math.imul(hash, 31) + c.charCodeAt(0);
    return [106 + (hash & 63), 106 + ((hash >>> 6) & 63), 106 + ((hash >>> 12) & 63)];
}

function png(width: number, height: number, pixels: Buffer) {
    function chunk(type: string, bytes: Buffer) {
        const header = Buffer.alloc(8);
        header.writeUInt32BE(bytes.length);
        header.write(type, 4);
        const checksum = Buffer.alloc(4);
        checksum.writeUInt32BE(crc32(Buffer.concat([header.subarray(4), bytes])));
        return Buffer.concat([header, bytes, checksum]);
    }
    const header = Buffer.alloc(13);
    header.writeUInt32BE(width); header.writeUInt32BE(height, 4);
    header[8] = 8; header[9] = 2;
    return Buffer.concat([Buffer.from("89504e470d0a1a0a", "hex"), chunk("IHDR", header),
        chunk("IDAT", deflateSync(pixels)), chunk("IEND", Buffer.alloc(0))]);
}

export type Camera = { position: Position; target: Position; fov: number };
export type PreviewBlock = { x: number; y: number; z: number; state: string };

export function renderWorld(view: View, camera?: Camera, edits: PreviewBlock[] = []) {
    const min = [0, 1, 2].map(i => Math.min(...view.regions.map(r => r[i])) - view.origin[i]) as Position;
    const max = [0, 1, 2].map(i => Math.max(...view.regions.map(r => r[i + 3])) - view.origin[i] + 1) as Position;
    const center = min.map((n, i) => (n + max[i]) / 2) as Position;
    const radius = Math.hypot(...minus(max, min)) / 2;
    const fov = camera?.fov ?? 45;
    const distance = radius / Math.sin(fov * Math.PI / 360) * 1.03;
    const position = camera?.position ?? unit([1, .75, 1]).map((n, i) => center[i] + n * distance) as Position;
    const target = camera?.target ?? center;
    if (Math.hypot(...minus(target, position)) < .001) throw Error("Camera position and target must differ");
    const front = unit(minus(target, position));
    const right = unit(cross(front, Math.abs(front[1]) > .999 ? [0, 0, 1] : [0, 1, 0]));
    const up = cross(right, front);
    const scale = Math.tan(fov * Math.PI / 360);
    const width = 384, height = 288;
    const stride = width * 3 + 1;
    const pixels = Buffer.alloc(stride * height);
    const overlay = new Map<string, string>();
    for (const { x, y, z, state } of edits) {
        const absolute = [x + view.origin[0], y + view.origin[1], z + view.origin[2]];
        if (!view.regions.some(r => absolute.every((n, i) => n >= r[i] && n <= r[i + 3]))) throw Error("Simulated block outside approved regions");
        overlay.set(`${x},${y},${z}`, state);
    }
    const shades = new Map<string, Position>();
    for (let row = 0; row < height; row++) for (let col = 0; col < width; col++) {
        const u = (2 * (col + .5) - width) / height * scale;
        const v = (height - 2 * (row + .5)) / height * scale;
        const ray = front.map((n, i) => n + u * right[i] + v * up[i]) as Position;
        let start = 0, end = Infinity, normal = 1;
        for (let i = 0; i < 3; i++) {
            if (Math.abs(ray[i]) < 1e-10) {
                if (position[i] < min[i] || position[i] >= max[i]) end = -1;
                continue;
            }
            const a = (min[i] - position[i]) / ray[i], b = (max[i] - position[i]) / ray[i];
            if (Math.min(a, b) > start) { start = Math.min(a, b); normal = i; }
            end = Math.min(end, Math.max(a, b));
        }
        let rgb: Position = [213, 226, 237];
        if (start < end) {
            const cell = position.map((n, i) => Math.floor(n + (start + 1e-7) * ray[i]));
            const step = ray.map(Math.sign);
            const delta = ray.map(n => Math.abs(n) < 1e-10 ? Infinity : Math.abs(1 / n));
            const next = cell.map((n, i) => delta[i] === Infinity ? Infinity : (n + Number(step[i] > 0) - position[i]) / ray[i]);
            for (let iterations = 0; iterations < 1024 && start < end; iterations++) {
                const [x, y, z] = cell;
                const state = (overlay.size ? overlay.get(`${x},${y},${z}`) : undefined) ??
                    worldBlock(view, x + view.origin[0], y + view.origin[1], z + view.origin[2]);
                if (state && !/^minecraft:(air|cave_air|void_air)$/.test(state)) {
                    let base = shades.get(state);
                    if (!base) { base = color(state); shades.set(state, base); }
                    const light = normal === 1 ? 1 : normal === 0 ? .78 : .9;
                    rgb = base.map(n => Math.round(n * light)) as Position;
                    break;
                }
                normal = next[0] < next[1] ? (next[0] < next[2] ? 0 : 2) : (next[1] < next[2] ? 1 : 2);
                start = next[normal];
                next[normal] += delta[normal];
                cell[normal] += step[normal];
            }
        }
        const offset = row * stride + 1 + col * 3;
        pixels.set(rgb, offset);
    }
    return { image: png(width, height, pixels), camera: { position, target, fov } };
}
