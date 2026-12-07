let controlsTimer;
function showControls() {
  document.documentElement.classList.add('controls-visible');
  clearTimeout(controlsTimer);
  controlsTimer = setTimeout(() => document.documentElement.classList.remove('controls-visible'), 2200);
}
addEventListener('pointermove', showControls, { passive: true });
addEventListener('pointerdown', showControls, { passive: true });

for (const button of document.querySelectorAll('[data-open]')) {
  button.addEventListener('click', () => {
    const dialog = document.getElementById(button.dataset.open);
    dialog.showModal();
    if (dialog.id === 'chat-dialog') refreshChat();
    if (dialog.id === 'upload-dialog') refreshModels();
  });
}
for (const button of document.querySelectorAll('[data-close]')) {
  button.addEventListener('click', () => button.closest('dialog').close());
}

const copyObs = document.querySelector('#copy-obs');
const obsDialog = document.querySelector('#obs-dialog');
const obsLink = document.querySelector('#obs-link');
let copyTimer;
copyObs.addEventListener('click', async () => {
  const url = new URL(location.href);
  url.searchParams.set('obs', '1');
  obsLink.value = url.href;
  const copied = await navigator.clipboard?.writeText(url.href).then(() => true, () => false);
  if (!copied) {
    obsDialog.showModal();
    obsLink.select();
    // LAN pages served over HTTP may only have the legacy copy command.
    if (!document.execCommand?.('copy')) return;
    obsDialog.close();
  }
  copyObs.textContent = '已复制 OBS 链接';
  clearTimeout(copyTimer);
  copyTimer = setTimeout(() => { copyObs.textContent = '复制 OBS 透明源链接'; }, 1800);
});

const uploadForm = document.querySelector('#upload-form');
const fileInput = document.querySelector('#model-file');
const uploadButton = uploadForm.querySelector('button');
const uploadStatus = document.querySelector('#upload-status');
const uploadProgress = document.querySelector('#upload-progress');
uploadForm.addEventListener('submit', (event) => {
  event.preventDefault();
  const file = fileInput.files[0];
  const maxMb = file?.name.toLowerCase().endsWith('.zip') ? 96 : 512;
  if (!file?.size || file.size > maxMb * 1024 * 1024) {
    uploadStatus.textContent = `请选择不超过 ${maxMb} MB 的模型文件。`;
    return;
  }
  fileInput.disabled = uploadButton.disabled = true;
  uploadProgress.value = 0;
  uploadProgress.hidden = false;
  uploadStatus.textContent = '正在上传…';
  const request = new XMLHttpRequest();
  request.open('POST', '/upload');
  request.responseType = 'json';
  request.setRequestHeader('Content-Type', 'application/octet-stream');
  request.setRequestHeader('X-Model-Name', encodeURIComponent(file.name));
  request.upload.addEventListener('progress', (event) => {
    if (event.lengthComputable) uploadProgress.value = event.loaded / event.total * 100;
  });
  request.addEventListener('load', () => {
    if (request.status === 201) {
      uploadProgress.value = 100;
      fileInput.value = '';
      refreshModels();
    }
    uploadStatus.textContent = request.response?.message ?? request.response?.error ?? '上传失败，请重试。';
  });
  request.addEventListener('error', () => { uploadStatus.textContent = '连接已断开，请检查头显。'; });
  request.addEventListener('loadend', () => { fileInput.disabled = uploadButton.disabled = false; });
  request.send(file);
});

const modelList = document.querySelector('#model-list');
const modelStatus = document.querySelector('#model-status');
const deleteConfirm = document.querySelector('#delete-confirm');
const deleteLabel = document.querySelector('#delete-label');
const deleteCancel = document.querySelector('#delete-cancel');
const deleteApply = document.querySelector('#delete-apply');
let deleteModel;
let deleting = false;

