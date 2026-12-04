import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { mkdtemp, rm, readFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, delimiter } from "node:path";
import { fileURLToPath } from "node:url";
import { createInterface } from "node:readline";
import { createServer } from "node:net";

if (!process.env.EBAI_TEST_PG_URL)
    throw Error("Set EBAI_TEST_PG_URL to an isolated test database");
const [jar, classpath] = process.argv.slice(2);
const temporary = await mkdtemp(join(tmpdir(), "ebai-construction-test-"));
const sockets = createServer();
await new Promise((r) => sockets.listen(0, "127.0.0.1", r));
const port = sockets.address().port;
await new Promise((r) => sockets.close(r));
const address = `http://127.0.0.1:${port}`;
const children = [];
function lines(child) {
    const values = [],
        waiters = [];
    createInterface({ input: child.stdout }).on("line", (l) =>
        waiters.length ? waiters.shift()(l) : values.push(l),
    );
    return async (text) => {
        if (text !== undefined) child.stdin.write(text + "\n");
        return values.length
            ? values.shift()
            : new Promise((r, j) => {
                  const timeout = setTimeout(
                      () => j(Error("Timed out waiting for child output")),
                      35000,
                  );
                  waiters.push((v) => {
                      clearTimeout(timeout);
                      r(v);
                  });
              });
    };
}
try {
    const backend = spawn(
        join(process.env.JAVA_HOME, "bin", "java"),
        [
            "--class-path",
            jar + delimiter + classpath,
            fileURLToPath(new URL("ConstructionHarness.java", import.meta.url)),
            temporary,
            address,
            process.env.EBAI_TEST_PG_URL,
            String(port),
        ],
        { stdio: ["pipe", "pipe", "inherit"] },
    );
    children.push(backend);
    const server = lines(backend);
    const [player, session] = (await server()).split(" ");
    assert.match(player, /^[a-f0-9-]{36}$/);
    assert.match(session, /^[a-f0-9-]{36}$/);
    const mcp = spawn(
        process.execPath,
        [fileURLToPath(new URL("../dist/index.js", import.meta.url))],
        {
            env: { ...process.env, HOME: temporary },
            stdio: ["pipe", "pipe", "inherit"],
        },
    );
    children.push(mcp);
    const rpc = lines(mcp);
    let id = 0;
    async function call(method, params) {
        const result = JSON.parse(
            await rpc(
                JSON.stringify({ jsonrpc: "2.0", id: ++id, method, params }),
            ),
        );
        assert(!result.error, JSON.stringify(result.error));
        return result.result;
    }
    await call("initialize", {
        protocolVersion: "2025-11-25",
        capabilities: {},
        clientInfo: { name: "p3-test", version: "1" },
    });
    mcp.stdin.write('{"jsonrpc":"2.0","method":"notifications/initialized"}\n');
    async function tool(name, args) {
        const result = await call("tools/call", { name, arguments: args });
        assert(!result.isError, JSON.stringify(result));
        return JSON.parse(result.content[0].text);
    }
    const code = await server("invite");
    await call("tools/call", {
        name: "pair",
        arguments: { server: address, code },
    });
    assert.equal(await server("confirm"), "true");
    const work = await tool("use_session", { server: address, uuid: session });
    assert.equal(work.session.id, session);
    const work_ref = work.work_ref;
    assert.equal(await server("cells"), "0");
    const plan = await tool("plan_recipe", {
        work_ref,
        recipe: `export default api=>{const s=api.createStructure([5,2,3]);for(let x=0;x<5;x++)api.setBlock(s,[x,0,1],'minecraft:stone');api.setBlock(s,[2,1,1],'minecraft:oak_log[axis=x]');return s;}`,
    });
    assert.equal(plan.blocks, 6);
    assert.equal(await server("cells"), "0");
    const accepted = await tool("execute", { work_ref, plan_id: plan.plan_id });
    assert.equal(
        (await tool("execute", { work_ref, plan_id: plan.plan_id })).task_id,
        accepted.task_id,
    );
    assert.equal(
        (
            await tool("retry_request", {
                work_ref,
                request_id: accepted.request_id,
            })
        ).task_id,
        accepted.task_id,
    );
    assert.equal(await server("tasks"), "1");
    let snapshot;
    for (let n = 0; n < 100; n++) {
        snapshot = await tool("status", { work_ref });
        if (snapshot.tasks[0]?.state === "COMPLETED") break;
        await new Promise((r) => setTimeout(r, 25));
    }
    assert.equal(snapshot.tasks[0].state, "COMPLETED");
    assert.equal(snapshot.tasks[0].cursor, 6);
    assert.equal(await server("cells"), "6");
    const commit = await tool("commit", {
        work_ref,
        message: "first checkpoint",
    });
    assert.match(commit.commit_id, /^[a-f0-9-]{36}$/);
    const finished = await tool("finish", { work_ref });
    assert.equal(finished.state, "CLOSED");
    assert.equal((await tool("finish", { work_ref })).state, "CLOSED");
    const denied = await call("tools/call", {
        name: "execute",
        arguments: { work_ref, plan_id: plan.plan_id },
    });
    assert(denied.isError);
    console.log(
        "P3 integration: actual MCP stdio + signed HTTP + PostgreSQL + recipe + batched engine + dedup + checkpoint + finish passed (world access simulated).",
    );
} finally {
    for (const child of children.reverse()) {
        child.stdin.end();
        await new Promise((r) => {
            child.once("exit", r);
            setTimeout(() => {
                child.kill("SIGKILL");
                r();
            }, 3000).unref();
        });
    }
    await rm(temporary, { recursive: true, force: true });
}
