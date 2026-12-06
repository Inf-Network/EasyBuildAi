import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createServer } from 'node:http';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { randomUUID } from 'node:crypto';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

test('recovery keeps independent targets across process restart and never writes', async () => {
    const home = await mkdtemp(join(tmpdir(), 'ebai-p4-'));
    const serverId = randomUUID(), player = randomUUID(), first = randomUUID(), second = randomUUID();
    const calls = [];
    const server = createServer(async (req, res) => {
        let body = ''; for await (const part of req) body += part;
        if (req.url === '/v1/info') return res.end(serverId);
        if (req.url === '/v1/challenge') return res.end('A'.repeat(32));
        const fields = body.split('\n');
        const payload = JSON.parse(Buffer.from(fields[4], 'base64url').toString());
        calls.push([fields[2], payload.action]);
        if (payload.action === 'list_sessions') return res.end(JSON.stringify({ sessions: [{id:first},{id:second}] }));
        res.end(JSON.stringify({ session: { id: fields[2] }, plans: [{id:'existing'}], tasks: [{state:'RUNNING',cursor:4}] }));
    });
    await new Promise(r => server.listen(0, '127.0.0.1', r));
    const address = `http://127.0.0.1:${server.address().port}`;
    const run = async code => JSON.parse((await promisify(execFile)(process.execPath, ['--input-type=module', '-e', code], {env:{...process.env,HOME:home}})).stdout);
    const imports = `import {useSession,listSessions,operation} from ${JSON.stringify(new URL('../dist/construction.js',import.meta.url).href)};`;
    try {
        const result = await run(`${imports}
            import {saveBinding,identity} from ${JSON.stringify(new URL('../dist/identity.js',import.meta.url).href)};
            await identity();
            await saveBinding(${JSON.stringify(serverId+'|'+address)},${JSON.stringify(player)});
            const a=await useSession(${JSON.stringify(address)},${JSON.stringify(first)});
            const b=await useSession(${JSON.stringify(address)},${JSON.stringify(second)},true);
            const list=await listSessions(${JSON.stringify(address)});
            console.log(JSON.stringify({a,b,list}));`);
        assert.notEqual(result.a.work_ref,result.b.work_ref);
        for (const session of [result.a, result.b]) {
            assert.match(session.next, /call read_heightmap first/);
            assert.match(session.next, /read_blocks with format: "columns"/);
        }
        assert.equal(result.list.sessions.length,2);
        const recovered = await run(`${imports} console.log(JSON.stringify(await operation(${JSON.stringify(result.a.work_ref)},{action:'status'})));`);
        assert.equal(recovered.session.id,first);
        assert.equal(recovered.tasks[0].cursor,4);
        assert.equal(recovered.plans[0].id,'existing');
        assert.deepEqual(calls.map(([, action]) => action), ['status', 'resume_session', 'list_sessions', 'status']);
        await assert.rejects(run(`${imports} await operation('missing',{action:'execute'});`));
    } finally {
        server.closeAllConnections(); await new Promise(r=>server.close(r));
        await rm(home,{recursive:true,force:true});
    }
});
