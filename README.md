# Pocket CLI · Android 0.2.0

专为官方原版 Codex CLI 写的第三方原生 Android 测试客户端。**不是 OpenAI 官方 Android 版本**，也不代表 Android 获得上游支持。第一版的目标是找到原版在真实应用 UID 下的可用边界，而不是接管手机或日常工程。仓库仅包含本客户端和构建脚本，无账号、签名私钥或预装的模型。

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

在本版源码根目录执行，不能用旧公开仓库 0.1.5 的快照代替。Linux 主机需 JDK 17/21、Node 22.16+、Python 3、Bash、curl、Android SDK platform 36+、Build Tools 36+。ARM64 Linux 使用系统原生 aapt2、zipalign、apksigner；若 SDK 资源表不兼容，设置 `ANDROID_RES` 指向系统的 `framework-res.apk`。SDK 的 `android.jar` 仍负责 Java 编译。首次需访问固定的官方 CLI 归档和基础模块；若源仓库私有，在 `cache/` 放置哈希一致的 `devkit-base.tar.gz` 和三个官方归档。测试签名位于 `$HOME/.local/share/pocket-cli-test/`，不可提交、分享。

```bash
export ANDROID_SDK_ROOT=/path/to/Android/Sdk
bash scripts/build.sh
# JVM 测试依赖 libandroid-json-java；可设置 ANDROID_JSON_JAR
bash scripts/test.sh --live out/pocket-cli-0.2.0-arm64.apk
```

`--live` 限 ARM64 Linux，使用隔离临时 HOME、原版程序和本机模拟模型，额外验证已签名 APK 的网关启动、请求签名、会话重放、书签、文件冲突、跨账号隔离、原生块解码。网关测试由构建机 Node 运行 APK 中的资源，不能替代 Android 内嵌 Node 真机测试。

## 网络和本地数据

默认直连。浏览器模式只打开固定版本原版 CLI 生成的 `https://auth.openai.com/oauth/authorize` 链接，检查 S256、state 和回调地址，原样交给系统浏览器。仅接受 `http://127.0.0.1:1455/auth/callback` 或官方备用端口 1457。回调监听、PKCE 和令牌交换均在原版 CLI 内完成，客户端不创建第二个登录服务器。设备码模式只打开官方设备授权页面。宿主不读认证文件，不记录原始协议、标准错误、设备码或模型内容到诊断中。提示词、代码与工具结果可能传给模型服务。账号凭据、CLI 自身状态和日志由 CLI 管理，位于应用专用 `no_backup` 下。临时线程不代表所有 CLI 状态或服务端记录都被清除。聊天的可见历史在私有目录持久化，Codex 保留自己的线程；账号退出不执行磁盘清除。

Android 的 DNS 环境可能不同于 musl 期望的 Linux 系统。如果直连只在域名解析阶段失败，可在 Codex 账号弹窗点击 **网络：直连** 并确认开启本机 DNS 辅助后重启应用。此选项不是必需，也不是远端中转：通过 `HTTPS_PROXY` 使用本机回环的临时、随机口令认证 CONNECT 隧道，仅放行 `auth.openai.com`、`chatgpt.com`、`api.openai.com` 的 TCP 443，由 Android 解析地址，不解密、不改写 TLS 或 HTTP 内容，不能保证所有上游传输都支持该选项。不接受用户自签 CA。关闭进程时释放端口。应用不含统计 SDK，不更改 CLI 的上游身份或安全策略。

## 验证记录和限制

```bash
# Debian / Ubuntu：需 libandroid-json-java，或设置 ANDROID_JSON_JAR
bash scripts/test.sh          # 协议、拒绝路径、离线事件回放
bash scripts/test.sh --live   # 仅限 Linux ARM64，真实 CLI/Host，独立空 HOME，回环模拟模型
bash scripts/test.sh --live out/pocket-cli-0.2.0-arm64.apk  # 从最终 APK 提取并测试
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
