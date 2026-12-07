// Local harness: serves the green page with a synthetic frame so the VRM expression path can be
// checked in a real browser without the headset.
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { extname, join, normalize } from 'node:path';

const root = new URL('../public/', import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1');
const modules = new URL('../node_modules/', import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1');

const types = {
  '.html': 'text/html; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.vrm': 'model/gltf-binary',
};

function frame() {
  const t = Date.now() / 1000;
  const jaw = 0.55 + 0.4 * Math.sin(t * 2);
  const blink = Math.max(0, Math.sin(t * 1.5)) ** 8;
  const coefficients = {
    jawOpen: Math.max(0, jaw), mouthClose: 0.1, mouthSmileLeft: 0.4, mouthSmileRight: 0.4,
    eyeBlinkLeft: blink, eyeBlinkRight: blink, eyeSquintLeft: 0, eyeSquintRight: 0,
    mouthFrownLeft: 0, mouthFrownRight: 0, browInnerUp: 0.1,
  };
  return { coefficients, head: null, hands: null, bust: false, yaw: 0, model: { id: 'demo', kind: 'vrm' }, status: '' };
}

const server = createServer(async (request, response) => {
  const url = new URL(request.url, 'http://localhost');
  if (url.pathname === '/frame') {
    response.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
    response.end(JSON.stringify(frame()));
    return;
  }
  if (url.pathname === '/' || url.pathname === '/green-output.html') {
    response.writeHead(200, { 'Content-Type': types['.html'] });
    response.end(await readFile(join(root, 'green-output.html')));
    return;
  }
  if (url.pathname === '/demo/avatar.vrm') {
    response.writeHead(200, { 'Content-Type': types['.vrm'] });
    response.end(await readFile(join(root, 'local/spatial-avatar.vrm')));
    return;
  }
  let file = null;
  if (url.pathname.startsWith('/vendor/')) {
    const rest = decodeURIComponent(url.pathname.slice('/vendor/'.length));
    const map = {
      'three.module.js': 'three/build/three.module.js',
      'three.core.js': 'three/build/three.core.js',
      'loaders/GLTFLoader.js': 'three/examples/jsm/loaders/GLTFLoader.js',
      'utils/BufferGeometryUtils.js': 'three/examples/jsm/utils/BufferGeometryUtils.js',
      'three-vrm.js': '@pixiv/three-vrm/lib/three-vrm.module.min.js',
    };
    if (map[rest]) file = join(modules, map[rest]);
  } else {
    const name = normalize(decodeURIComponent(url.pathname)).replace(/^(\.\.[/\\])+/, '').replace(/^[/\\]/, '');
    file = join(root, name);
  }
  if (!file) { response.writeHead(404).end(); return; }
  try {
    const body = await readFile(file);
    response.writeHead(200, { 'Content-Type': types[extname(file)] ?? 'application/octet-stream', 'Cache-Control': 'no-store' });
    response.end(body);
  } catch {
    response.writeHead(404).end();
  }
});

server.listen(8799, '127.0.0.1', () => console.log('harness http://127.0.0.1:8799/'));
