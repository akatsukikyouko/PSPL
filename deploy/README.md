# PSPL 模型与弹幕服务

服务挂载在 `https://himesakazone.cc/PSPL`。浏览器可以在此下载已提供的模型，`/PSPL/manifest.json` 提供同一份机器可读列表。把获准分发的模型放在服务文件夹中，命名为 `lapan.vrm` 和 `dafeyu.zip`。缺少的文件会从列表中省略。

准备 Node.js 22 或更新版本。把下面的变量配置在服务器的环境文件中，并用启动用户可以读取的权限保存。

```dotenv
PSPL_PORT=8767
PSPL_ASSET_DIR=/opt/pspl/models
PSPL_TRUST_PROXY=1
BILIBILI_APP_ID=
BILIBILI_ACCESS_KEY_ID=
BILIBILI_ACCESS_KEY_SECRET=
```

在 PSPL 源码目录启动服务。命令默认监听本机地址，部署时可交给现有的进程管理器。

```bash
node --env-file=/etc/pspl.env deploy/pspl-server.mjs
```

使用 systemd 时，把源码和模型放在 `/opt/pspl`，安装本目录的 `pspl.service`。systemd 从 `/etc/pspl.env` 读取环境变量。

在现有 `himesakazone.cc` 的 Caddy 站点块中导入 `/opt/pspl/deploy/Caddyfile.pspl`，再校验配置并重载 Caddy。路由保留 `/PSPL` 前缀。

```caddyfile
@pspl path /PSPL /PSPL/*
handle @pspl {
    reverse_proxy 127.0.0.1:8767 {
        header_up X-Real-IP {http.request.remote.host}
    }
}
```

从另一台设备打开 `https://himesakazone.cc/PSPL/manifest.json` 检查模型列表和 `danmaku` 状态。公开构建在主播发起连接时通过此服务向 B 站申请弹幕会话，随后由头显直连 B 站接收弹幕。项目密钥只由服务进程读取。会话凭证保存在进程内，部署使用单个服务进程。
