# Pocket CLI 冻结交接｜v0.34.0 之后从哪里继续

冻结日期：2026-12-25

适用基线：产品版本 **0.34.0**（`versionCode 44`），应用包名 `ai.codexia`
产品代码冻结提交：`9b24bbb1897096edca8e698cef5acff69e5c6566`（标签 `v0.34.0`）

这份文档给以后接手的人或其他 AI 使用。先读根目录 `AGENTS.md`，再读本文和 `docs/roadmap.zh-CN.md`。仓库中的旧 `docs/parity.zh-CN.md` 是 0.25.0 的历史盘点，不能当作当前完成度或当前缺陷清单。

> 冻结只表示暂停功能开发，不是 1.0.0，也不代表全部真机验收完成。冻结后只增加了交接文档；应用代码、Manifest、提示词、构建脚本和 APK 均保持 `v0.34.0`。

## 1. 当前状态

| 项目 | 状态 |
| --- | --- |
| 开发分支 | `codex-dev` |
| 唯一远端 | `codex`：`https://github.com/dafeiyu-ya/codex-android.git` |
| 冻结产品提交 | `9b24bbb1897096edca8e698cef5acff69e5c6566` |
| 已推送版本标签 | `v0.31.0`、`v0.32.0`、`v0.33.0`、`v0.34.0` |
| 正式应用 | 0.34.0，ARM64，minSdk 28，targetSdk 36，本地网关端口 9797 |
| 内置官方 Codex | 固定 **0.179.0**，未修改 ELF 或服务通信 |
| 当前工作区 | 干净；无待提交应用代码、无运行中的后台任务 |
| 下一次计划版本号 | 建议 `0.35.0` / `versionCode 45`，尚未创建，不要提前打标签 |

`v0.34.0` 标签指向产品冻结提交 `9b24bbb`。包含本文档的后续文档提交位于标签之后是正常的，不需要、也不允许移动 `v0.34.0` 标签。

手机共享目录 `RikkaHub` 中最后一次交付物（不入 Git）：

- `pocket-cli-0.34.0-arm64.apk`，SHA-256 `8e5f5deb1942b171f83d368f8a958c45a99bdf4bb8854b7512901b1ef2692998`
- `pocket-cli-background-0.34.0.md`

没有把 APK 上传到 GitHub Release。GitHub 的 Tag 与 Release 是两回事，发布 Release 或上传 APK 必须另外得到用户确认。

## 2. 恢复开发的最短步骤

1. 克隆后切到 `codex-dev`，确认工作区干净、`codex` 远端正确；先读 `AGENTS.md`。
2. 读本文的“已开始但未完成的 0.35.0”和“已确认的问题”；不要从历史旧报告直接恢复已退役功能。
3. 写代码前检查 `git log -5 --oneline`、`git status -sb`、`git fetch` 后的远端；不要把本机旧构建目录当成当前源码。
4. 先处理已复现的 P0 回归，再继续全量对照。每个版本单独提交代码、补回归测试、完整重编和签名；版本提交再配中文附注 `vX.Y.Z` 标签。
5. 除非用户明确要求，不推送；推送只去 `codex` 的 `codex-dev`，不强推、不改写历史、不碰 Gemini 参考仓库。

不要依赖接手机器上不存在的 `cache/release0340`、`cache/host-env`、签名私钥或 `out/`。这些都在 `.gitignore` 中，只属于交付工作区。

### 构建与签名前提

- Linux 主机，Bash、curl、Git、JDK 17/21、Node.js 22.16+、Python 3.11+、PyYAML（Ubuntu 包 `python3-yaml`）。
- Android SDK platform 36+、对应 build-tools（`aapt2 d8 zipalign apksigner`）和 NDK。`ANDROID_SDK_ROOT` 或 `ANDROID_HOME` 指向 SDK；NDK 可在 SDK 的 `ndk/` 下或设置 `ANDROID_NDK_HOME`。`aapt2` 处理 `specialUse` 需要 Android 34+ 的平台资源；必要时设置 `ANDROID_RES` 为 Android 34+ 的资源 JAR。
- 构建还会下载固定官方 Codex 归档和固定 `devkit-2026.12.14` 基础归档并核对 SHA-256；官方 Codex/Host/bwrap 原文件不得被替换。`ANDROID_JSON_JAR` 可指向 `libandroid-json-java`；旧构建环境里的 `cache/host-env` 不是仓库依赖。
- 构建命令：仓库根目录 `bash scripts/build.sh`。脚本缺签名库时会生成临时本地签名身份，**但生成的新身份无法覆盖已安装的旧包**。若要交付可覆盖升级的 APK，必须让用户通过私密渠道恢复原签名库（证书 SHA-256 前缀 `63bfedcb84f645ceefed443ce3d368062ac75f2465c0b829069e08eff54aeb9e`），不要把私钥、密码、p12/jks 提交或粘贴到仓库/对话中。重新生成身份后只能重新安装并验证，不能谎称覆盖升级通过。
- 编译完成后会生成 `out/pocket-cli-<版本>-arm64.apk`。交付前核对：包名、版本、签名、zipalign、六项权限、官方三组件 SHA-256、网关文件清单、`assets/app/FILES`、提示词生成物和实际安装副本。用 `cmp` 对比已有交付包，不覆盖内容不同的同名 APK。

