import { readFile, writeFile } from "node:fs/promises";
import { pathToFileURL } from "node:url";
import { createApi } from "./helpers.mjs";

const [recipePath, outputPath] = process.argv.slice(2);
const api = createApi();
const recipe = await import(pathToFileURL(recipePath).href);
const result = await (recipe.default ?? recipe.build)(api);
const structure = result instanceof api.Structure ? result : result?.structure;
if (!(structure instanceof api.Structure))
    throw Error("Recipe must return a Lodestone Structure");
const size = structure.getSize();
if (
    size.length !== 3 ||
    !size.every((n) => Number.isSafeInteger(n) && n > 0 && n <= 256) ||
    size.reduce((a, b) => a * b, 1) > 1000000
)
    throw Error("Structure size exceeds limits");
if (structure.getBlocks().length > 32768) throw Error("Too many blocks");
structure.updateBlockStates();
const blocks = structure.getBlocks().map((block) => {
    const [x, y, z] = block.pos;
    if (
        ![x, y, z].every(Number.isSafeInteger) ||
        !structure.isInside(block.pos)
    )
        throw Error("Block outside structure");
    const state = block.state.toString();
    if (!state.startsWith("minecraft:"))
        throw Error("Only vanilla blocks supported");
    if (block.nbt != null && !(block.nbt instanceof api.NbtCompound))
        throw Error("Block entity NBT must be an NbtCompound");
    return { x, y, z, state, ...(block.nbt ? { nbt: block.nbt.toString() } : {}) };
});
await writeFile(outputPath, JSON.stringify({ version: 1, size, blocks }));
