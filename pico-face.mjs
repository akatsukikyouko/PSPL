import { createSocket } from 'node:dgram';
import { arkitNamesByPicoIndex, toArkit } from './public/tracking.mjs';

const headerPort = 29765;
const legacyPort = 29763;
const faceTimeoutMs = 400;
const ping = Buffer.from('MARCO\0');
const pong = Buffer.from('POLO');

// PICO Connect's legacy StreamingHeader16 layout, documented by UnifiedPicoModule.
// https://github.com/WolalaQAQ/UnifiedPicoModule/blob/main/Protocol/Header16Decoder.cs
export function decodePicoFace(packet, port = headerPort) {
  if (port === legacyPort ? packet.length !== 892 : packet.length < 908 || packet[2] !== 2) return null;
  const start = port === legacyPort ? 8 : 24;
  const weights = arkitNamesByPicoIndex.map((_, index) => packet.readFloatLE(start + index * 4));
  return weights.every(Number.isFinite) ? toArkit(weights) : null;
}

export class PicoFaceInput {
  #sockets = new Map();
  #errors = new Map();
  #frame;
  #packets = 0;
  #rejected = 0;
  #heartbeats = 0;

  start() {
    if (this.#sockets.size) return;
    this.#errors.clear();
    for (const port of [headerPort, legacyPort]) this.#listen(port);
  }

  #listen(port) {
    const socket = createSocket('udp4');
    this.#sockets.set(port, socket);
    socket.on('error', (error) => {
      this.#errors.set(port, error.code);
      if (this.#sockets.delete(port)) socket.close();
    });
    socket.on('message', (packet, peer) => {
      if (packet.equals(ping)) {
        this.#heartbeats++;
        socket.send(pong, peer.port, peer.address, () => {});
        return;
      }
      this.#packets++;
      const coefficients = decodePicoFace(packet, port);
      if (!coefficients) {
        this.#rejected++;
        return;
      }
      const now = performance.now();
      const active = this.#frame && now - this.#frame.receivedAt < faceTimeoutMs;
      if (active && (this.#frame.port !== port || this.#frame.sourcePort !== peer.port)) return;
      this.#frame = { coefficients, receivedAt: now, sourcePort: peer.port, port };
    });
    socket.bind({ port, address: '127.0.0.1', exclusive: true });
  }

  status() {
    const diagnostics = {
      ports: [...this.#sockets.keys()],
      portErrors: Object.fromEntries(this.#errors),
      packets: this.#packets,
      rejected: this.#rejected,
      heartbeats: this.#heartbeats,
    };
    if (!this.#sockets.size) return this.#errors.size ?
      { state: 'error', message: '电脑的面捕 UDP 端口无法打开。', ...diagnostics } :
      { state: 'disabled', ...diagnostics };
    if (!this.#frame || performance.now() - this.#frame.receivedAt >= faceTimeoutMs) {
      return { state: 'waiting', ...diagnostics };
    }
    return { state: 'live', coefficients: this.#frame.coefficients, port: this.#frame.port, ...diagnostics };
  }

  close() {
    for (const socket of this.#sockets.values()) socket.close();
    this.#sockets.clear();
    this.#frame = undefined;
  }
}
