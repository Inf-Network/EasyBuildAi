import { createHash, createPrivateKey, createPublicKey, generateKeyPairSync, randomUUID, sign } from "node:crypto";
import { homedir } from "node:os";
import { join } from "node:path";
import { chmod, link, mkdir, readFile, rename, rm, writeFile } from "node:fs/promises";

const root = join(homedir(), ".easybuildai");
export const digest = (value: string) => createHash("sha256").update(value).digest("hex");

export function signingInput(...fields: string[]) {
    return Buffer.from("ebai-v1." + fields.map((field) => Buffer.from(field).toString("base64url")).join("."));
}

export async function identity() {
    await mkdir(root, { recursive: true, mode: 0o700 });
    const path = join(root, "identity.pem");
    let pem: string;
    try {
        pem = await readFile(path, "utf8");
    } catch (error) {
        if (!hasCode(error, "ENOENT")) throw error;
        const key = generateKeyPairSync("ed25519").privateKey.export({ format: "pem", type: "pkcs8" });
        const tmp = join(root, randomUUID());
        await writeFile(tmp, key, { flag: "wx", mode: 0o600 });
        try {
            await link(tmp, path);
        } catch (error) {
            if (!hasCode(error, "EEXIST")) throw error;
        } finally {
            await rm(tmp, { force: true });
        }
        pem = await readFile(path, "utf8");
    }
    await chmod(path, 0o600);
    const privateKey = createPrivateKey(pem);
    const publicKey = createPublicKey(privateKey).export({ format: "der", type: "spki" }).toString("base64url");
    return {
        publicKey,
        keyId: digest(publicKey),
        proof: (...fields: string[]) => sign(null, signingInput(...fields), privateKey).toString("base64url"),
    };
}

export async function saveBinding(server: string, player: string) {
    const target = bindingPath(server);
    const temp = join(root, randomUUID());
    await writeFile(temp, player, { flag: "wx", mode: 0o600 });
    try {
        await rename(temp, target);
    } finally {
        await rm(temp, { force: true });
    }
}

export async function binding(server: string) {
    return readFile(bindingPath(server), "utf8").catch((error: unknown) => {
        if (hasCode(error, "ENOENT")) return undefined;
        throw error;
    });
}

const bindingPath = (server: string) => join(root, digest(server) + ".player");

function hasCode(error: unknown, code: string): boolean {
    return typeof error === "object" && error !== null && "code" in error && error.code === code;
}
