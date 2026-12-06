import { createRequire } from "node:module";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright-core";
import type { Position, View } from "./preview.js";

export type Camera = { position: Position; target: Position; fov: number };
export type PreviewBlock = { x: number; y: number; z: number; state: string };

type Scene = { size: Position; camera: Camera; blocks: [string, number[]][] };
const width = 384;
const height = 288;
const origin = "http://preview.invalid";
const entry = fileURLToPath(new URL("./preview-browser.js", import.meta.url));
const require = createRequire(import.meta.url);
const pack = join(dirname(require.resolve("@mattzh72/lodestone")), "../assets/default-pack");
const assets = new Map([
    "assets.json", "atlas.png", "block-flags/opaque.txt", "block-flags/transparent.txt",
    "block-flags/non_self_culling.txt", "block-flags/emissive.json",
].map(name => [`${origin}/pack/${name}`, join(pack, name)]));
let rendering = false;

function translate(position: Position, offset: Position): Position {
    return [position[0] - offset[0], position[1] - offset[1], position[2] - offset[2]];
}

export function renderScene(view: View, camera?: Camera, edits: PreviewBlock[] = []) {
    const min = [0, 1, 2].map(i => Math.min(...view.regions.map(r => r[i]))) as Position;
    const size = [0, 1, 2].map(i => Math.max(...view.regions.map(r => r[i + 3])) - min[i] + 1) as Position;
    if (size.some(n => n < 1 || n > 1024) || size[0] * size[1] * size[2] > 2 ** 30) {
        throw Error("Preview bounds exceed the Lodestone renderer limits");
    }
    const offset = translate(min, view.origin);
    const target = camera?.target ?? size.map((n, i) => offset[i] + n / 2) as Position;
    const fov = camera?.fov ?? 45;
    const distance = Math.hypot(...size) / 2 / Math.sin(fov * Math.PI / 360) * 1.03;
    const position = camera?.position ?? [1, .75, 1].map((n, i) => target[i] + n * distance / Math.hypot(1, .75, 1)) as Position;
    if (Math.hypot(...translate(target, position)) < .001) throw Error("Camera position and target must differ");

    const within = (x: number, y: number, z: number) => view.regions.some(r =>
        x >= r[0] && x <= r[3] && y >= r[1] && y <= r[4] && z >= r[2] && z <= r[5]);
    const index = (x: number, y: number, z: number) => ((x - min[0]) * size[1] + y - min[1]) * size[2] + z - min[2];
    const overlay = new Map<number, string>();
    for (const edit of edits) {
        const x = edit.x + view.origin[0], y = edit.y + view.origin[1], z = edit.z + view.origin[2];
        if (!within(x, y, z)) throw Error("Simulated block outside approved regions");
        overlay.set(index(x, y, z), edit.state);
    }

    const groups = new Map<string, number[]>();
    let blockCount = 0;
    function add(state: string, i: number) {
        if (!state || /^(?:minecraft:)?(?:air|cave_air|void_air)$/.test(state)) return;
        if (++blockCount > 1_000_000) throw Error("Lodestone preview exceeds the one-million-block rendering limit");
        let group = groups.get(state);
        if (!group) groups.set(state, group = []);
        group.push(i);
    }
    for (const [key, section] of view.sections) {
        if (view.refreshing.has(key)) continue;
        const [sx, sy, sz] = key.split(",").map(Number);
        for (let cell = 0; cell < section.indices.length; cell++) {
            const paletteIndex = section.indices[cell];
            if (!paletteIndex) continue;
            const x = sx + (cell & 15), y = sy + (cell >> 8), z = sz + ((cell >> 4) & 15);
            if (!within(x, y, z)) continue;
            const i = index(x, y, z);
            if (!overlay.has(i)) add(section.palette[paletteIndex], i);
        }
    }
    for (const [i, state] of overlay) add(state, i);

    const scene: Scene = { size, blocks: [...groups], camera: {
        position: translate(position, offset), target: translate(target, offset), fov,
    } };
    return { scene, camera: { position, target, fov } };
}

export async function renderWorld(view: View, camera?: Camera, edits: PreviewBlock[] = []) {
    if (rendering) throw Error("A preview render is already running; retry shortly");
    rendering = true;
    try {
        const prepared = renderScene(view, camera, edits);
        const executablePath = process.env.EBAI_PREVIEW_CHROME;
        const browser = await chromium.launch({
            ...(executablePath ? { executablePath } : { channel: "chrome" }),
            args: ["--enable-unsafe-swiftshader"], timeout: 10000,
        }).catch(error => {
            throw Error("Cannot start Chrome for the Lodestone preview. Install Google Chrome or set EBAI_PREVIEW_CHROME to a Chromium executable.", { cause: error });
        });
        try {
            const page = await browser.newPage({ viewport: { width, height }, serviceWorkers: "block" });
            await page.route("**/*", async route => {
                const url = route.request().url();
                const path = assets.get(url);
                if (path) return route.fulfill({ path });
                if (url === `${origin}/render.js`) return route.fulfill({ path: entry, contentType: "text/javascript" });
                if (url === `${origin}/scene`) return route.fulfill({ json: prepared.scene });
                if (url === `${origin}/`) return route.fulfill({ contentType: "text/html", body:
                    `<!doctype html><style>body{margin:0}canvas{display:block}</style><canvas width="${width}" height="${height}"></canvas><script type="module" src="/render.js"></script>` });
                return route.abort();
            });
            await page.goto(origin, { timeout: 10000 });
            const status = await page.waitForFunction(() => document.body.dataset.renderStatus, undefined, { timeout: 45000 });
            const result = await status.jsonValue();
            if (result !== "ready") throw Error(`Lodestone preview failed: ${result}`);
            const image = await page.screenshot({ timeout: 10000 });
            return { image, camera: prepared.camera };
        } finally {
            await browser.close();
        }
    } finally {
        rendering = false;
    }
}
