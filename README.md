# Pocket CLI · Android 0.11.0

专为官方原版 Codex CLI 写的第三方原生 Android 测试客户端。**不是 OpenAI 官方 Android 版本**，也不代表 Android 获得上游支持。第一版的目标是找到原版在真实应用 UID 下的可用边界，而不是接管手机或日常工程。仓库仅包含本客户端和构建脚本，无账号、签名私钥或预装的模型。

## 0.11.0 · 工具变化、默认读写与单轮计划

- 从扩展安装 GitHub CLI 后，用户在同一对话观察到回答从「没有」变为「有」。这是用户反馈，不等于命令运行或 GitHub 已登录。完全访问模式在每轮更新常用工具清单。`/tools` 在本地列出常用工具，`/tools gh` 在本地读取实际版本与退出状态，不向模型发消息，也不读取登录令牌。
- 默认模式首次读取独立项目时，可以选择仅授权读取，或允许本会话读写。后者允许在同一项目中新建和编辑文本，批量提交前后沿用草稿保护、目录身份检查、原文匹配、冲突回退与 `/undo`。授权不覆盖其他项目、任意命令或完全访问模式的写入。未绑定项目的普通工作区不会获整目录写权限。先前已经选择仅授权读取的会话，可切换权限后重新选择。
- 单独 `/plan` 切换只读；`/plan 分析这次改动` 仅本轮制定计划。完全访问模式的本机任务结束后刷新文件视图，不覆盖未保存编辑。修正使用 stdio MCP 时因环境配置被扩展而重复询问授权的问题。
- CLI 与 Code Mode Host 固定到官方 0.179.0。更新页可以手动检查上游稳定版与 ARM64 组件信息；实际升级由同签名 APK 提供，不从网关热替换二进制。

## 0.10.0 · 工作台功能恢复

- 会话管理：从会话列表多选、导出 ZIP、另存或分享；可导入本版 ZIP。只迁移本地提问与回复，不导入授权、账号、工具执行环境或官方线程。导入后新发消息从新线程开始。请保管好含对话正文的压缩包。
- 操作：移动会话到项目、删除单条本地消息、撤销、清空本地回收站。不会删除服务器上下文。切换项目撤销原目录的授权。
- 聊天：命令结果和文件差异以有长度上限的摘要保存在本地历史中；子代理列表来自 Codex 报告的协作事件。不要将敏感命令或输出发到不可信项目。
- 扩展：在 MCP 页面添加 stdio 或 Streamable HTTP，新建和编辑默认停用，明确启用后随完全访问会话使用。命令名应在已安装工具中；本地子进程与远端服务必须可信。密钥只在应用私有配置中保存，不随对话导出。插件页读取 Codex 已安装列表，支持启用、停用和卸载；不提供其他代理的市场。
- 项目：设置中可以添加工作区下的参考目录；在完全访问时把这些路径交给 Codex。/plan、/default、/full 切换权限，/compact 请求压缩当前线程。
- 定时任务：自动执行可设置最低电量和充电条件，新会话可以带上一次结果。保持账号显式授权、只读。PDF 工具箱恢复合并、拆分、提取、旋转、压缩和转图片；按界面提示安装缺少的开发组件。

## 0.9.0 · Android 原生工作台

同签名覆盖安装，无需清除项目或对话。输入框旁选择 **只读、默认、完全访问**，或跟随上级设置。全局与单个项目都可以设置首选权限，设置不代表授予权限。

- 只读：分析和制定计划，不提交修改。默认：独立项目可按会话授权读取，改动需审阅。未选独立项目时，不授权整个工作区连续读取。
- 完全访问：明确授权后，官方 CLI 可以执行本机命令、联网和直接写盘。起始目录不是安全边界，应用可访问的其他项目和账号信息也可能被读取、修改或外传。仅用于可信任务，直接修改不进入 /undo。
- 项目记忆查看器读取项目 `memory/` 下的 Markdown 文件，不读取账号的私有记忆库。
- 原隔离开发线程保留历史记录，再次发送时启用新的本机线程，不会自动补发旧消息或提升权限。

[当前计划](docs/roadmap.zh-CN.md) · [旧版说明归档](docs/release-history-0.6-0.8.md)

## 0.5.1 · 项目交互模式

