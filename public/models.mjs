const maxModelBytes = 96 * 1024 * 1024;
const localCore = '/local/live2dcubismcore.min.js';
const officialCore = 'https://cubism.live2d.com/sdk-web/core/05/live2dcubismcore.min.js';
let cubismRuntime;

function surface() {
  const canvas = document.createElement('canvas');
  canvas.className = 'avatar-canvas';
  canvas.setAttribute('aria-label', '虚拟角色模型');
  return canvas;
}

function observeSurface(canvas, host, resize) {
  const update = () => resize(Math.max(1, host.clientWidth), Math.max(1, host.clientHeight));
  const observer = new ResizeObserver(update);
  observer.observe(host);
  update();
  return () => { observer.disconnect(); canvas.remove(); };
}

function lowerRestPoseArms(humanoid) {
  if (!humanoid) return;
  for (const side of ['left', 'right']) {
    const shoulder = humanoid.getNormalizedBoneNode(`${side}UpperArm`);
    const elbow = humanoid.getNormalizedBoneNode(`${side}LowerArm`);
    if (!shoulder || !elbow) continue;
    const { x, y } = elbow.position;
    if (Math.abs(x) > 2 * Math.abs(y)) shoulder.rotation.z = -Math.sign(x) * Math.PI / 3;
  }
  humanoid.update();
}

function applyExpressions(manager, applied) {
  if (!manager?.getExpression) return;
  for (const [name, value] of applied) {
    const expression = manager.getExpression(name);
    for (const bind of expression?._binds ?? []) {
      const weight = (bind.weight ?? 1) * value;
      for (const mesh of bind.primitives ?? []) {
        const influences = mesh?.morphTargetInfluences;
        if (influences && bind.index < influences.length) influences[bind.index] = weight;
      }
    }
  }
}

export function bindVrmEyes(scene, manager, channelNames) {
  const channels = new Map(channelNames.filter((name) => name.startsWith('eye'))
    .map((name) => [name.toLowerCase(), name]));
  channels.set('blink', 'blink');
  channels.set('blinkleft', 'eyeBlinkLeft');
  channels.set('blinkright', 'eyeBlinkRight');
  const channelFor = (name) => channels.get(name.replace(/^VRM\./, '')
    .replace(/_L$/i, 'Left').replace(/_R$/i, 'Right').toLowerCase());
  const targets = new Map();
  const bind = (mesh, index, channel, scale) => {
    const weights = mesh.morphTargetInfluences;
    if (!weights || index < 0 || index >= weights.length) return;
    if (!targets.has(weights)) targets.set(weights, new Map());
    targets.get(weights).set(index, { channel, scale });
  };

  // Expressions can supply bindings for assets without named morph targets.
  for (const [name, expression] of Object.entries(manager?.expressionMap ?? {})) {
    const channel = channelFor(name);
    if (!channel) continue;
    for (const target of expression._binds) {
      for (const mesh of target.primitives ?? []) bind(mesh, target.index, channel, target.weight ?? 1);
    }
  }
  // The headset writes named targets directly, including the combined and individual blinks.
  scene.traverse((node) => {
    for (const [name, index] of Object.entries(node.morphTargetDictionary ?? {})) {
      const channel = channelFor(name);
      if (channel) bind(node, index, channel, 1);
    }
  });

  return (frame) => {
    const blink = Math.max(frame.eyeBlinkLeft ?? 0, frame.eyeBlinkRight ?? 0);
    for (const [weights, bindings] of targets) {
      for (const [index, { channel, scale }] of bindings) {
        weights[index] = (channel === 'blink' ? blink : frame[channel] ?? 0) * scale;
      }
    }
  };
}

