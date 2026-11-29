# AI 控屏（Android 无障碍 + 读屏 + 悬浮窗急停）

一个**用你自己的模型 API 驱动 Android 手机界面**的参考实现方案：AI 读取屏幕（控件文本 + 截图 + OCR），自主决策，通过无障碍服务执行点击/输入/滑动，全程可被悬浮窗一键中断。

本仓库当前是**方案文档集**（设计 + 协议 + 实现骨架 + 路线图），尚未包含可编译工程。文档按"让下一个 AI 或工程师无需追问即可继续编码"的标准编写。

---

## 1. 一句话事实

| 项 | 取值 |
|---|---|
| 支持系统 | **Android 10（API 29）～ Android 14/15（targetSdk 35）** |
| 语言/栈 | Kotlin 1.9 + Jetpack Compose + Coroutines/Flow，AGP 8.x，JDK 17，单 `app` 模块 |
| 读屏 | AccessibilityService 节点树（文本）+ 截图（图像）+ ML Kit OCR（图上的字）三源融合 |
| 截图 | **Android 11+**：`AccessibilityService.takeScreenshot`（免授权）<br>**Android 10**：`MediaProjection`（需一次系统录屏授权） |
| 执行 | `dispatchGesture` / `ACTION_CLICK` / `ACTION_SET_TEXT`，15 种动作，优先语义、坐标兜底 |
| 中断 | 前台悬浮窗按钮 + 通知栏"停止" + 音量键三连击（三通道任一立即 `CANCELLED`） |
| 模型 | OpenAI 兼容 `/v1/chat/completions`（DeepSeek/通义/Kimi/OpenAI/自建网关均可），支持 tools 与 JSON 两种模式 |
| 坐标 | 全链路统一"图像空间"，客户端 `÷scale` 还原设备坐标（**铁律，见 02 §5.6**） |

---

## 2. 文档地图

| 文件 | 内容 | 什么时候读 |
|---|---|---|
| [docs/01-总体方案.md](docs/01-总体方案.md) | 目标与边界、架构图、进程/线程模型、状态机、数据流、选型对比、性能预算、隐私合规 | **第一次接手必读**，先建立全局 |
| [docs/02-核心实现.md](docs/02-核心实现.md) | 工程结构、Manifest、权限、无障碍服务、节点树、双截图源、OCR 融合、动作执行器、悬浮窗、保活、模型网关、主循环、上下文、设置、Trace、错误码、坑清单 | 写代码时逐节照做 |
| [docs/03-AI交互协议.md](docs/03-AI交互协议.md) | Observation/Action JSON Schema、15 动作语义、系统提示词全文、few-shot、裁剪规则、版本兼容 | 改提示词、换模型、写 mock server 时 |
| [docs/04-开发路线与验收.md](docs/04-开发路线与验收.md) | M0–M5 里程碑、T01–T38 任务 backlog、S01–S19 测试矩阵、DoD、风险表、ROM 兼容、FAQ、交接模板 | 排期、分工、验收时 |

推荐阅读顺序：**README → 01 → 03（§2 观测 + §3 动作）→ 02 → 04**。

---

## 3. 当前状态

| 阶段 | 内容 | 状态 |
|---|---|---|
| D | 方案文档（01–04 + README） | ✅ 已完成（2026-11-29） |
| M0 | 工程骨架、Gradle、Manifest、设置页雏形 | ⬜ 未开始 |
| M1 | 无障碍服务接入、权限引导、悬浮窗 | ⬜ 未开始 |
| M2 | 读屏（双截图源 + 节点树 + OCR 融合） | ⬜ 未开始 |
| M3 | 动作执行器 + 模型网关 + 主循环闭环 | ⬜ 未开始 |
| M4 | 观测/思考/动作日志面板、Trace、错误处理 | ⬜ 未开始 |
| M5 | 安全策略、黑名单、回归集、多机型验收 | ⬜ 未开始 |

> 下一步做什么：打开 04 §2 的 backlog，从 **T01（Gradle 骨架）** 开始；每完成一项把 04 的 checkbox 打勾，并在 04 §9 变更记录追加一行。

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

## 9. 链接

- 文档全部为本仓库相对路径，可离线阅读。
- 所有 Mermaid 图在 GitHub / Typora / VS Code 预览下可直接渲染。
- 代码片段是**实现骨架**（含真实 API 调用与关键坑注释），不是可直接编译的完整工程；变量名与类名即文档契约，落地时请保持一致。