常用方向性校验（不是手机真机验收）：

```bash
bash scripts/test.sh                 # 提示词、离线 Java/JS 契约；需先完成构建
bash scripts/test.sh --stream        # 流式交接回归
bash scripts/test.sh --providers --live
bash scripts/test.sh --skills-media --live
python3 scripts/prompts.py check
node tests/turn-input-contract.mjs
node tests/run-replay.mjs
node tests/session-projects.mjs
node tests/project-inputs.mjs
node tests/background-recovery.mjs
python3 scripts/audit-codex-elf.py out/pocket-cli-<版本>-arm64.apk
```

后两个 `--live` 只做隔离临时目录中的本地官方 CLI 协议检查，不发模型轮次。完整旧 `scripts/test.sh --live` 会启动模拟模型和本机回环测试，只有确有需要才跑；它也不能代替 Android 真机验证。Android 安装、真实账号授权、真实模型、Keystore、媒体设备解码、后台/锁屏和 Shizuku/Root 未在本次冻结时完成全量真机验收。

## 3. 已完成到 0.34.0 的能力

这是继续工作时的功能底线，不要为了“重写”而丢失：

- **执行架构**：Android 原生 Java 工作台 → 本机 Node 网关 → Java `Session` → 官方 App Server stdio → Android 原生开发工具/真实项目目录。模型线程的权威在官方 Codex；本地 `runs.mjs` 的会话是 UI/历史投影，不能把修改本地投影写成修改官方线程上下文。
- **权限**：只有完全访问和疯狂模式两种执行权限；`/plan`、`/review` 是单轮工作方式，安全模式仅分析；不再提供 `/full 任务` 单轮提权。疯狂模式经 `android_exec` 运行受支持的单条 Android 系统工具，除基础查询外逐条确认，Shizuku/Root 身份不静默切换。普通开发 Shell 仍是应用身份。禁止把模型受限 Shell 转交手动终端代跑。
- **官方引擎与工具包**：Codex CLI/Code Mode Host/bwrap 为固定 0.179.0；按需下载并验签的 Devkit `devkit-2026.12.14`（23 个模块，含 4 个共享库）；APK 不重复打包基础归档和网关 Node 库；首次安装、覆盖升级复用、模块/组件管理已接入真实后端。
- **聊天与历史**：原生 SSE、流式文字与步骤卡交接（0.30.0 方案 B）、工具组折叠、命令动作/路径/进度/结果状态、历史分页、Markdown/代码/公式、独立视图和重新加载。生成图片通过应用私有范围引用展示，历史恢复不开放 Codex 私有目录，不自动重发旧请求。
- **会话和项目（0.32.0）**：会话/项目/全局的模型与思考强度继承和重置；嵌套项目按最深目录归类；移动会话同步 cwd、撤销旧授权、保留原线程并通过官方 `thread/settings/update` 必要时复核；移除项目只取消登记，不删除目录；会话搜索、重命名、置顶、杂项、回收站手动清除、恢复、批量结果和 ZIP 导入导出（含插话位置）。删除/清空本地投影不等于删除官方线程。
- **项目指令、记忆、附件（0.33.0）**：`AGENTS.md` 版本冲突保护、清空确认、展示同级 `AGENTS.override.md` 和上次线程来源；项目 `memory/` 笔记只读预览，不冒充 Codex 记忆；官方 `features.memories` 开关和已加载线程摘要按需读取；手写正文与附件分开提交，支持 UTF-8（256 KiB/件、512 Ki 字符累计）、图片、PDF 页图（8 页/3 MiB），按型号声明的音频能力支持 WAV/MP3/M4A/OGG/纯音频 WebM；入队与准备校验、临时副本清理、历史失效提示、草稿恢复、能力不支持时不降级发路径。
- **设置与提供商（0.26–0.28）**：全屏设置子页（不弹应用自己的 AlertDialog）、九类设置、ChatGPT 官方浏览器授权、OpenAI API Key、自定义 Responses API（`wire_api=responses`，不转 Chat Completions）、Keystore 保护凭据、切换前任务互斥和凭据隔离、只按当前提供商恢复模型。接口读取失败不再静默回退 ChatGPT，明确损坏后通过确认重置。
- **Git、文件、终端（0.25/0.31）**：HTTPS/公开 HTTP/`git@`/`ssh://` 克隆；项目目录信任配置；文件根目录、长按复制/移动、大目录过滤、乐观锁保存；手动 PTY 终端（最多 8 个、回放、断线重连、容量环）、停止与退出码。GitHub 登录、git 身份/分支/差异/提交/拉取/推送真实后端；`pull --ff-only`，不自动解分叉。
- **后台与恢复（0.34.0）**：手动常驻与安装占用分离；常驻通知只展示计数/状态；划掉界面后按任务、终端和工作状态复核空闲再结束；更换工具包前检查活跃终端；隐藏时降低绘制和刷新，限制会话页/图片缓存；区分本机 SSE 断开、官方重试、本地 App Server 退出和网关重启；只在确认已开始的普通轮次提供手动继续，其他情况恢复草稿或重新选附件，不自动重发任务/恢复审批/切换提供商。
- **扩展与安全**：自定义 skill 通过官方目录登记和结构化输入；官方 bundled/system skill、imagegen、ChatGPT Apps 独立开关；自定义 MCP 命名键值字段/环境变量/状态刷新/Host 边界；Git 风险项、敏感文件分享拒绝、外部 URL/URI 和安装/网关签名校验；不增加防截图或额外权限。