export async function loadVrm(file, host, readFrame, options = {}) {
  const [THREE, { GLTFLoader }, { VRMLoaderPlugin, VRMUtils }, { createVrmSpringClock }, { createVrmSpringPose }] = await Promise.all([
    import('three'), import('/vendor/loaders/GLTFLoader.js'), import('/vendor/three-vrm.js'),
    import('./vrm-spring-clock.mjs'), import('./vrm-spring-pose.mjs'),
  ]);
  const manager = new THREE.LoadingManager();
  manager.setURLModifier((url) => {
    if (/^(blob:|data:)/.test(url)) return url;
    throw new Error('请使用贴图和缓冲区都内嵌的 .vrm 文件。');
  });
  const loader = new GLTFLoader(manager);
  loader.register((parser) => new VRMLoaderPlugin(parser));
  const gltf = await loader.parseAsync(await file.arrayBuffer(), '');
  const vrm = gltf.userData.vrm;
  if (!vrm) throw new Error('文件没有有效的 VRM 0.x / 1.0 模型信息。');
  if (vrm.meta) VRMUtils.rotateVRM0(vrm);
  VRMUtils.removeUnnecessaryVertices(vrm.scene);
  lowerRestPoseArms(vrm.humanoid);

  const camera = new THREE.PerspectiveCamera(32, 1, 0.01, 50);
  const scene = new THREE.Scene();
  scene.add(new THREE.HemisphereLight(0xf4ecff, 0x77849f, 1.25));
  const key = new THREE.DirectionalLight(0xf2eeff, 1.35);
  key.position.set(2, 3, 5);
  scene.add(key, vrm.scene);
  const box = new THREE.Box3().setFromObject(vrm.scene);
  const size = box.getSize(new THREE.Vector3());
  const center = box.getCenter(new THREE.Vector3());
  if (!Number.isFinite(size.length()) || size.length() === 0) {
    VRMUtils.deepDispose(vrm.scene);
    throw new Error('模型没有可渲染的几何体。');
  }
  const target = vrm.humanoid?.getNormalizedBoneNode('head')?.getWorldPosition(new THREE.Vector3()) ?? center;
  target.y -= size.y * 0.16;
  camera.position.set(target.x, target.y, target.z + Math.max(size.x * 1.55, size.y * 1.10, 0.5));
  camera.lookAt(target);
  const canvas = surface();
  let renderer;
  try { renderer = new THREE.WebGLRenderer({ canvas, alpha: true, antialias: true }); }
  catch (error) { VRMUtils.deepDispose(vrm.scene); throw error; }
  renderer.setPixelRatio(Math.min(devicePixelRatio, 2));
  const managerExpressions = vrm.expressionManager;
  globalThis.psplVrmExpressions = !!managerExpressions;
  globalThis.psplVrm = vrm;
  const applied = new Map();
  const applyMotion = options.attachMotion?.(vrm.humanoid, { legacy: vrm.meta?.metaVersion === '0' });
  const baseYaw = vrm.scene.rotation.y;
  let userYaw = 0;
  let userPitch = 0;
  let userZoom = 1;
  let offsetX = 0;
  let offsetY = 0;
  const frameTarget = new THREE.Vector3();
  let framing = options.readView?.() ?? 0;
  const channelNames = Object.keys(readFrame());
  const applyEyes = bindVrmEyes(vrm.scene, managerExpressions, channelNames);
  const otherChannels = channelNames.filter((name) => !name.startsWith('eye'));
  const custom = new Map(otherChannels.flatMap((name) => {
    const actual = Object.keys(managerExpressions?.expressionMap ?? {}).find((candidate) => candidate.toLowerCase() === name.toLowerCase());
    return actual ? [[name, actual]] : [];
  }));
  const direct = [];
  vrm.scene.traverse((node) => {
    for (const [name, index] of Object.entries(node.morphTargetDictionary ?? {})) {
      const normalized = name.replace(/_L$/i, 'Left').replace(/_R$/i, 'Right').toLowerCase();
      const channel = otherChannels.find((value) => value.toLowerCase() === normalized);
      if (channel && !custom.has(channel)) direct.push([node.morphTargetInfluences, index, channel]);
    }
  });
  const directChannels = new Set(direct.map(([, , name]) => name));
  const unmapped = (name) => !custom.has(name) && !directChannels.has(name);
  return {
    label: `VRM ${vrm.meta?.metaVersion === '0' ? '0.x' : '1.0'}`,
    controls: {
      orbit(dx, dy) {
        userYaw += dx * 0.006;
        userPitch = Math.max(-0.7, Math.min(0.7, userPitch + dy * 0.004));
      },
      pan(dx, dy) { offsetX -= dx * 0.004; offsetY += dy * 0.004; },
      zoom(factor) { userZoom = Math.max(0.35, Math.min(3, userZoom * factor)); },
      reset() { userYaw = 0; userPitch = 0; userZoom = 1; offsetX = 0; offsetY = 0; },
    },
    mount() {
      host.append(canvas);
      const detach = observeSurface(canvas, host, (width, height) => {
        renderer.setSize(width, height, false);
        camera.aspect = width / height;
        camera.updateProjectionMatrix();
      });
      let previous = performance.now();
      let springPrimed = false;
      const springPose = createVrmSpringPose(vrm.springBoneManager?.joints ?? []);
      const draw = () => renderer.render(scene, camera);
      const advanceSprings = createVrmSpringClock((step) => {
        applyMotion?.(step);
        if (!springPrimed) {
          vrm.update(0);
          scene.updateMatrixWorld(true);
          vrm.springBoneManager?.reset();
          springPrimed = true;
        }
        vrm.update(step);
      });
      renderer.setAnimationLoop((now) => {
        const frame = readFrame();
        const elapsed = Math.max((now - previous) / 1000, 0);
        const delta = Math.min(elapsed, 0.05);
        const set = (name, value) => applied.set(name, value);
        applied.clear();
        for (const [channel, expression] of custom) set(expression, frame[channel]);
        // Pass the channel through unchanged: the native window writes jawOpen straight into the
        // mouth shape, and subtracting mouthClose here made the web copy visibly weaker.
        if (unmapped('jawOpen')) set('aa', Math.max(0, frame.jawOpen));
        if (unmapped('mouthSmileLeft') && unmapped('mouthSmileRight')) set('happy', Math.min(frame.mouthSmileLeft, frame.mouthSmileRight) * 0.6);
        if (options.readView) {
          framing = THREE.MathUtils.damp(framing, options.readView(), 12, delta);
          const verticalFit = size.y / (2 * Math.tan(THREE.MathUtils.degToRad(camera.fov / 2)));
          const horizontalFit = size.x / (2 * Math.tan(THREE.MathUtils.degToRad(camera.fov / 2)) * camera.aspect);
          const fullDistance = Math.max(verticalFit, horizontalFit) * 1.18;
          const closeDistance = Math.max(size.x * .9, size.y * .66, .35);
          frameTarget.copy(center).lerp(target, framing);
          frameTarget.x += offsetX;
          frameTarget.y += offsetY;
          const distance = THREE.MathUtils.lerp(fullDistance, closeDistance, framing) * userZoom;
          const cosPitch = Math.cos(userPitch);
          camera.position.set(
            frameTarget.x + Math.sin(userYaw) * cosPitch * distance,
            frameTarget.y + Math.sin(userPitch) * distance,
            frameTarget.z + Math.cos(userYaw) * cosPitch * distance,
          );
          camera.lookAt(frameTarget);
          vrm.scene.rotation.y = baseYaw + THREE.MathUtils.degToRad(options.readYaw?.() ?? 0);
        }
        const resetSpringPose = !springPrimed || elapsed > 1;
        if (resetSpringPose) springPrimed = false;
        advanceSprings(elapsed);
        springPose.update(elapsed, resetSpringPose);
        // three-vrm's expression manager does not write morph influences in this build, so the
        // collected weights are applied through the expression binds ourselves.
        applyExpressions(managerExpressions, applied);
        for (const [weights, index, channel] of direct) weights[index] = frame[channel];
        applyEyes(frame);
        springPose.render(draw);
        previous = now;
      });
      return detach;
    },
    dispose() {
      renderer.setAnimationLoop(null);
      renderer.dispose();
      renderer.forceContextLoss();
      VRMUtils.deepDispose(vrm.scene);
    },
  };
}

