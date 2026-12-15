# Freefall for Android 0.3.0 — Live voice + screen

英文原生 Android 客户端，Android 11 / API 30 及以上。此版按 Freefall Live 接入持续屏幕与原始音频，以 Android 上的 Skydive 式实时协作为目标。

完整分析见仓库根 `SKYDIVE_ANDROID_REANALYSIS.md`；当前验证见 `VALIDATION.md`。它是可编译的实时链路实现，尚未经过真机或真实模型验收。

## 0.3.0 的核心变化

- 首页默认开启 **Live voice + screen**：启动一次后持续看屏幕、持续听原始音频，不需要说完后点击 Send。
- 新增 `LiveAudioService`：麦克风前台服务、通知、Mute/Listen/Stop；原始 PCM16 mono 24 kHz 以 v1 kind 2 媒体发送，设备仅支持 48 kHz 时转换。录音不中断屏幕和操作路径。
- 屏幕独立采集、变化帧过滤、心跳与发送背压；idle 时仍维持会话，模型按上游适配器节奏处理最新画面。
- 接收模型的局部转录；复用 Freefall 的双意图判断，置信度足够时提前启动有界的首步 planner。完整表达或后续原生工具接管未完成的提前计划。
- 文字输入进入同一个 Live 模型上下文，取消旧动作但不重新连接模型，不再进入普通任务的 busy 路径。
- Android 控件树查询接入原 `find → act` resolver；密码字段、自身 App 和不可见节点不列出。
- 屏幕转录、回复、文字注释、圆/箭头/框选、颜色与清除；模型可调用 annotate；Guide 模式禁止点击/输入。
- 按原安全门运行：可信低风险 allow 或针对该动作的人工批准可免去重复本地确认；不确定/高风险仍需确认。旧确认、重复指令、迟到回调不能授权新任务。
- 播放 PCM 回复或系统 TTS；插话时清空旧播放。支持设备上的回声消除时启用，但实际双向语音效果需测试。

**提前启动依赖模型的局部转录能力、决策与 planner 可用性。原始音频持续送达，不代表每个供应商都会在句尾前产生工具调用。** 如果局部转录缺失、判断不确定或提前 planner 不可用，会继续使用原生 Live 通路。普通图像/文字模型不能自动变成实时音频模型。

## 安装

```bash
adb install -r freefall-android-debug.apk
```

versionCode 3 / versionName 0.3.0。沿用本工作区已有的调试签名，可覆盖前一版本；源代码不包含签名私钥。它不是应用商店发布签名包。

## 启动 brain

仓库仍采用“Android 原生客户端 + 电脑/服务器 Python brain”。在仓库根目录：

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -e .
```

Live 模型、决策模型、planner 与 key 由自己的 brain 主机配置。例如 `freefall.toml`：

```toml
provider = "gemini:YOUR_IMAGE_MODEL"
decider = "structured:gemini:YOUR_FAST_IMAGE_MODEL"
live_provider = "gemini-live:YOUR_LIVE_MODEL"
grounder = ""
live_early_intent = true
```

请将占位符换成供应商当前支持的模型，并在主机配置自己的供应商 key。也可使用 OpenAI Realtime、OpenAI planner/decider 或实验性的上游 Qwen Live 适配器。`grounder = ""` 表示只用 Android 控件树定位；需要图像兜底时，配置原项目的视觉 grounding 适配器。`live_early_intent = false` 可关闭提前 planner，只保留原生实时模型。

```bash
freefall serve --host 127.0.0.1 --port 8765 --config freefall.toml
```

App Settings 可选填 `LIVE PROVIDER`（vendor:model）；留空使用 brain 的配置。不要把 URL、key 或令牌当成模型名称。

`fake:fixture` 是上游脚本模型，只适合开发测试，不理解真实语音，也不能用于真实 Drive 执行。App 的本机 scripted demo 同样只是流程演示。

## 连接手机

```bash
adb reverse tcp:8765 tcp:8765
```

USB 手机默认 `ws://127.0.0.1:8765/v1/session`；模拟器可用 `ws://10.0.2.2:8765/v1/session`。

