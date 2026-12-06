import { randomUUID } from "node:crypto";
import { homedir } from "node:os";
import { join } from "node:path";
import { mkdir, readFile, rename, writeFile } from "node:fs/promises";
import { binding, digest, identity } from "./identity.js";
import { subscribe } from "./preview.js";
import { fetchServer } from "./transport.js";

export const worldReadGuidance =
    'For terrain height, slopes, and foundations, call read_heightmap first. ' +
    'When exact states across layers of an existing structure are needed, call read_blocks with format: "columns".';

const root = join(homedir(), ".easybuildai", "construction");
export type Work = {
    server: string;
    serverId: string;
    player: string;
    session: string;
};
const refs = /^[a-f0-9-]{36}$/;
export async function remote(server: string, route: string, fields?: string[]) {
    const response = await fetchServer(server + route, {
        method: fields ? "POST" : "GET",
        body: fields?.join("\n"),
        redirect: "error",
        signal: AbortSignal.timeout(35000),
    });
    if (!response.body) throw Error("Empty server response");
    let data = Buffer.alloc(0);
    for await (const chunk of response.body) {
        data = Buffer.concat([data, chunk]);
        if (data.length > 4194304) throw Error("Server response too large");
    }
    if (!response.ok)
        throw Error(
            response.status === 400
                ? (() => {
                      try {
                          return (
                              JSON.parse(data.toString()).error ??
                              "Request refused"
                          );
                      } catch {
                          return "Request refused";
                      }
                  })()
                : "Request refused",
        );
    return data.toString("utf8");
}
export async function listSessions(server: string) {
    // The signed protocol always carries a UUID; discovery uses a reserved target
    // and never persists a work reference or chooses a construction session.
    const work = await target(server, "00000000-0000-0000-0000-000000000000");
    return {
        ...(await send(work, randomUUID(), JSON.stringify({ action: "list_sessions" }))),
        next: "Ask the player to select a UUID, then call use_session with mode=resume. Never choose the most recent session.",
    };
}
export async function readWork(ref: string): Promise<Work> {
    if (!refs.test(ref)) throw Error("Invalid work_ref");
    return JSON.parse(await readFile(join(root, ref + ".work"), "utf8"));
}
async function save(path: string, value: unknown) {
    await mkdir(root, { recursive: true, mode: 0o700 });
    const temporary = join(root, randomUUID() + ".tmp");
    await writeFile(temporary, JSON.stringify(value), {
        mode: 0o600,
        flag: "wx",
    });
    await rename(temporary, path);
}
async function target(server: string, session: string): Promise<Work> {
    const url = new URL(server);
    if (
        (url.protocol !== "https:" &&
            !(url.protocol === "http:" && url.hostname === "127.0.0.1")) ||
        url.username ||
        url.password ||
        url.search ||
        url.hash
    )
        throw Error("Invalid server address");
    server = url.href.replace(/\/+$/, "");
    const serverId = await remote(server, "/v1/info");
    const player = await binding(serverId + "|" + server);
    if (!player) throw Error("Not paired");
    return { server, serverId, player, session };
}
export async function useSession(server: string, session: string, resume = false) {
    const work = await target(server, session);
    const snapshot = await send(
        work,
        randomUUID(),
        JSON.stringify({ action: resume ? "resume_session" : "status" }),
    );
    const work_ref = randomUUID();
    await save(join(root, work_ref + ".work"), work);
    if (snapshot.world_preview === true) void subscribe(work).catch(() => {});
    return {
        work_ref,
        ...snapshot,
        next: "Carry work_ref on all subsequent calls. Query status for the current relative_regions before planning. Check existing plans and task progress before submitting or executing; never repeat existing work. " + worldReadGuidance,
    };
}
async function send(work: Work, request: string, raw: string) {
    const key = await identity();
    const nonce = await remote(work.server, "/v1/challenge", [
        work.player,
        key.keyId,
        "build",
    ]);
    const proof = key.proof(
        work.serverId,
        work.server,
        work.player,
        key.keyId,
        "build",
        "POST",
        "/v1/build",
        nonce,
        work.session,
        request,
        digest(raw),
    );
    return JSON.parse(
        await remote(work.server, "/v1/build", [
            nonce,
            proof,
            work.session,
            request,
            Buffer.from(raw).toString("base64url"),
        ]),
    );
}
export async function operation(
    work_ref: string,
    payload: object,
    request_id = randomUUID(),
) {
    const work = await readWork(work_ref),
        raw = JSON.stringify(payload);
    if (Buffer.byteLength(raw) > 3000000)
        throw Error(
            "Plan exceeds 3 MB payload limit; split it into smaller plans",
        );
    const action = (payload as { action?: string }).action;
    if (action === "status" || action === "session" || action === "history" || action === "read_heightmap" || action === "read_blocks")
        return { request_id, ...(await send(work, request_id, raw)) };
    // Persist writes before transmission; retries never change target or payload.
    await save(join(root, request_id + ".request"), { work_ref, work, raw });
    return transmit(work, request_id, raw);
}
async function transmit(work: Work, request_id: string, raw: string) {
    let failure: unknown;
    for (let attempt = 0; attempt < 2; attempt++) {
        try {
            return { request_id, ...(await send(work, request_id, raw)) };
        } catch (error) {
            failure = error;
        }
    }
    throw Error(
        `Request ${request_id} failed; retry with retry_request. ${failure instanceof Error ? failure.message : "Connection failed"}`,
    );
}
export async function retryRequest(work_ref: string, request_id: string) {
    if (!refs.test(request_id)) throw Error("Invalid request_id");
    const saved = JSON.parse(
        await readFile(join(root, request_id + ".request"), "utf8"),
    );
    if (saved.work_ref !== work_ref)
        throw Error("Request belongs to another work_ref");
    return transmit(saved.work, request_id, saved.raw);
}