function script(source) {
  return new Promise((resolve, reject) => {
    const tag = document.createElement('script');
    tag.src = source;
    tag.onload = resolve;
    tag.onerror = () => { tag.remove(); reject(new Error(`无法加载 ${source}。`)); };
    document.head.append(tag);
  });
}

async function live2d() {
  cubismRuntime ??= (async () => {
    if (!window.PIXI) await script('/vendor/pixi.js');
    if (!window.Live2DCubismCore) {
      const local = await fetch(localCore, { method: 'HEAD' }).catch(() => undefined);
      if (local?.ok) await script(localCore).catch(() => undefined);
      if (!window.Live2DCubismCore) await script(officialCore).catch(() => undefined);
      if (!window.Live2DCubismCore) {
        throw new Error('Live2D 运行库加载失败，请检查设备能否访问 Live2D 官网后重试。');
      }
    }
    if (!window.PIXI.live2d?.Live2DModel) await script('/vendor/cubism.js');
    window.PIXI.live2d.Live2DModel.registerTicker(window.PIXI.Ticker);
    return window.PIXI;
  })().catch((error) => { cubismRuntime = undefined; throw error; });
  return cubismRuntime;
}

async function unzipModel(zip, chooseModel) {
  const { unzip } = await import('/vendor/fflate.js');
  const bytes = new Uint8Array(await zip.arrayBuffer());
  const extract = (filter) => new Promise((resolve, reject) => {
    unzip(bytes, { filter }, (error, contents) => error ? reject(error) : resolve(contents));
  });
  const entries = [];
  const isModel = /\.(vrm|model3\.json)$/i;
  const includesEntry = (name) => !name.startsWith('__MACOSX/') && !name.split('/').at(-1).startsWith('._');
  await extract(({ name }) => {
    if (includesEntry(name) && isModel.test(name)) entries.push(name);
    return false;
  });
  if (!entries.length) throw new Error('这个 ZIP 没有 .vrm 或 .model3.json 文件。');
  const selected = entries.length === 1 ? entries[0] : await chooseModel(entries);
  if (!selected) throw new DOMException('已取消模型导入。', 'AbortError');
  const vrm = /\.vrm$/i.test(selected);
  const directory = selected.slice(0, selected.lastIndexOf('/') + 1);
  let size = 0;
  const files = await extract(({ name, originalSize }) => {
    const cubismAsset = /\.(moc3|png|jpe?g|webp|json|wav|mp3|ogg)$/i.test(name);
    if (name !== selected && (vrm || !includesEntry(name) || !name.startsWith(directory) || !cubismAsset || isModel.test(name))) return false;
    size += originalSize;
    if (size > maxModelBytes) throw new Error('选中的模型解压后超过 96 MB。');
    return true;
  });
  return Object.entries(files).map(([path, bytes]) => {
    const file = new File([bytes], path.split('/').at(-1));
    Object.defineProperty(file, 'webkitRelativePath', { value: path });
    return file;
  });
}

