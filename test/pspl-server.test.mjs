import assert from 'node:assert/strict';
import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { once } from 'node:events';
import { createPsplServer } from '../deploy/pspl-server.mjs';

test('/PSPL serves available models and session-scoped Bilibili requests', async (t) => {
  const assets = await mkdtemp(join(tmpdir(), 'pspl-server-'));
  await writeFile(join(assets, 'dafeyu.zip'), 'fixture');
  const key = 'fixture-key';
  const secret = 'fixture-secret';
  const calls = [];
  const server = createPsplServer({
    env: { PSPL_ASSET_DIR: assets, BILIBILI_APP_ID: '1234567890123', BILIBILI_ACCESS_KEY_ID: key, BILIBILI_ACCESS_KEY_SECRET: secret },
    fetchRequest: async (url, { body, headers }) => {
      assert.equal(headers['x-bili-accesskeyid'], key);
      assert.match(headers.authorization, /^[a-f0-9]{64}$/);
      const action = url.split('/').at(-1);
      calls.push({ action, fields: JSON.parse(body) });
      return Response.json({ code: 0, data: action === 'start' ? {
        game_info: { game_id: 'game-fixture' },
        anchor_info: { room_id: 123 },
        websocket_info: { auth_body: 'websocket-session', wss_link: ['wss://example.test/chat'] },
      } : {} });
    },
  });
  t.after(async () => {
    await new Promise((close) => server.close(close));
    await rm(assets, { recursive: true, force: true });
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const base = `http://127.0.0.1:${server.address().port}/PSPL`;
  const manifest = await (await fetch(`${base}/manifest.json`)).json();
  assert.deepEqual(manifest, {
    models: [{ id: 'dafeyu', name: '大肥鱼', format: 'Live2D', size: 7, url: '/PSPL/models/dafeyu.zip' }],
    danmaku: true,
  });
  assert.equal(await (await fetch(`${base}/models/dafeyu.zip`)).text(), 'fixture');
  assert.equal((await fetch(`${base}/models/lapan.vrm`)).status, 404);
  const api = (action, body, token) => fetch(`${base}/bilibili/${action}`, {
    method: 'POST', body: JSON.stringify(body),
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  });
  const result = await (await api('start', { code: 'streamer-fixture' })).text();
  assert.equal(result.includes(key), false);
  assert.equal(result.includes(secret), false);
  const { pspl_session: token } = JSON.parse(result).data;
  assert.equal((await api('heartbeat', { game_id: 'external-id' })).status, 401);
  assert.equal((await api('heartbeat', { game_id: 'external-id' }, token)).status, 200);
  assert.equal((await api('end', {}, token)).status, 200);
  assert.equal((await api('heartbeat', {}, token)).status, 401);
  assert.deepEqual(calls, [
    { action: 'start', fields: { code: 'streamer-fixture', app_id: 1234567890123 } },
    { action: 'heartbeat', fields: { game_id: 'game-fixture' } },
    { action: 'end', fields: { game_id: 'game-fixture', app_id: 1234567890123 } },
  ]);
});