async function refreshModels() {
  try {
    const response = await fetch('/models', { cache: 'no-store' });
    if (!response.ok) throw new Error('无法读取自定义模型。');
    const { models } = await response.json();
    modelList.replaceChildren(...models.map((model) => {
      const row = document.createElement('li');
      const label = document.createElement('div');
      const format = document.createElement('small');
      label.textContent = model.name;
      format.textContent = model.format;
      label.append(format);
      const button = document.createElement('button');
      button.type = 'button';
      button.textContent = '删除';
      button.setAttribute('aria-label', `删除 ${model.name}`);
      button.className = 'danger';
      button.addEventListener('click', () => {
        if (deleting) return;
        deleteModel = model;
        deleteLabel.textContent = `删除「${model.name}」？`;
        deleteConfirm.hidden = false;
        deleteCancel.focus();
      });
      row.append(label, button);
      return row;
    }));
    modelStatus.textContent = models.length ? '' : '还没有自定义模型。';
  } catch (error) {
    modelStatus.textContent = error.message;
  }
}

function cancelDelete() {
  deleteModel = undefined;
  deleteConfirm.hidden = true;
}
deleteCancel.addEventListener('click', cancelDelete);
document.querySelector('#upload-dialog').addEventListener('close', cancelDelete);
deleteApply.addEventListener('click', async () => {
  if (!deleteModel || deleting) return;
  const { id, name } = deleteModel;
  deleting = deleteApply.disabled = deleteCancel.disabled = true;
  try {
    const response = await fetch('/models', {
      method: 'DELETE', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ id }),
    });
    if (!response.ok) {
      const result = await response.json();
      throw new Error(result.error ?? '无法删除模型。');
    }
    cancelDelete();
    await refreshModels();
    modelStatus.textContent = `已删除「${name}」。`;
  } catch (error) {
    modelStatus.textContent = error.message;
  } finally {
    deleting = deleteApply.disabled = deleteCancel.disabled = false;
  }
});

const chatDialog = document.querySelector('#chat-dialog');
const chatForm = document.querySelector('#chat-form');
const chatButton = chatForm.querySelector('button');
const chatStatus = document.querySelector('#chat-status');
const identity = document.querySelector('#identity-code');
const identityLabel = chatForm.querySelector('label');
let chatActive = false;
let hasSavedIdentity = false;
let chatBusy = false;
let chatTimer;

async function readChat(payload) {
  const response = await fetch('/chat', payload ? {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(payload),
  } : { cache: 'no-store' });
  const next = await response.json();
  if (!response.ok) throw new Error(next.error ?? '无法连接弹幕服务。');
  chatActive = ['connecting', 'live', 'stopping'].includes(next.status);
  hasSavedIdentity = next.hasSavedIdentity === true;
  chatButton.textContent = chatActive ? '断开连接' : '连接直播间';
  identity.hidden = identityLabel.hidden = chatActive;
  identity.placeholder = hasSavedIdentity ? '已保存身份码' : '';
  chatStatus.textContent = next.status === 'live' ? `已连接直播间 ${next.room}`
    : next.status === 'stopping' ? '正在断开直播间…'
    : chatActive ? '正在连接直播间…'
    : next.status === 'error' ? next.info || '直播间连接失败。'
    : next.configured ? '等待连接直播间。' : '当前 PSPL 版本缺少 B 站项目配置。';
  return next.status;
}

async function refreshChat() {
  clearTimeout(chatTimer);
  if (!chatDialog.open || chatBusy) return;
  try {
    const status = await readChat();
    if (chatDialog.open) chatTimer = setTimeout(refreshChat, status === 'live' ? 1500 : 1000);
  } catch (error) {
    chatStatus.textContent = error.message;
  }
}
chatDialog.addEventListener('close', () => {
  clearTimeout(chatTimer);
  identity.value = '';
});
chatForm.addEventListener('submit', async (event) => {
  event.preventDefault();
  const code = identity.value.trim();
  if (chatBusy || (!chatActive && !code && !hasSavedIdentity)) return;
  chatBusy = chatButton.disabled = true;
  clearTimeout(chatTimer);
  const action = chatActive ? 'disconnect' : 'connect';
  try {
    const status = await readChat(action === 'connect' ? { action, code } : { action });
    identity.value = '';
    if (chatDialog.open) chatTimer = setTimeout(refreshChat, status === 'live' ? 1500 : 1000);
  } catch (error) {
    chatStatus.textContent = error.message;
  } finally {
    chatBusy = chatButton.disabled = false;
  }
});