## 4. 未完成：0.35.0 全量对照（只做了审计，不要当成已实现）

参照基线是本地只读 Gemini 参考仓 `17df072507c0ca51666444c30e76653f5475c54e`。该参考仓不在本公开仓库内；没有它只能审计本仓库，不能独立复跑原版语义比对。

已做的审计工作（起点是 `9b24bbb`，没有修改产品代码）：

1. 按 git blob 真实内容核对两仓：Gemini 2,075 个文件，当前 1,313 个文件；归一化包路径后为同内容 610、仅换包名 211、有变更 242、仅 Gemini 1,012、仅当前 250。仅原版中有大量测试、旧 Web 资源、旧网关/ACP/调度代码和不再申请的权限；**这些数字是源码盘点，不是完成率**。
2. 用 Java 编译 API 解析并索引：原版 420 个 Java 单元、当前 433 个单元（含生成类），均无解析错误；只把字面 `/api/...` 路径（原版 183、当前 168）和类型解析后的调用作为线索，再人工核对。不要把 grep 结果或“未被引用”直接当删除依据。
3. 对当前仓库/已签名 APK 做了隔离验证：源码与 APK 清单一致，官方三组件、签名、九种语言 Java 翻译表一致；此前 0.34.0 的离线回归通过。另用 APK 内网关在临时 HOME 复现了下述问题，并用 Java 解析器核对响应解析。
4. **尚未完成**：逐页核对每个可达界面、逐项判定原版差异应迁移/删除/适配权限、把审计结论按优先级让用户确认、以及任何 0.35.0 功能实现。原版 ACP/agy/Claude 登录、书签、调度、无障碍服务、旧权限不能按“缺失”自动补回。

### 4.1 已复现、应优先修的回归

