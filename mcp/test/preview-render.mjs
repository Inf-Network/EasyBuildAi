import assert from "node:assert/strict";
import { test } from "node:test";
import { renderScene, renderWorld } from "../dist/preview-render.js";

function snapshot() {
    const indices = new Uint16Array(4096);
    indices[15] = 1;
    indices[31] = 2;
    return {
        origin: [0, 64, 0],
        regions: [[-1, 64, 0, 0, 64, 1]],
        sections: new Map([["-16,64,0", {
            palette: ["", "minecraft:oak_planks", "minecraft:oak_stairs[facing=east,half=top,shape=straight,waterlogged=false]"],
            indices,
        }]]),
        refreshing: new Set(),
    };
}

test("Lodestone scene preserves states, rebases the camera, and applies temporary edits", () => {
    const view = snapshot();
    const camera = { position: [1, 2, 3], target: [-1, 0, 0], fov: 60 };
    const result = renderScene(view, camera, [
        { x: -1, y: 0, z: 0, state: "minecraft:air" },
        { x: 0, y: 0, z: 0, state: "minecraft:glass" },
    ]);
    assert.deepEqual(result.camera, camera);
    assert.deepEqual(result.scene.camera, { position: [2, 2, 3], target: [0, 0, 0], fov: 60 });
    assert.deepEqual(result.scene.blocks, [[view.sections.get("-16,64,0").palette[2], [1]], ["minecraft:glass", [2]]]);
    assert.equal(view.sections.get("-16,64,0").indices[15], 1);
    assert.throws(() => renderScene(view, camera, [{ x: 1, y: 0, z: 0, state: "minecraft:stone" }]), /outside approved regions/);
    view.refreshing.add("-16,64,0");
    assert.deepEqual(renderScene(view).scene.blocks, []);
});

test("headless Lodestone produces a PNG and renders simulated material changes", {
    skip: process.env.EBAI_TEST_PREVIEW_CHROME !== "1",
}, async () => {
    const view = snapshot();
    const { image } = await renderWorld(view);
    assert.equal(image.subarray(0, 8).toString("hex"), "89504e470d0a1a0a");
    assert.equal(image.readUInt32BE(16), 384);
    assert.equal(image.readUInt32BE(20), 288);
    const edited = await renderWorld(view, undefined, [{ x: -1, y: 0, z: 0, state: "minecraft:dark_oak_planks" }]);
    assert.notDeepEqual(edited.image, image);
});
