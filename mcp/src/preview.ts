import { randomUUID } from "node:crypto";
import { zstdDecompressSync } from "node:zlib";
import { readWork, remote, type Work } from "./construction.js";
import { digest, identity } from "./identity.js";
import { WebSocket } from "undici";
import { transport } from "./transport.js";

export type Position = [number, number, number];
type Region = [...Position, ...Position];
type Section = { palette: string[]; indices: Uint16Array };
export type View = {
    origin: Position; regions: Region[]; total: number; sequence: number; bytes: number; received: number;
    sections: Map<string, Section>;
    refreshing: Set<string>;
};
type PreviewSocket = InstanceType<typeof WebSocket>;
type Subscription = { socket: PreviewSocket; view: View };
const subscriptions = new Map<string, Promise<Subscription>>();
const refreshes = new Map<string, Promise<Subscription>>();
const scope = (work: Work) => `${work.server}|${work.serverId}|${work.player}|${work.session}`;

export function ingest(view: View, compressed: ArrayBuffer) {
    if (compressed.byteLength > 65536) throw Error("Preview frame too large");
    const data = zstdDecompressSync(new Uint8Array(compressed), { maxOutputLength: 1_100_000 });
    const sequence = data.readInt32BE(0);
    if (sequence !== view.sequence + 1) throw Error("Preview stream out of sequence");
    const coordinates = [4, 8, 12].map(i => data.readInt32BE(i));
    if (coordinates.some(n => n % 16 !== 0)) throw Error("Invalid preview section");
    const key = coordinates.join(",");
    if (!view.sections.has(key) && view.sections.size >= view.total) throw Error("Too many preview sections");
    const delta = data.readUInt8(16);
    if (delta > 1) throw Error("Invalid preview frame kind");
    const previous = view.sections.get(key);
    if (delta && !previous) throw Error("Preview delta has no initial section");
    const count = data.readUInt16BE(17);
    if (count > 4096) throw Error("Invalid preview palette");
    const palette = [""];
    let offset = 19;
    for (let i = 0; i < count; i++) {
        const length = data.readUInt16BE(offset);
        if (length < 1 || length > 256 || offset + length + 2 > data.length) throw Error("Invalid preview state");
        palette.push(data.toString("utf8", offset + 2, offset + length + 2));
        offset += length + 2;
    }
    if (offset + 8192 !== data.length) throw Error("Invalid preview indices");
    let indices = new Uint16Array(4096);
    for (let i = 0; i < indices.length; i++) {
        const index = data.readUInt16BE(offset + 2 * i);
        if (index > count) throw Error("Invalid preview index");
        indices[i] = index;
    }
    // Budget variable-sized palettes as well as the fixed section arrays.
    if (delta && previous) {
        const merged = new Map<string, number>([["", 0]]);
        const combined = indices.map((index, i) => {
            const state = index ? palette[index] : previous.palette[previous.indices[i]];
            if (!merged.has(state)) merged.set(state, merged.size);
            return merged.get(state)!;
        });
        indices = combined;
        palette.splice(0, palette.length, ...merged.keys());
    }
    const size = (s: Section) => 8192 + s.palette.reduce((n, state) => n + 64 + 2 * state.length, 0);
    view.bytes += size({ palette, indices }) - (previous ? size(previous) : 0);
    if (view.bytes > 96 * 1024 * 1024) throw Error("Preview cache limit reached");
    view.sections.set(key, { palette, indices });
    if (!delta) view.refreshing.delete(key);
    view.sequence = sequence;
}

function applyCoverage(view: View | undefined, message: string): View {
    const { sections: total, origin, regions } = JSON.parse(message);
    const vector = (v: unknown, length: number) => Array.isArray(v) && v.length === length && v.every(Number.isSafeInteger);
    if (!Number.isSafeInteger(total) || total < 1 || total > 8192 || !vector(origin, 3) ||
        !Array.isArray(regions) || regions.length < 1 || regions.length > 32 || !regions.every(r => vector(r, 6))) {
        throw Error("Invalid preview coverage");
    }
    if (!view) return { origin, regions, total, sequence: 0, bytes: 0, received: 0, sections: new Map(), refreshing: new Set() };
    if (total < view.total || !view.origin.every((value, axis) => value === origin[axis]) ||
        !view.regions.every((old, i) => regions[i] && old.every((value, axis) => value === regions[i][axis]))) {
        throw Error("Invalid preview expansion");
    }
    const additions: Region[] = regions.slice(view.regions.length);
    for (const key of view.sections.keys()) {
        const coordinates = key.split(",").map(Number);
        if (additions.some(region => coordinates.every((value, axis) =>
            value <= region[axis + 3] && value + 15 >= region[axis]))) view.refreshing.add(key);
    }
    view.regions = regions;
    view.total = total;
    return view;
}

