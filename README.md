# AI 控屏（Android 无障碍 + 读屏 + 悬浮窗急停）

一个**用你自己的模型 API 驱动 Android 手机界面**的参考实现方案：AI 读取屏幕（控件文本 + 截图 + OCR），自主决策，通过无障碍服务执行点击/输入/滑动，全程可被悬浮窗一键中断。

本仓库包含两样东西：**① 一组方案文档**（设计 + 协议 + 路线图，按"让下一个 AI 或工程师无需追问即可继续编码"的标准编写）；**② 一套可编译的参考实现**（Kotlin 工程，GitHub Actions 产出 debug APK）。文档仍是权威口径，代码是文档的落地；两者冲突时以文档为准并改代码。

---

## 1. 一句话事实

| 项 | 取值 |
|---|---|
| 支持系统 | **Android 10（API 29）～ Android 14/15（targetSdk 35）** |
| 语言/栈 | Kotlin 2.0 + Jetpack Compose + Coroutines，AGP 8.7.3，JDK 17，单 `app` 模块（包名 `com.example.aicontrol`） |
| 读屏 | AccessibilityService 节点树（文本）+ 截图（图像）+ ML Kit OCR（图上的字）三源融合 |
| 截图 | **Android 11+**：`AccessibilityService.takeScreenshot`（免授权）<br>**Android 10**：`MediaProjection`（需一次系统录屏授权） |
| 执行 | `dispatchGesture` / `ACTION_CLICK` / `ACTION_SET_TEXT`，15 种动作，优先语义、坐标兜底 |
| 中断 | 前台悬浮窗按钮 + 通知栏"停止" + 音量键三连击（三通道任一立即 `CANCELLED`） |
| 模型 | OpenAI 兼容 `/v1/chat/completions`（DeepSeek/通义/Kimi/OpenAI/自建网关均可），支持 tools 与 JSON 两种模式 |
| 坐标 | 全链路统一"图像空间"，客户端 `÷scale` 还原设备坐标（**铁律，见 02 §5.6**） |
| 指令输入 | 主界面「任务指令」输入框 + 悬浮窗输入框（两边共享同一目标）；留空则由模型自行判断当前界面的主要任务 |
| 界面配色 | 文字色四档：跟随系统 / 强制浅色 / 强制深色 / 自定义 `#RRGGBB`；主界面与悬浮窗同时生效 |
| 人工确认 | 命中黑名单/高危词或模型 `ask_user` 时，主界面弹窗 + 悬浮窗内联「确认继续 / 放弃任务」 |
| 代码状态 | 可编译、单测通过（68 个 JVM 用例）、debug APK 已出包（minSdk 29） |

