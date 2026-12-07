# PICO Space Pro 面部追踪：绕过 Spatial SDK 直接取数（实测记录）

> 结论先行：**不需要沉浸式，也不需要 PC 串流。** 普通 app 进程可以通过系统的公开 native 库
> 直接拿到 52 维 ARKit 面部表情（含眨眼），共享空间里可用。
> PICO Spatial SDK 6.3.4 只是没有提供 Kotlin 接口。

## 验证过的调用链

```
libeyetrackingclient.pxr.so   （/system_ext/lib64，且列入 public.libraries.txt，第三方可加载）
  └─ CreateClient()                      → PXR::TrackingClient 实例
  └─ StartAlgorithm(client, 7, "8", 5000) → 启动面部追踪（第二个参数是 mode 的字符串形式）
  └─ GetFaceTrackingData(client, ts, 0, &PicoFTInfo) → 读取共享内存环 sm_tracking_face_data
```

### 关键实测结果（`adb shell` + app UID 运行原生探针）

```
StartAlgorithm(mode=8 type=7) ret=0
t=500ms face_ret=0
  face ok: nonzero=51  head: 0.000 0.000 0.086 0.066 0.000 0.000 0.000 0.316 0.147 0.226 ...
summary: face_ok=116/116
```

服务端日志同时显示面部算法真的在跑：

```
[FaceTrackingSDK] before parameters=data_path:/system/etc/pxr/avatar;...;ft_mode:0;
pico_ft: FT_HALF_FACE_DETECT init model=ft_stn error=0
pico_ft: FT_HALFFACE_DETECT enabled fps=30.000
```

## PicoFTInfo 内存布局（实测推断）

| 偏移 | 内容 |
| --- | --- |
| 0 | `int64 timestamp`（纳秒，与设备 uptime 吻合） |
| 8 | `float blendShapeWeight[72]`（0–51 为 ARKit 序列，52–71 为 viseme） |
| 296 | `int32 videoInputValid[10]`（实测前两位为 1） |
| 之后 | emotionProb / laughingProb / reserved（本次全 0） |

## 服务端语义（从 logcat 反推）

| 现象 | 含义 |
| --- | --- |
| `StartAlgorithm` 第二参数传 `"4"` 启动眼动 | 参数是 **mode 的十进制字符串**，eye=4 |
| 传 `"8"` 启动面部 | face=8；`4\|8=12` 之类可推断为位掩码 |
| `validateTrackingMode: X mode does not supported` → ret -8 | mode 非法 |
| `system is sleep, return null` → ret -7 | 头显休眠 |
| `Permission Denial: EYE_TRACKING / FACE_TRACKING` | 但实测只授予 EYE 也能读面部数据 |
| `get tracking data shared memory: type 7 / 3` | 眼动 shm type=7，面部 shm type=3 |
| `sm_tracking_face_data` / `sm_tracking_face_lip_sync_data` | 面部与唇形同步的共享内存名 |

## 其他有价值的事实

- `com.picovr.permission.FACE_TRACKING` / `EYE_TRACKING` 都是 **dangerous** 运行时权限。
- `pb` 侧 `pxreyetrackingservice` 是原生服务，AIDL 事务码 `GetData` = 8，
  描述符 `AIDL::cpp::IEyeTrackingService::GetData::cppClient`。
- 服务端权限检查文案 `uid 2000, and it is not debuggable` 说明判定依据是 **ROM 的
  ro.debuggable**，不是应用自身的 debuggable 标志。
- `libpxrplugin.so`（Unity 用的那套 `Pxr_StartFaceTracking`）依赖运行时初始化的函数指针，
  **不能**独立加载；真正可用的是 `libeyetrackingclient.pxr.so`。
- 眼动数据同时可取：`GetEyeTrackingData(client, 0, 0, buf)`，返回注视姿态四元数。

## 头部 6DoF（libtrackingclient.pxr.so）

同一套思路：`CreateClient()` → `GetHeadTrackingData(client, 0, buf)`。只有真实应用进程
（`untrusted_app`）能访问 `pvrtracking`；`run-as` 启动的 `runas_app` 会被 SELinux 拒绝。

### 结构布局（实测）

| 偏移 | 内容 |
| --- | --- |
| 0 | `int64 timestamp`（纳秒） |
| 8 | `double px, py, pz`（米） |
| 32 | `double qw, qx, qy, qz` |

**注意四元数顺序是 `(w, x, y, z)`**，不是常见的 `(x, y, z, w)`。按后者解析会把接近 1 的
w 当成 x，每次都会算出一个接近 180° 的旋转，表现为任何轴序方案都不对。

