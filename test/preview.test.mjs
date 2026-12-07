import assert from 'node:assert/strict';
import { test } from 'node:test';
import { brotliCompressSync, deflateSync } from 'node:zlib';
import { readFile } from 'node:fs/promises';
import { arkitNamesByPicoIndex, createVmcPreview, createVtsPreview, toArkit } from '../public/tracking.mjs';
import { BilibiliChat, decodePackets, encodePacket, signRequest } from '../bilibili.mjs';
import { encodeVmcFrame } from '../desktop.mjs';

test('PICO index order produces 52 normalized ARKit weights and excludes visemes', () => {
  const raw = new Float32Array(72);
  [raw[7], raw[19], raw[28], raw[38], raw[51], raw[52]] = [1.25, 0.5, 0.75, -0.5, 0.25, 1];
  const shapes = toArkit(raw);
  assert.equal(new Set(arkitNamesByPicoIndex).size, 52);
  assert.equal(Object.keys(shapes).length, 52);
  assert.equal(shapes.jawOpen, 1);
  assert.equal(shapes.mouthSmileLeft, 0.5);
  assert.equal(shapes.eyeBlinkLeft, 0.75);
  assert.equal(shapes.eyeBlinkRight, 0);
  assert.equal(shapes.tongueOut, 0.25);
  assert.throws(() => toArkit([0]), RangeError);
  raw[17] = NaN;
  assert.throws(() => toArkit(raw), TypeError);
});

test('native asset and bridge share the full coefficient map', async () => {
  const file = new URL('../spatial-app/app/src/main/assets/pico-arkit.json', import.meta.url);
  assert.deepEqual(JSON.parse(await readFile(file, 'utf8')), arkitNamesByPicoIndex);
});

test('desktop previews use inverted VTS blink and version-specific VMC names', () => {
  const shapes = { jawOpen: 0.5, eyeBlinkLeft: 0.25, eyeBlinkRight: 1, mouthSmileLeft: 1, mouthSmileRight: 0 };
  const vts = createVtsPreview(shapes);
  assert.equal(vts.messageType, 'InjectParameterDataRequest');
  assert.deepEqual(vts.data.parameterValues[0], { id: 'EyeOpenLeft', value: 0.75 });
  assert.equal(createVmcPreview(shapes, '0.x')[0].args[0], 'Blink_L');
  const vmc = createVmcPreview(shapes, '1.0');
  assert.deepEqual(vmc[0].args, ['blinkLeft', 0.25]);
  assert.equal(vmc.at(-1).address, '/VMC/Ext/Blend/Apply');
});

test('VMC preview encodes real OSC messages, order, numeric types, and immediate bundle time', () => {
  const raw = new Float32Array(72);
  raw[28] = 0.5;
  const shapes = toArkit(raw);
  const packet = encodeVmcFrame(shapes, '0.x');
  assert.deepEqual(packet.subarray(0, 16), Buffer.from('#bundle\0\0\0\0\0\0\0\0\x01'));
  const firstLength = packet.readUInt32BE(16);
  const first = packet.subarray(20, 20 + firstLength);
  assert.ok(first.includes(Buffer.from('/VMC/Ext/Blend/Val\0')));
  assert.ok(first.includes(Buffer.from(',sf\0Blink_L\0')));
  assert.equal(first.readFloatBE(first.length - 4), 0.5);
  assert.ok(packet.includes(Buffer.from('/VMC/Ext/Blend/Apply')));
  assert.equal(createVmcPreview(shapes, 'arkit').length, 53);
});

test('Bilibili packet decoder handles concatenated, zlib, and Brotli messages', () => {
  const message = Buffer.concat([encodePacket(3), encodePacket(5, '{"example":true}')]);
  for (const [version, compress] of [[2, deflateSync], [3, brotliCompressSync]]) {
    const wrapped = encodePacket(5, compress(message));
    wrapped.writeUInt16BE(version, 6);
    const packets = [...decodePackets(wrapped)];
    assert.deepEqual(packets.map(({ operation }) => operation), [3, 5]);
    assert.deepEqual(JSON.parse(packets[1].payload.toString()), { example: true });
  }
  assert.throws(() => [...decodePackets(message.subarray(0, 4))], RangeError);
});

test('Bilibili signed session authenticates, reads text danmaku, and closes cleanly', async () => {
  const requests = [];
  let socket;
  class FakeSocket extends EventTarget {
    readyState = 1;
    sent = [];
    constructor() { super(); socket = this; }
    send(packet) { this.sent.push([...decodePackets(packet)][0].operation); }
    close() { this.readyState = 3; this.dispatchEvent(new Event('close')); }
    receive(op, message) { this.dispatchEvent(new MessageEvent('message', { data: encodePacket(op, JSON.stringify(message)) })); }
  }
  const chat = new BilibiliChat({
    appId: '9007199254740993', accessKey: 'test-key', secret: 'test-secret', Socket: FakeSocket,
    fetchRequest: async (url, request) => {
      requests.push({ url, ...request });
      return Response.json({ code: 0, data: { game_info: { game_id: 'test-game' }, anchor_info: { room_id: 4000 }, websocket_info: { auth_body: '{"test":true}', wss_link: ['wss://example.test'] } } });
    },
  });
  assert.equal((await chat.start('demo-code')).status, 'connecting');
  try {
    assert.equal(requests[0].body, '{"code":"demo-code","app_id":9007199254740993}');
    const headers = requests[0].headers;
    const expected = signRequest(requests[0].body, 'test-key', 'test-secret', headers['x-bili-timestamp'], headers['x-bili-signature-nonce']);
    assert.equal(headers.authorization, expected.authorization);
    assert.match(headers.authorization, /^[a-f\d]{64}$/);
    socket.dispatchEvent(new Event('open'));
    socket.receive(8, { code: 0 });
    assert.deepEqual(socket.sent, [7, 2]);
    socket.receive(5, { cmd: 'LIVE_OPEN_PLATFORM_DM', data: { uname: '测试观众', msg: '测试弹幕' } });
    assert.equal(chat.status().status, 'live');
    assert.equal(chat.status().room, 4000);
    assert.equal(chat.status().messages[0].text, '测试弹幕');
  } finally {
    await chat.stop();
  }
  assert.ok(requests.at(-1).url.endsWith('/v2/app/end'));
  assert.match(requests.at(-1).body, /"game_id":"test-game"/);
  assert.deepEqual(chat.status().messages, []);
});
