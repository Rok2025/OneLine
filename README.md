# OneLine

**每次只练一句英语。** OneLine 是一款安卓口语练习工具。按住麦克风说一句中文或英文，松开后看原句、听推荐的日常美语。点「重听」可以跟读，不会再次调用模型。

| 你说 | 可能听到的推荐表达 |
| --- | --- |
| 我刚才说到哪儿了？ | Where was I? |
| I very like this book. | I really like this book. |
| Could you give me a minute? | Could you give me a minute? |

如果原句已经自然，应用会保留原句并显示「这句可以直接用」。

## 先选版本

| 应用 | 适合谁 | 如何安装 |
| --- | --- | --- |
| **OneLine Pro 0.2.0** · 蓝色图标 | 想直接在手机上练习，或需要切换多种连接方式 | [下载签名 APK](https://github.com/Rok2025/OneLine/releases/download/v0.2.0/OneLine-Pro-v0.2.0.apk) · [v0.2.0 预发布说明和校验文件](https://github.com/Rok2025/OneLine/releases/tag/v0.2.0) |
| **OneLine 0.1.0** · 绿色图标 | 已在使用 Mac 服务，或希望将 OneLine 设为默认桌面 | 从 [v0.1.0 预发布页](https://github.com/Rok2025/OneLine/releases/tag/v0.1.0) 下载 APK 和 Mac 配置说明 |

两个版本都需要 Android 8.0 及以上。OneLine Pro 的包名是 `cn.rok.oneline.standalone`，原版是 `cn.rok.oneline`。两者可并装，手机端不会自动迁移配置和历史。安装 OneLine Pro 无需卸载原版，也不会改变系统默认桌面。

**已安装 Pro 调试版？** 调试版与预发布 APK 包名相同、签名不同，无法直接覆盖安装。可以继续使用调试版。若要换装，请先自行保存需要的练习文字和配置，卸载 Pro 调试版会清除其本机数据。无需卸载绿色图标的原版 OneLine。

## OneLine Pro 快速上手

一个 APK 包含三种模式。预发布包的 Mac 和授权服务地址均须使用 HTTPS。打开「连接设置」，任选一种，点「保存并使用」。

| 连接方式 | 需要填写 | 录音去向 |
| --- | --- | --- |
| **Mac 中转** | 已有 OneLineServer 地址和对应设备令牌 | 手机 → Mac → OpenAI。练习时 Mac 需保持唤醒 |
| **API Key 直连** · [查看图解](#api-key-直连图解) | 自己的 OpenAI 项目密钥 | 手机 → OpenAI。无需自建服务 |
| **服务器授权** | 自建[临时凭证服务](server/token-service/README.md)的 HTTPS 站点地址和独立设备授权码 | 手机向授权服务换取临时凭证，录音直接发给 OpenAI |

已有 [Mac 服务](#mac-中转配置)的用户可以沿用原地址。选择「服务器授权」时，请填写凭证服务的 HTTPS 站点根地址，例如 `https://example.com`。应用会自动请求 `/oneline/v1/secret`，无需手动填写接口路径。

### API Key 直连图解

在自己的手机上，点主页右上角的「连接设置」，选择「API Key 直连」。输入自己的 OpenAI API Key，点「保存并使用」。回到主页点「测试连接」，看到「连接成功」后，按住「按住说」说一句话，松开发送。

[![OneLine Pro 直连操作示意图。左屏打开连接设置，中屏选择直连、输入密钥并保存，右屏测试连接并开始练习。](docs/images/oneline-pro-api-key-guide.png)](docs/images/oneline-pro-api-key-guide.png)

### 三种模式通用的练习步骤

1. **测试连接。** 首页显示当前模式。Mac 模式检查服务是否可达，另外两种会尝试建立 OpenAI 会话，不上传录音。成功建连后还需要实际说一句来验证转写和播放。
2. **练一句。** 允许麦克风权限，按住说中文或英文，最长 20 秒。松开后核对原句和推荐句。建议先试上面的三条例句。
3. **重听和回顾。** 「重听」播放当前句的缓存音频。「历史」展示最近 50 条成功练习的文字。切换配置会清空待重试录音和当前播放缓存，已存文字保留。

### 连接、费用和数据

- 手机直连需能访问 OpenAI Realtime API，麦克风需支持 24 kHz 录音。应用不提供 API 额度，调用可能产生费用。
- 各模式独立保存配置。原地址不变时，凭证栏留空可沿用已存值。更换地址需要重新填写。HTTPS 服务的设备令牌至少 24 位，不要把 OpenAI 密钥填入设备令牌栏。
- 手机使用 Android Keystore 保护本机凭证，应用使用时仍会接触密钥明文。手填密钥只建议用于自己的测试设备。按 [OpenAI 密钥安全建议](https://help.openai.com/en/articles/5112595-best-practices-for-api-key-safety)，向其他人提供服务时请用服务器授权。临时凭证只在内存缓存，有效期剩余不超过 60 秒时在下次建连前刷新。
- 三种模式均将练习文字保存在 OneLine Pro 本机数据库。Mac 模式也会在 Mac 留存文字。清除应用数据或卸载会删除本机配置与历史。

## 从源码安装与验证

准备 JDK 17、Android SDK 35，并在 `android-app/local.properties` 配置 `sdk.dir` 或设置 `ANDROID_HOME`。从仓库根目录执行以下命令构建 OneLine Pro 并运行本地测试。

```sh
cd android-app
./gradlew :app-standalone:assembleDebug :app-standalone:testDebugUnitTest :app-standalone:lintDebug
```

构建完成后，可以把 APK 传到手机上安装。也可以在手机开启 USB 调试并信任电脑后，留在 `android-app` 目录执行以下命令。

```sh
adb install -r app-standalone/build/outputs/apk/debug/app-standalone-debug.apk
```

原版的构建命令为 `./gradlew :app:assembleDebug`，安装包在 `app/build/outputs/apk/debug/app-debug.apk`。

本地测试模拟 Mac 接口、临时凭证服务和 OpenAI WebSocket。真机验收还需分别验证语音转写、推荐句与播放是否一致，临时凭证过期后的刷新，断网重试及重启后历史记录的读取。授权服务的独立测试命令见[服务说明](server/token-service/README.md)。

## Mac 中转配置

原版和 OneLine Pro 的 Mac 模式共用 OneLineServer。只用手机直连或服务器授权时可跳过本节。

在 Mac 安装 `uv` 和 FFmpeg，将自己的 OpenAI API 密钥单独保存在 `~/.config/oneline/openai-api-key`（权限 `600`），不要写入项目目录。建议同时在 `~/.config/oneline/device-token` 保存独立的随机设备令牌（至少 24 个可见 ASCII 字符，权限 `600`）。未配置令牌时，Mac 服务默认不校验设备身份。

在仓库根目录执行以下命令，将示例地址换成 Mac 在测试网络上的局域网 IP。

```sh
cd server/worker
uv sync --locked
uv run --locked uvicorn oneline.app:app --host 192.168.1.10 --port 8788
```

HTTP 仅限调试版在可信局域网使用。使用发行包时，按 [Mac 配置说明](https://github.com/Rok2025/OneLine/releases/download/v0.1.0/OneLine-Mac-Setup.zh-CN.md) 配置 HTTPS 和设备令牌。Mac 会把录音发送给 OpenAI Realtime，并在本机保存转写和推荐表达。

在手机的「连接设置」中填写实际服务根地址和对应的设备令牌，调试地址示例为 `http://192.168.1.10:8788`。连不上时，用手机浏览器访问该地址的 `/healthz`，检查监听地址、端口、防火墙和局域网设备隔离。

### 可选的 Mac 菜单栏工具

在仓库根目录执行 `./server/menu-bar/build.sh`，打开生成的 `server/menu-bar/build/OneLineServer.app`。它使用 `server/worker` 的 Python 环境，可启动和停止服务、复制连接地址、查看日志。退出菜单栏工具会停止由它启动的服务。

- 运行日志在 `~/Library/Logs/OneLine/server.log`。
- 练习文字默认保存在 `~/Library/Application Support/Voice History/oneline.sqlite3`。
- 「查看语音记录」依赖另行运行的 WhyWhy 本地服务。没有该服务也能练习。

### Mac 服务接口

| 请求 | 作用 |
| --- | --- |
| `GET /healthz` | 确认 OneLineServer 可达 |
| `POST /v1/practice` | 上传本句的 `request_id` 与 M4A 录音，返回原句、推荐句和 WAV 音频 |
| `GET /v1/practice/{request_id}/receipt` | 查询本次录音的接收状态 |

Mac 使用 FFmpeg 将录音转换为 24 kHz 单声道 PCM16，每句独立建立 Realtime 会话。上传上限 2 MiB，处理超时 30 秒。临时授权服务使用独立的 `POST /oneline/v1/secret` 接口，不接收录音。

## 项目目录

| 目录 | 内容 |
| --- | --- |
| [android-app/app-standalone](android-app/app-standalone) | OneLine Pro 三模式应用及测试 |
| [android-app/app](android-app/app) | 原版安卓客户端，使用 Mac 中转 |
| [server/worker](server/worker) | Mac 上的 OneLineServer |
| [server/menu-bar](server/menu-bar) | Mac 菜单栏控制工具 |
| [server/token-service](server/token-service) | 独立的临时凭证服务 |

设计草图见[练习流程](design/practice-flow.svg)和[界面状态](design/android-screens.svg)。实际功能以安装的版本为准。
