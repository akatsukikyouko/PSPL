import { loadPreparedLive2d } from './models.mjs';
import { toArkit } from './tracking.mjs';

const status = document.querySelector('#status');
const host = document.querySelector('main');
const neutral = toArkit(new Float32Array(52));
let frame = neutral;
let pose = null;
let face = 0;
let blend = 0;
let from = 0;
let transitionStart = performance.now();
const zoomDurationMs = 400;
const maxSideFeatherPercent = 7;
globalThis.psplUpdateFrame = (next, look, head) => {
  frame = { ...neutral, ...next };
  const view = look ? 1 : 0;
  if (view !== face) {
    from = blend;
    face = view;
    transitionStart = performance.now();
  }
  pose = head;
};

let avatar;
let detach;
let drawSnapshot;
let readPixels;
let renderError;
globalThis.psplReadSnapshot = () => {
  try {
    if (renderError) return 'error:' + renderError;
    return drawSnapshot?.().toDataURL('image/png').slice('data:image/png;base64,'.length);
  } catch (error) {
    return 'error:' + (error.message || '无法读取 Live2D 画面。');
  }
};
globalThis.psplSendSnapshot = () => {
  try {
    if (renderError) return 'error:' + renderError;
    if (!drawSnapshot) return null;
    const start = performance.now();
    const canvas = drawSnapshot();
    window.PSPLFramePort.postMessage(readPixels(canvas));
    return 'sent:' + (performance.now() - start).toFixed(2);
  } catch (error) {
    return 'error:' + (error.message || '无法读取 Live2D 画面。');
  }
};
try {
  const response = await fetch('/live2d-model.json');
  if (!response.ok) throw new Error('找不到头显上的模型。');
  const { settings, hiddenParts } = await response.json();
  const modelUrl = new URL('/live2d-assets/' + settings.split('/').map(encodeURIComponent).join('/'), location.href).href;
  avatar = await loadPreparedLive2d(modelUrl, hiddenParts, host, () => frame, {
    spatial: true, capture: true, readView: () => blend, readHead: () => pose,
  });
  detach = avatar.mount();
  status.hidden = true;
  const canvas = host.querySelector('canvas');
  const output = document.createElement('canvas');
  const paint = output.getContext('2d', { willReadFrequently: true });
  const transparentBlack = (opacity) => `rgba(0,0,0,${opacity})`;
  let previous = performance.now();
  const copyFrame = (source) => {
    if (output.width !== source.width || output.height !== source.height) {
      output.width = source.width;
      output.height = source.height;
    }
    paint.globalCompositeOperation = 'copy';
    paint.drawImage(source, 0, 0);
  };
  readPixels = (source) => {
    if (source !== output) copyFrame(source);
    const { width, height } = output;
    const { data } = paint.getImageData(0, 0, width, height);
    // Android Canvas expects premultiplied RGBA pixels.
    for (let i = 0; i < data.length; i += 4) {
      const alpha = data[i + 3];
      if (alpha === 255) continue;
      const factor = alpha / 255;
      data[i] *= factor;
      data[i + 1] *= factor;
      data[i + 2] *= factor;
    }
    const packet = new Uint8Array(data.length + 4);
    const header = new DataView(packet.buffer);
    header.setUint16(0, width, true);
    header.setUint16(2, height, true);
    packet.set(data, 4);
    return packet.buffer;
  };
  drawSnapshot = () => {
    const now = performance.now();
    const elapsed = Math.min(1, (now - transitionStart) / zoomDurationMs);
    const smooth = elapsed * elapsed * (3 - 2 * elapsed);
    blend = from + (face - from) * smooth;
    const edge = 98 - 14 * blend;
    avatar.drawFrame(Math.min(now - previous, 100));
    previous = now;
    if (blend <= 0.001) return canvas;
    copyFrame(canvas);
    const { width, height } = output;
    paint.globalCompositeOperation = 'destination-in';
    const rim = transparentBlack(1 - blend);
    const bottomFade = paint.createLinearGradient(0, 0, 0, height);
    bottomFade.addColorStop(edge / 100, '#000');
    bottomFade.addColorStop(1, rim);
    paint.fillStyle = bottomFade;
    paint.fillRect(0, 0, width, height);
    const side = maxSideFeatherPercent * blend / 100;
    const sidesFade = paint.createLinearGradient(0, 0, width, 0);
    sidesFade.addColorStop(0, rim);
    sidesFade.addColorStop(side, '#000');
    sidesFade.addColorStop(1 - side, '#000');
    sidesFade.addColorStop(1, rim);
    paint.fillStyle = sidesFade;
    paint.fillRect(0, 0, width, height);
    return output;
  };
} catch (error) {
  renderError = error.message || '无法显示 Live2D 角色。';
  status.textContent = renderError;
}

addEventListener('pagehide', () => {
  detach?.();
  avatar?.dispose();
  avatar = null;
}, { once: true });