直接覆盖同签名 0.5.0，包名 `ai.codexia`、版本码 11。点输入栏旁的权限标签可选当前会话模式。新会话发送前的选择随首条消息绑定，已有会话选择「跟随默认」清除覆盖。也可在项目详情选择默认值，或在「设置 → Codex 行为 → 权限模式」设全局默认。优先级：会话 > 项目 > 全局。正在运行的任务不会被切换到更宽松的策略；新模式下轮生效。

| 模式 | 项目文件访问与修改 |
|---|---|
| 逐项确认 | 每次列目录、检索、读取前确认。默认。 |
| 本轮连读 | 首次请求时确认项目后，本轮内不再逐个询问读取。 |
| 会话连读 | 首次请求时确认项目后，同一会话、同一目录可跨轮读取。切换模式、账号、重启进程或目录身份变化后需重新确认。 |
| 只做计划 | 分析和规划，按次确认读取，拒绝修改和提交。 |
| 不询问 | 拒绝需要授权的项目工具和交互问题，不弹窗等待，不等于自动批准。 |

选择连读模式只是设置偏好，不代表已经授予权限。请先进入具体项目，确认愿意把该目录下符合规则的文件名、搜索结果与文本发送给模型。没有绑定独立目录时，不会向整个工作区授予连读。安全模式下连读回落到逐项。上述模式不改变官方客户端的沙箱，修改保存必须经人确认。并行数另见「设置 → 后台与并行」。

## 0.5.0 · 本机项目与 Codex 线程

`ai.codexia` · 版本码 10 · 使用与 0.4.0 相同的安装身份和工具快照。直接覆盖，不需要清除数据。首次安装仍走下述 0.4.0 的模块流程；已经完整安装 Devkit 的设备不应因升级重复选包。

### 在手机上开发

进入原生「项目」，从目标目录新建对话。可以直接说：「找出加法函数为什么返回了差值，修复实现，在 tests/unit 下补回归用例，一起交给我审核。不要运行命令。」工作台通过 `thread/start` 注册项目工具，是否调用由实际模型决定。已有的官方持久线程继续按原 ID 恢复，不替换它的工具清单；旧版会话如缺少新工具，需在原项目中新建对话。

- **读项目**：`pocket_list` 和 `pocket_tree` 列出单层或递归目录。`pocket_search` 是字面量查找，不执行脚本。需先确认目录范围；会向模型发送匹配行片段，单次最多 80 处，目录大小、深度和扫描预算有限。`pocket_read` 读取 64 KiB 以内的 UTF-8 文件，`pocket_read_lines` 对 1 MiB 以内的文件分段读取（每次最多 400 行、64 KiB）。请仅同意向模型发送可分享的内容；按文件名筛选不能识别所有源码里硬编码的秘密。
- **改项目**：`pocket_propose_edit` 在本轮已读取的代码上做唯一文本替换，允许多次修改同一草稿；`pocket_propose_create` 可创建包含新父目录的文件。此时磁盘不动。`pocket_review` 最多一次提交 12 个文件，逐项预览，最后必须点「确认保存」才写盘。保存、拒绝或冲突结果返回当前轮。未主动提交的有效草稿在正常结束后仍由客户端展示，不能代表 CLI 已获知最终保存结果。
- **保护和撤销**：启动保存前先全组检查，写入时再核对原文，单文件临时写入后换名。部分失败时仅回退仍匹配的已写文件；不保证掉电或系统强杀下的跨文件原子性。`/undo` 需在相应会话中预览并确认；历史只保存在当前进程，有容量上限，切换账号会清空。安卓侧检查常规文件和链接数，不跟随软链接，不自动接受覆盖。
- **提问和插话**：普通问题通过工作台已有问答卡片提交，回答按运行 ID、问题 ID 和当前官方线程绑定。插话按钮走 `turn/steer`，必须匹配当前 turn；没有确认时不自动重发。普通发送仍可排队。额外系统权限和 Shell 提权不是问题卡片，不能用这个通道批准。
- **多会话**：设置 → 后台与并行，可选择 1–4 个不同会话同时运行（默认 1）。共享一个原版 App Server，每个运行单独绑定官方线程、回合和文件确认。相同会话按顺序运行，定时任务只在空闲时单独运行。项目默认型号和思考强度的更新会影响该项目的新对话。
- **历史与恢复**：聊天历史记录计划、工具状态和插话，工具状态不复制项目原文或搜索结果。按账号保存运行中和排队中的消息与部分回复。非正常退出后显示继续、重发或忽略入口，未确认的请求、授权和附件不自动重放。恢复标记不是对全部 CLI 历史的备份。

