import * as THREE from 'three';
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js';
import { VRMLoaderPlugin } from '@pixiv/three-vrm';
import { readFileSync } from 'node:fs';

globalThis.self = globalThis;
globalThis.URL.createObjectURL = () => 'blob:mock';
globalThis.createImageBitmap = async () => ({ width: 1, height: 1, close() {} });

const buffer = readFileSync(process.argv[2]);
const arrayBuffer = buffer.buffer.slice(buffer.byteOffset, buffer.byteOffset + buffer.byteLength);

const loader = new GLTFLoader();
loader.register((parser) => new VRMLoaderPlugin(parser));

const gltf = await new Promise((resolve, reject) => {
  loader.parse(arrayBuffer, '', resolve, reject);
});

const vrm = gltf.userData.vrm;
if (!vrm) {
  console.log('NO VRM in userData');
  process.exit(1);
}
console.log('metaVersion:', vrm.meta?.metaVersion);
const manager = vrm.expressionManager;
console.log('expressionManager:', Boolean(manager));
console.log('preset expressions:', Object.keys(manager?.expressionMap ?? {}).sort());

const names = new Set();
vrm.scene.traverse((node) => {
  for (const name of Object.keys(node.morphTargetDictionary ?? {})) names.add(name);
});
console.log('morph targets:', [...names].sort().slice(0, 40));
console.log('morph count:', names.size);

// Reproduce models.mjs channel matching for a few key channels.
const channelNames = ['jawOpen', 'eyeBlinkLeft', 'eyeBlinkRight', 'mouthSmileLeft', 'mouthClose'];
const custom = new Map(channelNames.flatMap((name) => {
  const actual = Object.keys(manager?.expressionMap ?? {}).find((key) => key.toLowerCase() === name.toLowerCase());
  return actual ? [[name, actual]] : [];
}));
const direct = [];
vrm.scene.traverse((node) => {
  for (const [name] of Object.entries(node.morphTargetDictionary ?? {})) {
    const normalized = name.replace(/_L$/i, 'Left').replace(/_R$/i, 'Right').toLowerCase();
    const blinkAlias = { blinkleft: 'eyeBlinkLeft', blinkright: 'eyeBlinkRight' }[normalized];
    const channel = blinkAlias ?? channelNames.find((value) => value.toLowerCase() === normalized);
    if (channel && !custom.has(channel)) direct.push([channel, name]);
  }
});
console.log('custom map:', [...custom.entries()]);
console.log('direct map:', direct);