**可直接下载的 APK**：[Releases · latest](https://github.com/aiusetest/ai-control-android/releases/latest) 下的 `ai-control-v0.1.1-debug.apk`（debug 签名，约 74 MB，含 ML Kit 中文模型；安装时允许"未知来源"）。

---

## 2. 文档地图

| 文件 | 内容 | 什么时候读 |
|---|---|---|
| [docs/01-总体方案.md](docs/01-总体方案.md) | 目标与边界、架构图、进程/线程模型、状态机、数据流、选型对比、性能预算、隐私合规 | **第一次接手必读**，先建立全局 |
| [docs/02-核心实现.md](docs/02-核心实现.md) | 工程结构、Manifest、权限、无障碍服务、节点树、双截图源、OCR 融合、动作执行器、悬浮窗、保活、模型网关、主循环、上下文、设置、Trace、错误码、坑清单 | 写代码时逐节照做 |
| [docs/03-AI交互协议.md](docs/03-AI交互协议.md) | Observation/Action JSON Schema、15 动作语义、系统提示词全文、few-shot、裁剪规则、版本兼容 | 改提示词、换模型、写 mock server 时 |
| [docs/04-开发路线与验收.md](docs/04-开发路线与验收.md) | M0–M5 里程碑、T01–T38 任务 backlog、S01–S19 测试矩阵、DoD、风险表、ROM 兼容、FAQ、交接模板 | 排期、分工、验收时 |

推荐阅读顺序：**README → 01 → 03（§2 观测 + §3 动作）→ 02 → 04**。

### 代码地图（`app/src/main/java/com/example/aicontrol/`）

| 包 | 文件 | 职责 |
|---|---|---|
| `core` | `Logger` / `JsonLite` / `Trace` / `SettingsStore` | 日志、零依赖 JSON、JSONL 回放、加密配置 |
| `a11y` | `A11yService` + `Models` | 无障碍服务、节点树遍历、手势/语义动作、音量键急停 |
| `capture` | `ScreenSource` / `A11yScreenshotSource` / `MediaProjectionSource` / `ScreenCaptureService` / `CaptureHub` | 双截图源、授权时序、节流、FLAG_SECURE 探测、坐标空间 |
| `percept` | `ObservationBuilder` / `ObservationTypes` / `ObservationText` / `OcrRecognizer` | 节点树+截图+OCR 融合成 Observation，转模型文本 |
| `llm` | `ModelClient` / `ProtocolParser` / `PromptBuilder` / `LlmTypes` | OpenAI 兼容网关、三层解析、系统提示词、计费 |
| `action` | `ActionExecutor` / `ActionEnvelope` | 15 种动作执行、错误码、坐标还原 |
| `agent` | `AgentEngine` / `AgentModels` / `GoalPolicy` / `AgentEvents` | 主循环状态机、预算、LoopGuard、急停、任务归一化 |
| `overlay` | `OverlayService` | 悬浮窗（胶囊+日志+开始/暂停/停止）、前台通知 |
| `ui` | `MainActivity` | 设置、权限引导、启动入口 |
| `data` | `AppGraph` | 进程内单例依赖装配 |

---

## 3. 当前状态

| 阶段 | 内容 | 状态 |
|---|---|---|
| D | 方案文档（01–04 + README） | ✅ 已完成 |
| M0 | 工程骨架、Gradle、Manifest、设置页 | ✅ 已完成 |
| M1 | 无障碍服务接入、权限引导、悬浮窗 | ✅ 已完成 |
| M2 | 读屏（双截图源 + 节点树 + OCR 融合） | ✅ 已完成 |
| M3 | 动作执行器 + 模型网关 + 主循环闭环 | ✅ 已完成（代码就绪，**真机联调未做**） |
| M4 | 日志面板、Trace、错误处理 | 🟡 部分（Trace 与日志已就绪，面板是悬浮窗文本日志） |
| M5 | 安全策略、黑名单、回归集、多机型验收 | ⬜ 未开始 |

> **v0.1.1 新增**：任务指令输入框（主界面 + 悬浮窗共享）、界面文字配色（四档 + 自定义色）、暂停/继续语义、人工确认闭环（弹窗与悬浮窗双入口）、已修 10 项实现缺陷。

> **代码已完成到"能装上的 APK"，但尚未在真机上跑通闭环。**下一步：见 04 §2 的 M5 与 T31–T38（真机联调清单），四项必须实测——① Android 10 录屏授权与旋转；② 节点树/截图坐标一致性；③ 三种模型响应模式；④ 急停三通道。

---

## 4. 续跑铁律（改动前必看）

1. **不要新增第二套协议**。Android 10 与 11+ 只差"图片来源"，观测/动作/提示词完全共用，见 01 §3.4 版本支持矩阵。
2. **坐标只有一种**。模型看到的一切坐标都是"图像空间"，客户端负责 `÷scale`。任何模块不得私自引入设备坐标或 dp。
3. **急停必须始终可用**。悬浮窗按钮、通知栏、音量键三连击任一失效都算回归缺陷；主循环每一步开始前检查 `isStopped`。
4. **安全默认拒绝**。支付类/银行类包名默认黑名单；高危词（转账、卸载、改密、验证码）必须 `ask_user`。
5. **每步可回放**。所有观测与决策写入 JSONL trace，字段只增不改。
6. **改文档就改版本**。协议字段变更升版本并登记到 03 §9；milestone 变更登记到 04 §9。
7. **不确定就写"待验证"**。不要用编造的 API 行为填空；文档中所有"坑"都来自真实限制（API 29 无 `takeScreenshot`、`rowStride` 对齐、FGS 启动顺序等）。

---

## 5. 五分钟看懂架构

```mermaid
flowchart LR
  subgraph 感知
    A[AccessibilityService<br/>节点树] --> P[Perception<br/>元素表融合]
    S[ScreenSource<br/>a11y 截图 / MediaProjection] --> P
    O[ML Kit OCR] --> P
  end
  P -->|Observation JSON + 压缩图| L[LLM 网关<br/>OpenAI 兼容]
  L -->|Action JSON| X[ActionExecutor<br/>手势 / 语义动作]
  X --> D[设备]
  P --> R[AgentRuntime<br/>状态机 + 预算 + LoopGuard]
  X --> R
  R --> OV[悬浮窗 / 通知<br/>中断·状态·日志]
```

状态机：`IDLE → PREPARING → (WAITING_CAPTURE*) → RUNNING → VERIFYING → … → DONE / CANCELLED / ERROR / WAITING_USER`（*仅 Android 10）。

---

## 6. 关键数字（性能与成本预算）

| 指标 | API 30+ | API 29 |
|---|---|---|
| 单次观测（树+图+OCR+融合） | ≤ 600ms | ≤ 700ms |
| 截图最小间隔 | 600ms | 700ms |
| 单任务步数上限 | 40 | 40 |
| 单任务时长上限 | 5 min | 5 min |
| 单任务成本上限 | ¥2.0（可配） | 同左 |
| 单次请求 token | ≤ 6000 | 同左 |

超限即 `ERROR(Budget)` 并释放悬浮窗交互权（保留停止按钮）。

---

## 7. 术语

| 术语 | 含义 |
|---|---|
| 节点树 | `AccessibilityNodeInfo` 树，无障碍服务读到的控件层级 |
| 元素表 | 节点树压平后的可操作元素列表，带 `node_id` 与序号 |
| 观测 Observation | 一步的完整输入：屏幕元信息 + 元素表 + 图片（+ OCR 补充文本） |
| 图像空间 | 缩放后的图片坐标系，所有给模型的坐标都在此空间 |
| 语义动作 | 基于 `node_id` 的动作（点控件），比坐标点击更稳 |
| 悬浮窗 | `TYPE_ACCESSIBILITY_OVERLAY` 窗口，只在无障碍服务运行时存在 |
| Trace | 每步观测/决策/结果的 JSONL 记录，用于回放与排障 |

---

## 8. 已知限制（务必在验收时确认）

- **Android 10 必须有一次系统"屏幕录制"授权**（每次授权仅对本次 `getMediaProjection` 有效；应用侧会尽量保留 10 分钟避免反复弹窗）。介意此弹窗的用户应使用 Android 11+。
- 银行/支付/密码类界面因 `FLAG_SECURE` 无法截图，只能依赖节点树文本；此时 `screen.secure = true`，模型会收到"无图"提示。
- 部分 ROM（尤其国产）会杀后台无障碍服务，保活策略见 04 §6，需逐机型实测。
- 模型幻觉会点错位置：因此有 `expected` 字段 + 校验 + LoopGuard，但仍需人工兜底。
- iOS 不支持本方案（无等价无障碍自动化 API）。

---

## 9. 本地构建 / CI 构建

**本地**（需要 JDK 17 + Android SDK 35）：

```bash
./gradlew :app:testDebugUnitTest   # 59 个 JVM 单测
./gradlew :app:assembleDebug       # 产出 app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:lintDebug
```

**CI**（本仓库已配好 `.github/workflows/build-apk.yml`）：push 到 `main` 或打 `v*` tag 即自动跑单测 + 打 debug APK + 上传工件；tag 运行还会把 APK 挂到对应 Release。工作流里用 `permissions: contents: write` 与 `GITHUB_TOKEN`，**不涉及任何个人访问令牌**。

**构建方式的选择**：Android SDK 的 `aapt2/d8` 是 x86-64 二进制，aarch64 容器无法本地构建，因此以 GitHub Actions（x86-64）为准；本机只做纯 JVM 逻辑单测（协议解析、预算、坐标换算、动作解析）。

---

## 10. 链接

- 文档全部为本仓库相对路径，可离线阅读。
- 所有 Mermaid 图在 GitHub / Typora / VS Code 预览下可直接渲染。
- 代码片段是**可直接编译的参考实现**（`app/` 模块），变量名与类名即文档契约，改动时请保持一致；若文档与代码冲突，改代码前先在文档里改口径。