正式 CLI、Host 与 bwrap 与 0.4.0 完全一致，工具链加载器不进入其进程环境。本机的 Linux 只读沙箱探针没有通过时，仍关闭模型 Shell；手动终端是独立功能。没有以宿主命令代跑受限操作。构建环境以回环模型和模拟用户批准测通真实 CLI + Host → Java 文档处理 → 原线程恢复读回；并行调度、插话和用户问答使用离线协议夹具，未使用真实用户授权或在设备上替用户安装。

## 0.4.0 · 原生工作台、工具模块和组件市场

- 应用 `ai.codexia`，ARM64，端口 9797，versionCode 9。使用相同的本地测试签名，可以直接覆盖 0.2.0 / 0.3.0。不要卸载旧版或清数据。原 Gemini 工程、数据和远程仓库不参与升级。
- **安装顺序**：来源选择 → 从 GitHub 下载 → 勾选模块 → 开始安装 → 下载与校验 → 暂存解包、等长迁移、首次配置 → 三栏工作台。0.3 的精简包缓存不是完整 Devkit，升级会再显示一次来源选择。保留旧缓存本体、终端原目录、项目、聊天和登录文件。也可以选择本地固定版本的 `devkit-ai.geminia.tar.gz` 或 `.tar`（原始文件名，不是本应用包名）；本地完整包是旧整包布局。想单独管理模块请选择 GitHub 路径。也接受同一版本的基础块 `.tar.gz`。
- **容量**：安装包缓存了原始基础块。保持原默认勾选，另需下载命令行增强、C/C++ 构建及其依赖，合计约 279 MiB。首装只选基础则不下载可选块。开发工具可以晚于安装再添加，无需先登录或调用模型。
- **左抽屉 → 扩展**：工具包模块、组件、GitHub、常用指令、技能。若未固定到抽屉，在更多中打开。**设置 → 更新**提供工具模块和组件直达、组件更新检查、Devkit 校验、修复、选择本地文件与卸载。卸载工具包会清除整个工具目录及相关组件，界面有二次确认。
- **左下角账号菜单 → 设置**：还原通用、账户与型号、Codex 行为、后台与并行、存储、设备与权限、更新、用量与耗电、排障。账户页管理官方 ChatGPT 授权、默认模型和思考强度；聊天输入栏仍可选择会话模型。宿主不接受其他引擎和第三方 API Key。任务通知和工作岛按需启用，Android 13+ 可能需要在系统设置允许通知。
- **引擎与本机工具隔离**：Termux/通用组件运行环境只用于开发工具，不向 `RuntimeFiles.command` 注入加载器/预加载库。Codex 仍使用原版 CLI 的只读会话和文件审核流程。命令行、项目档案和扩展安装与账号授权、代理权限分开处理。没有将旧代理插件、自动启动 MCP、外部提权、系统全盘读写、多代理并行或客户端自动升级移入当前运行路径。用户导入技能可显式输入 `/skill 目录名 任务内容` 作为文档参考。没有加入任何截屏限制。
- **数据来源与信任**：固定模块 JSON 用 Ed25519 + 固定 SHA-256 校验，原始 `gz`、`tar` 校验完成后才对暂存的工具做路径迁移。19 个功能块（含基础）及 4 个共享层。内置两份原签名组件索引，1 个预置组件和 63 个社区组件；仍按依赖、设备与可用空间判断。签名只确认来源，不能证明任意社区组件无风险。手动安装的程序可使用应用本身的权限，请只安装信任的工具。浏览器组件和 LibreOffice 等仍需按需安装。工具模块安装与 CLI 独立更新，固定版本的 CLI 随 APK 更新。
- **验收范围**：本地 Linux 夹具用真实工具归档、APK 内的 Java tar 解包器和 Node 暂存迁移，检查了首装默认依赖链以及三个真实扩展归档的加卸载；夹具不执行 Android 的 postinst。没有用真实凭据或替用户登录。原生库、实际下载、首次配置、通知样式仍以目标 Android 系统为准。

以下按历史版本保留当时的行为和测试记录，不是当前安装指引。

## 0.3.0 · 本地工作台开发版

本版延续 `ai.codexia`、9797 和原有本地签名，可以覆盖同签名 0.2.0，**无需卸载**。不会接管 `ai.geminia` 或 `dev.pocket.cli` 的数据。此工程含私有来源代码，只作本地交付，不得直接推到公开仓库。

### 登录和网络

