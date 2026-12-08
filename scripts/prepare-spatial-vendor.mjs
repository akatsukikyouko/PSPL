import { copyFile, mkdir } from 'node:fs/promises';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('..', import.meta.url));
const destination = resolve(root, 'spatial-app/app/src/main/assets/vendor');
const files = {
  'pixi.js': 'pixi.js/dist/browser/pixi.min.js',
  'cubism.js': 'pixi-live2d-display/dist/cubism4.min.js',
  'three.module.js': 'three/build/three.module.js',
  'three.core.js': 'three/build/three.core.js',
  'loaders/GLTFLoader.js': 'three/examples/jsm/loaders/GLTFLoader.js',
  'utils/BufferGeometryUtils.js': 'three/examples/jsm/utils/BufferGeometryUtils.js',
  'three-vrm.js': '@pixiv/three-vrm/lib/three-vrm.module.min.js',
  'licenses/pixi.js.txt': 'pixi.js/LICENSE',
  'licenses/pixi-live2d-display.txt': 'pixi-live2d-display/LICENSE',
  'licenses/three.txt': 'three/LICENSE',
  'licenses/three-vrm.txt': '@pixiv/three-vrm/LICENSE',
};

for (const [name, source] of Object.entries(files)) {
  const target = resolve(destination, name);
  await mkdir(dirname(target), { recursive: true });
  await copyFile(resolve(root, 'node_modules', source), target);
}
