// Runs two isolated Spigot servers with a loopback HTTP proxy and test players.
import assert from "node:assert/strict";
import { execFile, spawn } from "node:child_process";
import { copyFile, mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { connect as tcpConnect } from "node:net";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { createInterface } from "node:readline";
import { createHash, randomUUID } from "node:crypto";
import { promisify } from "node:util";

const [spigot, worldEdit, eulaFile, mineflayerModule] = process.argv.slice(2).map(p => resolve(p));
const previewBenchmark = process.env.EBAI_PREVIEW_BENCHMARK === "1";
assert(mineflayerModule && process.env.JAVA_HOME,
    "Usage: JAVA_HOME=... node mcp/test/spigot-cross-server.mjs SPIGOT WORLDEDIT EULA MINEFLAYER_ENTRY");
assert.match(await readFile(eulaFile, "utf8"), /^eula=true\s*$/m);
const { default: mineflayer } = await import(pathToFileURL(mineflayerModule));
const root = await mkdtemp(join(tmpdir(), "ebai-p5-"));
console.log("P5 test logs:", root);
const env = { ...process.env, HOME: root };
const servers = [];
const address = port => "http://127.0.0.1:" + port;
const delay = ms => new Promise(r => setTimeout(r, ms));
async function until(fn, label, timeout = 30000) {
    const deadline = Date.now() + timeout;
    while (Date.now() < deadline) {
        const result = await fn();
        if (result) return result;
        await delay(100);
    }
    throw Error("Timed out: " + label);
}
async function listen(server) {
    await new Promise((ok, fail) => server.once("error", fail).listen(0, "127.0.0.1", ok));
    return server.address().port;
}
async function reservePort() {
    const socket = createServer();
    const port = await listen(socket);
    await new Promise(ok => socket.close(ok));
    return port;
}
async function stop(child, command) {
    if (!child || child.exitCode !== null || child.signalCode !== null) return;
    await new Promise(ok => {
        const timer = setTimeout(() => child.kill("SIGKILL"), 15000);
        child.once("exit", () => { clearTimeout(timer); ok(); });
        child.stdin.end(command);
    });
}
async function createInstance(name) {
    const dir = join(root, name);
    const data = join(dir, "plugins/EasyBuildAi");
    await mkdir(data, { recursive: true });
    await copyFile(eulaFile, join(dir, "eula.txt"));
    await copyFile(worldEdit, join(dir, "plugins/worldedit.jar"));
    await copyFile("build/libs/EasyBuildAi-1.1.0.jar", join(dir, "plugins/EasyBuildAi.jar"));
    const state = { name, dir, data, id: randomUUID(), backend: await reservePort(), game: await reservePort(), drop: false, received: [], keys: new Set(), logs: [] };
    const proxy = createServer(async (req, res) => {
        try {
            const chunks = [];
            for await (const chunk of req) chunks.push(chunk);
            const body = Buffer.concat(chunks);
            const upstream = await fetch(address(state.backend) + req.url, {
                method: req.method, body: req.method === "POST" ? body : undefined,
            });
            const response = await upstream.text();
            const fields = body.toString().split("\n");
            if (req.url === "/v1/challenge" && upstream.ok) state.keys.add(fields[1]);
            if (req.url === "/v1/build" && fields.length === 5) {
                const { action } = JSON.parse(Buffer.from(fields[4], "base64url"));
                if (action === "execute" && upstream.ok) {
                    state.received.push({ request: fields[3], nonce: fields[0], ...JSON.parse(response) });
                    if (state.drop) return res.destroy();
                }
            }
            res.writeHead(upstream.status).end(response);
        } catch {
            res.writeHead(502).end();
        }
    });
    state.proxy = proxy;
    if (previewBenchmark) {
        proxy.on("upgrade", (req, client, head) => {
            const upstream = tcpConnect(state.backend, "127.0.0.1", () => {
                upstream.write(`${req.method} ${req.url} HTTP/1.1\r\n${req.rawHeaders.flatMap((v, i, a) => i % 2 ? [] : [`${v}: ${a[i + 1]}`]).join("\r\n")}\r\n\r\n`);
                upstream.write(head);
                client.pipe(upstream).pipe(client);
            });
            upstream.on("error", () => client.destroy());
            client.on("error", () => upstream.destroy());
            client.on("close", () => upstream.destroy());
        });
    }
    state.url = address(await listen(proxy));
    servers.push(state);
    const offline = createHash("md5").update("OfflinePlayer:P5Builder").digest();
    offline[6] = (offline[6] & 0x0f) | 0x30;
    offline[8] = (offline[8] & 0x3f) | 0x80;
    const uuid = offline.toString("hex").replace(/^(........)(....)(....)(....)/, "$1-$2-$3-$4-");
    await writeFile(join(dir, "ops.json"), JSON.stringify([{ uuid, name: "P5Builder", level: 4 }]));
    await writeFile(join(dir, "server.properties"), [
        "server-ip=127.0.0.1", "server-port=" + state.game, "online-mode=false",
        "level-type=minecraft:flat", "generate-structures=false", "view-distance=3",
        'generator-settings={"layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":3}],"biome":"minecraft:plains"}',
        "simulation-distance=3", "enforce-secure-profile=false", "spawn-protection=0",
    ].join("\n"));
    return state;
}
async function start(state, approval) {
    await writeFile(join(state.data, "config.yml"),
        `public-base-url: ${state.url}\npairing-port: ${state.backend}\nserver-id: ${state.id}\napproval:\n  test-provider: ${approval}\nbuild:\n  blocks-per-tick: 1\nworld-read:\n  max-volume: 48\n  max-samples: 8\n  max-column-samples: 16\n  interval-millis: 2000\n  chunks-per-tick: 1\n` +
        (previewBenchmark ? `world-preview:\n  send-concurrency: 2\n` : ""));
    state.logs = [];
    state.process = spawn(join(process.env.JAVA_HOME, "bin/java"), [
        "-Xms256M", "-Xmx768M", "-jar", spigot, "nogui",
    ], { cwd: state.dir, stdio: ["pipe", "pipe", "pipe"] });
    for (const stream of [state.process.stdout, state.process.stderr]) {
        createInterface({ input: stream }).on("line", line => state.logs.push(line));
    }
    await until(() => {
        assert.equal(state.process.exitCode, null, state.logs.slice(-30).join("\n"));
        return state.logs.some(line => line.includes("Done ("));
    }, state.name + " startup", 120000);
    assert(state.logs.some(line => line.includes("EasyBuildAi 已启用")), state.logs.slice(-35).join("\n"));
    console.log(state.name + " ready with approval " + approval);
}
async function connect(state, username = "P5Builder") {
    const bot = mineflayer.createBot({ host: "127.0.0.1", port: state.game, username, version: "1.21.11", auth: "offline", hideErrors: true });
    const inbox = [];
    bot.on("message", message => inbox.push(message));
    await new Promise((ok, fail) => {
        const timer = setTimeout(() => fail(Error("Minecraft login timed out")), 30000);
        bot.once("spawn", () => { clearTimeout(timer); ok(); });
        bot.once("error", err => { clearTimeout(timer); fail(err); });
    });
    state.bot = bot;
    return { bot, inbox };
}
function findString(node, regex) {
    if (typeof node === "string") return node.match(regex)?.[1];
    if (node && typeof node === "object") {
        for (const value of Object.values(node)) {
            const match = findString(value, regex);
            if (match) return match;
        }
    }
}
async function message(client, regex, action) {
    const start = client.inbox.length;
    action();
    return until(() => client.inbox.slice(start).map(m => findString(m.json, regex) ?? findString(m.toString(), regex)).find(Boolean), regex.toString());
}
let mcp;
async function startMcp() {
    const child = spawn(process.execPath, ["mcp/dist/index.js"], { env, stdio: ["pipe", "pipe", "inherit"] });
    mcp = child;
    const lines = createInterface({ input: child.stdout })[Symbol.asyncIterator]();
    let id = 0;
    async function rpc(method, params) {
        child.stdin.write(JSON.stringify({ jsonrpc: "2.0", id: ++id, method, params }) + "\n");
        const { value } = await new Promise((ok, fail) => {
            const timer = setTimeout(() => fail(Error("MCP timed out: " + method)), 80000);
            lines.next().then(ok, fail).finally(() => clearTimeout(timer));
        });
        const response = JSON.parse(value);
        assert.equal(response.id, id);
        assert(!response.error, JSON.stringify(response.error));
        return response.result;
    }
    await rpc("initialize", { protocolVersion: "2025-11-25", capabilities: {}, clientInfo: { name: "p5-test", version: "1" } });
    child.stdin.write('{"jsonrpc":"2.0","method":"notifications/initialized"}\n');
    return async (name, args, expectError = false) => {
        const result = await rpc("tools/call", { name, arguments: args });
        assert.equal(Boolean(result.isError), expectError, JSON.stringify(result));
        return expectError ? result.content[0].text : name === "render_world" ? result : result.structuredContent ?? JSON.parse(result.content[0].text);
    };
}
async function pair(state, client, tool) {
    const start = client.inbox.length;
    const code = await message(client, /配对码 ([\w-]{32})/, () => client.bot.chat("/ebai help"));
    assert(client.inbox.slice(start).some(entry => entry.toString().includes("本服连接地址：" + state.url)),
        "The help message must show the configured address directly");
    const install = /(npx --yes @infnetwork\/easybuildai-mcp@1\.1\.0)/;
    assert(client.inbox.slice(start).some(entry => findString(entry.json, install)),
        "The help message must offer the full MCP launch command");
    assert(client.inbox.slice(start).some(entry => entry.toString().includes("复制安装并配对提示词")),
        "The help message must show the install-prompt button");
    assert(!client.inbox.slice(start).some(entry => entry.toString().includes("npx --yes")),
        "The install command must be in the clipboard prompt, not in visible chat");
    const result = await message(client, /(\/(?:easybuildai|ebai) key confirm [\w-]+)/, () => {
        state.pair = tool("pair", { server: state.url, code });
    });
    assert.equal((await state.pair).status, "pending");
    await message(client, /(配对成功)/, () => client.bot.chat(result));
    await message(client, /(EasyBuildAi 连接完成)/, () => {
        state.connection = tool("pair_status", { server: state.url });
    });
    assert.equal((await state.connection).status, "connected");
}
async function select(client) {
    await message(client, /(First position set|worldedit\.selection\.cuboid\.explain\.primary)/i, () => client.bot.chat("//pos1 0,80,0"));
    await message(client, /(Second position set|worldedit\.selection\.cuboid\.explain\.secondary)/i, () => client.bot.chat("//pos2 7,82,7"));
}
const uuidPattern = "[a-f0-9-]{36}";
async function openSession(client) {
    await select(client);
    return message(client, new RegExp("施工会话 (" + uuidPattern + ")"), () => client.bot.chat("/ebai start"));
}
const blocks = state => ({ version: 1, blocks: [{ x: 0, y: 0, z: 0, state }, { x: 1, y: 0, z: 0, state }] });
async function completed(tool, work_ref, id) {
    return until(async () => {
        const state = (await tool("status", { work_ref })).tasks.find(t => t.id === id);
        assert(!["FAILED", "INTERRUPTED"].includes(state?.state), JSON.stringify(state));
        return state?.state === "COMPLETED" && state;
    }, "completion", 12000);
}
async function checkBlock(state, material) {
    const start = state.logs.length;
    state.process.stdin.write("execute if block 0 80 0 minecraft:" + material + "\n");
    await until(() => state.logs.slice(start).find(line => line.includes("Test passed")), state.name + " world block");
}

async function benchmarkPreview() {
    const state = await createInstance("preview");
    await start(state, "allow");
    const tool = await startMcp();
    const player = await connect(state);
    await pair(state, player, tool);
    const command = async (cmd, pattern) => {
        const start = state.logs.length;
        state.process.stdin.write(cmd + "\n");
        return until(() => state.logs.slice(start).find(line => pattern.test(line)), pattern.toString());
    };
    const tick = () => command("tick query", /Percentiles: P50:/);
    const cpu = async () => {
        const { stdout } = await promisify(execFile)("ps", ["-o", "time=", "-p", String(state.process.pid)]);
        return stdout.trim().split(":").reduce((n, part) => n * 60 + Number(part), 0);
    };
    await command("tp P5Builder 0 82 0", /Teleported/);
    await command("gamemode creative P5Builder", /Creative Mode/);
    await command("fill -32 80 -32 31 80 31 minecraft:stone", /Successfully filled/);
    if (process.env.EBAI_PREVIEW_DENSE === "1") {
        await message(player, /(First position set|worldedit\.selection\.cuboid\.explain\.primary)/i, () => player.bot.chat("//pos1 -32,16,-32"));
        await message(player, /(Second position set|worldedit\.selection\.cuboid\.explain\.secondary)/i, () => player.bot.chat("//pos2 31,79,31"));
        player.bot.chat("//set stone,dirt,oak_planks,white_wool,red_wool,green_wool,blue_wool,gold_block");
        await until(() => player.bot.blockAt(player.bot.entity.position.offset(0, -3, 0))?.name !== "air", "dense terrain reaches game client");
    }
    if (process.env.EBAI_PREVIEW_DENSE !== "1") {
        await message(player, /(First position set|worldedit\.selection\.cuboid\.explain\.primary)/i, () => player.bot.chat("//pos1 -32,16,-32"));
    }
    await message(player, /(Second position set|worldedit\.selection\.cuboid\.explain\.secondary)/i, () => player.bot.chat("//pos2 31,159,31"));
    const session = await message(player, new RegExp("施工会话 (" + uuidPattern + ")"), () => player.bot.chat("/ebai start"));
    await delay(5200);
    const sample = await cpu();
    const baselineStart = performance.now();
    const baseline = [];
    for (let i = 0; i < 3; i++) { await delay(5100); baseline.push(await tick()); }
    const baselineCpu = await cpu() - sample;
    const baselineSeconds = (performance.now() - baselineStart) / 1000;
    const warmCpuStart = await cpu();
    const warmStart = performance.now();
    const { work_ref } = await tool("use_session", { server: state.url, uuid: session });
    const preview = () => tool("preview_status", { work_ref });
    const warm = [];
    for (let i = 0; i < 3; i++) { await delay(5100); warm.push(await tick()); }
    const during = await preview();
    const warmCpu = await cpu() - warmCpuStart;
    const warmSeconds = (performance.now() - warmStart) / 1000;
    const complete = await until(async () => {
        const status = await preview();
        return status.ready_sections === status.total_sections && status;
    }, "preview coverage", 50000);
    const readySeconds = (performance.now() - warmStart) / 1000;
    const first = await tool("render_world", { work_ref });
    const second = await tool("render_world", { work_ref, camera: { position: [85, 175, 110], target: [32, 65, 32] } });
    assert.equal(first.content[1].mimeType, "image/png");
    assert.notEqual(first.content[1].data, second.content[1].data);
    assert.equal((await preview()).compressed_bytes, complete.compressed_bytes);
    const Item = (await import(pathToFileURL(resolve(mineflayerModule, "../../prismarine-item/index.js")))).default("1.21.11");
    const { Vec3 } = (await import(pathToFileURL(resolve(mineflayerModule, "../../vec3/index.js")))).default;
    const item = new Item(player.bot.registry.itemsByName.gold_block.id, 64);
    await player.bot.creative.setInventorySlot(36, item);
    const floor = new Vec3(1, 80, 0);
    const above = floor.offset(0, 1, 0);
    const timings = [];
    let previous = complete.sequence;
    const editsStarted = performance.now();
    for (let i = 0; i < 6; i++) {
        for (const edit of [() => player.bot.placeBlock(player.bot.blockAt(floor), new Vec3(0, 1, 0)),
            () => player.bot.dig(player.bot.blockAt(above))]) {
            const started = performance.now();
            await edit();
            const status = await until(async () => {
                const current = await preview();
                return current.sequence > previous && current;
            }, "player edit reached MCP", 5000);
            previous = status.sequence;
            timings.push(Math.round(performance.now() - started));
        }
    }
    const edited = await preview();
    const editsElapsedMs = performance.now() - editsStarted;
    const editTicks = await tick();
    const simulated_plan = { version: 1, blocks: [{ x: 33, y: 65, z: 32, state: "minecraft:gold_block" }] };
    const checkpoint = await tool("commit", { work_ref });
    const planned = await tool("plan", { work_ref, plan: simulated_plan });
    const task = await tool("execute", { work_ref, plan_id: planned.plan_id });
    await completed(tool, work_ref, task.task_id);
    const simulated = await tool("render_world", { work_ref, simulated_plan,
        camera: { position: [35, 69, 34], target: [33.5, 65.5, 32.5] } });
    const actualCache = await tool("render_world", { work_ref, camera: simulated.structuredContent.camera });
    assert.notEqual(simulated.content[1].data, actualCache.content[1].data);
    assert.equal((await preview()).sequence, edited.sequence, "AI construction must not send an incremental frame");
    const rolled = await tool("rollback", { work_ref, task_id: task.task_id });
    await completed(tool, work_ref, rolled.task_id);
    const builtAgain = await tool("plan", { work_ref, plan: simulated_plan });
    const nextTask = await tool("execute", { work_ref, plan_id: builtAgain.plan_id });
    await completed(tool, work_ref, nextTask.task_id);
    const restored = await tool("restore", { work_ref, commit_id: checkpoint.commit_id });
    await completed(tool, work_ref, restored.task_id);
    assert.equal((await preview()).sequence, edited.sequence, "AI rollback and restore must not send incremental frames");
    await message(player, /(施工范围已扩展，原点不变)/, () => player.bot.chat(`/ebai expand ${session} east 1`));
    const expanded = await until(async () => {
        const status = await preview();
        return status.total_sections === 180 && status.ready_sections === 180 && status;
    }, "preview coverage after expansion", 20000);
    assert.equal(expanded.sequence, edited.sequence + 36, "Only new sections should be transmitted");
    await message(player, /(施工范围已扩展，原点不变)/, () => player.bot.chat(`/ebai expand ${session} east 1`));
    const refreshed = await until(async () => {
        const status = await preview();
        return status.sequence === expanded.sequence + 36 && status.ready_sections === 180 && status;
    }, "preview coverage after same-section expansion", 20000);
    await command("setblock 33 81 0 minecraft:gold_block", /Changed the block/);
    const camera = { position: [63, 69, 34], target: [65.5, 65.5, 32.5] };
    const stale = await tool("render_world", { work_ref, camera });
    const reconnected = await tool("preview_refresh", { work_ref });
    assert.equal(reconnected.total_sections, refreshed.total_sections);
    assert.equal(reconnected.refreshing, true);
    assert(reconnected.sequence < refreshed.sequence, "Refresh starts a fresh subscription");
    const otherSession = await message(player, new RegExp("施工会话 (" + uuidPattern + ")"), () => {
        player.bot.chat("//pos1 -32,16,32");
        player.bot.chat("//pos2 31,159,47");
        player.bot.chat("/ebai start");
    });
    const other = await tool("use_session", { server: state.url, uuid: otherSession });
    const secondPreview = await until(async () => {
        const status = await tool("preview_status", { work_ref: other.work_ref });
        return status.ready_sections === status.total_sections && status;
    }, "second concurrent preview", 30000);
    assert.equal(secondPreview.sequence, 36);
    await until(async () => {
        const status = await preview();
        return status.ready_sections === status.total_sections;
    }, "refreshed preview", 55000);
    const fresh = await tool("render_world", { work_ref, camera });
    assert.notEqual(fresh.content[1].data, stale.content[1].data, "Refresh picks up the out-of-band block change");
    console.log(JSON.stringify({ baseline, baselineCpu, baselineSeconds, warm, warmCpu, warmSeconds, during,
        readySeconds, complete, expansion: { expanded, refreshed }, edits: { timings, elapsedMs: editsElapsedMs,
            bytes: edited.compressed_bytes - complete.compressed_bytes, frames: edited.sequence - complete.sequence, tick: editTicks } }, null, 2));
    await message(player, /(已撤销 EasyBuildAi 配对)/, () => player.bot.chat("/ebai key revoke"));
    await delay(200);
    await tool("preview_status", { work_ref }, true);
}

try {
    if (previewBenchmark) await benchmarkPreview();
    else {
    const [a, b] = [await createInstance("a"), await createInstance("b")];
    await start(a, "allow");
    await start(b, "deny");
    let tool = await startMcp();
    let one = await connect(a);
    let two = await connect(b);
    await pair(a, one, tool);
    await pair(b, two, tool);
    const first = await openSession(one);
    await select(two);
    await message(two, /(测试审批器拒绝)/, () => two.bot.chat("/ebai start"));
    assert.deepEqual((await tool("list_sessions", { server: b.url })).sessions, []);
    await stop(b.process, "stop\n");
    await start(b, "allow");
    two = await connect(b);
    const second = await openSession(two);
    assert.notEqual(first, second);
    await tool("use_session", { server: b.url, uuid: first }, true);
    const { work_ref: refA } = await tool("use_session", { server: a.url, uuid: first });
    const { work_ref: refB } = await tool("use_session", { server: b.url, uuid: second });
    assert.equal(a.keys.size, 1);
    assert.deepEqual(a.keys, b.keys);
    await tool("set_requirement", { work_ref: refA, requirement: "P5 原始施工需求" });
    const planA = await tool("plan", { work_ref: refA, plan: blocks("minecraft:stone") });
    const planB = await tool("plan", { work_ref: refB, plan: blocks("minecraft:gold_block") });
    await tool("execute", { work_ref: refB, plan_id: planA.plan_id }, true);
    const doneB = await tool("execute", { work_ref: refB, plan_id: planB.plan_id });
    assert.equal((await completed(tool, refB, doneB.task_id)).cursor, 2);
    await checkBlock(b, "gold_block");
    const bounds = { work_ref: refB, min_x: 0, min_y: 0, min_z: 0, max_x: 0, max_y: 2, max_z: 1, step: 1 };
    const beforeRead = await tool("status", { work_ref: refB });
    const overview = await tool("read_heightmap", bounds);
    assert.deepEqual(overview.samples, [
        { x: 0, y: 0, z: 0, state: "minecraft:gold_block" },
        { x: 0, y: null, z: 1, state: null },
    ]);
    assert.match(await tool("read_blocks", bounds, true), /读取过于频繁.*\d+ms/);
    assert.match(await tool("read_blocks", { ...bounds, max_x: 8 }, true), /读取范围超出施工范围/);
    assert.match(await tool("read_blocks", { ...bounds, max_x: 7, max_z: 7 }, true), /读取范围过大/);
    assert.match(await tool("read_blocks", { ...bounds, max_x: 1 }, true), /读取采样数量过大.*需要 12，上限 8/);
    await delay(2000);
    const exact = await tool("read_blocks", { ...bounds, max_z: 0 });
    assert.deepEqual(exact.samples.map(({ y, state }) => [y, state]), [
        [0, "minecraft:gold_block"], [1, "minecraft:air"], [2, "minecraft:air"],
    ]);
    await delay(2000);
    const columns = await tool("read_blocks", { ...bounds, max_x: 1, format: "columns" });
    assert.equal(columns.format, "columns");
    assert.equal(columns.min_y, 0);
    assert.equal(columns.max_y, 2);
    assert.deepEqual(columns.columns, [
        { x: 0, z: 0, runs: [[1, "minecraft:gold_block"], [2, "minecraft:air"]] },
        { x: 0, z: 1, runs: [[3, "minecraft:air"]] },
        { x: 1, z: 0, runs: [[1, "minecraft:gold_block"], [2, "minecraft:air"]] },
        { x: 1, z: 1, runs: [[3, "minecraft:air"]] },
    ]);
    const afterRead = await tool("status", { work_ref: refB });
    assert.equal(afterRead.session.activity, beforeRead.session.activity);
    assert.deepEqual(afterRead.tasks, beforeRead.tasks);


    a.drop = true;
    const error = await tool("execute", { work_ref: refA, plan_id: planA.plan_id }, true);
    const original = a.received.at(-1);
    assert(error.includes(original.request));
    assert.equal(a.received.length, 2);
    assert.equal(a.received[0].task_id, original.task_id);
    assert.notEqual(a.received[0].nonce, original.nonce);
    await completed(tool, refA, original.task_id);
    await checkBlock(a, "stone");
    await stop(mcp);
    await stop(a.process, "stop\n");
    a.drop = false;
    await start(a, "allow");
    one = await connect(a);
    await message(one, new RegExp("施工会话 (" + first + ")"), () => one.bot.chat("/ebai resume " + first));
    tool = await startMcp();
    const retry = await tool("retry_request", { work_ref: refA, request_id: original.request });
    assert.equal(retry.task_id, original.task_id);
    assert.notEqual(a.received.at(-1).nonce, original.nonce);
    const recovered = await tool("use_session", { server: a.url, uuid: first, mode: "resume" });
    assert.equal(recovered.tasks.length, 1);
    assert.equal(recovered.tasks[0].id, original.task_id);
    assert.equal(recovered.tasks[0].state, "COMPLETED");
    assert.equal(recovered.plans[0].id, planA.plan_id);
    assert.equal(recovered.session.requirement, "P5 原始施工需求");
    assert.deepEqual(recovered.relative_bounds, { min: [0, 0, 0], max: [7, 2, 7] });
    const changedPlan = await tool("plan", { work_ref: recovered.work_ref, plan: blocks("minecraft:emerald_block") });
    const snippet = `import {operation} from "./mcp/dist/construction.js";
        try { await operation(${JSON.stringify(refA)}, {action:"execute", plan_id:${JSON.stringify(changedPlan.plan_id)}}, ${JSON.stringify(original.request)}); }
        catch (error) { console.log(error.message); }`;
    const changed = await promisify(execFile)(process.execPath, ["--input-type=module", "-e", snippet], { env });
    assert.match(changed.stdout, /请求 ID 已用于不同负载/);
    assert.equal((await tool("status", { work_ref: refA })).tasks.length, 1);
    const continued = await tool("execute", { work_ref: recovered.work_ref, plan_id: changedPlan.plan_id });
    await completed(tool, recovered.work_ref, continued.task_id);
    await checkBlock(a, "emerald_block");
    await checkBlock(b, "gold_block");

    await tool("commit", { work_ref: recovered.work_ref, message: "P5 A" });
    const checkpointB = await tool("commit", { work_ref: refB, message: "P5 B" });
    async function statusAction(client, id, state, command) {
        const start = client.inbox.length;
        await message(client, state, () => client.bot.chat("/ebai status " + id + " chat"));
        const action = client.inbox.slice(start).map(entry =>
            findString(entry.json, new RegExp("(/ebai " + command + " " + id + ")"))).find(Boolean);
        assert.equal(action, "/ebai " + command + " " + id);
        return action;
    }
    const finishB = await statusAction(two, second, /(状态：活跃)/, "finish");
    await message(two, /(施工已结束，选区已释放)/, () => two.bot.chat(finishB));
    assert.equal((await tool("status", { work_ref: refB })).session.state, "CLOSED");
    await tool("use_session", { server: b.url, uuid: second, mode: "resume" }, true);
    const reopenB = await statusAction(two, second, /(状态：已结束)/, "reopen");
    const overlap = await message(two, new RegExp("施工会话 (" + uuidPattern + ")"), () => two.bot.chat("/ebai start"));
    await message(two, /(原选区与其他活动施工会话重叠)/, () => two.bot.chat(reopenB));
    await message(two, /(施工已结束，选区已释放)/, () => two.bot.chat("/ebai finish " + overlap));
    await message(two, /(已重新开启原施工会话)/, () => two.bot.chat(reopenB));
    assert.equal((await tool("status", { work_ref: refB })).session.state, "ACTIVE");
    assert.equal((await tool("history", { work_ref: refB })).commits[0].id, checkpointB.commit_id);
    await checkBlock(b, "gold_block");

    await message(two, /(将永久删除会话)/, () => two.bot.chat("/ebai admin session delete " + overlap));
    await message(two, /(已永久删除会话及历史)/, () => two.bot.chat("/ebai admin session delete " + overlap + " confirm"));
    await message(two, /(找不到施工会话)/, () => two.bot.chat("/ebai reopen " + overlap));

    await message(one, /(已撤销 EasyBuildAi 配对)/, () => one.bot.chat("/ebai key revoke"));
    await tool("plan", { work_ref: refA, plan: blocks("minecraft:dirt") }, true);
    await checkBlock(a, "emerald_block");
    const other = await connect(a, "P5Other");
    await pair(a, other, tool);
    assert.deepEqual((await tool("list_sessions", { server: a.url })).sessions, []);
    await tool("use_session", { server: a.url, uuid: first }, true);
    await tool("use_session", { server: a.url, uuid: first, mode: "resume" }, true);
    one.bot.quit();
    assert.equal((await tool("status", { work_ref: refB })).tasks.length, 1);
    const terrainStart = b.logs.length;
    b.process.stdin.write("setblock 15 80 0 minecraft:oak_log[axis=x]\nsetblock 16 80 0 minecraft:red_wool\n");
    await until(() => b.logs.slice(terrainStart).filter(line => line.includes("Changed the block")).length === 2, "placed blocks on chunk boundary");
    await message(two, /(First position set|worldedit\.selection\.cuboid\.explain\.primary)/i, () => two.bot.chat("//pos1 15,80,0"));
    await message(two, /(Second position set|worldedit\.selection\.cuboid\.explain\.secondary)/i, () => two.bot.chat("//pos2 16,82,0"));
    const acrossChunks = await message(two, new RegExp("施工会话 (" + uuidPattern + ")"), () => two.bot.chat("/ebai start"));
    const acrossWork = await tool("use_session", { server: b.url, uuid: acrossChunks });
    const acrossRead = await tool("read_blocks", {
        work_ref: acrossWork.work_ref, min_x: 0, min_y: 0, min_z: 0, max_x: 1, max_y: 0, max_z: 0, step: 1,
    });
    assert.deepEqual(acrossRead.samples.map(sample => sample.state), ["minecraft:oak_log[axis=x]", "minecraft:red_wool"]);
    const previousPlan = await tool("plan", { work_ref: acrossWork.work_ref,
        plan: { version: 1, blocks: [{ x: 0, y: 0, z: 0, state: "minecraft:dirt" }] } });
    await message(two, /(First position set|worldedit\.selection\.cuboid\.explain\.primary)/i, () => two.bot.chat("//pos1 19,80,0"));
    await message(two, /(Second position set|worldedit\.selection\.cuboid\.explain\.secondary)/i, () => two.bot.chat("//pos2 20,82,0"));
    await message(two, /(施工范围已扩展，原点不变)/, () => two.bot.chat("/ebai expand " + acrossChunks));
    await message(two, /(施工范围已扩展，原点不变)/, () => two.bot.chat("/ebai expand " + acrossChunks + " west 1"));
    const expanded = await tool("status", { work_ref: acrossWork.work_ref });
    assert.deepEqual(expanded.world_origin, [15, 80, 0]);
    assert.deepEqual(expanded.relative_bounds, { min: [-1, 0, 0], max: [5, 2, 0] });
    assert.deepEqual(expanded.relative_regions, [
        { min: [0, 0, 0], max: [1, 2, 0] },
        { min: [4, 0, 0], max: [5, 2, 0] },
        { min: [-1, 0, 0], max: [-1, 2, 0] },
    ]);
    const acrossBounds = { work_ref: acrossWork.work_ref, min_x: -1, min_y: 0, min_z: 0, max_x: 4, max_y: 0, max_z: 0, step: 1 };
    assert.match(await tool("read_blocks", acrossBounds, true), /跨越未获批空隙/);
    await tool("plan", { work_ref: acrossWork.work_ref,
        plan: { version: 1, blocks: [{ x: 2, y: 0, z: 0, state: "minecraft:stone" }] } }, true);
    const oldTask = await tool("execute", { work_ref: acrossWork.work_ref, plan_id: previousPlan.plan_id });
    await completed(tool, acrossWork.work_ref, oldTask.task_id);
    const offsetPlan = await tool("plan_recipe", {
        work_ref: acrossWork.work_ref, offset: [-1, 0, 0],
        recipe: 'export default api => { const s = api.createStructure([6,1,1]); api.setBlock(s,[0,0,0],"minecraft:emerald_block"); api.setBlock(s,[5,0,0],"minecraft:blue_wool"); return s; }',
    });
    const offsetTask = await tool("execute", { work_ref: acrossWork.work_ref, plan_id: offsetPlan.plan_id });
    await completed(tool, acrossWork.work_ref, offsetTask.task_id);
    await delay(2000);
    const westRead = await tool("read_blocks", { ...acrossBounds, max_x: 0 });
    assert.deepEqual(westRead.samples.map(sample => [sample.x, sample.state]), [[-1, "minecraft:emerald_block"], [0, "minecraft:dirt"]]);
    await two.bot.look(0, Math.PI / 2);
    await two.bot.waitForTicks(2);
    await message(two, /(施工范围已扩展，原点不变)/, () => two.bot.chat("/ebai expand " + acrossChunks + " 2"));
    const lookedUp = await tool("status", { work_ref: acrossWork.work_ref });
    assert.deepEqual(lookedUp.world_origin, [15, 80, 0]);
    assert.deepEqual(lookedUp.relative_bounds, { min: [-1, 0, 0], max: [5, 4, 0] });
    const ref = acrossWork.work_ref;
    const tilePlan = nbt => ({ version: 1, blocks: [{ x: 0, y: 1, z: 0, state: "minecraft:chest", nbt }] });
    const contents = count => `{Items:[{Slot:0b,id:"minecraft:stone",count:${count}}]}`;
    const consoleCommand = async (cmd, matcher) => {
        const start = b.logs.length;
        b.process.stdin.write(cmd + "\n");
        await until(() => b.logs.slice(start).some(line => matcher.test(line)), cmd);
    };
    const readCount = count => consoleCommand("data get block 15 81 0 Items[0].count", new RegExp("block data: " + count + "$"));
    await consoleCommand("deop P5Builder", /Made P5Builder no longer a server operator/);
    assert.match(await tool("plan", { work_ref: ref, plan: tilePlan(contents(3)) }, true), /缺少写入方块实体 NBT 的权限/);
    await consoleCommand("op P5Builder", /Made P5Builder a server operator/);
    await tool("plan", { work_ref: ref, plan: tilePlan("{broken") }, true);
    await tool("plan", { work_ref: ref, plan: { version: 1, blocks: [{ x: 0, y: 1, z: 0, state: "minecraft:stone", nbt: "{}" }] } }, true);
    const chestPlan = await tool("plan", { work_ref: ref, plan: tilePlan(contents(3)) });
    const chestTask = await tool("execute", { work_ref: ref, plan_id: chestPlan.plan_id });
    await completed(tool, ref, chestTask.task_id);
    await readCount(3);
    const chestCommit = await tool("commit", { work_ref: ref, message: "chest contents" });
    const changedChest = await tool("plan_recipe", {
        work_ref: ref, offset: [0, 1, 0],
        recipe: 'export default api => { const s = api.createStructure([1,1,1]); const n = api.createBlockNbt({Items:[{Slot:new api.NbtByte(0),id:"minecraft:stone",count:7}]}); api.setBlock(s,[0,0,0],"minecraft:chest",undefined,n); return s; }',
    });
    const changedChestTask = await tool("execute", { work_ref: ref, plan_id: changedChest.plan_id });
    await completed(tool, ref, changedChestTask.task_id);
    await readCount(7);
    const restoredChest = await tool("restore", { work_ref: ref, commit_id: chestCommit.commit_id });
    await completed(tool, ref, restoredChest.task_id);
    await readCount(3);
    await consoleCommand("data modify block 15 81 0 Items[0].count set value 5", /Modified block data/);
    const rolledChest = await tool("rollback", { work_ref: ref, task_id: restoredChest.task_id });
    assert.equal((await completed(tool, ref, rolledChest.task_id)).conflicts, 1);
    await readCount(5);
    const coverChest = await tool("plan", { work_ref: ref,
        plan: { version: 1, blocks: [{ x: 0, y: 1, z: 0, state: "minecraft:stone" }] } });
    const coverTask = await tool("execute", { work_ref: ref, plan_id: coverChest.plan_id });
    await completed(tool, ref, coverTask.task_id);
    await consoleCommand("execute if block 15 81 0 minecraft:stone", /Test passed/);
    const recoveredChest = await tool("rollback", { work_ref: ref, task_id: coverTask.task_id });
    await completed(tool, ref, recoveredChest.task_id);
    await readCount(5);
    console.log("P5 PASS: two Spigot servers, independent approval and worlds, response loss, restart, retry, changed payload, revocation, in-game finish/reopen, admin purge, async snapshots across two chunks, fixed-origin expansion, and block-entity NBT restore/rollback.");
    }
} finally {
    await stop(mcp);
    for (const state of servers) {
        state.bot?.quit();
        await stop(state.process, "stop\n");
        state.proxy.closeAllConnections();
        state.proxy.close();
        await writeFile(join(state.dir, "p5-console.log"), state.logs.join("\n"));
    }
    await rm(join(root, ".easybuildai"), { recursive: true, force: true });
}
