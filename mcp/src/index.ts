#!/usr/bin/env node
import packageInfo from "../package.json" with { type: "json" };
import { registerConstruction } from "./tools.js";
import { worldReadGuidance } from "./construction.js";
import { McpServer } from "@modelcontextprotocol/server";
import { serveStdio } from "@modelcontextprotocol/server/stdio";
import { z } from "zod/v4";
import { binding, digest, identity, saveBinding } from "./identity.js";
import { fetchServer } from "./transport.js";

const uuid = z.uuid();
const serverAddress = z.url({ protocol: /^https?$/ }).max(512);
const token = z.string().regex(/^[A-Za-z0-9_-]{32}$/);
const status = z.enum(["pending", "connected", "not_paired", "failed"]);
type Status = z.infer<typeof status>;

function base(value: string): string {
    const url = new URL(value);
    const loopbackHttp = url.protocol === "http:" && url.hostname === "127.0.0.1";
    if ((!loopbackHttp && url.protocol !== "https:") || url.username || url.password || url.search || url.hash) {
        throw new Error("Invalid server URL");
    }
    return url.href.replace(/\/+$/, "");
}

async function request(server: string, route: string, fields?: string[]): Promise<string> {
    const response = await fetchServer(server + route, {
        method: fields ? "POST" : "GET",
        body: fields?.join("\n"),
        redirect: "error",
        signal: AbortSignal.timeout(6000),
    });
    if (!response.ok || !response.body) throw new Error("Request refused");
    const reader = response.body.getReader();
    let value = "";
    try {
        for (;;) {
            const next = await reader.read();
            if (next.done) break;
            if (value.length + next.value.length > 256 || next.value.some((byte: number) => byte > 127)) {
                throw new Error("Invalid response");
            }
            value += Buffer.from(next.value).toString("ascii");
        }
        return value;
    } finally {
        await reader.cancel();
    }
}

const result = async (action: () => Promise<Status>) => {
    let state: Status;
    try {
        state = await action();
    } catch (error) {
        return { content: [{ type: "text" as const, text: error instanceof Error ? error.message : "Request failed" }],
            structuredContent: { status: "failed" as const }, isError: true };
    }
    return {
        content: [{ type: "text" as const, text: state }],
        structuredContent: { status: state },
        isError: state === "failed",
    };
};

serveStdio(() => {
    const mcp = new McpServer(
        { name: "easybuildai-builder", version: packageInfo.version },
        { instructions: worldReadGuidance },
    );
    mcp.registerTool("pair", {
        description: "Use the in-game one-time code. If pending, ask the player to confirm in Minecraft.",
        inputSchema: z.object({ server: serverAddress, code: token }),
        outputSchema: z.object({ status }),
    }, ({ server, code }) => result(async () => {
        const address = base(server);
        const id = uuid.parse(await request(address, "/v1/info"));
        const key = await identity();
        const proof = key.proof(id, address, "pair", "POST", "/v1/pair", code, digest(key.publicKey));
        const player = uuid.parse(await request(address, "/v1/pair", [code, key.publicKey, proof]));
        await saveBinding(id + "|" + address, player);
        return "pending";
    }));

    mcp.registerTool("pair_status", {
        description: "Check whether the player confirmed pairing and verify connectivity to the paired server.",
        inputSchema: z.object({ server: serverAddress }),
        outputSchema: z.object({ status }),
    }, ({ server }) => result(async () => {
        const address = base(server);
        const id = uuid.parse(await request(address, "/v1/info"));
        const player = await binding(id + "|" + address);
        if (!player) return "not_paired";
        const key = await identity();
        const nonce = token.parse(await request(address, "/v1/challenge", [player, key.keyId, "status"]));
        const route = "/v1/status";
        const proof = key.proof(id, address, player, key.keyId, "status", "POST", route, nonce);
        return status.parse(await request(address, route, [nonce, proof]));
    }));
    registerConstruction(mcp);
    return mcp;
});
