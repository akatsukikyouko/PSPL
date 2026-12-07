import { createPicoDemoFrame, createVmcPreview, createVtsPreview, toArkit } from './tracking.mjs';

const byId = (id) => document.getElementById(id);
const space = byId('space');
const mobile = matchMedia('(max-width: 760px)');
const avatar = { element: byId('avatar') };
const consolePanel = { element: byId('console') };
const chatPanel = { element: byId('chat') };
const objects = [avatar, consolePanel, chatPanel];
const clamp = (value, min, max) => Math.max(min, Math.min(max, value));

function place(item) {
  const width = item.element.offsetWidth * item.scale;
  const height = item.element.offsetHeight * item.scale;
  item.x = clamp(item.x, Math.min(8, (space.clientWidth - width) / 2), space.clientWidth - width - 8);
  item.y = clamp(item.y, 66, space.clientHeight - height - 10);
  item.element.style.transform = `translate3d(${item.x}px, ${item.y}px, 0) scale(${item.scale})`;
}

function resetLayout() {
  const width = space.clientWidth;
  const height = space.clientHeight;
  const scale = clamp((width - 36) / 1090, 0.57, 1);
  const left = (width - 1090 * scale) / 2;
  for (const [item, offset, y] of [[avatar, 20, -22], [consolePanel, 462, -6], [chatPanel, 826, -34]]) {
    Object.assign(item, { x: left + offset * scale, y: (height - item.element.offsetHeight * scale) / 2 + y, scale });
    place(item);
  }
}

function bindSpatialHandle(id, item, resize = false) {
  const handle = byId(id);
  let pointer;
  function focusObject() {
    for (const current of objects) current.element.style.zIndex = current === item ? 3 : 2;
  }
  handle.addEventListener('pointerdown', (event) => {
    if (mobile.matches || event.button !== 0 || pointer) return;
    focusObject();
    pointer = { id: event.pointerId, x: event.clientX, y: event.clientY, left: item.x, top: item.y, scale: item.scale };
    handle.setPointerCapture(event.pointerId);
  });
  handle.addEventListener('pointermove', (event) => {
    if (pointer?.id !== event.pointerId) return;
    const dx = event.clientX - pointer.x;
    const dy = event.clientY - pointer.y;
    if (resize) item.scale = clamp(pointer.scale + (dx + dy) / 550, 0.56, 1.35);
    else Object.assign(item, { x: pointer.left + dx, y: pointer.top + dy });
    place(item);
  });
  handle.addEventListener('lostpointercapture', () => { pointer = undefined; });
  handle.addEventListener('keydown', (event) => {
    const movement = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] }[event.key];
    if (!movement || mobile.matches) return;
    event.preventDefault();
    focusObject();
    if (resize) item.scale = clamp(item.scale + (movement[0] + movement[1]) * 0.06, 0.56, 1.35);
    else {
      item.x += movement[0] * 12;
      item.y += movement[1] * 12;
    }
    place(item);
  });
}

bindSpatialHandle('avatar-grip', avatar);
bindSpatialHandle('console-grip', consolePanel);
bindSpatialHandle('chat-grip', chatPanel);
bindSpatialHandle('resize', consolePanel, true);
byId('avatar-size').addEventListener('click', () => {
  avatar.scale = avatar.scale > 1 ? 0.86 : Math.min(1.19, avatar.scale + 0.15);
  place(avatar);
});
byId('reset-layout').addEventListener('click', resetLayout);
window.addEventListener('resize', resetLayout);
resetLayout();

const meters = Array.from(document.querySelectorAll('[data-coefficient]'), (meter) => ({
  name: meter.dataset.coefficient,
  output: meter.querySelector('output'),
  progress: meter.querySelector('progress'),
}));
const previews = Array.from(document.querySelectorAll('[data-expression]'));
const poses = { neutral: [], blink: [[28, 1], [38, 0.98]], mouth: [[7, 0.94]], smile: [[19, 0.91], [21, 0.89]] };
const playback = byId('playback');
let playing = !matchMedia('(prefers-reduced-motion: reduce)').matches;
let shapes;
let elapsed = 0;

function showFrame(weights, pose = 0) {
  shapes = toArkit(weights);
  for (const meter of meters) {
    const value = shapes[meter.name];
    meter.progress.value = value;
    meter.output.firstChild.data = String(Math.round(value * 100)).padStart(2, '0');
  }
  avatar.element.style.setProperty('--pose', `${pose}deg`);
}

