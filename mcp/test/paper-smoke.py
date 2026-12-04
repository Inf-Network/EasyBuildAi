"""Isolated Paper world-gateway smoke test. Requires an already accepted EULA and local test PG."""
import argparse
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import time
from urllib.parse import urlparse
import uuid
import zipfile

parser = argparse.ArgumentParser()
parser.add_argument('--paper', required=True)
parser.add_argument('--worldedit', required=True)
parser.add_argument('--libraries', required=True)
parser.add_argument('--cache', required=True)
parser.add_argument('--eula-file', required=True)
args = parser.parse_args()
repo = Path(__file__).resolve().parents[2]
if 'eula=true' not in Path(args.eula_file).read_text().lower().replace(' ', ''):
    raise RuntimeError('An existing user-accepted EULA file is required')
pg = urlparse('postgresql://' + os.environ['EBAI_TEST_PG_URL'])
if pg.hostname != '127.0.0.1':
    raise RuntimeError('Use an isolated loopback PostgreSQL test instance')
java = Path(os.environ['JAVA_HOME']) / 'bin'
root = Path(tempfile.mkdtemp(prefix='ebai-paper-smoke-'))
process = None
created = []
def sql(statement):
    subprocess.run(['psql', '-h', pg.hostname, '-p', str(pg.port), '-U', 'ebai_test', '-d', pg.path[1:], '-v', 'ON_ERROR_STOP=1', '-c', statement], check=True, stdout=subprocess.DEVNULL)
def port():
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0)); return sock.getsockname()[1]
def link_or_copy(source, target):
    try: os.link(source, target)
    except OSError: shutil.copy2(source, target)
try:
    main_db = 'ebai_smoke_' + uuid.uuid4().hex[:12]
    engine_db = 'ebai_smoke_' + uuid.uuid4().hex[:12]
    for name in [main_db, engine_db]:
        sql(f'CREATE DATABASE {name}'); created.append(name)
    shutil.copytree(args.libraries, root / 'libraries', copy_function=link_or_copy)
    shutil.copytree(args.cache, root / 'cache', copy_function=link_or_copy)
    plugins = root / 'plugins'; plugins.mkdir()
    plugin = repo / 'build/libs/EasyBuildAi-0.1.0-SNAPSHOT.jar'
    shutil.copy2(plugin, plugins / plugin.name)
    shutil.copy2(args.worldedit, plugins / 'worldedit.jar')
    config = plugins / 'EasyBuildAi'; config.mkdir()
    # Pairing public URL and port must match for a real local endpoint.
    p = port(); (config / 'config.yml').write_text(f"database:\n  type: postgresql\n  url: 127.0.0.1:{pg.port}/{main_db}\n  username: ebai_test\n  password: ''\npublic-base-url: http://127.0.0.1:{p}\npairing-port: {p}\n")
    shutil.copy2(args.eula_file, root / 'eula.txt')
    (root / 'server.properties').write_text('server-ip=127.0.0.1\nserver-port=0\nonline-mode=true\nlevel-type=minecraft:flat\nspawn-protection=0\nview-distance=2\nsimulation-distance=2\ngenerate-structures=false\n')
    classes = root / 'smoke-classes'; classes.mkdir()
    classpath = os.pathsep.join([str(plugin), str(Path(args.worldedit).resolve()), *map(str,(root / 'libraries').rglob('*.jar'))])
    subprocess.run([str(java / 'javac'), '--release', '21', '-proc:none', '-cp', classpath, '-d', str(classes), str(repo / 'mcp/test/PaperSmokePlugin.java')], check=True)
    with zipfile.ZipFile(plugins / 'PaperSmoke.jar', 'w') as archive:
        archive.writestr('plugin.yml', "name: PaperSmoke\nversion: '1'\nmain: PaperSmokePlugin\napi-version: '1.21.11'\ndepend: [EasyBuildAi, WorldEdit]\n")
        for file in classes.rglob('*.class'): archive.write(file, file.relative_to(classes))
    script = "import {generate} from './mcp/dist/recipe.js';import {exportBuild} from './mcp/dist/export.js';const p=await generate(`export default api=>{const s=api.createStructure([5,2,3]);api.setBlock(s,[2,1,1],'minecraft:oak_log[axis=x]');return s}`);console.log(JSON.stringify(await exportBuild(p,'schem','paper-smoke')));"
    result = subprocess.run(['node', '--input-type=module', '-e', script], cwd=repo, env={**os.environ, 'HOME':str(root)}, capture_output=True, text=True, check=True)
    schematic = json.loads(result.stdout)['path']
    log = root / 'server.log'
    print('Starting isolated Paper smoke server', flush=True)
    with log.open('w') as output:
        process = subprocess.Popen([str(java / 'java'), '-Xms512M', '-Xmx1G', f'-Debai.test.db=127.0.0.1:{pg.port}/{engine_db}', f'-Debai.test.schem={schematic}', '-jar', str(Path(args.paper).resolve()), '--nogui'], cwd=root, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT, text=True)
        deadline = time.monotonic() + 120
        while process.poll() is None and time.monotonic() < deadline: time.sleep(.5)
        if process.poll() is None: process.terminate(); process.wait(timeout=15)
    text = log.read_text()
    saved_log = repo / 'build/paper-smoke.log'; saved_log.write_text(text)
    if 'EBAI_P3_PAPER_SMOKE_PASS' not in text or 'EBAI_P3_PAPER_SMOKE_FAIL' in text or 'Error occurred while enabling EasyBuildAi' in text:
        print(text[-16000:]); raise RuntimeError(f'Paper smoke failed; log: {saved_log}')
    print('Paper 1.21.11 + WorldEdit 7.4.2 + PostgreSQL: plugin startup, real block states, checkpoint restoration, human-edit conflict, tile-entity preflight, finish and .schem read PASS', flush=True)
finally:
    if process and process.poll() is None: process.kill(); process.wait()
    for name in reversed(created): sql(f'DROP DATABASE {name} WITH (FORCE)')
    shutil.rmtree(root)