- 0.2.0 的 `token_exchange_failed: error sending request for url` 发生在浏览器已返回、官方 CLI 尝试换取令牌时。它没有提供 HTTP 状态，不能当成 403、账号被封或 DNS 故障的证明。此版本把链路错误与服务端拒绝区分开。
- 在 Codex 账号面板选择 **使用系统 DNS 登录 → 切换并重新授权 → 打开 auth.openai.com**。这是用户主动开启的本机、随机凭据 CONNECT，原版 CLI 自己验证 TLS 和管理令牌。切换立即重启 CLI，不用重装，不重放旧 OAuth 授权码。默认直连，不自动切换；网络开关也可恢复直连。注意检查 Android 对 `ai.codexia` 的联网许可。系统 DNS 不解决账户策略、服务端拒绝或所有网络故障。
- 只接受固定域名和 443 端口，支持多个 IPv4 / IPv6 地址失败后继续尝试；拒绝指向回环和本地私有地址的结果。诊断不记录请求体、登录链接、令牌、口令或 IP。

### 项目、工具和终端

- 复用原生文件树、编辑器、项目页、Git 面板、压缩包管理、xterm 前端、原项目 PTY、日程页、用量页。只有用户显式选择的附件才作为附件送给模型，文本限 64 KiB / 文件；图片限 8 MiB，合计 12 MiB。手打 `@路径` 不会触发隐式读文件。
- 新对话可用 `pocket_list`、`pocket_read`、`pocket_propose_edit`、`pocket_propose_create`。旧版创建的持久线程可能只保留旧工具，需在目标项目新建会话。工具只接收项目相对路径；拒绝路径穿越、隐藏文件、已知敏感文件、软链接及多重硬链接。列目录、发送文件需要用户逐次确认。仅支持 64 KiB 内的 UTF-8 文本和单处唯一替换。同一轮每文件一份提案，最多 8 份。回合结束后审阅差异，只有点击保存才落盘；文件已变化时拒写。输入 `/undo` 可确认撤销本进程内最近的保存，最多保留十份。退出登录、关闭进程后撤销栈清空。
- 示例：创建一个新项目，输入「请用 pocket_propose_create 提议新建 main.py，内容为打印 hello，不要运行命令」。确认保存后可在右侧文件树打开，再让 Codex 读取、提议修改，或在**手动终端**切到项目目录运行 `python3 main.py`。
- 自带的基础开发包包含 Bash、Git、Node、Python 3.14、npm/npx/pip 命令入口、7-Zip、curl 和常用命令。安装器验证原始模块以及重定位后的 ELF 闭包，程序安装在包管理器的原生目录，私有数据包分阶段解压并切换版本。只有 Termux 资产执行等长路径替换，Codex CLI / Code Mode Host / bwrap 不改任何字节。Python 第三方原生扩展、所有可选编译模块不在此版支持保证内。Git 项目克隆限不含明文凭据的 HTTPS URL，未注入电脑或其它应用的 GitHub 授权。
- **终端是给人操作的，不是 Codex Shell 的后门**。终端在应用 UID 下，用户手动执行的命令可以访问该应用的数据，不是独立系统沙箱。不要粘贴陌生命令。Codex 的 Linux 沙箱检查若失败，仍不向模型开放 Shell，不会将被拒命令交给终端执行。

### 定时与后台

- 账号页可由用户手动启停后台常驻服务。声明 INTERNET、FOREGROUND_SERVICE 和 FOREGROUND_SERVICE_SPECIAL_USE，无 Root、无全盘权限，不申请开机自启，不自动启动常驻服务。
- 定时任务支持日、周、月、间隔、单次和 Cron，按账号保存，默认禁用订阅调用，启用后运行会消耗额度。只在应用进程存活并已登录时调度，不保证系统休眠或进程结束后准点执行。错过需确认，任务不允许交互式项目工具或手动终端。没有给任务提供自动授权、隐式费用上限或任意后台提权。
- 用量统计取自 Codex 实际返回的令牌事件和适用的额度窗口，不估算价格或伪造余额。统计不等于官方账单。仅保存在本机。

### 测试边界

构建机可验证原版 CLI、Host 的真实启动和工具回调、网络切换、项目文件冲突、账户隔离、原生数据解码和软件包校验。模型和授权使用临时回环/离线夹具；网关 Git、PTY 用 Linux 夹具，Android PTY 只做交叉编译和依赖核验。真实账号、Android 安装器、本机终端及前台服务仍需设备验收。不是原上游全部扩展、特权和工具链模块的等价发行版。

