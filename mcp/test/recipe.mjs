import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { generate } from "../dist/recipe.js";
import { exportBuild } from "../dist/export.js";
import { NbtFile, Structure } from "@mattzh72/lodestone";

const recipe = `export default api=>{
 const s=api.createStructure([5,2,3]);
 for(let x=0;x<3;x++){api.setBlock(s,[x,0,1],'minecraft:stone');api.setBlock(s,[4-x,0,1],'minecraft:stone');}
 api.setBlock(s,[2,1,1],'minecraft:oak_log[axis=x]');
 return {structure:s,metadata:{name:'test'}};
}`;
test("recipe loops and symmetry produce sparse relative block plan; exports preserve palette and coordinates", async () => {
    const plan = await generate(recipe);
    assert.deepEqual(plan.size, [5, 2, 3]);
    assert.equal(plan.blocks.length, 6);
    assert(
        plan.blocks.some(
            (b) =>
                b.state === "minecraft:oak_log[axis=x]" &&
                b.x === 2 &&
                b.y === 1,
        ),
    );
    for (const format of ["nbt", "schem"]) {
        const result = await exportBuild(plan, format, "test");
        try {
            const file = NbtFile.read(await readFile(result.path));
            if (format === "nbt") {
                const s = Structure.fromNbt(file.root);
                assert.equal(s.getBlocks().length, 6);
                assert.deepEqual(s.getSize(), plan.size);
                assert.equal(
                    s.getBlock([2, 1, 1]).state.toString(),
                    "minecraft:oak_log[axis=x]",
                );
            } else {
                const s = file.root.getCompound("Schematic");
                assert.equal(s.getNumber("Version"), 3);
                assert.equal(s.getNumber("DataVersion"), 4671);
                assert.equal(s.getNumber("Width"), 5);
                const blocks = s.getCompound("Blocks");
                const palette = blocks.getCompound("Palette");
                const data = blocks
                    .get("Data")
                    .toSimplifiedJson()
                    .map((b) => (b + 256) % 256);
                assert.equal(data.length, 30);
                assert.equal(
                    data[(1 * 3 + 1) * 5 + 2],
                    palette.getNumber("minecraft:oak_log[axis=x]"),
                );
            }
        } finally {
            await rm(result.path, { force: true });
        }
    }
});
test("recipe cannot access a private file, signer, network, or child process", async () => {
    const temp = await mkdtemp(join(tmpdir(), "ebai-secret-"));
    const secret = join(temp, "secret");
    await writeFile(secret, "private-test-content");
    const cases = [
        `import fs from 'node:fs'; export default api=>{fs.readFileSync(${JSON.stringify(secret)});return api.createStructure([1,1,1]);}`,
        `import fs from 'node:fs'; export default api=>{fs.readFileSync(${JSON.stringify(new URL("../dist/identity.js", import.meta.url).pathname)});return api.createStructure([1,1,1]);}`,
        `export default async api=>{await fetch('https://example.com');return api.createStructure([1,1,1]);}`,
        `import{execSync}from'node:child_process';export default api=>{execSync('echo forbidden');return api.createStructure([1,1,1]);}`,
    ];
    try {
        for (const source of cases) await assert.rejects(generate(source));
    } finally {
        await rm(temp, { recursive: true, force: true });
    }
});
test("typed block entity NBT survives recipe generation and both exports", async () => {
    const plan = await generate(`export default api => {
        const s = api.createStructure([2,1,1]);
        const nbt = api.createBlockNbt({id:"minecraft:chest",Items:[{Slot:new api.NbtByte(0),id:"minecraft:stone",count:3}]});
        api.setBlock(s,[1,0,0],"minecraft:chest",undefined,nbt);
        return s;
    }`);
    assert.match(plan.blocks[0].nbt, /"minecraft:stone"/);
    for (const format of ["nbt", "schem"]) {
        const result = await exportBuild(plan, format, "tile");
        try {
            const file = NbtFile.read(await readFile(result.path));
            const entity = format === "nbt"
                ? Structure.fromNbt(file.root).getBlock([1, 0, 0]).nbt
                : file.root.getCompound("Schematic").getCompound("Blocks").getList("BlockEntities").getCompound(0).getCompound("Data");
            assert.equal(entity.getList("Items").getCompound(0).getNumber("count"), 3);
        } finally {
            await rm(result.path, { force: true });
        }
    }
});
test("recipe outside bounds and infinite loop are rejected", async () => {
    await assert.rejects(
        generate(
            `export default api=>{const s=api.createStructure([1,1,1]);api.setBlock(s,[1,0,0],'minecraft:stone');return s;}`,
        ),
    );
    await assert.rejects(
        generate(`export default api=>{while(true){};}`),
        /timeout/,
    );
});
