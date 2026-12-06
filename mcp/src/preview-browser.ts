/// <reference lib="dom" />
import { BlockState, Structure, ThreeStructureRenderer, loadDefaultPackResources } from "@mattzh72/lodestone";
import type { renderScene } from "./preview-render.js";

try {
    const { resources } = await loadDefaultPackResources({ baseUrl: new URL("/pack/", location.href) });
    const { size, blocks, camera } = await (await fetch("/scene")).json() as ReturnType<typeof renderScene>["scene"];
    const structure = new Structure(size);
    const yz = size[1] * size[2];
    for (const [raw, indices] of blocks) {
        const state = BlockState.parse(raw);
        for (const i of indices) {
            structure.addBlock([Math.floor(i / yz), Math.floor(i / size[2]) % size[1], i % size[2]],
                state.getName(), state.getProperties());
        }
    }
    const canvas = document.querySelector("canvas")!;
    const renderer = new ThreeStructureRenderer(canvas, structure, resources, {
        preserveDrawingBuffer: true,
        sunlight: { postProcess: { enabled: false } },
    });
    const [dx, dy, dz] = camera.target.map((n, i) => n - camera.position[i]);
    renderer.setViewport(0, 0, canvas.width, canvas.height);
    renderer.setCamera({ ...camera, up: Math.hypot(dx, dz) < Math.abs(dy) * .001 ? [0, 0, 1] : [0, 1, 0] });
    renderer.drawStructure();
    document.body.dataset.renderStatus = "ready";
} catch (error) {
    document.body.dataset.renderStatus = error instanceof Error ? error.message : String(error);
}
