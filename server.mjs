import { createServer } from 'node:http';
import { createReadStream } from 'node:fs';
import { stat } from 'node:fs/promises';
import { extname, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { networkInterfaces } from 'node:os';
import { DesktopOutputs } from './desktop.mjs';
import { PicoFaceInput } from './pico-face.mjs';

const root = fileURLToPath(new URL('./public/', import.meta.url));
const types = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.png': 'image/png',
  '.webp': 'image/webp',
};
const vendor = new Map(Object.entries({
  '/vendor/three.module.js': 'three/build/three.module.js',
  '/vendor/three.core.js': 'three/build/three.core.js',
  '/vendor/loaders/GLTFLoader.js': 'three/examples/jsm/loaders/GLTFLoader.js',
  '/vendor/utils/BufferGeometryUtils.js': 'three/examples/jsm/utils/BufferGeometryUtils.js',
  '/vendor/three-vrm.js': '@pixiv/three-vrm/lib/three-vrm.module.min.js',
  '/vendor/pixi.js': 'pixi.js/dist/browser/pixi.min.js',
  '/vendor/cubism.js': 'pixi-live2d-display/dist/cubism4.min.js',
  '/vendor/fflate.js': 'fflate/esm/browser.js',
}));
const modules = fileURLToPath(new URL('./node_modules/', import.meta.url));

const desktop = new DesktopOutputs();
const picoFace = new PicoFaceInput();
if (process.env.PSPL_PICO_FACE === '1') picoFace.start();

function sendJson(response, code, data) {
  response.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  response.end(JSON.stringify(data));
}

const readRoutes = new Map([
  ['/api/output/status', () => desktop.status()],
  ['/api/face/status', () => picoFace.status()],
  ['/api/local-address', () => ({
    address: process.env.PSPL_LAN_ADDRESS || Object.values(networkInterfaces()).flat()
      .find(({ address, family, internal }) => !internal && family === 'IPv4' &&
        /^(10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.)/.test(address))?.address || '',
  })],
]);
const writeRoutes = new Map([
  ['/api/face/start', () => {
    picoFace.start();
    return picoFace.status();
  }],
  ['/api/output/vts/start', (data) => desktop.startVts(data?.port)],
  ['/api/output/vts/stop', () => desktop.stopVts()],
  ['/api/output/vmc/start', (data) => desktop.startVmc(data?.port, data?.version)],
  ['/api/output/vmc/stop', () => desktop.stopVmc()],
  ['/api/output/frame', (data) => desktop.frame(data)],
]);

async function handleApi(request, response, path) {
  const origin = request.headers.origin;
  if (origin && origin !== `http://${request.headers.host}`) {
    sendJson(response, 403, { error: '请从本地预览页面连接。' });
    return;
  }
  const read = readRoutes.get(path);
  if (request.method === 'GET' && read) {
    sendJson(response, 200, read());
    return;
  }
  const write = writeRoutes.get(path);
  if (!write) {
    sendJson(response, 404, { error: '未知操作。' });
    return;
  }
  if (request.method !== 'POST' || request.headers['content-type']?.split(';')[0] !== 'application/json') {
    sendJson(response, 400, { error: '该操作需要 JSON 请求。' });
    return;
  }
  let body = '';
  for await (const chunk of request) {
    body += chunk;
    if (body.length > 8192) {
      sendJson(response, 413, { error: '请求内容过长。' });
      return;
    }
  }
  let data;
  try { data = JSON.parse(body); }
  catch {
    sendJson(response, 400, { error: '请求格式无效。' });
    return;
  }
  try {
    sendJson(response, 200, await write(data));
  } catch (error) {
    sendJson(response, 400, { error: error.message });
  }
}

const server = createServer(async (request, response) => {
  const host = request.headers.host ?? '';
  if (!/^(localhost|127\.0\.0\.1)(:\d+)?$/i.test(host)) {
    response.writeHead(403).end();
    return;
  }
  let url;
  try { url = new URL(request.url, 'http://localhost'); }
  catch { response.writeHead(400).end(); return; }
  if (url.pathname.startsWith('/api/')) {
    await handleApi(request, response, url.pathname).catch(() => {
      if (!response.headersSent) sendJson(response, 400, { error: '无法读取请求。' });
    });
    return;
  }
  if (request.method !== 'GET' && request.method !== 'HEAD') {
    response.writeHead(405, { Allow: 'GET, HEAD' }).end();
    return;
  }
  try {
    const asset = vendor.get(url.pathname);
    const base = asset ? modules : root;
    const file = resolve(base, asset ?? `.${decodeURIComponent(url.pathname === '/' ? '/index.html' : url.pathname)}`);
    const path = relative(base, file);
    const type = url.pathname === '/local/live2d-overrides.json' ? 'application/json; charset=utf-8' : types[extname(file)];
    if (path === '..' || path.startsWith(`..${sep}`) || !type || !(await stat(file)).isFile()) {
      response.writeHead(404).end();
      return;
    }
    response.writeHead(200, { 'Content-Type': type, 'Cache-Control': 'no-cache' });
    if (request.method === 'HEAD') response.end();
    else createReadStream(file).on('error', () => response.destroy()).pipe(response);
  } catch {
    response.writeHead(404).end();
  }
});

const port = Number(process.env.PORT ?? 4173);
server.listen(port, '127.0.0.1', () => console.log(`PSPL  http://127.0.0.1:${server.address().port}`));

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.once(signal, () => {
    server.close();
    picoFace.close();
    desktop.stopVts();
    desktop.stopVmc();
    process.exit();
  });
}
