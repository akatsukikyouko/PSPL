# PSPL空间虚拟直播助手

<img src="design/assets/app-icon/icon_preview.png" width="112" alt="PSPL 的二次元主播应用图标">

PSPL 是面向 PICO OS 6 的原生空间直播助手。戴着头显就能驱动虚拟角色、查看 B 站弹幕，并把角色画面送到局域网浏览器或 OBS。已在 PICO Space Pro 上验证系统面捕、Live2D 和 VRM 显示、网页输出与 B 站直连。

## 当前开放功能

| 功能 | 使用方式 |
| --- | --- |
| **Live2D 和 VRM 角色** | 在空间窗口里查看角色，支持全身和胸像构图。VRM 支持原生弹簧骨，Live2D 支持左右眼独立眨眼。本地构建可内置大肥鱼（Live2D）和 Lapan（VRM）。 |
| **头显面捕和头追** | 在「连接 → 头显追踪」开启系统面捕和系统头追。角色可跟随眨眼、张嘴和头部动作，也可重新校准朝向。 |
| **模型库** | 从头显文件导入，或在电脑浏览器上传。可删除自定义模型，重启后会恢复上次选择。支持 Live2D ZIP、VRM 0.x / 1.0 和 GLB，GLB 用于头显预览。 |
| **绿幕和 OBS 透明输出** | PSPL 启动时自动打开局域网页面。普通页面提供绿幕预览，OBS 透明模式可直接叠加角色，无需色度键抠像。 |
| **B 站文字弹幕** | 头显直接连接 B 站直播开放平台，在空间弹幕窗查看消息。主播身份码可以在头显或 PSPL 网页输入，连接成功后会保存。 |

## 开始使用

1. 在头显打开 PSPL，即可看到内置 VRM 1.0 示例 AvatarSample_A。也可以通过「载入模型」选择自己的角色。在「连接」里启用系统面捕和系统头追。
2. 让电脑和头显连在同一局域网。用电脑浏览器打开「连接」面板显示的地址。默认端口为 `8766`，端口占用时以头显显示的实际地址为准。
3. 移动鼠标可显示网页右上角的操作按钮。使用「上传模型」传文件，使用「B 站弹幕」输入主播身份码。Live2D ZIP 上限为 96 MB，VRM 和 GLB 上限为 512 MB。Live2D ZIP 内应有一个 `.model3.json` 和它引用的资源。
4. 在 OBS 中添加「浏览器」源，粘贴网页上的「复制 OBS 透明源链接」所得地址。透明模式和普通网页共用一个端口。 [OBS 浏览器源文档](https://obsproject.com/kb/browser-source)

## 从源码构建

准备 Node.js 22.16 或更新版本、JDK 21、Android SDK 35 和 NDK `27.2.12479018`。配置好 PICO Spatial SDK 开发环境，并在设备上启用 USB 调试。 [PICO Spatial SDK 搭建指南](https://developer-cn.picoxr.com/en/document/spatial-sdk/set-up-development-environment/)

在仓库根目录执行以下 Windows PowerShell 命令。macOS 或 Linux 上可在 `spatial-app` 中使用 `./gradlew`。

```powershell
npm ci
Push-Location spatial-app
.\gradlew.bat :app:assembleDebug
Pop-Location
```

APK 位于 `spatial-app/app/build/outputs/apk/debug/app-debug.apk`。使用 PICO CLI 安装和启动时，将序列号替换为 `pico-cli device list` 中对应的设备。

```powershell
$device = '替换成设备序列号'
pico-cli app install spatial-app/app/build/outputs/apk/debug/app-debug.apk --replace --device $device
pico-cli app launch com.pspl.spatiallive --activity .platform.LaunchActivity --device $device
```

### 本地资源

- 头显和 PSPL 直播网页优先使用本地 Cubism Core。需要离线使用 Live2D 时，从官方 SDK 获取 `live2dcubismcore.min.js`，放到 `public/local/` 后构建。未内置 Core 的版本在打开 Live2D 模型时从 Live2D 官方站点加载 Web Core，需要设备能够访问该站点。 [Live2D Cubism SDK for Web](https://www.live2d.com/en/sdk/download/web/)
- Vibe Lab 从仓库根目录执行 `gradlew assembleRelease`。Android 渲染依赖已预先放入应用资源，Gradle 构建无需运行 npm。升级相应 npm 依赖后，先执行 `npm ci`，再用 `node scripts/prepare-spatial-vendor.mjs` 更新这些资源。
- 默认内置 VRoid Project 的 AvatarSample_A © pixiv Inc.。私下测试时，可以用 `public/local/spatial-avatar.vrm` 覆盖默认 VRM，在 `public/local/spatial-live2d-prepared.zip` 放入有权使用的 Live2D 模型。 [AvatarSample_A 模型页](https://hub.vroid.com/characters/2843975675147313744) · [VRoid 示例使用条款](https://vroid.pixiv.help/hc/en-us/articles/4402394424089-VRoidPreset-A-Z)
- 发布构建会获取经过 SHA-256 校验的大肥鱼模型，并把它打包到 APK。用户可以在「载入模型 → 内置示例」里切换到大肥鱼。
- `npm start` 可在 `http://127.0.0.1:4173` 打开独立的桌面开发预览。日常头显面捕、B 站弹幕和 PSPL 直播网页由头显运行。

### B 站项目配置

使用有弹幕接入能力的 B 站开放平台项目。在仓库根目录的本机 `.env` 中配置以下三项，然后重新打包。主播只需要在连接时填写自己的身份码。 [哔哩哔哩直播开放平台文档](https://open-live.bilibili.com/document/eba8e2e1-847d-e908-2e5c-7a1ec7d9266f)

```dotenv
BILIBILI_APP_ID=
BILIBILI_ACCESS_KEY_ID=
BILIBILI_ACCESS_KEY_SECRET=
```

带本地项目配置的构建仅用于私下测试。参赛构建会通过 PSPL 公网服务向 B 站认证，由头显直接接收直播间弹幕。 [PSPL 公网入口](https://himesakazone.cc/PSPL)

## GitHub 发布

GitHub 发布源码及有再分发授权的内置资源。APK 保留在本机。Git 会忽略 `.env`、本地模型、Cubism Core、调试截图和签名文件。 [VRM 授权说明](https://vrm.dev/en/vrm/meta/license/)

## 测试

- `npm test` 覆盖网页动捕映射、VRM 弹簧骨和弹幕协议。
- 在 `spatial-app` 中运行 `.\gradlew.bat :app:testDebugUnitTest`，检查 Live2D 闭眼和 B 站请求协议。

## 许可证

本仓库尚未声明源码许可证。PICO Spatial SDK、Live2D Cubism、Three.js、Three‑VRM 和其他第三方组件适用各自的许可证或条款。

