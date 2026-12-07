import { createSocket } from 'node:dgram';
import { arkitNamesByPicoIndex, createVmcPreview, createVtsPreview } from './public/tracking.mjs';

function oscString(value) {
  const bytes = Buffer.from(value);
  const padded = Buffer.alloc(Math.ceil((bytes.length + 1) / 4) * 4);
  bytes.copy(padded);
  return padded;
}

export function encodeVmcFrame(shapes, version) {
  return oscBundle(createVmcPreview(shapes, version).map(blendMessage));
}

function oscMessage(address, types, args) {
  const values = args.map((value, index) => {
    if (types[index] === 's') return oscString(value);
    const bytes = Buffer.alloc(4);
    if (types[index] === 'i') bytes.writeInt32BE(value);
    else bytes.writeFloatBE(value);
    return bytes;
  });
  const packet = Buffer.concat([oscString(address), oscString(',' + types), ...values]);
  const size = Buffer.alloc(4);
  size.writeInt32BE(packet.length);
  return Buffer.concat([size, packet]);
}

const oscBundle = (messages) => Buffer.concat([oscString('#bundle'), Buffer.from([0, 0, 0, 0, 0, 0, 0, 1]), ...messages]);
const blendMessage = ({ address, args }) => oscMessage(address, args.length ? 'sf' : '', args);

export function encodeVmcPackets(shapes, version, head, seconds = performance.now() / 1000) {
  const messages = [
    oscMessage('/VMC/Ext/OK', 'iii', [1, 3, 0]),
    oscMessage('/VMC/Ext/T', 'f', [seconds]),
  ];
  if (head) {
    const [x, y, z] = head.position;
    const [rx, ry, rz, rw] = head.rotation;
    messages.push(oscMessage('/VMC/Ext/Bone/Pos', 'sfffffff', ['Head', x, y, -z, -rx, -ry, rz, rw]));
  }
  messages.push(...createVmcPreview(shapes, version).map(blendMessage));
  const packets = [];
  let size = 16;
  let group = [];
  for (const message of messages) {
    if (size + message.length > 1200) {
      packets.push(oscBundle(group));
      group = [];
      size = 16;
    }
    group.push(message);
    size += message.length;
  }
  packets.push(oscBundle(group));
  return packets;
}

function motionHead(value) {
  const { rotation, position } = value ?? {};
  if (!Array.isArray(rotation) || rotation.length !== 4 || rotation.some((n) => !Number.isFinite(n)) ||
      !Array.isArray(position) || position.length !== 3 || position.some((n) => !Number.isFinite(n))) return undefined;
  const magnitude = Math.hypot(...rotation);
  if (magnitude < 0.001) return undefined;
  return { rotation: rotation.map((value) => value / magnitude), position };
}

const portNumber = (port) => {
  if (!Number.isInteger(port) || port < 1024 || port > 65535) throw new Error('端口范围为 1024–65535。');
  return port;
};
const identity = { pluginName: 'PSPL Spatial Assistant', pluginDeveloper: 'PSPL' };

export class DesktopOutputs {
  #vts;
  #vmc;
  #vtsState = 'idle';
  #error = '';
  #timer;
  #token;
  #request = 0;
  #inputs;
  #vtsFrames = 0;
  #sourceAt = 0;
  #vtsModelLoaded;

  constructor({ Socket = WebSocket, makeUdp = createSocket } = {}) {
    this.Socket = Socket;
    this.makeUdp = makeUdp;
  }

  status() {
    return {
      vts: this.#vtsState, error: this.#error, vtsFrames: this.#vtsFrames,
      vtsModelLoaded: this.#vtsModelLoaded, inputActive: Date.now() - this.#sourceAt < 1200,
      vmc: this.#vmc ? { port: this.#vmc.port, version: this.#vmc.version, frames: this.#vmc.frames } : null,
    };
  }