### 最终参数

```kotlin
faceSmoothing = 0.40f   // 面部一阶低通
headSmoothing = 0.50f   // 头部一阶低通
blinkIdle = 0.30f       // 眨眼死区（同时吃掉跨眼串扰）
blinkSpan = 0.60f
blinkMax = 0.62f        // 封顶，避免眼睑塌进眼窝
blinkGamma = 0.85f
blinkWinkGap = 0.15f    // 单眼领先超过此值判定为 wink
blinkLeak = 0.75f       // 弱势眼按此比例减掉串扰
mouthGain = 1.5f        // jawOpen 放大
```

## 手部：已实现但默认关闭

手部数据链路是通的（`GetHandState`，`mode=1`，26 关节），关节顺序与 Spatial SDK 的
`HandJoint.Index` 一致（**PALM 在 0，WRIST 在 1**）。但只有手腕时，手臂朝向与肘部弯曲都靠
启发式估算，观感不自然，因此当前**默认不读手部数据**，双臂保持静止下垂姿势。

想重新启用：在 `StudioState.setNativeHeadTracking()` 里恢复 `startNativeHands()` 调用，
并按需要调整 `VrmRig.kt` 的 `armGain` / 肘部弯曲上限。

## 绿幕与局域网上传链接

- 路径 token **4 位且固定**（存在 SharedPreferences，重启不变）。
- 绿幕页面**随应用启动自动监听**，不需要先点按钮；按钮只用于停止/恢复。
- 访问裸地址 `/` 或不带斜杠的 token 都会 302 跳到当前页面，日常只需记 `IP:8766`。
- 设备没有局域网 IP 时（纯 USB 调试），地址回落到 `127.0.0.1`，需在电脑执行
  `adb forward tcp:8766 tcp:8766`（上传同理转发对应端口）。

实测（PC → 头显）：

```
GET /            → 302 Location=/5c68/
GET /5c68        → 302 Location=/5c68/
GET /5c68/       → 200
GET /5c68/frame  → 200
重启应用后 token 仍是 5c68
```

## 头部矫正交互

- 模型正下方「重新校准头追」：把当前姿态设为原点。
- 连接面板「左右镜像」：追踪帧与骨架左右相反时使用。

## 工具链备注

- 探针用 Android NDK r27c 交叉编译（`aarch64-linux-android21-clang`）。
- 设备可作为 app UID 运行：`run-as com.pspl.spatiallive`（PSPL 为 debuggable）。
- 本机原先没有 JDK，Gradle 构建需要先补 JDK 21。

## 已接入 PSPL

| 位置 | 内容 |
| --- | --- |
| `app/src/main/jni/face_bridge.c` | `dlopen` + `CreateClient` / `StartAlgorithm(mode "8")` / `GetFaceTrackingData`，JNI 暴露 `nativeStart/nativeRead/nativeStop` |
| `app/src/main/jni/Android.mk` | ndk-build 模块 `psplface`（刻意不用 CMake，NDK 自带） |
| `FaceCaptureNative.kt` | 加载 `libpsplface.so`，失败时静默降级 |
| `StudioState.setNativeFaceCapture()` | 33ms 轮询 → 取前 52 通道 → 直接喂 `publishFace()` |
| `StudioWindows.kt` 连接面板 | 「启用系统面捕（本机）」按钮；与 PC 面捕互斥 |

因为 72 维权重的前 52 位就是 PICO 的 BlendShapeIndex 顺序，与 `pico-arkit.json` 完全一致，
**VRM、Live2D、绿幕网页、VTS/VMC 输出全部无需改动**。

### 实测验证

真机（PB3110MGLB270578B）运行日志：

```
I PSPLFace: native start=0
I PSPLFace: live blink=0.30759922,0.14379951 jaw=0.2813263
I PSPLFace: tick blink=0.42654383,0.18136668 jaw=0.22618006 smile=0.09802164
I PSPLFace: tick blink=0.1622053,0.16254893 jaw=0.29982716 smile=0.10037012
```

服务端同时出现 `FaceTrackingSDK ... FT_HALFFACE_DETECT enabled fps=30`。
头显里 PSPL 的 VRM 窗口仍在共享空间悬浮显示，面捕与窗口显示互不干扰。

### 测试开关

```
pico-cli adb shell "run-as com.pspl.spatiallive sh -c 'touch files/native-face-auto'"
```

存在该文件时，应用启动即自动开启系统面捕，便于自动化验证；删掉即恢复手动按钮模式。

