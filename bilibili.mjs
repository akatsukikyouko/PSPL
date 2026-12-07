import { createHash, createHmac, randomUUID } from 'node:crypto';
import { brotliDecompressSync, inflateSync } from 'node:zlib';

const api = 'https://live-open.biliapi.com';
const headerLength = 16;
const packetLimit = 4 * 1024 * 1024;

export function signRequest(body, accessKey, secret, timestamp = Math.floor(Date.now() / 1000), nonce = randomUUID()) {
  const headers = {
    'x-bili-accesskeyid': accessKey,
    'x-bili-content-md5': createHash('md5').update(body).digest('hex'),
    'x-bili-signature-method': 'HMAC-SHA256',
    'x-bili-signature-nonce': nonce,
    'x-bili-signature-version': '1.0',
    'x-bili-timestamp': String(timestamp),
  };
  const signingText = Object.keys(headers).sort().map((key) => `${key}:${headers[key]}`).join('\n');
  return {
    ...headers,
    authorization: createHmac('sha256', secret).update(signingText).digest('hex'),
    accept: 'application/json',
    'content-type': 'application/json',
  };
}

export function encodePacket(operation, data = '') {
  const body = Buffer.from(data);
  const packet = Buffer.alloc(headerLength + body.length);
  packet.writeUInt32BE(packet.length, 0);
  packet.writeUInt16BE(headerLength, 4);
  packet.writeUInt16BE(1, 6);
  packet.writeUInt32BE(operation, 8);
  packet.writeUInt32BE(1, 12);
  body.copy(packet, headerLength);
  return packet;
}

export function* decodePackets(bytes, depth = 0) {
  if (bytes.length > packetLimit || depth > 2) throw new RangeError('Invalid packet size.');
  for (let offset = 0; offset < bytes.length;) {
    if (bytes.length - offset < headerLength) throw new RangeError('Incomplete packet header.');
    const length = bytes.readUInt32BE(offset);
    const header = bytes.readUInt16BE(offset + 4);
    const version = bytes.readUInt16BE(offset + 6);
    const operation = bytes.readUInt32BE(offset + 8);
    if (header < headerLength || length < header || length > bytes.length - offset) throw new RangeError('Incomplete packet.');
    const payload = bytes.subarray(offset + header, offset + length);
    if (version === 2 || version === 3) {
      const decompress = version === 2 ? inflateSync : brotliDecompressSync;
      yield* decodePackets(decompress(payload, { maxOutputLength: packetLimit }), depth + 1);
    } else if (version === 0 || version === 1) {
      yield { operation, payload };
    }
    offset += length;
  }
}

export class BilibiliChat {
  #session;
  #status = 'idle';
  #info = '';
  #messages = [];

  constructor({ appId, accessKey, secret, fetchRequest = fetch, Socket = WebSocket }) {
    this.appId = appId;
    this.accessKey = accessKey;
    this.secret = secret;
    this.fetchRequest = fetchRequest;
    this.Socket = Socket;
    this.configured = !!(accessKey && secret && /^[1-9]\d{0,18}$/.test(appId ?? '') && BigInt(appId) <= 9223372036854775807n);
  }

  status() {
    return { status: this.#status, info: this.#info, room: this.#session?.room ?? '', messages: [...this.#messages], configured: this.configured };
  }

  async #request(action, fields, includeAppId = true) {
    const plain = JSON.stringify(fields);
    const body = includeAppId ? `${plain.slice(0, -1)},"app_id":${this.appId}}` : plain;
    let response;
    let result;
    try {
      response = await this.fetchRequest(`${api}/v2/app/${action}`, {
        method: 'POST', body, redirect: 'error',
        headers: signRequest(body, this.accessKey, this.secret),
        signal: AbortSignal.timeout(8000),
      });
      result = await response.json();
    } catch {
      throw new Error('无法连接哔哩哔哩开放平台，请稍后重试。');
    }
    if (!response.ok || result?.code !== 0) {
      const code = Number.isSafeInteger(result?.code) ? result.code : response.status;
      if (code === 4002) throw new Error('B 站签名未通过（4002）。请核对直播开放平台的 Access Key ID 和 Secret。');
      throw new Error(`哔哩哔哩开放平台返回错误（${code}）。`);
    }
    return result.data;
  }