  #send(socket, messageType, data) {
    socket.send(JSON.stringify({ apiName: 'VTubeStudioPublicAPI', apiVersion: '1.0', requestID: `pspl-${++this.#request}`, messageType, data }));
  }

  startVts(port) {
    const address = `ws://127.0.0.1:${portNumber(port)}`;
    this.stopVts();
    const socket = new this.Socket(address);
    this.#vts = socket;
    this.#vtsState = 'connecting';
    const fail = (message) => {
      if (this.#vts !== socket) return;
      this.stopVts();
      this.#vtsState = 'error';
      this.#error = message;
    };
    this.#timer = setTimeout(() => fail('VTS 授权超时。请打开插件 API 并允许 PSPL。'), 90000);
    socket.addEventListener('open', () => {
      if (this.#vts !== socket) return;
      this.#vtsState = 'authorizing';
      if (this.#token) this.#send(socket, 'AuthenticationRequest', { ...identity, authenticationToken: this.#token });
      else this.#send(socket, 'AuthenticationTokenRequest', identity);
    });
    socket.addEventListener('message', ({ data }) => {
      if (this.#vts !== socket) return;
      let message;
      try { message = JSON.parse(data); } catch { return; }
      if (message.messageType === 'AuthenticationTokenResponse') {
        this.#token = message.data.authenticationToken;
        this.#send(socket, 'AuthenticationRequest', { ...identity, authenticationToken: this.#token });
      } else if (message.messageType === 'AuthenticationResponse') {
        if (message.data.authenticated) {
          clearTimeout(this.#timer);
          this.#vtsState = 'live';
          this.#send(socket, 'InputParameterListRequest');
        } else {
          this.#token = undefined;
          this.#send(socket, 'AuthenticationTokenRequest', identity);
        }
      } else if (message.messageType === 'InputParameterListResponse') {
        this.#inputs = new Map((message.data?.defaultParameters ?? []).map((parameter) => [parameter.name, parameter]));
        this.#vtsModelLoaded = message.data?.modelLoaded;
      } else if (message.messageType === 'InjectParameterDataResponse') {
        this.#vtsFrames++;
        this.#error = '';
      } else if (message.messageType === 'APIError') {
        const detail = `VTube Studio 拒绝请求（${Number(message.data?.errorID) || 'API'}）。`;
        if (this.#vtsState === 'live') this.#error = detail;
        else fail(detail);
      }
    });
    socket.addEventListener('error', () => fail('无法连接 VTube Studio。请检查插件 API 和端口。'));
    socket.addEventListener('close', () => fail('VTube Studio 连接已关闭。'));
    return this.status();
  }

  stopVts() {
    const socket = this.#vts;
    this.#vts = undefined;
    clearTimeout(this.#timer);
    if (socket && socket.readyState < 2) socket.close();
    this.#vtsState = 'idle';
    this.#inputs = undefined;
    this.#vtsModelLoaded = undefined;
    this.#vtsFrames = 0;
    this.#error = '';
    return this.status();
  }

  startVmc(port, version) {
    portNumber(port);
    if (!['0.x', '1.0', 'arkit'].includes(version)) throw new Error('请选择 VRM 0.x、1.0 或 ARKit 通道。');
    this.stopVmc();
    const socket = this.makeUdp('udp4');
    this.#vmc = { port, version, socket, frames: 0 };
    socket.on('error', () => { if (this.#vmc?.socket === socket) this.stopVmc(); });
    return this.status();
  }

  stopVmc() {
    const vmc = this.#vmc;
    this.#vmc = undefined;
    if (vmc) {
      try { vmc.socket.close(); }
      catch (error) { if (error.code !== 'ERR_SOCKET_DGRAM_NOT_RUNNING') throw error; }
    }
    return this.status();
  }

  frame(input) {
    const shapes = input?.coefficients ?? input;
    if (!shapes || arkitNamesByPicoIndex.some((name) => !Number.isFinite(shapes[name]) || shapes[name] < 0 || shapes[name] > 1)) {
      throw new Error('需要一帧完整且已归一化的 ARKit 系数。');
    }
    const head = motionHead(input?.head);
    this.#sourceAt = Date.now();
    if (this.#vtsState === 'live' && this.#vts?.readyState === 1 && this.#vts.bufferedAmount < 8192) {
      const preview = createVtsPreview(shapes, head);
      if (this.#inputs) {
        preview.data.parameterValues = preview.data.parameterValues.flatMap(({ id, value }) => {
          const spec = this.#inputs.get(id);
          if (!spec) return [];
          const clamped = Number.isFinite(spec.min) && Number.isFinite(spec.max) ? Math.min(spec.max, Math.max(spec.min, value)) : value;
          return [{ id, value: clamped }];
        });
      } else {
        preview.data.parameterValues = preview.data.parameterValues.slice(0, 4);
      }
      if (preview.data.parameterValues.length) this.#send(this.#vts, preview.messageType, preview.data);
    }
    if (this.#vmc) {
      const vmc = this.#vmc;
      const { socket, port, version } = vmc;
      const packets = encodeVmcPackets(shapes, version, head);
      packets.forEach((packet, index) => socket.send(packet, port, '127.0.0.1', (error) => {
        if (this.#vmc !== vmc) return;
        if (error) this.stopVmc();
        else if (index === packets.length - 1) vmc.frames++;
      }));
    }
    return this.status();
  }
}
