import { randomBytes } from 'node:crypto';
import { createReadStream } from 'node:fs';
import { stat } from 'node:fs/promises';
import { createServer } from 'node:http';
import { isIP } from 'node:net';
import { resolve } from 'node:path';
import { pipeline } from 'node:stream/promises';
import { pathToFileURL } from 'node:url';
import { signRequest } from '../bilibili.mjs';

const prefix = '/PSPL';
const biliApi = 'https://live-open.biliapi.com/v2/app';
const models = [
  { id: 'lapan', name: 'Lapan', format: 'VRM', file: 'lapan.vrm', type: 'model/gltf-binary' },
  { id: 'dafeyu', name: '大肥鱼', format: 'Live2D', file: 'dafeyu.zip', type: 'application/zip' },
];
const leaseMs = 90_000;
const startLimit = 8;
const maxSessions = 200;

class ApiError extends Error {
  constructor(status, code, message) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

function json(res, status, value, head = false) {
  const body = JSON.stringify(value);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(head ? undefined : body);
}

async function readIdentity(req) {
  let length = 0;
  const parts = [];
  if (Number(req.headers['content-length']) > 1024) {
    req.resume();
    throw new ApiError(413, 413, '请求过大。');
  }
  for await (const chunk of req.iterator({ destroyOnReturn: false })) {
    length += chunk.length;
    if (length > 1024) {
      req.resume();
      throw new ApiError(413, 413, '请求过大。');
    }
    parts.push(chunk);
  }
  let code;
  try { code = JSON.parse(Buffer.concat(parts).toString('utf8'))?.code; } catch { }
  if (typeof code !== 'string' || !code.trim() || code.length > 128) {
    throw new ApiError(400, 400, '请输入有效的主播身份码。');
  }
  return code.trim();
}

export function createPsplServer({ env = process.env, fetchRequest = fetch } = {}) {
  const { BILIBILI_APP_ID: appId, BILIBILI_ACCESS_KEY_ID: accessKey, BILIBILI_ACCESS_KEY_SECRET: secret } = env;
  const configured = /^[1-9]\d{0,18}$/.test(appId ?? '') && BigInt(appId) <= 9223372036854775807n && !!(accessKey && secret);
  const assetsDir = resolve(env.PSPL_ASSET_DIR || 'pspl-assets');
  const sessions = new Map();
  const limits = new Map();
  let pendingStarts = 0;

  async function upstream(action, body) {
    let response;
    let result;
    try {
      response = await fetchRequest(`${biliApi}/${action}`, {
        method: 'POST', body, redirect: 'error', headers: signRequest(body, accessKey, secret),
        signal: AbortSignal.timeout(6500),
      });
      result = await response.json();
    } catch {
      throw new ApiError(502, 502, '服务器暂时无法连接哔哩哔哩开放平台。');
    }
    if (!response.ok || result?.code !== 0) {
      const code = Number.isSafeInteger(result?.code) && result.code !== 0 ? result.code : response.status;
      throw new ApiError(502, code, `哔哩哔哩开放平台返回错误（${code}）。`);
    }
    return result.data;
  }

  function endSession(gameId) {
    return upstream('end', `{"game_id":${JSON.stringify(gameId)},"app_id":${appId}}`);
  }

  function prune() {
    const now = Date.now();
    for (const [key, limit] of limits) if (limit.until <= now) limits.delete(key);
    for (const [token, session] of sessions) {
      if (session.expires <= now && !session.busy) {
        sessions.delete(token);
        void endSession(session.gameId).catch(() => {});
      }
    }
  }

  async function openSession(req) {
    prune();
    const peer = req.socket.remoteAddress;
    const forwarded = req.headers['x-real-ip'];
    const trustedProxy = env.PSPL_TRUST_PROXY === '1' && ['127.0.0.1', '::1', '::ffff:127.0.0.1'].includes(peer);
    const address = trustedProxy && typeof forwarded === 'string' && isIP(forwarded) ? forwarded : peer;
    const limit = limits.get(address) ?? { count: 0, until: Date.now() + 60_000 };
    if (limit.count >= startLimit || (!limits.has(address) && limits.size >= 4096) || sessions.size + pendingStarts >= maxSessions) {
      throw new ApiError(429, 429, '连接请求过多，请稍后重试。');
    }
    limit.count++;
    limits.set(address, limit);
    pendingStarts++;
    try {
      const code = await readIdentity(req);
      const data = await upstream('start', `{"code":${JSON.stringify(code)},"app_id":${appId}}`);
      const gameId = data?.game_info?.game_id;
      const auth = data?.websocket_info?.auth_body;
      const links = data?.websocket_info?.wss_link;
      const validGame = (typeof gameId === 'string' && gameId.length > 0) || Number.isSafeInteger(gameId);
      if (!validGame || typeof auth !== 'string' || !auth || !Array.isArray(links) || !links.some((link) => typeof link === 'string' && link.startsWith('wss://'))) {
        if (validGame) await endSession(gameId).catch(() => {});
        throw new ApiError(502, 502, '哔哩哔哩未返回完整的弹幕连接信息。');
      }
      const token = randomBytes(32).toString('base64url');
      sessions.set(token, { gameId, expires: Date.now() + leaseMs, busy: false });
      return {
        pspl_session: token,
        game_info: { game_id: gameId },
        anchor_info: { room_id: data?.anchor_info?.room_id ?? '' },
        websocket_info: { auth_body: auth, wss_link: links.filter((link) => typeof link === 'string' && link.startsWith('wss://')) },
      };
    } finally {
      pendingStarts--;
    }
  }

  async function updateSession(req, action) {
    req.resume();
    const token = req.headers.authorization?.match(/^Bearer ([\w-]{43})$/)?.[1];
    const session = sessions.get(token);
    if (!session || session.expires <= Date.now()) throw new ApiError(401, 401, '弹幕会话已失效，请重新连接。');
    if (session.busy) throw new ApiError(409, 409, '弹幕会话正在处理另一条请求。');
    session.busy = true;
    try {
      if (action === 'end') {
        await endSession(session.gameId);
        sessions.delete(token);
      } else {
        await upstream('heartbeat', JSON.stringify({ game_id: session.gameId }));
        session.expires = Date.now() + leaseMs;
      }
      return {};
    } finally {
      session.busy = false;
    }
  }

  async function serve(req, res) {
    const path = req.url?.split('?', 1)[0];
    const head = req.method === 'HEAD';
    const action = path?.match(/^\/PSPL\/bilibili\/(start|heartbeat|end)$/)?.[1];
    if (action && req.method === 'POST') {
      if (!configured) throw new ApiError(503, 503, '弹幕服务尚未配置。');
      const data = action === 'start' ? await openSession(req) : await updateSession(req, action);
      return json(res, 200, { code: 0, data });
    }
    const model = models.find((entry) => path === `${prefix}/models/${entry.file}`);
    const index = path === prefix || path === `${prefix}/`;
    const manifest = path === `${prefix}/manifest.json`;
    if (!action && !model && !index && !manifest) throw new ApiError(404, 404, '页面不存在。');
    if (action || (req.method !== 'GET' && !head)) throw new ApiError(405, 405, '请求方式不受支持。');
    if (model) {
      const file = resolve(assetsDir, model.file);
      const info = await stat(file).catch(() => null);
      if (!info?.isFile()) throw new ApiError(404, 404, '模型暂未提供。');
      res.writeHead(200, { 'Content-Type': model.type, 'Content-Length': info.size, 'Content-Disposition': `attachment; filename="${model.file}"` });
      if (head) return res.end();
      return pipeline(createReadStream(file), res);
    }
    const available = [];
    for (const { id, name, format, file } of models) {
      const info = await stat(resolve(assetsDir, file)).catch(() => null);
      if (info?.isFile()) available.push({ id, name, format, size: info.size, url: `${prefix}/models/${file}` });
    }
    if (manifest) return json(res, 200, { models: available, danmaku: configured }, head);
    const links = available.map(({ name, format, url }) => `<li><a href="${url}">${name} (${format})</a></li>`).join('');
    const html = `<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>PSPL 模型</title><main><h1>PSPL 模型</h1>${links ? `<ul>${links}</ul>` : '<p>暂无模型下载。</p>'}</main></html>`;
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
    res.end(head ? undefined : html);
  }

  const server = createServer((req, res) => {
    void serve(req, res).catch((error) => {
      if (res.headersSent || res.destroyed) return res.destroy();
      req.resume();
      const failure = error instanceof ApiError ? error : new ApiError(500, 500, 'PSPL 服务暂时不可用。');
      json(res, failure.status, { code: failure.code, message: failure.message }, req.method === 'HEAD');
    });
  });
  server.requestTimeout = 15_000;
  const cleanup = setInterval(prune, 15_000);
  cleanup.unref();
  server.once('close', () => clearInterval(cleanup));
  return server;
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  const port = Number(process.env.PSPL_PORT || 8767);
  createPsplServer().listen(port, process.env.PSPL_HOST || '127.0.0.1');
}