| 优先级 | 问题与证据 | 影响/验收方向 |
| --- | --- | --- |
| **P0** | **存储扫描缓存跨账号/提供商残留**。`gateway/gw/storage.mjs` 的持久化 `ccapp-storage.json` 里保存 `scan.sessions`（会话标题/大小）和各项扫描结果；`GET /api/storage` 直接返回内存/磁盘缓存。用已签名 APK 的网关实测：账号 A 扫描出会话标题 `Scope-A-Fixture`，切到独立自定义提供商作用域 B 后 `GET /api/storage` 仍返回同一份 scan、包含 A 的标题；`GET /api/sessions` 为 0、读 A 的 native session 为 404。客户端 `SettingsOpsModels.parseStorage(cached)` 会解析并展示旧标题。 | 缓存扫描结果必须按当前 `identity.scope`/提供商绑定或在切换时失效并重扫；不能把旧标题带入设置页。保留旧数据，不删除用户文件。修后回归：A 扫描 → 切 B → `/api/storage` 不含 A 标题；切回 A 后的行为明确且不显示 B。 |
| **P0** | **超过 16 MiB 的本地会话保存失败会丢新回复**。`gateway/gw/runs.mjs` `MAX_RECORD=16<<20`，`persist()` 超限返回 false；`queue.mjs` 结束轮次时仍把新 turn push 到内存对象并记录，只有 `persist` 失败才发 `error`，未回滚或阻止再次读取差异。隔离实测：构造 255 轮、约 16,730,966 字节会话后发一轮带约 81 KiB 正文，轮次运行中搜索可见新内容（live 视图/内存），`end` 后磁盘仍很小且重新设置作用域加载后搜索变为 0，新回复丢失；旧 255 轮仍在。 | 这是数据可靠性问题。不能只简单移除上限导致无界内存；应在入队/写入前给出可理解限制，或采用分块/结构化持久化，并确保保存失败时不显示为已保存、不丢已有历史。补回归：接近上限、跨上限、重启后可见性和明确失败提示。 |
| **P1** | **帮助中心没有任何内置正文**。`HelpPageView` 读 `assets/app/web/help/<lang>.md`；构建脚本 `scripts/workbench.py` 复制 `gateway` 时忽略 `*.md`，APK 中 10 个 `help/*.md` 均不存在（客户端检查 `helpAssets=0/10`）；`/web/help/zh.md` 走静态路由 404。`HelpDocModel` 还硬编码了原项目的社区仓库/QQ/二维码链接，违反通用化约定。 | 帮助入口是可达页面，当前会读失败或显示旧帮助内容。要从参考仓库的 10 语帮助文档**改写为 Codex/Pocket CLI 的当前产品说明**并决定是否纳入构建，或明确调整帮助入口；删除原社区身份信息，不要复制个人/群信息。不要仅恢复一个按钮。 |
| **P1** | **离线公式预览资源缺失**。`MathPreviewDialog` 依赖 `/vendor/katex/katex.min.css`、`katex.min.js` 和字体；当前 APK 无 `assets/app/web/vendor/katex`，网关静态探测均 404。`MathPreviewDialog` 会拦截 `katex.local` 请求并调用 `NativeHostBridge.fetchStatic`，资源失败时只会有回退文本/无法渲染 KaTeX，不能按原版显示。 | 从带许可证的固定来源补回离线 KaTeX 资源并纳入 `FILES`/校验，或在 UI 明确降级为纯文本并避免假“离线预览”承诺。验收需要实际 WebView 渲染，不只是 HTTP 文件存在。 |
| **P1** | **运行状态把已配置 API 的凭据显示为未配置**。`Session` 发出的 identity/`/api/status` 实测 `keyMode="key"` 但无 `hasKey` 字段；`SettingsOpsModels.RuntimeStatusBox.credentialStateKey()` 在非 login 模式用 `hasKey` 判断，缺失为 false，客户端解析为 `key_missing`（显示“未配置”）。另外 `NativeActionClient.fetchQuotaBrief`、`NativeUsageClient.fetchBilling` 调用 `/api/billing?id=...`，当前网关 404（codex 与自定义 ID 均测）。 | 补正确、无密钥回显的状态字段，使已配置 API Key 与真实状态一致；对 `/api/billing` 要么按当前架构提供受控响应（明确不泄露密钥），要么让客户端安全降级并移除 404 路径。不能用“假余额”冒充官方用量。 |

### 4.2 待核实/低优先级的明确差异