async function hiddenPartsForLocalModel(name, moc) {
  if (!moc) return [];
  const response = await fetch('/local/live2d-overrides.json').catch(() => undefined);
  if (!response?.ok) return [];
  const profile = (await response.json().catch(() => undefined))?.[name];
  if (!Array.isArray(profile?.hiddenParts) || !profile.mocSha256) return [];
  const digest = await crypto.subtle.digest('SHA-256', await moc.arrayBuffer());
  const hash = Array.from(new Uint8Array(digest), (value) => value.toString(16).padStart(2, '0')).join('');
  return hash === profile.mocSha256.toLowerCase() ? profile.hiddenParts : [];
}

async function textureWithinLimit(file, limit) {
  const image = await createImageBitmap(file);
  try {
    const ratio = limit / Math.max(image.width, image.height);
    if (ratio >= 1) return file;
    const buffer = document.createElement('canvas');
    buffer.width = Math.max(1, Math.floor(image.width * ratio));
    buffer.height = Math.max(1, Math.floor(image.height * ratio));
    buffer.getContext('2d').drawImage(image, 0, 0, buffer.width, buffer.height);
    return await new Promise((resolve, reject) => buffer.toBlob((blob) => {
      if (blob) resolve(blob);
      else reject(new Error('无法缩放 Live2D 贴图。'));
    }, 'image/png'));
  } finally { image.close(); }
}

async function loadLive2d(files, host, readFrame, options) {
  const settingsFiles = files.filter((file) => /\.model3\.json$/i.test(file.name));
  if (settingsFiles.length !== 1) throw new Error('请选择只包含一个 .model3.json 的 Live2D ZIP 或目录。');
  const PIXI = await live2d();
  const canvas = surface();
  const settingsFile = settingsFiles[0];
  const pathOf = (file) => (file.webkitRelativePath || file.name).normalize('NFC');
  const origin = 'https://pspl-model.invalid';
  const settingsUrl = `${origin}/${pathOf(settingsFile).split('/').map(encodeURIComponent).join('/')}`;
  const assets = new Map(files.map((file) => [pathOf(file), file]));
  const urls = new Map();
  const release = () => { for (const url of urls.values()) URL.revokeObjectURL(url); };
  const settings = new PIXI.live2d.Cubism4ModelSettings({ ...JSON.parse(await settingsFile.text()), url: settingsUrl });
  const localAsset = (relativePath) => {
    const resolved = new URL(relativePath, settingsUrl);
    const path = decodeURIComponent(resolved.pathname.slice(1)).normalize('NFC');
    return resolved.origin === origin ? assets.get(path) : undefined;
  };
  settings.resolveURL = (relativePath) => {
    const file = localAsset(relativePath);
    if (!file) throw new Error(`缺少 Live2D 模型文件 ${relativePath}。`);
    if (!urls.has(file)) urls.set(file, URL.createObjectURL(file));
    return urls.get(file);
  };
  const hiddenParts = await hiddenPartsForLocalModel(settingsFile.name, localAsset(settings.moc));
  return renderLive2d(PIXI, canvas, settings, hiddenParts, host, readFrame, options, release);
}