## 0.2.0 · 原生工作台移植预览（本地开发分支）

本地从 `hachimia@17df072` 引入原项目的 Java 原生工作台、AndroidX 资源、安装界面、`AppFiles` 校验/原子部署机制和受签名保护的 Node 网关。此源代码含私有上游内容，未经授权不要推到公开仓库。0.1.x 的简化聊天界面已移除。

- **全新包名** `ai.codexia`，本机端口 `9797`。与 `ai.geminia`、`dev.pocket.cli` 隔离，不覆盖、不迁移密钥。第一次需要单独登录。请勿卸载旧版。
- **安装**：从 APK 部署已验证的工作台、网关和基础运行库。原 10 字节 Termux 前缀仅在固定运行库中重定位，生成并验证 `gwpin.json`。`scripts/runtime.py` 不对 Codex CLI、Code Mode Host 和 bwrap 执行任何替换。原工具包包含的可选编译器等并未全部打入，暂不直接安装旧包名的完整 Devkit。
- **界面**：`MainActivity` 安装后挂载原 `NativeWorkspaceShell`；使用原会话抽屉、原生编辑区与消息列表、右侧文件树、编辑器、通用设置、主题、字体、壁纸和音频组件。`/login` 或侧栏账号入口管理 Codex 登录和复制诊断。浏览器或设备码由 Java 直接交给原版 CLI，凭据不进入网关。无旧代理安装/升级/转发通道。
- **协议**：原生 `DevBridgeClient`、`Env` 请求签名与启动证明 → `gateway/` 的历史页、总线、SSE 和 Markdown 预排版 → 私有进程管道 → `Session`/`CodexTurn` → 官方 App Server。账号按摘要分隔 UI 投影；启动自检用临时线程，聊天使用持久线程，切换后按原线程 ID 走 `thread/resume`。无法确认目录、线程或权限时拒绝续聊，不静默建错线程。
- **范围**：用户能在应用内工作区新建项目、手动编辑文本、查看历史和书签。Codex 仍使用只读策略；已有 `pocket_read_sample` 不等同于模型获得任意文件访问权。Shell、终端、Git、完整 Devkit 模块管理、特权控制、定时任务和前台常驻服务尚未接入，应用进程被系统终止后不能保证继续运行。当前同一时间只分派一个 Codex 回合。
- **验收**：安装 → 开始安装 → 浏览器登录 → 发送普通消息 → 测试下方文件工具 → 切换新会话后返回旧会话追问 → 新建项目并在文件面板编辑保存。遇到问题保留对应阶段的脱敏诊断，不提供授权码或链接。移植后的真机安装与界面操作尚待验证。

## 0.1.5 · 补齐原版 Code Mode Host

- 上版能建立线程和调用客户端文件接口，但 APK 漏了 `codex-code-mode-host`。当模型通过 Code Mode 请求动态工具时，CLI 会在工具回调发出之前失败，外层回合仍然可能显示 `completed`。本版的测试请求只有在**收到正确的工具调用、文件回读成功、最终文本匹配**时才标记「读文件验证通过」。
- 将 `rust-v0.178.0` 的 Linux ARM64 musl 官方 Host 原样打包为 `lib/arm64-v8a/codex-code-mode-host`。该名称是 CLI 查找的精确文件名，不能只加 PATH 或改名为 `lib*.so`。保持 `extractNativeLibs=true`，不打开 debuggable，不复制可执行文件到可写目录，不另开 Host 网络端口。
- 设备自检应出现 `✓ Code Mode Host · SHA-256 匹配 · stdio 就绪`。自检只启动一次本地 gRPC stdio 检查初始 HTTP/2 SETTINGS，随即结束。真正的工具运行仍由 Codex 自行创建和管理 Host。若安装器未提取该文件或不允许执行，显示原因，不会向模型发送这项测试请求；摘要异常则停止。不同系统及 ROM 的安装器行为仍需验证。
- 验收：直接覆盖安装，启动自检，在新对话中发送「调用 pocket_read_sample，只原样回复文件内容」。看最后的 `[验证]` 行。仅看到 Host 自检成功不代表完整工具调用通过；Shell 探针和此项测试互相独立。

## 0.1.4 · 首个本机只读工具