- **通知点击不带会话定位**：`WorkbenchActions` 和 `GatewayService` 的 PendingIntent 只打开 `MainActivity`，不携带 session；`MainActivity.onNewIntent` 只派发分享 Intent；`NativeBridgeEventsHelper.openSessionFromNotification` 虽存在但当前通知路径未调用。原版 `Notify.openIntent` 会加 `session` 额外项。建议修复为只对本应用、当前账号有效且不存在时安全回退，不自动发送/重试。
- **DraftStore 没有账号/提供商作用域**：`DraftStore` 的 SharedPreferences map 只用 sessionId 或空字符串作 key，多个实例共享缓存；新会话空 key 草稿会跨界面/提供商复用。隔离客户端检查已确认两份实例共享空草稿及附件路径，但尚未走完“带附件草稿 → 切换提供商 → 新会话”端到端流程，接手后应先复现，再决定跟随作用域清理或隔离；不能在没有确认前把旧草稿发给不同服务。
- **公告关闭接口不存在**：`/api/notices` 返回空列表，但客户端仍实现 `/api/notices/dismiss`；网关无该路由（404）。当前无公告时不触发，属于契约不一致，未来恢复公告前需补或移除调用。
- **更新/存储设置里的部分旧接口应逐项验证可达性**：`SettingsOpsClient` 仍有 `upd_set/upd_apply/upd_repair`，`routeWorkbench` 只实现了部分路由；当前 UI 根据 `supported` 隐藏部分旧偏好，不能仅因旧页面存在就恢复它。先验证 UI 是否可达，再决定补后端或清理无效代码。
- **手动截屏**：`NativeHostBridge.armPrivShot` 在 Codex 构建返回空串，当前回退为捕获应用窗口，不能捕获其他应用/系统界面。原版无障碍读屏、点按等六项设备工具需要额外权限，不在本版本允许范围内；不要为了对齐而增加权限。
- **硬编码中文文案**：Java 源码中仍可从 AST 抽出约 72 个未出现在 `java-en.json` 的中文文案字面量（例如安装页/本地错误），部分可能是内部/调试信息；九门 `java-*.json` 翻译表内部已 0 缺失、0 空值、占位符一致。后续国际化和通用化时逐条判定用户可见项，不要把内部异常文本盲目翻译或泄露。
- **历史文档不可直接当现状**：`docs/parity.zh-CN.md` 是 0.25.0 的旧盘点；`docs/roadmap.zh-CN.md` 的 0.34 及以前条目是已交付历史。本文和最新路线图才是冻结点。

### 4.3 明确不恢复/不擅自加入的内容

- 书签和定时任务（0.16.0 用户明确不要；旧数据不删）。
- QEMU/Linux 虚拟机、快照、写回、独立助手 APK、ACP 代理/模型转发层、旧 Antigravity/Claude 登录、第三方兼容转发。
- 无障碍服务、秘密设备工具、未经授权的额外 Android 权限（不得增加 `WAKE_LOCK`、`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`、`QUERY_ALL_PACKAGES`、`MANAGE_EXTERNAL_STORAGE`、`REQUEST_INSTALL_PACKAGES` 等）。
- 自动登录、自动发起外部模型请求、静默提权、自动恢复旧审批/重发旧任务。
- 把旧 Gemini 的工厂重置、调度守护、推送通知或调试工具整体照搬。只按 `AGENTS.md` 和用户确认的范围逐项处理。
- 修改或重打包的官方 Codex CLI。升级固定版本是单独任务，必须重新核对官方资产 SHA-256 和 schema，并经过用户确认。

## 5. 推荐恢复顺序（待用户确认，不是已获批准的新范围）

1. **先做 0.35.0「审计收尾 + P0/P1 回归修复」**：处理上表 P0（存储扫描作用域、16 MiB 会话持久化），然后决定并完成帮助、KaTeX、状态/`/api/billing`、通知定位的最小修复；每项补针对性测试，完整重编签名后交付。0.35.0 不因审计中途而自动采用新权限或恢复退役功能。
2. **审计剩余可达功能**：从 `17df072` 的当前可达页面/入口反查后端和权限，评估哪些真正适用 Codex；输出逐项表格（原版行为、当前行为、判定：迁移/适配/删除/不适用、证据、测试、风险）。旧的 ACP 专用文件不自动算缺口。
3. **之后的版本再处理新能力或界面打磨**：例如由用户确认的剩余原版功能、主题/布局/输入框细节、真机稳定性/功耗/发布准备和 1.0.0。每版一个明确主题，不把多个未经验证的大改动混在一个版本里。

恢复开发时先给用户一份基于实际代码的简短说明和首批任务；若用户没有明确要求，不要自行发布 Release 或推送。代码提交前按 `AGENTS.md` 更新版本、文档和中文附注标签；格式、权限、官方组件和真机边界保持透明。

## 6. 原始参考和术语

- Gemini 参考提交：`17df072507c0ca51666444c30e76653f5475c54e`（只读；当前项目的功能基线，不并入本仓库）。
- 官方 Codex 固定版本：`0.179.0`；锁文件 `scripts/codex-pins.json`。
- Devkit 固定版本：`devkit-2026.12.14`；签名模块清单 `gateway/catalog/modules.json` 和 `scripts/codex-pins.json`/`android/assets/devkit-pin.json`。
- “完全访问”是用户选择的执行偏好，不等于已经授权；实际线程、目录、账号、MCP/附加目录仍要在任务环境中校验。官方线程是上下文权威，本地会话投影和历史转存可以辅助查看，但不能冒充引擎的线程或授权。
- “业务完成”“构建通过”“隔离协议通过”“真机验收通过”是四种不同结论；交付时分别说明。
