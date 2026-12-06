import { execFile } from "node:child_process";
import {
    access,
    mkdtemp,
    readFile,
    rm,
    writeFile,
    realpath,
    stat,
} from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { z } from "zod/v4";

export const sessionCoordinate = z.int().min(-2147483648).max(2147483647);
export const voxelSchema = z.strictObject({
    x: sessionCoordinate,
    y: sessionCoordinate,
    z: sessionCoordinate,
    state: z.string().min(1).max(512).startsWith("minecraft:"),
    nbt: z.string().min(1).refine(value => Buffer.byteLength(value) <= 16384, "Block entity NBT exceeds 16384 bytes").optional(),
});
export const planSchema = z.strictObject({
    version: z.literal(1),
    blocks: z.array(voxelSchema).min(1).max(32768),
});
export type BlockPlan = z.infer<typeof planSchema>;
const generatedSchema = planSchema.extend({
    size: z.tuple([
        z.int().positive().max(256),
        z.int().positive().max(256),
        z.int().positive().max(256),
    ]),
});
const root = resolve(dirname(fileURLToPath(import.meta.url)), "..");

/** OS sandbox plus a separate Node permission process; no home, network, credentials or signer. */
export async function generate(recipe: string) {
    if (Buffer.byteLength(recipe) > 262144) throw Error("Recipe too large");
    const temp = await realpath(
        await mkdtemp(join(tmpdir(), "easybuildai-recipe-")),
    );
    try {
        const input = join(temp, "recipe.mjs"),
            output = join(temp, "plan.json");
        await writeFile(input, recipe, { mode: 0o600 });
        const runner = join(root, "recipe", "worker.mjs");
        const modules = join(root, "node_modules");
        const executable = await realpath(process.execPath);
        const read = [join(root, "recipe"), modules, temp, dirname(executable)];
        const nodeArgs = [
            "--max-old-space-size=128",
            "--permission",
            ...read.map((p) => `--allow-fs-read=${p}`),
            `--allow-fs-write=${temp}`,
            runner,
            input,
            output,
        ];
        let command: string, args: string[];
        if (process.platform === "darwin") {
            command = "/usr/bin/sandbox-exec";
            const quote = (s: string) => JSON.stringify(s);
            const readable = read.map((p) => `(subpath ${quote(p)})`).join(" ");
            const profile = `(version 1)(allow default)(deny network*)(deny file-read-data (require-all (require-any (subpath "/Users") (subpath "/private/var/folders") (subpath "/private/tmp")) (require-not (require-any ${readable}))))(deny file-write* (require-not (require-any (subpath ${quote(temp)}) (literal "/dev/null"))))(deny process-fork)`;
            args = ["-p", profile, executable, ...nodeArgs];
        } else if (process.platform === "linux") {
            command = "/usr/bin/bwrap";
            await access(command);
            args = [
                "--unshare-all",
                "--new-session",
                "--die-with-parent",
                "--proc",
                "/proc",
                "--dev",
                "/dev",
                "--tmpfs",
                "/tmp",
            ];
            for (const p of [
                "/usr",
                "/lib",
                "/lib64",
                ...read.filter((p) => p !== temp),
            ]) {
                try {
                    await access(p);
                    args.push("--ro-bind", p, p);
                } catch {
                    /* Optional platform library directory. */
                }
            }
            args.push("--bind", temp, temp, executable, ...nodeArgs);
        } else
            throw Error(
                "Recipe requires macOS sandbox-exec or Linux bubblewrap; no unsafe fallback",
            );
        await new Promise<void>((resolvePromise, reject) =>
            execFile(
                command,
                args,
                {
                    cwd: temp,
                    env: { PATH: "/usr/bin:/bin", TMPDIR: temp },
                    timeout: 10000,
                    maxBuffer: 1048576,
                    killSignal: "SIGKILL",
                },
                (error) =>
                    error
                        ? reject(
                              Error(
                                  `Recipe sandbox failed: ${error.killed ? "timeout" : "invalid recipe or denied capability"}`,
                              ),
                          )
                        : resolvePromise(),
            ),
        );
        if ((await stat(output)).size > 4194304)
            throw Error("Generated plan too large");
        const text = await readFile(output, "utf8");
        if (Buffer.byteLength(text) > 4194304)
            throw Error("Generated plan too large");
        const result = generatedSchema.parse(JSON.parse(text));
        if (result.size.reduce((a, b) => a * b, 1) > 1000000)
            throw Error("Structure too large");
        const keys = new Set<string>();
        for (const b of result.blocks) {
            if (
                b.x < 0 || b.y < 0 || b.z < 0 ||
                b.x >= result.size[0] ||
                b.y >= result.size[1] ||
                b.z >= result.size[2]
            )
                throw Error("Generated coordinate outside structure");
            const key = `${b.x},${b.y},${b.z}`;
            if (keys.has(key)) throw Error("Duplicate coordinate");
            keys.add(key);
        }
        return result;
    } finally {
        await rm(temp, { recursive: true, force: true });
    }
}