- 删除宿主的防截屏标志、状态切换、最近任务截图和浏览器排除标志，包括授权期间。使用系统默认行为。之前的授权流程、包名、签名和 Codex 二进制保持不变。
- 真机 0.1.2 已有浏览器授权和文本对话成功的反馈；不代表 Linux 沙箱可用。当前开发主机（Android 内核上的 proot）中普通 Shell 可运行，单独运行固定版本 bwrap 时读取 `/proc/sys/kernel/overflowuid` 返回权限拒绝；Codex 中的 `command/exec` 在 app-server socket mount isolation 检查处失败。**这是两个不同的测试**，不能将其中任一结果当成独立 APK 里的确切失败点。新版从 bwrap 的标准错误中单独识别两种 overflow ID 读取失败，其他错误不会被自动归为此原因。
- 使用官方 App Server 的实验性 `dynamicTools` / `item/tool/call` 和文件接口 `fs/readFile`，不依赖 Shell，不把客户机文件权限泛化为模型的文件权限。只注册无参的 `pocket_read_sample`。不接收路径、命令或写入请求，不调整沙箱策略。

### 验证模型能否实际读取本机测试文件

在已登录的测试会话中发送一次：**调用 pocket_read_sample，只原样回复文件内容**。

1. 仅当本轮消息明确包含工具名时，宿主在私有 demo 目录创建一份一次性随机文本。随机值不拼进提示词，也不写入诊断。
2. 收到同一线程和轮次内的有效工具调用后才通过原版 CLI 读取该文件。校验读回内容与本轮随机值相同后，将实际读回的文字作为工具结果返回给 Codex；模型服务因此可见这段测试文本。无模型调用不读取，失败不返回预期值。结束、断开时尝试删除临时文件。
3. 只有 CLI 实际读回且模型最终文字逐字匹配（忽略首尾空白）才显示 **[验证] 本机文件与模型回复一致**。仅有 `turn/completed` 或模型声称已调用均不计通过。没有调用、文件读取失败、模型改写内容分别标记。这个结果不能证明任意项目文件访问、写入、编译或 Shell 可用。
4. `bash scripts/test.sh --live` 在隔离 HOME 中用原版 CLI 验证只读线程注册、`fs/readFile` 和随机文本读取；工具请求和模型回复在本地测试中由协议夹具回放。真实在线端到端由用户在 App 中发起，更新后旧的临时对话不会保留。

## 0.1.2 · 区分登录失败阶段

- 这是诊断更新，不是绕过或消除 HTTP 403 的补丁。保留两种官方登录方式和原有沙箱。`account/login/start` 成功仅表示该流程启动，`account/login/completed` 仍有成功和失败两种结果；不能只凭 completed 判断已经登录。
- 旧版会把不同来源的错误折叠成同一行 403。新版只在当前内存中匹配固定版本 CLI 的错误格式，区分设备码申请、设备码轮询、授权页回调、授权码换令牌、工作区权限、凭据保存与登录后跳转。只有明确的错误文本才提示对应类别；无法确定时显示未识别。诊断只输出预定义文案、分类状态码和失败时间（UTC），不回显响应正文、请求 ID、授权链接、state、验证码或凭据。
- 如原浏览器错误页仍在，先看错误类型，无需重新登录。`token_exchange_failed` 对应授权码换令牌失败，不说明服务器拒绝的具体原因。不要重放旧回调、重复索取设备码或发送完整错误页面。需要复测时仅操作一次，查看诊断里 `account/login` 的最后一行。无后台重试，不自动切换登录方式或代理。
- 本版使用模拟事件分别覆盖设备码、授权页及令牌端点 403、异常页面、超时、敏感数据隐藏、状态恢复等。真实账号与网络仍需在用户主动发起的登录中验证。

## 0.1.1 · 浏览器登录测试

- `0.1.0` 真机反馈：Android API 37 / ARM64 已通过原版摘要、版本、握手、账号读取、临时只读线程；沙箱探针 rc=1，设备码在 `account/login/start` 收到 403 / RPC -32603，没有获得设备码。不能据此确定账号、网络或组织策略，也不能据此断言账号被封。两项失败分开诊断。
- 该版把官方 `chatgpt` 浏览器流程放在主入口，`chatgptDeviceCode` 独立保留。显式选择，不自动发起、切换或重复申请。浏览器方式不依赖设备码签发，但不能保证网络、服务或账号一定可用。
- 诊断区分设备码申请、回调启动、授权完成和只读探针的常见错误。认证链接、state、设备码和授权回调参数不写入诊断。Codex CLI 与 bwrap 仍为同一版本的原始文件。

## 构建与验证

