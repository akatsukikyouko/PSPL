import { execFileSync } from 'node:child_process';
import { createConnection, createServer, isIPv4 } from 'node:net';
import { networkInterfaces } from 'node:os';

const [serial, address, port = '8766'] = process.argv.slice(2);
const localAddresses = Object.values(networkInterfaces()).flat().map(({ address }) => address);
if (!/^emulator-\d+$/.test(serial ?? '') || !isIPv4(address) || !localAddresses.includes(address)
    || !/^\d{4,5}$/.test(port) || Number(port) < 1024 || Number(port) > 65535) {
  console.error('用法：node scripts/lan-upload-relay.mjs <模拟器序列号> <本机局域网 IPv4> [PSPL 网页端口]');
  process.exit(1);
}

const adb = process.env.PSPL_ADB || 'adb';
const forwarded = execFileSync(adb, ['-s', serial, 'forward', 'tcp:0', `tcp:${port}`], { encoding: 'utf8' }).trim();
if (!/^\d+$/.test(forwarded)) throw new Error('ADB 未返回有效的转发端口。');

const relay = createServer((client) => {
  const peer = client.remoteAddress ?? '';
  if (!/^(127\.|10\.|192\.168\.|169\.254\.|172\.(1[6-9]|2[0-9]|3[01])\.)/.test(peer)) {
    client.destroy();
    return;
  }
  const upstream = createConnection({ host: '127.0.0.1', port: Number(forwarded) });
  client.on('error', () => upstream.destroy());
  upstream.on('error', () => client.destroy());
  client.on('close', () => upstream.destroy());
  client.pipe(upstream).pipe(client);
});

process.once('exit', () => {
  try { execFileSync(adb, ['-s', serial, 'forward', '--remove', `tcp:${forwarded}`], { stdio: 'ignore' }); }
  catch { /* The emulator or ADB server may already be stopped. */ }
});
for (const signal of ['SIGINT', 'SIGTERM']) process.once(signal, () => process.exit());
relay.on('error', (error) => {
  console.error(error.message);
  process.exit(1);
});
relay.listen(Number(port), address, () => {
  console.log(`PSPL 模拟器网页转发已启动：http://${address}:${port}`);
});
