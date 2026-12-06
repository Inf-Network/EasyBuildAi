import { createHash, randomUUID } from "node:crypto";
import { link, mkdir, readFile, rm, writeFile } from "node:fs/promises";
import { homedir } from "node:os";
import { join } from "node:path";
import { isIP } from "node:net";
import { TLSSocket } from "node:tls";
import { Agent, buildConnector, fetch } from "undici";

const directory = join(homedir(), ".easybuildai", "tls-pins");
const hash = (value: string | Buffer) => createHash("sha256").update(value).digest("hex");

async function verify(socket: TLSSocket, hostname: string, port: string) {
    const host = hostname.replace(/^\[|\]$/g, "").toLowerCase();
    const endpoint = `${host}:${port || "443"}`;
    const target = join(directory, hash(endpoint));
    const cert = socket.getPeerX509Certificate();
    if (!cert || !(isIP(host) ? cert.checkIP(host) : cert.checkHost(host))) {
        throw Error(`TLS certificate does not match ${endpoint}`);
    }
    const now = Date.now();
    if (now < Date.parse(cert.validFrom) || now >= Date.parse(cert.validTo)) {
        throw Error(`TLS certificate is outside its validity period for ${endpoint}`);
    }
    const pin = hash(cert.publicKey.export({ type: "spki", format: "der" }));
    async function savedPin() {
        try { return await readFile(target, "utf8"); }
        catch (error) {
            if ((error as NodeJS.ErrnoException).code !== "ENOENT") throw error;
            return undefined;
        }
    }
    const saved = await savedPin();
    const selfSigned = cert.issuer === cert.subject && cert.verify(cert.publicKey);
    if (!socket.authorized && (!selfSigned || String(socket.authorizationError) !== "DEPTH_ZERO_SELF_SIGNED_CERT")) {
        throw Error(`Untrusted TLS certificate chain for ${endpoint}`);
    }
    if (saved !== undefined) {
        if (saved !== pin) throw Error(`TLS public key changed for ${endpoint}. Verify the server identity before removing ${target}`);
        return;
    }
    if (!selfSigned) return;
    await mkdir(directory, { recursive: true, mode: 0o700 });
    const temporary = join(directory, randomUUID());
    await writeFile(temporary, pin, { flag: "wx", mode: 0o600 });
    try {
        try { await link(temporary, target); }
        catch (error) {
            if ((error as NodeJS.ErrnoException).code !== "EEXIST") throw error;
            if (await savedPin() !== pin) throw Error(`TLS public key changed for ${endpoint}`);
        }
    } finally {
        await rm(temporary, { force: true });
    }
}

// Undici receives the socket only after verification, before any HTTP body or WSS upgrade is sent.
// Avoid TLS session resumption so every new connection presents its certificate.
const connect = buildConnector({ rejectUnauthorized: false, maxCachedSessions: 0, timeout: 5000 });
export const transport = new Agent({ connect(options, callback) {
    connect(options, (error, socket) => {
        if (error) return callback(error, null);
        if (!(socket instanceof TLSSocket)) return callback(null, socket);
        const onError = () => {};
        socket.on("error", onError);
        void verify(socket, options.hostname, options.port).then(() => {
            socket.off("error", onError);
            if (socket.destroyed) callback(Error("TLS connection closed during verification"), null);
            else callback(null, socket);
        }, failure => {
            socket.destroy();
            callback(failure instanceof Error ? failure : Error("TLS verification failed"), null);
        });
    });
} });

export async function fetchServer(url: string, options: Parameters<typeof fetch>[1]) {
    try { return await fetch(url, { ...options, dispatcher: transport, redirect: "error" }); }
    catch (error) {
        if (error instanceof Error && error.cause instanceof Error) throw error.cause;
        throw error;
    }
}
