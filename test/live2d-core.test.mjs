import assert from 'node:assert/strict';
import test from 'node:test';

const bundledCore = '/local/live2dcubismcore.min.js';
const hostedCore = 'https://cubism.live2d.com/sdk-web/core/05/live2dcubismcore.min.js';

async function checkCore(t, { bundled, failingScript, expected, rejection }) {
  const loaded = [];
  const browser = { PIXI: { live2d: { Live2DModel: { registerTicker() {} } } } };
  globalThis.window = browser;
  globalThis.document = {
    createElement: () => ({ remove() {} }),
    head: {
      append(script) {
        loaded.push(script.src);
        if (script.src === failingScript) {
          script.onerror();
          return;
        }
        browser.Live2DCubismCore = {};
        script.onload();
      },
    },
  };
  t.after(() => { delete globalThis.window; delete globalThis.document; });
  t.mock.method(globalThis, 'fetch', async (url, options) => ({
    ok: bundled && url === bundledCore && options.method === 'HEAD',
  }));

  const { loadPreparedLive2d } = await import(`../public/models.mjs?${encodeURIComponent(t.name)}`);
  await assert.rejects(loadPreparedLive2d('/missing-model.json'), rejection ?? /找不到处理后的 Live2D 模型/);
  assert.deepEqual(loaded, expected);
}

test('Live2D prefers the bundled Core when present', (t) =>
  checkCore(t, { bundled: true, expected: [bundledCore] }));

test('Live2D fetches the hosted Core in a build without a local copy', (t) =>
  checkCore(t, { bundled: false, expected: [hostedCore] }));

test('Live2D falls back to the hosted Core when the bundled script fails', (t) =>
  checkCore(t, { bundled: true, failingScript: bundledCore, expected: [bundledCore, hostedCore] }));

test('Live2D reports the Core download failure before loading the model', (t) =>
  checkCore(t, { bundled: false, failingScript: hostedCore, expected: [hostedCore], rejection: /Live2D 运行库加载失败/ }));
