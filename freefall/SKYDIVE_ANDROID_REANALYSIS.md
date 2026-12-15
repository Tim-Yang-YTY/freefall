# Skydive Android 复刻：重新分析与 0.3.0 实现

目标明确为 Android 上的实时视听协作助手。前两版主要打通了任务式操作和可靠性，持续音频与边说边做的缺口确实没有完成；本版把 Freefall Live 接为主入口。

## 官方产品所定义的体验

[Skydive 产品介绍](https://openai.com/index/meet-skydive/)强调持续图像与原始音频、请求明确即开始、执行中纠正、屏幕协作和用户接管。[官方使用说明](https://help.openai.com/en/articles/20001745-using-skydive-on-your-mac)补充了同一会话切换语音/文字、静音和停止的操作。

公开页面没有提供可直接移植的推理服务或性能实现。这里复刻可观察的交互与客户端能力，采用 Freefall 的公开模型适配与推理框架，不宣称复制了专有模型、推理加速或数据政策。

## 五个维度的工程落点

| 维度 | Android 目标 | 0.3.0 的实现与实际边界 |
|---|---|---|
| 持续视听输入 | 屏幕更新和语音持续进入模型 | Accessibility 截屏独立运行，AudioRecord 原始 PCM 经前台麦克风服务持续发送，复用 Freefall v1 kind 1/2 媒体。Live 默认开启，不依赖 Send。模型侧仍受 Freefall 适配器帧率约束 |
| 边说边开始 | 要求明确后启动首步 | 原始音频始终走 Live；局部转录并行使用 Freefall 的 addressed_to_agent / intent_complete 双判断，高置信度时提前启动有界的首步 planner。若供应商不提前提供局部转录，不能保证提前动作 |
| 执行中改向 | 最新要求接管旧计划 | 语音 barge-in、原生模型中断或同会话文字会撤销旧动作权限，取消工具与委托 planner，并保留 Live backend 上下文；新文字不再撞上普通任务的 busy 检查 |
| 屏幕文字与绘图协作 | 在正在使用的 App 上说明和指示 | 实时转录、回复浮层、PCM/TTS、原生标注，以及模型 annotate 工具：点、圆、箭头、框、文字、颜色、清除。Guide 禁止输入操作 |
| 用户接管 | 明确暂停与停止 | 手动点击/滚动/编辑事件暂停动作与采集；Mute 只关麦克风；Resume 恢复已有会话；Stop 关闭会话与麦克风前台服务。已提交系统手势不承诺撤回 |

## 数据链路

```mermaid
flowchart TD
    Phone["Android 持续屏幕与 PCM"] --> Live["Freefall Live 会话"]
    Live --> Early["局部意图双判断"]
    Early --> Planner["首步 Planner"]
    Live --> Gate["原安全门与目标定位"]
    Planner --> Gate
    Gate --> Device["Android 操作与屏幕标注"]
    Device --> Phone
```

输入持续发送，模型使用最新图像观察执行效果。原始音频与提前意图路径并行；局部转录不是用户必须操作的发送步骤。完整表达或后续原生工具调用会接管未完成的提前计划，避免两条执行路径同时操作。

## 从 Freefall 复用与补齐的内容

- 复用 `/v1/session`、13 字节媒体头、LiveAgent、Gemini Live / OpenAI Realtime 适配器、resolver、planner、安全门和确认协议。
- Android 新增麦克风前台服务、24 kHz PCM 编码与 48→24 kHz 转换、连续音频发送、语音回放和中断清空。
- 新增 Android 当前应用控件树查询，排除密码字段与自身界面；控件映射为现有 AX 角色和截图坐标，供原 resolver 使用。
- Live prompt 改为 Android 动作与触摸目标；支持命名源/目标的拖动，保留输入框原文和选区语义。
- 低风险动作必须有可信 brain 的有效 allow 判断，或该动作的明确人工批准，才能免去第二次本地确认。不确定/高风险仍须确认，权限只使用一次且绑定当前修订。
- 任何 stop 路径都撤销工具 epoch，避免忽略 cancellation 的迟到定位结果在恢复后重新执行。

## Android 约束

麦克风前台服务由可见的 MainActivity 在用户启动 Live 后创建，包含 `RECORD_AUDIO`、前台麦克风权限、通知与 Mute/Stop 动作，符合 [Android 的前台麦克风启动约束](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)。底层使用 [AudioRecord](https://developer.android.com/reference/android/media/AudioRecord) 与可用时的 [AcousticEchoCanceler](https://developer.android.com/reference/android/media/audiofx/AcousticEchoCanceler)。实际厂商行为与回声控制仍须设备测试。

屏幕以变化 JPEG 持续传到 brain；这不是 H.264/H.265 视频编码器。模型侧复用 Freefall 的采样/变化门控：Gemini Live 与 OpenAI Realtime 适配器各有帧率和计费限制，不能由 APK 单方面变成 Skydive 的底层视觉推理系统。

## 已证明与尚未证明

136 项 Python 回归、70 项纯 Java 校验、Android SDK 构建及签名验证通过。

真实 Java Wire → Python brain 的集成测试持续发送有声 PCM 与变化画面；模拟后端在没有最终转录或 audio.end 的情况下提供局部转录，经双判断启动 planner，客户端收到了第一条操作。随后同一个 backend 实例处理文字纠正、AX 查询、注释与语音输出。所有双向 JSON 消息按原协议校验。

这个测试证明媒体和执行链路贯通，不证明真实模型能够稳定听懂一句尚未说完的人类请求。当前没有连接 Android 真机/模拟器，也没有调用真实付费模型 API；后台授权、音频路由、回声、系统手势、实际成功率和 p50/p95 延迟仍未验证。

下一轮验收应直接测这五个维度，而不是再把“APK 编译成功”当作复刻完成。重点场景是：说话未结束时启动首步；执行中插话改向；同会话语音转文字再转语音；跨 App 继续听看；人工接管；敏感步骤暂停；麦克风静音后立即不再上传；断线后不执行缓存动作。
