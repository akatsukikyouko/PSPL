import assert from 'node:assert/strict';
import { test } from 'node:test';
import { decodePicoFace } from '../pico-face.mjs';

test('PICO Connect face packets map their expression slots to ARKit names', () => {
  for (const size of [908, 912]) {
    const packet = Buffer.alloc(size);
    packet[2] = 2;
    packet.writeFloatLE(0.75, 24 + 7 * 4);
    packet.writeFloatLE(0.5, 24 + 28 * 4);
    packet.writeFloatLE(1.25, 24 + 38 * 4);

    const frame = decodePicoFace(packet);
    assert.equal(Object.keys(frame).length, 52);
    assert.equal(frame.jawOpen, 0.75);
    assert.equal(frame.eyeBlinkLeft, 0.5);
    assert.equal(frame.eyeBlinkRight, 1);
  }
});

test('PICO Connect face decoder rejects incomplete and invalid packets', () => {
  const packet = Buffer.alloc(908);
  assert.equal(decodePicoFace(packet), null);
  packet[2] = 2;
  assert.equal(decodePicoFace(packet.subarray(0, 907)), null);
  packet.writeFloatLE(NaN, 24 + 7 * 4);
  assert.equal(decodePicoFace(packet), null);
});

test('PICO legacy socket accepts the 892-byte body without confusing it with a header packet', () => {
  const packet = Buffer.alloc(892);
  packet.writeFloatLE(0.75, 8 + 7 * 4);
  assert.equal(decodePicoFace(packet, 29763).jawOpen, 0.75);
  assert.equal(decodePicoFace(packet, 29765), null);
  assert.equal(decodePicoFace(packet.subarray(0, -1), 29763), null);
});