function setPlaying(value) {
  playing = value;
  playback.setAttribute('aria-pressed', String(playing));
  byId('playback-symbol').textContent = playing ? 'Ⅱ' : '▶';
  byId('playback-label').textContent = playing ? '暂停演示' : '播放演示';
  byId('tracking-status').textContent = playing ? '模拟追踪' : '模拟帧已暂停';
  if (playing) previews.forEach((button) => button.setAttribute('aria-pressed', 'false'));
}

playback.addEventListener('click', () => setPlaying(!playing));
for (const button of previews) {
  button.addEventListener('click', () => {
    setPlaying(false);
    for (const current of previews) current.setAttribute('aria-pressed', String(current === button));
    const weights = new Float32Array(72);
    for (const [index, weight] of poses[button.dataset.expression]) weights[index] = weight;
    showFrame(weights);
  });
}

let lastSample = performance.now();
function tick(now) {
  if (now - lastSample >= 1000 / 30) {
    if (playing) {
      elapsed += Math.min(now - lastSample, 100) / 1000;
      showFrame(createPicoDemoFrame(elapsed), Math.sin(elapsed * 0.7) * 1.5);
    }
    lastSample = now;
  }
  requestAnimationFrame(tick);
}
showFrame(createPicoDemoFrame(0));
setPlaying(playing);
requestAnimationFrame(tick);

const modelDialog = byId('model-dialog');
const modelStatus = byId('model-status');
const archiveForm = byId('archive-form');
const archiveModel = byId('archive-model');
const poster = byId('avatar-poster');
let avatarModel;
let modelLoad = 0;
let resolveArchive;

function finishArchive(value) {
  resolveArchive?.(value);
  resolveArchive = undefined;
  archiveForm.hidden = true;
  archiveModel.replaceChildren();
}

function chooseArchive(entries) {
  archiveModel.replaceChildren(...entries.map((entry) => new Option(entry, entry)));
  modelStatus.textContent = 'ZIP 里有多个模型。';
  archiveForm.hidden = false;
  archiveModel.focus();
  return new Promise((resolve) => { resolveArchive = resolve; });
}

archiveForm.addEventListener('submit', (event) => {
  event.preventDefault();
  const choice = archiveModel.value;
  finishArchive(choice);
  modelStatus.textContent = '正在读取模型…';
});

modelDialog.addEventListener('close', () => {
  modelLoad++;
  finishArchive();
});

function clearAvatar() {
  avatarModel?.detach();
  avatarModel?.model.dispose();
  avatarModel = undefined;
  poster.hidden = false;
  avatar.element.querySelector('.avatar-demo').textContent = '示例';
}

byId('open-model').addEventListener('click', () => modelDialog.showModal());
byId('reset-model').addEventListener('click', () => {
  modelLoad++;
  finishArchive();
  clearAvatar();
  modelStatus.textContent = '已恢复示例立绘。';
});
for (const input of [byId('model-file'), byId('model-folder')]) {
  input.addEventListener('change', async () => {
    const files = Array.from(input.files);
    input.value = '';
    if (!files.length) return;
    finishArchive();
    const selection = ++modelLoad;
    modelStatus.textContent = '正在读取模型…';
    try {
      const { loadAvatar } = await import('./models.mjs');
      const model = await loadAvatar(files, byId('avatar-art'), () => shapes, (entries) => selection === modelLoad ? chooseArchive(entries) : undefined);
      if (selection !== modelLoad) { model.dispose(); return; }
      clearAvatar();
      avatarModel = { model, detach: model.mount() };
      poster.hidden = true;
      avatar.element.querySelector('.avatar-demo').textContent = model.label;
      modelStatus.textContent = `已载入 ${model.label}。请选择一个模拟表情查看模型反应。`;
      modelDialog.close();
    } catch (error) {
      if (selection === modelLoad && error.name !== 'AbortError') modelStatus.textContent = error.message || '载入失败，请检查模型文件。';
    }
  });
}

const packetDialog = byId('packet-dialog');
const vrmVersion = byId('vrm-version');
const outputPort = byId('output-port');
const outputButton = byId('connect-output');
const outputMessage = byId('output-status');
let snapshot;
let outputProtocol;
let desktop = { vts: 'idle', vmc: null };
let sending = false;
function showPacket(data) {
  byId('packet-json').textContent = JSON.stringify(data, (_, value) => typeof value === 'number' ? Number(value.toFixed(4)) : value, 2);
}

