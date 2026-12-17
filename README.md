# Pocket CLI · Android 0.1.5

专为官方原版 Codex CLI 写的第三方原生 Android 测试客户端。**不是 OpenAI 官方 Android 版本**，也不代表 Android 获得上游支持。第一版的目标是找到原版在真实应用 UID 下的可用边界，而不是接管手机或日常工程。仓库仅包含本客户端和构建脚本，无账号、签名私钥或预装的模型。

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

## 不可变原则

- 固定 OpenAI **`rust-v0.178.0`** 的 Linux ARM64 musl 发布物。只读校验后原样打包；不编译、修改、重定位、压缩壳处理、打补丁或伪装 Codex。不使用第三方修改版、终端解析、私有接口或其它代理。任何原文件摘要不符都停止。
- 保持官方沙箱、安全检查及 TLS 验证。禁止因 Android 不支持某项能力而自动授予更高权限。**只读不等于限制所有读取范围**，不要用于敏感数据。没有账号风险保证。
- Android 原生 Java 视图 → 进程内串行会话控制器 → 原版 `codex app-server --stdio`。无 WebView、Node 网关、ACP、中间模型服务、Root、插件或外部存储访问权限。包名 `dev.pocket.cli`，独立目录与签名；不依赖旧应用。App Server 接口随版本变化，此版本不自动升级。

## 在另一台机器构建

Linux，JDK 17/21、Python 3、Bash、curl、Android SDK platform 36 或更高与 Build Tools 36 或更高。无需 Gradle、Node、NDK 或 GitHub 登录。首次构建需访问 GitHub Release，或预先将三个未改名的官方（codex、codex-code-mode-host、bwrap） `.tar.gz` 放入 `cache/`（可设 `CODEX_CACHE`）。建议留出 2 GB 空间。

```bash
git clone --single-branch -b codex-dev https://github.com/dafeiyu-ya/codex-android.git
cd codex-android
export ANDROID_SDK_ROOT=/path/to/Android/Sdk
bash scripts/build.sh
# out/pocket-cli-0.1.5-arm64.apk
```

可选 `ANDROID_JAR`、`BUILD_TOOLS` 指定工具。ARM64 Linux 主机还需 PATH 中可直接执行的 `aapt2`、`zipalign`、`apksigner`，D8 用 SDK 中的 Java 版。若旧版 aapt2 不认识 SDK 35+ 资源表，可安装系统的 `android-framework-res` 或把 `ANDROID_RES` 指向兼容的 `framework-res.apk`；Java 编译仍使用新 SDK。当前测试构建使用 JDK 21、Android 37.2 的 android.jar、Build Tools 37 的 D8、Ubuntu ARM64 的资源链接及签名工具。

脚本在 `$HOME/.local/share/pocket-cli-test/` 首次生成**新的本地测试签名**，后续重用。不要上传该目录，勿复用其它应用的私钥。不同构建机的 APK 若签名不同，不能相互覆盖。自行卸载重装会清除此应用的本地数据。安装前可独立检查：

```bash
apksigner verify --verbose --print-certs out/pocket-cli-0.1.5-arm64.apk
python3 scripts/runtime.py verify out/pocket-cli-0.1.5-arm64.apk
```

## 手机测试单

1. 仅支持 `arm64-v8a`。`minSdk 28` / `targetSdk 36` 是打包参数，并非各系统已验证。安装后打开 **Pocket CLI → 启动并自检**。首次运行需读取约 365 MB 文件做摘要检查。CLI 可能自行联网；自检不主动发送模型消息。
2. 打开 **诊断**，先看摘要、`--version`、Code Mode Host、`initialize`、`command/exec` 探针结果、`account/read` 和 `thread/start`。探针在应用私有 `demo` 目录尝试读取样例、创建随机空目录（意外成功则移除并判失败）。这只是小范围检测，不能证明完整沙箱有效。
3. Shell 探针失败时可进行**文本对话和独立只读文件工具测试**：线程请求 `read-only`、`shell_tool=false` 和 `unified_exec=false`；不解除沙箱。所有申请扩大权限的请求均拒绝，路径、审批主体、只读策略或服务商回传异常时关闭连接。**不承诺设备可执行 Linux 命令**。
4. 点 **浏览器登录 → 打开 auth.openai.com**，用安装本应用的同一部手机、同一系统环境下的浏览器完成授权，不需要设备码。保持应用运行，10 分钟内完成。浏览器最终访问 `127.0.0.1` 是官方 CLI 的本机回调，完成后切回应用，以 `account/read · 已授权` 为准。若回调打不开，告知停在授权页还是回环页，不要复制网址。也可以另选 **改用设备码登录**；设备码启动返回 403 时不要反复尝试。登录与计费取决于所用账号和服务。点 **退出账号** 调用 `account/logout`，**断开**只关闭本地会话，不会登出。
5. 先问「只回复 OK，不要调用工具」，再试连续追问、点停止、新建对话。仅探针通过时才尝试「只读 sample.txt，告诉我第二行」。默认模型由 Codex 自己选择。当前不提供项目导入、写入、手动提权、完整开发工具链、持久历史或后台保活。
6. 失败时使用 **诊断 → 复制诊断**。仅复制阶段、返回码和归类结果；不要附授权页截图。请一并告诉维护者最后一次操作和设备 Android 版本。

## 网络和本地数据

默认直连。浏览器模式只打开固定版本原版 CLI 生成的 `https://auth.openai.com/oauth/authorize` 链接，检查 S256、state 和回调地址，原样交给系统浏览器。仅接受 `http://127.0.0.1:1455/auth/callback` 或官方备用端口 1457。回调监听、PKCE 和令牌交换均在原版 CLI 内完成，客户端不创建第二个登录服务器。设备码模式只打开官方设备授权页面。宿主不读认证文件，不记录原始协议、标准错误、设备码或模型内容到诊断中。提示词、代码与工具结果可能传给模型服务。账号凭据、CLI 自身状态和日志由 CLI 管理，位于应用专用 `no_backup` 下。临时线程不代表所有 CLI 状态或服务端记录都被清除。界面可跨屏幕旋转保留，进程被系统终止后临时聊天会丢失。

Android 的 DNS 环境可能不同于 musl 期望的 Linux 系统。如果直连只在域名解析阶段失败，可断开后主动选择 **网络 → 本机 DNS 辅助** 再启动。此选项不是必需，也不是远端中转：通过 `HTTPS_PROXY` 使用本机回环的临时、随机口令认证 CONNECT 隧道，仅放行 `auth.openai.com`、`chatgpt.com`、`api.openai.com` 的 TCP 443，由 Android 解析地址，不解密、不改写 TLS 或 HTTP 内容，不能保证所有上游传输都支持该选项。不接受用户自签 CA。关闭进程时释放端口。应用不含统计 SDK，不更改 CLI 的上游身份或安全策略。

## 验证记录和限制

```bash
# Debian / Ubuntu：需 libandroid-json-java，或设置 ANDROID_JSON_JAR
bash scripts/test.sh          # 协议、拒绝路径、离线事件回放
bash scripts/test.sh --live   # 仅限 Linux ARM64，真实 CLI/Host，独立空 HOME，回环模拟模型
bash scripts/test.sh --live out/pocket-cli-0.1.5-arm64.apk  # 从最终 APK 提取并测试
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