0.3.0 起还需要 NDK，设置 `ANDROID_NDK_HOME` 或把它安装在 `$ANDROID_SDK_ROOT/ndk`，Android 34+ 平台资源必须能识别 `specialUse`。需要 ARM64 Linux 主机自行构建时可设置 `CC_ANDROID` 指向本机可运行的 NDK 交叉编译器包装命令；`ANDROID_RES` 可单独指定能正常链接的 `android-34/android.jar`。不需要重新编译 Codex。本地验证使用 NDK 30 sysroot，clang/LLD 18，SDK 37.2 的 Java API 和平台 34 的链接资源。

在本版源码根目录执行，不能用旧公开仓库 0.1.5 的快照代替。Linux 主机需 JDK 17/21、Node 22.16+、Python 3、Bash、curl、Android SDK platform 36+、Build Tools 36+。ARM64 Linux 使用系统原生 aapt2、zipalign、apksigner；若 SDK 资源表不兼容，设置 `ANDROID_RES` 指向系统的 `framework-res.apk`。SDK 的 `android.jar` 仍负责 Java 编译。首次需访问固定的官方 CLI 归档和基础模块；若源仓库私有，在 `cache/` 放置哈希一致的 `devkit-base.tar.gz` 和三个官方归档。测试签名位于 `$HOME/.local/share/pocket-cli-test/`，不可提交、分享。

```bash
export ANDROID_SDK_ROOT=/path/to/Android/Sdk
export ANDROID_JAR=$(ls "$ANDROID_SDK_ROOT"/platforms/android-*/android.jar | sort -V | tail -1)
bash scripts/build.sh
# JVM 测试依赖 libandroid-json-java；可设置 ANDROID_JSON_JAR
bash scripts/test.sh --live out/pocket-cli-0.7.0-arm64.apk
```

`--live` 限 ARM64 Linux，使用隔离临时 HOME、原版程序和本机模拟模型，额外验证已签名 APK 的网关启动、请求签名、会话重放、书签、文件冲突、跨账号隔离、原生块解码。网关测试由构建机 Node 运行 APK 中的资源，不能替代 Android 内嵌 Node 真机测试。

### 可选归档回归

构建需 Python 3.11+。`node scripts/catalog.mjs` 校验随源码保留的三份原签名清单。正常 `--live` 使用随 APK 的基础块；可在 `cache/real` 放置对应 release 的原始归档，文件名为 `cli.tar.gz`、`lua.tar.gz`、`gh.tar.gz` 启用 `TEST_DEVKIT=1`，再提供 `lib-clang.tar.gz`、`lib-guile.tar.gz`、`lib-libllvm.tar.gz`、`build.tar.gz` 启用 `TEST_FULL_DEFAULTS=1`。仅在工作区私有文件系统执行，不能在 Android 共享目录解包。额外归档不进入源码和 APK。

## 网络和本地数据

默认直连。浏览器模式只打开固定版本原版 CLI 生成的 `https://auth.openai.com/oauth/authorize` 链接，检查 S256、state 和回调地址，原样交给系统浏览器。仅接受 `http://127.0.0.1:1455/auth/callback` 或官方备用端口 1457。回调监听、PKCE 和令牌交换均在原版 CLI 内完成，客户端不创建第二个登录服务器。设备码模式只打开官方设备授权页面。宿主不读认证文件，不记录原始协议、标准错误、设备码或模型内容到诊断中。提示词、代码与工具结果可能传给模型服务。账号凭据、CLI 自身状态和日志由 CLI 管理，位于应用专用 `no_backup` 下。临时线程不代表所有 CLI 状态或服务端记录都被清除。聊天的可见历史在私有目录持久化，Codex 保留自己的线程；账号退出不执行磁盘清除。

Android 的 DNS 环境可能不同于 musl 期望的 Linux 系统。如果直连只在域名解析阶段失败，可在 Codex 账号弹窗点击 **网络：直连** 并确认切换到系统 DNS，应用会自动重启 Codex 进程。此选项不是必需，也不是远端中转：通过 `HTTPS_PROXY` 使用本机回环的临时、随机口令认证 CONNECT 隧道，仅放行 `auth.openai.com`、`chatgpt.com`、`api.openai.com` 的 TCP 443，由 Android 解析地址，不解密、不改写 TLS 或 HTTP 内容，不能保证所有上游传输都支持该选项。不接受用户自签 CA。关闭进程时释放端口。应用不含统计 SDK，不更改 CLI 的上游身份或安全策略。