for (const button of document.querySelectorAll('[data-protocol]')) {
  button.addEventListener('click', () => {
    const isVts = button.dataset.protocol === 'vts';
    outputProtocol = button.dataset.protocol;
    snapshot = shapes;
    byId('packet-title').textContent = isVts ? 'VTube Studio' : 'Warudo';
    byId('packet-options').hidden = isVts;
    outputPort.value = isVts ? 8001 : desktop.vmc?.port ?? 39539;
    if (!isVts && desktop.vmc) vrmVersion.value = desktop.vmc.version;
    renderDesktop(desktop);
    showPacket(isVts ? createVtsPreview(snapshot) : createVmcPreview(snapshot, vrmVersion.value));
    packetDialog.showModal();
  });
}
vrmVersion.addEventListener('change', () => showPacket(createVmcPreview(snapshot, vrmVersion.value)));

function outputEnabled() {
  return outputProtocol === 'vts' ? ['connecting', 'authorizing', 'live'].includes(desktop.vts) : !!desktop.vmc;
}

function renderDesktop(state) {
  desktop = state;
  byId('output-summary').textContent = [state.vts === 'live' ? 'VTS' : '', state.vmc ? 'Warudo' : ''].filter(Boolean).join(' · ') || '待连接';
  if (!outputProtocol) return;
  const isVts = outputProtocol === 'vts';
  outputButton.textContent = outputEnabled() ? '停止输出' : '开始输出';
  outputPort.disabled = outputEnabled();
  vrmVersion.disabled = !isVts && !!state.vmc;
  outputMessage.textContent = isVts ? ({
    idle: '请在 VTube Studio 打开插件 API。', connecting: '正在连接 VTube Studio…',
    authorizing: '请在 VTube Studio 的弹窗中允许 PSPL。', live: 'VTube Studio 已授权，正在发送表情。', error: state.error,
  }[state.vts] ?? '') : state.vmc ? '正在向本机 Warudo 发送 VMC 数据。' : '请在 Warudo 启用 VMC Receiver，并设置相同端口。';
}

async function outputRequest(path, data) {
  const response = await fetch(`/api/output/${path}`, data === undefined ? undefined : {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data),
  });
  const state = await response.json();
  if (!response.ok) throw new Error(state.error || '桌面服务无法连接。');
  return state;
}

byId('output-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  const action = outputEnabled() ? 'stop' : 'start';
  outputButton.disabled = true;
  try { renderDesktop(await outputRequest(`${outputProtocol}/${action}`, { port: outputPort.valueAsNumber, version: vrmVersion.value })); }
  catch (error) { outputMessage.textContent = error.message; }
  finally { outputButton.disabled = false; }
});

window.setInterval(async () => {
  if (sending || (desktop.vts !== 'live' && !desktop.vmc)) return;
  sending = true;
  try { renderDesktop(await outputRequest('frame', shapes)); }
  catch (error) { outputMessage.textContent = error.message; }
  finally { sending = false; }
}, 50);

async function refreshDesktop() {
  try { renderDesktop(await outputRequest('status')); } catch { /* Output remains optional in preview. */ }
  window.setTimeout(refreshDesktop, 900);
}
refreshDesktop();

const samples = [
  { id: 'demo-1', name: '极光泡泡', text: '悬浮角色在左边！', icon: '✨' },
  { id: 'demo-2', name: '布丁汽水', text: '眨眼测试通过～', icon: '🍮' },
  { id: 'demo-3', name: '像素猫猫', text: '准备好了，开播吧！', icon: '🐱' },
  { id: 'demo-4', name: '星糖列车', text: '今天玩什么游戏呀？', icon: '⭐' },
];
function renderDemoChat() {
  const list = byId('chat-messages');
  list.replaceChildren(...samples.map(({ name, text, icon }) => {
    const item = document.createElement('li');
    const emblem = document.createElement('span');
    const message = document.createElement('span');
    const author = document.createElement('strong');
    emblem.className = 'chat-emblem';
    emblem.setAttribute('aria-hidden', 'true');
    emblem.textContent = icon ?? Array.from(name)[0] ?? '✦';
    author.textContent = name;
    message.append(author, document.createTextNode(text));
    item.append(emblem, message);
    return item;
  }));
  list.scrollTop = list.scrollHeight;
}
renderDemoChat();