远程 brain 需要可信 WSS/TLS 和 `FREEFALL_SESSION_TOKEN`（至少 32 个无空白 ASCII 字符，使用安全随机值）。App Settings 填同一 pairing token；代理需转发 Authorization 头。令牌用 Android Keystore AES-GCM 保存并绑定端点，换端点不自动转发旧令牌。配对令牌不是供应商 API key，也不是多用户账号系统。

## 使用

1. 在系统 Accessibility 中启用 Freefall，回到 App。侧载应用可能需要先允许受限设置。
2. 保持 **Live voice + screen** 开启，选择 Dry-run、Guide 或 Drive。
3. 点击 Start Live session，允许麦克风并阅读共享说明。麦克风前台服务必须从可见 Activity 启动；随后 App 可退到后台。
4. 切到目标 App 后直接说话。屏幕与音频持续进入 Live；不用点 Send。
5. 要补充要求，继续说话或点 Ask 输入文字。两种输入共享同一 Live 上下文。
6. Mute 只关麦克风；屏幕和正在运行的任务可以继续。Listen 恢复麦克风。
7. 手动点击/滚动/编辑会触发接管暂停。Resume 明确恢复；Stop 关闭会话与麦克风服务。控制条标题可拖动。

Dry-run 只规划；Guide 解释/指示但不操作；Drive 在安全审查后操作。**Live 并不绕过发送、删除、支付等步骤的安全确认。** `local` decider 不能证明视觉动作安全，使用它时仍会较多请求确认。

关掉 Live 开关后，仍可使用 0.2 的单任务模式：系统语音转文字或键入后点 Send。

## 数据和能力边界

Live 打开后，屏幕和麦克风会持续共享，包括没有说话的间隙。Mute 停止麦克风采集/上传；暂停停止新的视听采集；Stop 关闭连接和前台服务。控制条区域在传输图像中涂黑；密码字段所在屏幕跳过，系统受保护截图失败时停止会话。自定义敏感页面未声明安全标志时不保证自动识别。

屏幕使用连续变化 JPEG，没有 H.264 视频编码器。Gemini/OpenAI 的图像节奏、原生局部转录、延迟与计费仍受具体适配器/API 限制，不能保证 Skydive 的速度。

音频队列、网络待发量和迟到块均有限制。过慢的设备或连接会暂停 Live，避免继续回放积压的旧指令。Accessibility 手动输入归因和局部像素校验仍是启发式机制；不能保证捕获所有触摸，也不能撤销已交给系统的单个手势。

本机不保存截图或原始音频文件。任务文字与步骤可进入本机 Activity（最多 200 条），brain 可启用文字日志；模型供应商有各自数据政策。不要将此解释为继承了 Skydive 的隐私承诺。

## 构建和验证

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
./build.sh
./scripts/test-jvm.sh
```

需要 JDK 17+、Android SDK platform 35、build-tools 35.0.0 和 zip。Android Studio 配置为 Gradle wrapper 8.9 / AGP 8.7.3；本次实际构建使用独立 SDK 脚本。

136 项 Python 回归、70 项纯 Java 校验通过；APK 构建、API 声明与签名验证通过。双向协议校验的 Java→Python 集成持续发送 PCM 和变化画面，并在没有 audio.end 或最终转录前收到提前规划的操作，之后在同一个 backend 中完成文字改向、控件查询、注释与声音返回。

该集成使用模拟模型事件，证明传输/调度链路，不证明真实模型理解能力。**尚未连接 Android 真机/模拟器，尚未调用真实付费模型；前台授权、音频路由、回声、手势、耗电和真实成功率均未实测。** 3 项依赖当前沙箱外的本地 control socket/特殊原始握手的既有测试未运行，见仓库 `VALIDATION.md`。
