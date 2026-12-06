import assert from "node:assert/strict";
import { spawn, execFileSync } from "node:child_process";
import { createPrivateKey, createPublicKey, randomUUID, sign } from "node:crypto";
import { once } from "node:events";
import { mkdtemp, readFile, rm } from "node:fs/promises";
import { request as http } from "node:http";
import { createServer } from "node:https";
import { createServer as tcp } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createInterface } from "node:readline";
import { fileURLToPath } from "node:url";
import { digest, signingInput } from "../dist/identity.js";

const [jar, spigot] = process.argv.slice(2);
assert(jar && spigot, "pass plugin jar and Spigot API classpath");
const temp = await mkdtemp(join(tmpdir(), "ebai-p1-"));
const children = [];
const proxies = [];

function lines(child) {
    const list = createInterface({ input: child.stdout })[Symbol.asyncIterator]();
    return async (input) => {
        if (input !== undefined) child.stdin.write(input + "\n");
        const entry = await list.next();
        assert(!entry.done, "process exited early");
        return entry.value;
    };
}

async function listen(server) {
    server.listen(0, "127.0.0.1");
    await once(server, "listening");
    return server.address().port;
}

try {
    const cert = join(temp, "cert.pem");
    const key = join(temp, "tls.pem");
    execFileSync("openssl", [
        "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
        "-subj", "/CN=localhost", "-addext", "subjectAltName=IP:127.0.0.1", "-keyout", key, "-out", cert,
    ], { stdio: "ignore" });
    const tls = { cert: await readFile(cert), key: await readFile(key) };
    async function backend(loopback = false) {
        const reservation = tcp();
        const port = await listen(reservation);
        await new Promise((resolve) => reservation.close(resolve));
        const proxy = createServer(tls, (req, res) => {
            const downstream = http({ hostname: "127.0.0.1", port, path: req.url, method: req.method,
                headers: req.headers }, (upstream) => {
                res.writeHead(upstream.statusCode, upstream.headers);
                upstream.pipe(res);
            });
            downstream.on("error", () => res.destroy());
            req.pipe(downstream);
        });
        proxies.push(proxy);
        const address = loopback ? "http://127.0.0.1:" + port : "https://127.0.0.1:" + await listen(proxy);
        const id = randomUUID();
        const location = await mkdtemp(join(temp, "server-"));
        const java = process.env.JAVA_HOME ? join(process.env.JAVA_HOME, "bin/java") : "java";
        const child = spawn(java, ["-cp", [jar, spigot].join(process.platform === "win32" ? ";" : ":"),
            fileURLToPath(new URL("PairingHarness.java", import.meta.url)),
            String(port), address, location, id], { stdio: ["pipe", "pipe", "inherit"] });
        children.push(child);
        const command = lines(child);
        return { address, id, port, command, player: await command() };
    }
    const first = await backend();
    const second = await backend();
    const local = await backend(true);
    const mcp = spawn(process.execPath, [fileURLToPath(new URL("../dist/index.js", import.meta.url))], {
        env: { ...process.env, HOME: temp, NODE_EXTRA_CA_CERTS: cert },
        stdio: ["pipe", "pipe", "inherit"],
    });
    children.push(mcp);
    const rpc = lines(mcp);
    let id = 0;
    async function call(method, params) {
        const msg = JSON.parse(await rpc(JSON.stringify({ jsonrpc: "2.0", id: ++id, method, params })));
        assert.equal(msg.id, id);
        assert(!msg.error, JSON.stringify(msg.error));
        return msg.result;
    }
    const initialized = await call("initialize", { protocolVersion: "2025-11-25", capabilities: {}, clientInfo: { name: "p1-test", version: "1" } });
    assert.match(initialized.instructions, /call read_heightmap first/);
    assert.match(initialized.instructions, /read_blocks with format: "columns"/);
    mcp.stdin.write('{"jsonrpc":"2.0","method":"notifications/initialized"}\n');
    assert.deepEqual((await call("tools/list", {})).tools.map((tool) => tool.name).sort(), ["commit", "connect", "execute", "export", "history", "list_sessions", "pair", "pair_status", "plan", "plan_recipe", "preview_refresh", "preview_status", "preview_stop", "read_blocks", "read_heightmap", "render_world", "restore", "resume_session", "retry_request", "rollback", "session", "set_requirement", "status", "use_session"]);
    async function tool(name, args, expected) {
        const result = await call("tools/call", { name, arguments: args });
        assert.deepEqual(result.structuredContent, { status: expected });
        assert.deepEqual(result.content, [{ type: "text", text: expected }]);
    }
    for (const server of [first, second, local]) {
        const args = { server: server.address };
        const expired = await server.command("invite");
        await server.command("expire");
        await tool("pair", { ...args, code: expired }, "failed");
        const code = await server.command("invite");
        await tool("pair", { ...args, code }, "pending");
        await tool("pair", { ...args, code }, "failed");
        await tool("pair_status", args, "pending");
        await tool("connect", args, "failed");
        assert.equal(await server.command("wrong-player"), "false");
        assert.equal(await server.command("confirm"), "true");
        assert.equal(await server.command("persisted"), "true");
        await tool("connect", args, "connected");
    }

    await tool("connect", { server: "http://example.com:20382" }, "failed");

    const privateKey = createPrivateKey(await readFile(join(temp, ".easybuildai", "identity.pem")));
    const publicKey = createPublicKey(privateKey).export({ format: "der", type: "spki" }).toString("base64url");
    const keyId = digest(publicKey);
    const post = (server, route, ...fields) => fetch("http://127.0.0.1:" + server.port + route, {
        method: "POST", body: fields.join("\n"),
    });
    const challenge = async (server) => {
        const result = await post(server, "/v1/challenge", server.player, keyId, "connect");
        assert.equal(result.status, 200);
        return result.text();
    };
    const proof = (server, nonce, address = server.address) => sign(null, signingInput(
        server.id, address, server.player, keyId, "connect", "POST", "/v1/connect", nonce,
    ), privateKey).toString("base64url");

    const nonce = await challenge(first);
    assert.equal((await post(first, "/v1/connect", nonce, proof(first, nonce, second.address))).status, 403);
    assert.equal((await post(second, "/v1/connect", nonce, proof(first, nonce))).status, 403);
    assert.equal((await post(first, "/v1/status", nonce, proof(first, nonce))).status, 403);
    const copies = await Promise.all(Array.from({ length: 4 }, () => post(first, "/v1/connect", nonce, proof(first, nonce))));
    assert.deepEqual(copies.map((copy) => copy.status).sort(), [200, 403, 403, 403]);
    await Promise.all(copies.map((copy) => copy.text()));
    const afterRestart = await challenge(first);
    assert.equal(await first.command("restart-check " + afterRestart + " " + proof(first, afterRestart)), "true");
    const expiring = await challenge(first);
    await first.command("expire");
    assert.equal((await post(first, "/v1/connect", expiring, proof(first, expiring))).status, 403);
    const revoked = await challenge(first);
    await first.command("revoke");
    assert.equal((await post(first, "/v1/connect", revoked, proof(first, revoked))).status, 403);
    await tool("connect", { server: second.address }, "connected");
    console.log("P1 integration: MCP stdio, two HTTPS servers and local HTTP, pairing, persistence, expiration and replay checks passed");
} finally {
    await Promise.all(children.map((child) => {
        if (child.exitCode !== null || child.signalCode !== null) return Promise.resolve();
        const exited = once(child, "exit");
        child.kill();
        return exited;
    }));
    for (const proxy of proxies) {
        proxy.closeAllConnections();
        proxy.close();
    }
    await rm(temp, { recursive: true, force: true });
}