## 验证记录和限制

```bash
# Debian / Ubuntu：需 libandroid-json-java，或设置 ANDROID_JSON_JAR
bash scripts/test.sh          # 协议、拒绝路径、离线事件回放
bash scripts/test.sh --live   # 仅限 Linux ARM64，真实 CLI/Host，独立空 HOME，回环模拟模型
bash scripts/test.sh --live out/pocket-cli-0.7.0-arm64.apk  # 从最终 APK 提取并测试
```

本版在 ARM64 Ubuntu 工作区（Android 内核上的 proot，不是 Android APK 的运行环境）实测 CLI 版本、stdio 初始化、读未登录状态、创建/关闭/重建临时只读线程。`command/exec` 返回 1，原因 `cannot establish app-server socket mount isolation`。这不是安卓真机验收。设备码 403、浏览器授权成功/失败/超时、消息、停止、错序和注销采用离线合成事件测试；没有授权真实 ChatGPT 账号、没有请求付费模型。正式 APK 需在目标设备确认安装、SELinux/seccomp、网络、登录、工具、停止和生存期。

`tests/host_roundtrip.py` 仅用于 Linux ARM64 工程测试：临时目录、无账号的本机回环 SSE 测试服务、独立配置，指定一次 Code Mode 调用。测试检查原版 CLI 能实际启动同目录的 Host，本地 JavaScript 调用 `tools.pocket_read_sample({})` 后产生 `item/tool/call`，再通过 `fs/readFile` 读回随机值，并校验工具输出确实到达测试服务。应用 Java 的状态机与界面结果另用事件回放测试。模拟服务不在 APK 中，不读取登录信息，不代替真实 Android 安装和在线模型验收。

## 原始发布物与参考

- [固定版 Host 定位逻辑](https://github.com/openai/codex/blob/rust-v0.178.0/codex-rs/install-context/src/lib.rs) · [官方 stdio 启动](https://github.com/openai/codex/blob/rust-v0.178.0/codex-rs/core/src/code_mode_host.rs) · [上游 Code Mode 动态工具测试](https://github.com/openai/codex/blob/rust-v0.178.0/codex-rs/core/tests/suite/code_mode_dynamic_tools_tests.rs)
- [Android 17 原生文件名规则](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-release/libs/androidfw/ApkParsing.cpp) · [Android 17 安装提取](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-release/core/jni/com_android_internal_content_NativeLibraryHelper.cpp)

- [官方登录说明](https://developers.openai.com/codex/auth/) · [固定版登录流程](https://github.com/openai/codex/blob/rust-v0.178.0/codex-rs/app-server/src/request_processors/account_processor.rs) · [官方回调实现](https://github.com/openai/codex/blob/rust-v0.178.0/codex-rs/login/src/server.rs) · [设备码实现](https://github.com/openai/codex/blob/rust-v0.178.0/codex-rs/login/src/device_code_auth.rs)

- [固定版 OpenAI Release](https://github.com/openai/codex/releases/tag/rust-v0.178.0) · [版本元数据与资产 SHA-256](https://api.github.com/repos/openai/codex/releases/tags/rust-v0.178.0)
- [OpenAI App Server 文档](https://developers.openai.com/codex/app-server/) · [固定版协议源码](https://github.com/openai/codex/tree/rust-v0.178.0/codex-rs/app-server-protocol)；协议字段另用原版的 `app-server generate-json-schema` 核对。
- `scripts/runtime.py` 保存压缩包 SHA-256 和对应解压成员 SHA-256，打包后、App 启动时重新校验。解压成员仅更名以供 Android 安装器提取，在只读 `nativeLibraryDir` 直接执行，不作 JNI 加载。下载摘要来自固定 Release 元数据，内部摘要由已验证归档计算，不等于独立签名验证。
- [原版 bwrap 源码和构建文件](https://github.com/openai/codex/tree/rust-v0.178.0/codex-rs/bwrap) · [对应 vendored bubblewrap 源码](https://github.com/openai/codex/tree/rust-v0.178.0/codex-rs/vendor/bubblewrap) · [完整标签源码](https://github.com/openai/codex/archive/refs/tags/rust-v0.178.0.tar.gz)
- 本应用采用 Apache-2.0。字素截断函数从 hachimia 基线 `17df072` 移植。见 `LICENSE`、`NOTICE` 和 `android/assets/licenses`。本仓库没有上传上游二进制、旧工程提交历史或本地测试签名。