export async function subscribe(work: Work) {
    return refreshes.get(scope(work)) ?? startSubscription(work);
}

async function startSubscription(work: Work) {
    const id = scope(work);
    const existing = subscriptions.get(id);
    if (existing) return existing;
    if (subscriptions.size >= 2) throw Error("Close an existing preview before subscribing to another session");
    const pending = open(work, () => { if (subscriptions.get(id) === pending) subscriptions.delete(id); });
    subscriptions.set(id, pending);
    try { return await pending; }
    catch (error) {
        if (subscriptions.get(id) === pending) subscriptions.delete(id);
        throw error;
    }
}

async function open(work: Work, onClose: () => void) {
    const key = await identity();
    const nonce = await remote(work.server, "/v1/challenge", [work.player, key.keyId, "preview"]);
    const request = randomUUID();
    const proof = key.proof(work.serverId, work.server, work.player, key.keyId, "preview", "GET", "/v1/preview", nonce,
        work.session, request, digest(""));
    const url = new URL(work.server + "/v1/preview");
    url.protocol = url.protocol === "https:" ? "wss:" : "ws:";
    const socket = new WebSocket(url, { dispatcher: transport });
    socket.binaryType = "arraybuffer";
    return new Promise<Subscription>((resolve, reject) => {
        let view: View | undefined;
        const deadline = setTimeout(() => {
            reject(Error("Preview subscription timed out"));
            socket.close();
        }, 6000);
        socket.addEventListener("open", () => socket.send([nonce, proof, work.session, request].join("\n")));
        socket.addEventListener("error", event => {
            clearTimeout(deadline);
            view?.sections.clear();
            onClose();
            reject(event.error ?? Error(event.message || "Preview connection failed"));
        });
        socket.addEventListener("close", () => {
            clearTimeout(deadline);
            view?.sections.clear();
            onClose();
            reject(Error("Preview unavailable or authorization denied"));
        });
        socket.addEventListener("message", event => {
            try {
                if (typeof event.data === "string") {
                    const first = !view;
                    view = applyCoverage(view, event.data);
                    if (first) {
                        clearTimeout(deadline);
                        resolve({ socket, view });
                    }
                } else if (view && event.data instanceof ArrayBuffer) {
                    ingest(view, event.data);
                    view.received += event.data.byteLength;
                }
                else throw Error("Invalid preview message");
            } catch (error) {
                reject(error);
                socket.close(1000);
            }
        });
    });
}

export async function previewFor(ref: string) {
    return subscribe(await readWork(ref));
}

export async function stopPreview(ref: string) {
    const id = scope(await readWork(ref));
    const current = refreshes.get(id) ?? subscriptions.get(id);
    if (current) await closeSubscription((await current).socket);
}

async function closeSubscription(socket: PreviewSocket) {
    if (socket.readyState === WebSocket.CLOSED) return;
    await new Promise<void>((resolve, reject) => {
        const deadline = setTimeout(() => {
            socket.removeEventListener("close", closed);
            reject(Error("Preview connection did not close in time"));
        }, 6000);
        function closed() { clearTimeout(deadline); resolve(); }
        socket.addEventListener("close", closed, { once: true });
        socket.close();
    });
}

export async function refreshPreview(ref: string) {
    const work = await readWork(ref);
    const id = scope(work);
    const refresh = refreshes.get(id);
    if (refresh) return refresh;
    const current = subscriptions.get(id);
    const pending = (async () => {
        const previous = await current?.catch(() => undefined);
        if (previous) await closeSubscription(previous.socket);
        return startSubscription(work);
    })();
    refreshes.set(id, pending);
    try { return await pending; }
    finally { refreshes.delete(id); }
}
