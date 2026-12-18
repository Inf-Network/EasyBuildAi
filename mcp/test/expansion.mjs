import assert from "node:assert/strict";
import { test } from "node:test";
import { createServer } from "node:http";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { randomUUID } from "node:crypto";
import { execFile, spawn } from "node:child_process";
import { promisify } from "node:util";
import { createInterface } from "node:readline";
import { fileURLToPath } from "node:url";

test("MCP expansion validates arguments and retains the request after response loss and restart", async () => {
    const home = await mkdtemp(join(tmpdir(), "ebai-expansion-"));
    const serverId = randomUUID(), player = randomUUID(), session = randomUUID();
    const receipts = new Map();
    const calls = [];
    let enabled = false, drop = true, maxX = 9, mcp;
    const snapshot = () => ({ ai_expansion_enabled: enabled, session: { id: session },
        world_origin: [100, 70, 100], relative_bounds: { min: [0, 0, 0], max: [maxX, 9, 9] } });
    const server = createServer(async (req, res) => {
        let body = "";
        for await (const chunk of req) body += chunk;
        if (req.url === "/v1/info") return res.end(serverId);
        if (req.url === "/v1/challenge") return res.end("A".repeat(32));
        const fields = body.split("\n");
        const payload = JSON.parse(Buffer.from(fields[4], "base64url").toString());
        if (payload.action !== "expand") return res.end(JSON.stringify(snapshot()));
        calls.push({ target: fields[2], request: fields[3], payload });
        if (!enabled) {
            res.writeHead(400);
            return res.end(JSON.stringify({ error: "请在游戏内执行 /ebai ai-expand 开启。" }));
        }
        if (!receipts.has(fields[3])) {
            maxX += payload.blocks;
            receipts.set(fields[3], snapshot());
        }
        if (drop) { drop = false; return res.destroy(); }
        res.end(JSON.stringify(receipts.get(fields[3])));
    });
    await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
    const address = `http://127.0.0.1:${server.address().port}`;
    const env = { ...process.env, HOME: home };
    async function start() {
        mcp = spawn(process.execPath, [fileURLToPath(new URL("../dist/index.js", import.meta.url))],
            { env, stdio: ["pipe", "pipe", "inherit"] });
        const pending = new Map();
        createInterface({ input: mcp.stdout }).on("line", line => {
            const response = JSON.parse(line);
            const resolve = pending.get(response.id);
            if (resolve) { pending.delete(response.id); resolve(response); }
        });
        let id = 0;
        async function rpc(method, params) {
            const requestId = ++id;
            const response = await new Promise((resolve, reject) => {
                const timer = setTimeout(() => { pending.delete(requestId); reject(Error("MCP timeout")); }, 15000);
                pending.set(requestId, response => { clearTimeout(timer); resolve(response); });
                mcp.stdin.write(JSON.stringify({ jsonrpc: "2.0", id: requestId, method, params }) + "\n");
            });
            assert.equal(response.error, undefined);
            return response.result;
        }
        await rpc("initialize", { protocolVersion: "2025-11-25", capabilities: {}, clientInfo: { name: "expansion-test", version: "1" } });
        mcp.stdin.write('{"jsonrpc":"2.0","method":"notifications/initialized"}\n');
        return (name, args) => rpc("tools/call", { name, arguments: args });
    }
    async function stop() {
        if (!mcp || mcp.exitCode !== null) return;
        await new Promise(resolve => {
            const timer = setTimeout(() => mcp.kill("SIGKILL"), 3000);
            mcp.once("exit", () => { clearTimeout(timer); resolve(); });
            mcp.stdin.end();
        });
    }
    try {
        await promisify(execFile)(process.execPath, ["--input-type=module", "-e",
            `import {identity,saveBinding} from ${JSON.stringify(new URL("../dist/identity.js", import.meta.url).href)};
            await identity(); await saveBinding(${JSON.stringify(serverId + "|" + address)}, ${JSON.stringify(player)});`], { env });
        let tool = await start();
        const bound = await tool("use_session", { server: address, uuid: session });
        const { work_ref } = bound.structuredContent;
        assert.equal(bound.structuredContent.ai_expansion_enabled, false);
        const refused = await tool("expand", { work_ref, direction: "east", blocks: 5 });
        assert.equal(refused.isError, true);
        assert.match(refused.content[0].text, /\/ebai ai-expand/);
        const validCalls = calls.length;
        for (const args of [{ direction: "diagonal", blocks: 1 }, { direction: "east", blocks: 0 },
            { direction: "east", blocks: 1.5 }, { direction: "east", blocks: 60_000_001 }]) {
            assert.equal((await tool("expand", { work_ref, ...args })).isError, true);
        }
        assert.equal(calls.length, validCalls);
        enabled = true;
        const expanded = await tool("expand", { work_ref, direction: "east", blocks: 5 });
        assert.notEqual(expanded.isError, true);
        assert.deepEqual(expanded.structuredContent.relative_bounds.max, [14, 9, 9]);
        assert.deepEqual(expanded.structuredContent.world_origin, [100, 70, 100]);
        const request = expanded.structuredContent.request_id;
        assert(calls.filter(call => call.request === request).length >= 2);
        assert.equal(receipts.size, 1);
        await stop();
        tool = await start();
        const replay = await tool("retry_request", { work_ref, request_id: request });
        assert.deepEqual(replay.structuredContent, expanded.structuredContent);
        assert.equal(maxX, 14);
        assert(calls.every(call => call.target === session));
    } finally {
        await stop();
        server.closeAllConnections();
        await new Promise(resolve => server.close(resolve));
        await rm(home, { recursive: true, force: true });
    }
});