export async function loadPreparedLive2d(url, hiddenParts, host, readFrame, options) {
  const [PIXI, source] = await Promise.all([live2d(), fetch(url)]);
  if (!source.ok) throw new Error('找不到处理后的 Live2D 模型。');
  const settings = new PIXI.live2d.Cubism4ModelSettings({ ...await source.json(), url });
  const replacements = new Map();
  const resolve = (path) => {
    const resolved = new URL(path, url);
    if (resolved.origin !== location.origin || !resolved.pathname.startsWith(options.assetRoot ?? '/live2d-assets/')) {
      throw new Error('Live2D 资源必须位于模型包内。');
    }
    return resolved.href;
  };
  settings.resolveURL = (path) => replacements.get(path) ?? resolve(path);
  return renderLive2d(PIXI, surface(), settings, hiddenParts, host, readFrame, options, () => {
    for (const url of replacements.values()) URL.revokeObjectURL(url);
  }, async (gl) => {
    const limit = gl.getParameter(gl.MAX_TEXTURE_SIZE);
    if (limit >= 4096) return;
    for (const path of settings.textures) {
      const response = await fetch(resolve(path));
      if (!response.ok) throw new Error(`缺少 Live2D 贴图 ${path}。`);
      replacements.set(path, URL.createObjectURL(await textureWithinLimit(await response.blob(), limit)));
    }
  });
}