  async start(code) {
    if (!this.configured) throw new Error('本地服务还未配置哔哩哔哩开放平台的项目 ID 和开发密钥。');
    if (typeof code !== 'string' || !code.trim() || code.length > 128) throw new Error('请输入有效的主播身份码。');
    if (this.#session) throw new Error('已有弹幕会话，请先断开连接。');
    const session = { timers: [], closed: false };
    this.#session = session;
    this.#status = 'connecting';
    this.#info = '';
    this.#messages = [];
    session.startRequest = this.#request('start', { code: code.trim() }).then((data) => {
      session.gameId = data?.game_info?.game_id;
      session.room = data?.anchor_info?.room_id ?? '';
      return data;
    });
    try {
      const data = await session.startRequest;
      if (!session.closed) this.#connect(session, data?.websocket_info);
    } catch (error) {
      if (!session.closed) await this.#finish(session, 'error', error.message);
      throw error;
    }
    return this.status();
  }

  #connect(session, info) {
    const endpoint = info?.wss_link?.find((link) => typeof link === 'string' && link.startsWith('wss://'));
    if (!session.gameId || !endpoint || typeof info?.auth_body !== 'string') throw new Error('哔哩哔哩未返回完整的弹幕连接信息。');
    let socket;
    try { socket = new this.Socket(endpoint); } catch { throw new Error('无法打开哔哩哔哩弹幕连接。'); }
    session.socket = socket;
    socket.binaryType = 'arraybuffer';
    const fail = (message) => { if (!session.closed) void this.#finish(session, 'error', message); };
    const authTimeout = setTimeout(() => fail('弹幕连接认证超时。'), 8000);
    session.timers.push(authTimeout);
    socket.addEventListener('open', () => {
      if (!session.closed) socket.send(encodePacket(7, info.auth_body));
    });
    socket.addEventListener('close', () => fail('弹幕连接已关闭，请重新连接。'));
    socket.addEventListener('error', () => fail('弹幕长连失败，请重新连接。'));
    socket.addEventListener('message', (event) => {
      if (session.closed) return;
      try {
        for (const { operation, payload } of decodePackets(Buffer.from(event.data))) {
          if (operation === 8) {
            const result = JSON.parse(payload.toString());
            if (result?.code !== 0) { fail('哔哩哔哩弹幕长连认证失败。'); return; }
            if (this.#status !== 'connecting') continue;
            clearTimeout(authTimeout);
            this.#status = 'live';
            session.lastHeartbeat = Date.now();
            socket.send(encodePacket(2));
            session.timers.push(setInterval(() => {
              if (Date.now() - session.lastHeartbeat > 45_000) { fail('弹幕连接心跳超时。'); return; }
              if (socket.readyState === 1) socket.send(encodePacket(2));
            }, 20_000));
          } else if (operation === 3) {
            session.lastHeartbeat = Date.now();
          } else if (operation === 5) {
            const message = JSON.parse(payload.toString());
            if (message.cmd === 'LIVE_OPEN_PLATFORM_INTERACTION_END') { fail('哔哩哔哩已结束弹幕推送。'); return; }
            if (this.#status === 'live' && message.cmd === 'LIVE_OPEN_PLATFORM_DM' && typeof message.data?.msg === 'string') {
              this.#messages.push({ id: randomUUID(), name: String(message.data.uname || '观众').slice(0, 80), text: message.data.msg.slice(0, 500) });
              if (this.#messages.length > 30) this.#messages.shift();
            }
          }
        }
      } catch {
        fail('无法解析哔哩哔哩弹幕数据。');
      }
    });
    session.timers.push(setInterval(() => {
      this.#request('heartbeat', { game_id: session.gameId }, false).catch((error) => fail(error.message));
    }, 20_000));
  }

  #finish(session, status, message = '') {
    if (session.cleanup) return session.cleanup;
    session.closed = true;
    session.timers.forEach(clearTimeout);
    if (session.socket && session.socket.readyState < 2) session.socket.close();
    this.#status = 'stopping';
    session.cleanup = (async () => {
      await session.startRequest.catch(() => {});
      if (session.gameId) {
        try { await this.#request('end', { game_id: session.gameId }); }
        catch (error) { message = `${message ? `${message} ` : ''}结束场次时，${error.message}`; status = 'error'; }
      }
      this.#session = undefined;
      this.#status = status;
      this.#info = message;
      if (status === 'idle') this.#messages = [];
    })();
    return session.cleanup;
  }

  async stop() {
    if (this.#session) await this.#finish(this.#session, 'idle');
    else {
      this.#status = 'idle';
      this.#info = '';
      this.#messages = [];
    }
    return this.status();
  }
}
