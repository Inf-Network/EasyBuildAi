import {
    Structure,
    NbtFile,
    NbtCompound,
    NbtInt,
    NbtShort,
    NbtByteArray,
    NbtIntArray,
    NbtList,
    NbtString,
    NbtTag,
    BlockState,
} from "@mattzh72/lodestone";
import { homedir } from "node:os";
import { join } from "node:path";
import { mkdir, writeFile } from "node:fs/promises";
import { randomUUID } from "node:crypto";
import type { BlockPlan } from "./recipe.js";

function entityTag(snbt: string): NbtCompound {
    const tag = NbtTag.fromString(snbt);
    if (!(tag instanceof NbtCompound) || !/^minecraft:[a-z0-9_]+$/.test(tag.getString("id")))
        throw Error('Block entity export requires a vanilla id in its NBT (for example "minecraft:chest")');
    for (const key of ["x", "y", "z"]) tag.delete(key);
    return tag;
}

export async function exportBuild(
    plan: BlockPlan & { size: [number, number, number] },
    format: "nbt" | "schem",
    name: string,
) {
    if (!/^[a-zA-Z0-9_-]{1,64}$/.test(name)) throw Error("Invalid export name");
    const [width, height, length] = plan.size;
    let bytes: Uint8Array;
    if (format === "nbt") {
        const structure = new Structure(plan.size);
        for (const b of plan.blocks) {
            const state = BlockState.parse(b.state);
            structure.addBlock(
                [b.x, b.y, b.z],
                state.getName(),
                state.getProperties(),
                b.nbt ? entityTag(b.nbt) : undefined,
            );
        }
        bytes = structure.writeNbt({ dataVersion: 4671, compression: "gzip" });
    } else {
        // Sponge v3: x is fastest, then z, then y. Unspecified cells export as air.
        const palette = new Map<string, number>([["minecraft:air", 0]]);
        for (const b of plan.blocks)
            if (!palette.has(b.state)) palette.set(b.state, palette.size);
        const cells = new Uint32Array(width * height * length);
        for (const b of plan.blocks)
            cells[(b.y * length + b.z) * width + b.x] = palette.get(b.state)!;
        const data: number[] = [];
        for (let value of cells) {
            do {
                const next = value & 127;
                value >>>= 7;
                data.push(next | (value ? 128 : 0));
            } while (value);
        }
        const file = NbtFile.create({ compression: "gzip" });
        const schematic = new NbtCompound(),
            blocks = new NbtCompound(),
            pal = new NbtCompound();
        for (const [state, index] of palette) pal.set(state, new NbtInt(index));
        blocks.set("Palette", pal);
        blocks.set("Data", new NbtByteArray(data));
        const entities = plan.blocks.flatMap(b => {
            if (!b.nbt) return [];
            const data = entityTag(b.nbt);
            const id = data.getString("id");
            data.delete("id");
            return [new NbtCompound()
                .set("Id", new NbtString(id))
                .set("Pos", new NbtIntArray([b.x, b.y, b.z]))
                .set("Data", data)];
        });
        if (entities.length) blocks.set("BlockEntities", new NbtList(entities));
        schematic.set("Version", new NbtInt(3));
        schematic.set("DataVersion", new NbtInt(4671));
        schematic.set("Width", new NbtShort(width));
        schematic.set("Height", new NbtShort(height));
        schematic.set("Length", new NbtShort(length));
        schematic.set("Offset", new NbtIntArray([0, 0, 0]));
        schematic.set("Blocks", blocks);
        file.root.set("Schematic", schematic);
        bytes = file.write();
    }
    const directory = join(homedir(), ".easybuildai", "exports");
    await mkdir(directory, { recursive: true, mode: 0o700 });
    const path = join(directory, `${name}-${randomUUID()}.${format}`);
    await writeFile(path, bytes, { mode: 0o600, flag: "wx" });
    return { path, format, blocks: plan.blocks.length, size: plan.size };
}