async function renderLive2d(PIXI, canvas, settings, hiddenParts, host, readFrame, options, release, prepareTextures) {
  const { spatial, capture } = options;
  let model;
  let app;
  try {
    app = new PIXI.Application({
      view: canvas, backgroundAlpha: 0, antialias: !spatial,
      resolution: spatial ? 1 : Math.min(devicePixelRatio, 2), autoDensity: false, autoStart: !capture,
    });
    await prepareTextures?.(app.renderer.gl);
    model = await PIXI.live2d.Live2DModel.from(settings, { autoInteract: false, autoUpdate: !capture });
  } catch (error) {
    model?.destroy({ texture: true, baseTexture: true });
    app?.destroy(false);
    release();
    throw error;
  }
  model.anchor.set(0.5, 0.5);
  app.stage.addChild(model);
  const width = model.internalModel.width;
  const height = model.internalModel.height;
  let bounds = { left: -width / 2, right: width / 2, top: -height / 2, bottom: height / 2 };
  let userScale = 1;
  let panX = 0;
  let panY = 0;
  const place = () => {
    if (!spatial) return;
    const { width: w, height: h } = app.renderer;
    const zoom = options.readView?.() ?? 0;
    const offset = options.readHead?.()?.position ?? [0, 0, 0];
    const fullHeight = bounds.bottom - bounds.top;
    const bustHeight = fullHeight * 0.39;
    const usableHeight = h * 0.88;
    const fullScale = Math.min(w * 0.90 / (bounds.right - bounds.left), usableHeight / fullHeight);
    const bustScale = Math.min(usableHeight / bustHeight, fullScale * 2.7);
    const scale = (fullScale + (bustScale - fullScale) * zoom) *
      (1 + Math.max(-0.08, Math.min(0.08, offset[2])));
    const focusY = bounds.top + (fullHeight + (bustHeight - fullHeight) * zoom) / 2;
    const effective = scale * userScale;
    model.scale.set(effective);
    model.position.set(
      w / 2 - effective * (bounds.left + bounds.right) / 2 + offset[0] * w * 0.65 + panX,
      h * 0.47 - effective * focusY - offset[1] * h * 0.65 + panY,
    );
  };
  const core = model.internalModel.coreModel;
  const partIndices = hiddenParts.map((id) => core.getModel().parts.ids.indexOf(id)).filter((index) => index !== -1);
  model.internalModel.on('beforeModelUpdate', () => {
    for (const index of partIndices) core.setPartOpacityByIndex(index, 0);
    const frame = readFrame();
    const head = options.readHead?.();
    const parameters = {
      ParamEyeLOpen: 1 - frame.eyeBlinkLeft,
      ParamEyeROpen: 1 - frame.eyeBlinkRight,
      ParamMouthOpenY: Math.max(0, frame.jawOpen - frame.mouthClose * 0.55),
      ParamMouthForm: (frame.mouthSmileLeft + frame.mouthSmileRight - frame.mouthFrownLeft - frame.mouthFrownRight) / 2,
      ParamBrowLY: frame.browInnerUp - frame.browDownLeft,
      ParamBrowRY: frame.browInnerUp - frame.browDownRight,
    };
    if (head) {
      const [x, y, z, w] = head.rotation;
      const degree = 180 / Math.PI;
      parameters.ParamAngleX = -Math.asin(Math.max(-1, Math.min(1, 2 * (w * y - z * x)))) * degree;
      parameters.ParamAngleY = Math.atan2(2 * (w * x + y * z), 1 - 2 * (x * x + y * y)) * degree;
      parameters.ParamAngleZ = -Math.atan2(2 * (w * z + x * y), 1 - 2 * (y * y + z * z)) * degree;
    }
    for (const [id, value] of Object.entries(parameters)) {
      const index = core.getParameterIndex(id);
      if (index < core.getParameterCount()) core.setParameterValueByIndex(index, value);
    }
  });
  return {
    label: 'Live2D',
    controls: {
      orbit(dx, dy) { panX += dx; panY += dy; },
      pan(dx, dy) { panX += dx; panY += dy; },
      zoom(factor) { userScale = Math.max(0.4, Math.min(3, userScale * factor)); },
      reset() { userScale = 1; panX = 0; panY = 0; },
    },
    drawFrame(elapsed = 0) {
      if (capture) model.update(elapsed);
      place();
      app.render();
    },
    mount() {
      host.append(canvas);
      const detach = observeSurface(canvas, host, (w, h) => {
        app.renderer.resize(w, h);
        model.scale.set(Math.min(w / width, h / height));
        model.position.set(w / 2, h / 2);
      });
      if (!spatial) return detach;
      app.render();
      bounds = measureVisibleBounds(canvas, model) ?? bounds;
      place();
      if (!capture) app.ticker.add(place, undefined, PIXI.UPDATE_PRIORITY.HIGH);
      return () => { app.ticker.remove(place); detach(); };
    },
    dispose() {
      app.destroy(false, { children: true, texture: true, baseTexture: true });
      release();
    },
  };
}

function measureVisibleBounds(canvas, model) {
  const sample = document.createElement('canvas');
  sample.width = 96;
  sample.height = 144;
  const ctx = sample.getContext('2d', { willReadFrequently: true });
  ctx.drawImage(canvas, 0, 0, sample.width, sample.height);
  const { data } = ctx.getImageData(0, 0, sample.width, sample.height);
  let left = sample.width, right = 0, top = sample.height, bottom = 0;
  for (let y = 0; y < sample.height; y++) {
    for (let x = 0; x < sample.width; x++) {
      if (data[4 * (y * sample.width + x) + 3] < 48) continue;
      left = Math.min(left, x);
      right = Math.max(right, x + 1);
      top = Math.min(top, y);
      bottom = Math.max(bottom, y + 1);
    }
  }
  if (right <= left || bottom <= top) return undefined;
  const sourceX = (x) => (x * canvas.width / sample.width - model.x) / model.scale.x;
  const sourceY = (y) => (y * canvas.height / sample.height - model.y) / model.scale.y;
  return { left: sourceX(left), right: sourceX(right), top: sourceY(top), bottom: sourceY(bottom) };
}

export async function loadAvatar(files, host, readFrame, chooseModel, options = {}) {
  const first = files[0];
  if (!first || files.reduce((size, file) => size + file.size, 0) > maxModelBytes) {
    throw new Error('请选择不超过 96 MB 的模型文件。');
  }
  const assets = files.length === 1 && /\.zip$/i.test(first.name) ? await unzipModel(first, chooseModel) : files;
  if (assets.length === 1 && /\.vrm$/i.test(assets[0].name)) return loadVrm(assets[0], host, readFrame);
  return loadLive2d(assets, host, readFrame, options);
}
