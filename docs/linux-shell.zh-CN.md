# 手机本地 Linux 沙箱 · 0.6.0

## 使用和边界

1. 进入「项目」，选择一个单独的项目目录，新建对话。没有绑定独立项目的工作区根目录不能用此模式。
2. 输入框旁的权限标签 → **Linux 沙箱**。发送后检查弹窗给出的项目路径并单次允许。也可以在项目默认或设置里选择该模式。设置偏好不代替授权。安全模式暂时关闭 Linux；定时任务不启动 VM。
3. 示例：「请实际调用 Shell，运行 `pwd`、`id`、`python3 -B --version`、`rg --version`，再查找项目里的 TODO，报告实际输出。不要改文件。」模型决定是否使用命令。若只得到了文字回复，看是否存在工具卡和返回码，不要把回复当成执行结果。
4. 本轮命令在虚拟机内的 `/workspace` 运行，不是手机终端。输入是启动时从用户授权项目复制出的**只读源码快照**。没有完整 Git 历史、Android SDK、项目依赖缓存或手机 Termux 环境；包括 Bash、BusyBox、Python 3.12、rg 和 Git 等来宾工具。适合源码检索、脚本和不依赖写盘/联网的测试。未保证编译任意工程。禁用外网；安装依赖、写构建目录等会失败。
5. 每轮重新生成快照。文件改动仍走工作台的提案和确认保存；要验证新文件请在**下一轮**运行测试。高内存模式独占一轮，其他会话排队。临时客体为 448 MiB 内存，另有模拟与应用运行开销；建议至少 500 MiB 可写空间。冷启动需要准备磁盘。单次 VM 有 30 分钟上限，完成、停止或异常退出后关闭。未授予手机 Root、Shizuku 或额外 Android 权限。
6. 选择 Linux 模式意味着同意在本轮给模型工具提供整个过滤后的项目快照，并非每个文件单独确认。命令输出可能发给模型。只针对可信项目授权。采用 UTF-8 白名单、相对路径、链接检查和敏感文件名排除；不复制隐藏目录（包括 `.git`、`.env`）、依赖/构建缓存、软硬链接、密钥文件等。最多 3000 个文件、单个 1 MiB、总计 24 MiB，有目录深度和枚举预算。文件名过滤不能检测源码中所有硬编码秘密。项目范围外和无法纳入快照的内容不通过 Shell 补读。

## 为什么 Android 直连不工作

固定版本为 Codex 0.178.0。对照官方标签 `rust-v0.178.0` 的 `codex-rs/uds/src/daemon_directory.rs`、`linux-sandbox/src/daemon_mounts.rs` 和 `linux-sandbox/src/linux_run_main.rs`。守护套接字使用固定的 `/tmp`；隔离检查需要关联已打开目录的挂载标识和真实挂载表。宿主 proot 中 `/tmp` 的 `mnt_id` 在该进程的 `mountinfo` 中没有对应项；直接用官方 bwrap 运行最小命令又在读取 `/proc/sys/kernel/overflowuid` 时遇到拒绝。Legacy Landlock 对文件系统受限策略明确要求 Bubblewrap。三项是分别验证的现象，不等于已定位独立安装 APK 在每个 ROM 上的首次失败系统调用。不能用修改 TMPDIR、伪造挂载表或直接放开文件系统来代替隔离。

## 运行结构

```text
Android 工作台 ── 私有 stdio ── 官方 Codex App Server 与 Code Mode Host
                              │ environment/add、environment/status、environment/info
                              │ turn/start 仅选 pocket-linux，readOnly + networkAccess=false
                              ↓
                  随机凭据认证的单连接回环端口
                              │ 透明字节流，经 QEMU virtio-serial
                              ↓
手机上运行的独立 ARM64 Linux 内核（TCG，无网卡，无主机目录共享）
  访客回环 ── 官方 codex exec-server（普通 uid 1000）
                        └── 官方 Codex Linux 沙箱 + bwrap → Bash / Python / rg / Git
```

- 先用非特权用户验证对照文件可写、临时 HTTP 测试服务可达；再让未修改的 `codex sandbox` 读取该文件，要求改写、新建目录、连接同一服务全部失败，核对 seccomp 状态并实跑来宾工具。随后再次核对服务仍可达，才启动执行器。项目目录另行只读挂载，不靠一个本就不可写的文件冒充沙箱验证。
- 访客 init 的系统初始化和用户切换只发生在隔离内核中。QEMU 进程继承普通 Android 应用身份。启动器不把宿主环境、Android 登录文件、Codex 令牌、终端环境变量或项目磁盘直通给来宾。会话启动使用 `environment/add`，每次生成独立随机能力凭据；客体仅持 SHA-256。单连接桥和执行器分别验证。模型服务和 OAuth 仍由原应用中的官方客户端处理，未进入虚拟机。
- 执行器只通过官方 App Server 协议选择，参考 `app-server/src/request_processors/environment_processor.rs`、`app-server-protocol/src/protocol/v2/turn.rs`、`core/tests/suite/remote_env.rs`。不得截取被官方沙箱拒绝的 Shell 命令改到其他执行器重跑。状态、认证、Bash 或路径验证失败时结束 Linux 轮次，不提交到其他 Shell。其他普通会话继续使用本地原权限策略。
- 内核与工具盘按摘要校验。原版 `codex` 和 `bwrap` 在首次使用时从 Android 原生安装目录原样复制到 SquashFS 容器固定位置，容器整体再次校验。`codex-code-mode-host` 留在手机主 CLI 旁。三个原版文件不做路径替换，不挂预加载库，不重新编译。只对 Termux 提供的 Android QEMU 及运行库按工程规范做等长路径替换。

## 构建和验证

- 固定清单 `scripts/sandbox-deps.json`，包括 Termux 组件、Ubuntu 来宾包的 SHA-256、来源和 SquashFS 容器布局（仅文件系统头尾）。原料位置 `cache/phone-vm`，可用 `POCKET_VM_CACHE` 指定；构建机需要 `dpkg-deb`、`mksquashfs`。镜像上滚动更新的旧 `.deb` 可能下线，使用保留的同版本缓存，不能跳过哈希。保持正式应用身份与独立本地分支，不把二进制缓存、用户对话、令牌或本地签名提交到 Git。
- 运行 `bash scripts/build.sh`，`bash scripts/test.sh --live out/pocket-cli-0.6.0-arm64.apk`，然后 `bash scripts/test-sandbox.sh out/pocket-cli-0.6.0-arm64.apk`。要在 ARM64 Linux 上运行最后一项，需有 `qemu-system-aarch64`，也可令 `VMHOST` 指向其离线安装根。测试执行两轮，每次更换随机项目文件，复用同一 Codex 线程，核验错误连接被拒、快照不含隐私夹具、写入和套接字被拒、Python 测试真实执行。
- 构建机是手机上的 Ubuntu proot。测试使用 Ubuntu 版 QEMU 进程承载同一套客体、实际 Java 启动/传输代码及官方二进制；模型为回环夹具，不使用真实账号。APK 的宿主为 Termux Android 版 QEMU，原生库加载、设备可执行内存策略与系统回收行为需在独立 APK 上验证。不能将 Linux 测试结果称为 Android APK 在线实测。
