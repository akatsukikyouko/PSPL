import { loadPreparedLive2d, loadVrm } from './models.mjs';
import { toArkit } from './tracking.mjs';
import { bindWebVrmMotion } from './web-vrm-motion.mjs';
import './green-controls.mjs';

const host = document.querySelector('main');
const status = document.querySelector('#status');
const lifetime = new AbortController();
const base = new URL('.', location.href);
let frame = toArkit(new Float32Array(52));
let motion = {};
// Exposed so a headless check can read what the page actually received and applied.
globalThis.psplDebug = {
  get frame() { return frame; },
  get motion() { return motion; },
  get kind() { return document.querySelector('main')?.dataset.modelKind; },
};
let modelId;
let activeAvatar;
let unmount;
let blend = 0;
let lastFrame = performance.now();
let animationFrame;

function showStatus(message) {
  status.textContent = message;
  status.hidden = !message;
}

function disposeAvatar() {
  unmount?.();
  activeAvatar?.dispose();
  activeAvatar = undefined;
  unmount = undefined;
}

async function checkedFetch(url) {
  const response = await fetch(url, { cache: 'no-store', signal: lifetime.signal });
  if (!response.ok) throw new Error('无法读取 PSPL 的角色或动捕数据。');
  return response;
}

async function loadModel(model) {
  const location = new URL(`${encodeURIComponent(model.id)}/`, base);
  let next;
  if (model.kind === 'live2d') {
    const manifest = await (await checkedFetch(new URL('manifest.json', location))).json();
    const assets = new URL('live2d-assets/', location);
    const settings = manifest.settings.split('/').map(encodeURIComponent).join('/');
    next = await loadPreparedLive2d(new URL(settings, assets).href, manifest.hiddenParts, host, () => frame, {
      spatial: true, assetRoot: assets.pathname, readView: () => blend, readHead: () => motion.head,
    });
  } else {
    const file = await (await checkedFetch(new URL('avatar.vrm', location))).blob();
    next = await loadVrm(file, host, () => frame, {
      readView: () => blend, readYaw: () => motion.yaw,
      attachMotion: (humanoid, axes) => bindWebVrmMotion(humanoid, () => motion, axes),
    });
  }
  if (modelId !== model.id || lifetime.signal.aborted) {
    next.dispose();
    return;
  }
  disposeAvatar();
  try {
    activeAvatar = next;
    unmount = next.mount();
    host.dataset.modelKind = model.kind;
    showStatus('');
    applyFraming();
  } catch (error) {
    disposeAvatar();
    throw error;
  }
}

const bustMode = new URLSearchParams(location.search).has('bust');

function animate(now) {
  // The OBS page shows the whole body by default; bust framing is opt-in via ?bust because a
  // cropped head reads as "the model is cut off" in the stream.
  const target = bustMode && motion.bust ? 1 : 0;
  blend += (target - blend) * (1 - Math.exp(-Math.min(now - lastFrame, 50) / 75));
  lastFrame = now;
  animationFrame = requestAnimationFrame(animate);
  if (++reportTicks % 60 === 0) report();
}

let reportTicks = 0;
function report() {
  const values = [
    `jaw=${(frame?.jawOpen ?? 0).toFixed(3)}`,
    `blink=${(frame?.eyeBlinkLeft ?? 0).toFixed(3)}`,
    `expressions=${globalThis.psplVrmExpressions ? 1 : 0}`,
    `kind=${host.dataset.modelKind ?? 'none'}`,
  ].join('&');
  fetch(new URL(`report?${values}`, base), { cache: 'no-store', signal: lifetime.signal }).catch(() => {});
}

// Mouse controls so the OBS operator can frame the avatar without touching the headset.
let dragging = false;
let lastPointerX = 0;
let lastPointerY = 0;
host.addEventListener('pointerdown', (event) => {
  dragging = true;
  lastPointerX = event.clientX;
  lastPointerY = event.clientY;
  host.setPointerCapture?.(event.pointerId);
});
host.addEventListener('pointerup', () => { dragging = false; });
host.addEventListener('pointercancel', () => { dragging = false; });
host.addEventListener('pointermove', (event) => {
  if (!dragging || !activeAvatar?.controls) return;
  const dx = event.clientX - lastPointerX;
  const dy = event.clientY - lastPointerY;
  lastPointerX = event.clientX;
  lastPointerY = event.clientY;
  if (event.shiftKey) activeAvatar.controls.orbit(dx, dy);
  else activeAvatar.controls.pan(dx, dy);
});
host.addEventListener('wheel', (event) => {
  if (!activeAvatar?.controls) return;
  event.preventDefault();
  activeAvatar.controls.zoom(event.deltaY > 0 ? 0.94 : 1.06);
}, { passive: false });
host.addEventListener('dblclick', () => activeAvatar?.controls?.reset());

// OBS browser sources swallow pointer input unless "Interact" is enabled, so the same framing
// can be set from the URL: ?zoom=1.4&x=60&y=-20
const framing = new URLSearchParams(location.search);
function applyFraming() {
  const controls = activeAvatar?.controls;
  if (!controls) return;
  const zoom = Number(framing.get('zoom'));
  if (Number.isFinite(zoom) && zoom > 0) controls.zoom(zoom);
  const x = Number(framing.get('x') ?? 0);
  const y = Number(framing.get('y') ?? 0);
  if (Number.isFinite(x) && Number.isFinite(y) && (x || y)) controls.pan(-x * 250, y * 250);
}
animationFrame = requestAnimationFrame(animate);

const gain = Number(new URLSearchParams(location.search).get('gain') ?? 1) || 1;

async function readMotion() {
  while (!lifetime.signal.aborted) {
    const start = performance.now();
    let interval = 40;
    try {
      const next = await (await checkedFetch(new URL('frame', base))).json();
      if (next.coefficients && Object.keys(next.coefficients).length) {
        // ?gain= lets the stream match the headset's amplitude without code changes.
        frame = gain === 1
          ? next.coefficients
          : Object.fromEntries(Object.entries(next.coefficients).map(([key, value]) => [key, value * gain]));
      }
      motion = next;
      if (next.model?.id !== modelId) {
        modelId = next.model?.id;
        if (next.model) {
          const requestedModel = next.model;
          showStatus('正在加载角色…');
          loadModel(requestedModel).catch((error) => {
            if (modelId === requestedModel.id && !lifetime.signal.aborted) showStatus(error.message);
          });
        } else {
          disposeAvatar();
          delete host.dataset.modelKind;
        }
      }
      if (!next.model) showStatus(next.status || '等待 PSPL 中的角色…');
    } catch {
      if (lifetime.signal.aborted) break;
      modelId = undefined;
      disposeAvatar();
      delete host.dataset.modelKind;
      showStatus('等待 PSPL 网页推送连接…');
      interval = 700;
    }
    await new Promise((resolve) => setTimeout(resolve, Math.max(0, interval - (performance.now() - start))));
  }
}
readMotion();

addEventListener('pagehide', () => {
  lifetime.abort();
  cancelAnimationFrame(animationFrame);
  disposeAvatar();
}, { once: true });
