# Pocket CLI 工程约定

- 上游 hachimia 为私有仓库。涉及其源码的本地迁移提交不得推到公开仓库，除非获得用户明确的公开授权。
- 唯一开发分支 `codex-dev`，唯一推送目标 `codex` = `https://github.com/dafeiyu-ya/codex-android.git`。推送前核对目标，不改写远程历史，不触碰旧应用仓库。
- **绝不修改 Codex CLI。** 仅固定的 OpenAI 官方发布物；严禁改写 ELF、重新编译、重新打补丁、伪装身份、解密或更改官方服务通信、绕过审批/沙箱。遇到不支持的环境停下并报告，不自动降权防护。升级要重新验证原始资产、SHA-256 和 schema。
- 原生 Android Java + 官方 app-server stdio，无其它代理、ACP 兼容层、第三方登录和模型转发层。禁止默认代理、遥测、静默提权、打包账号或签名信息。
- 登录、外部模型请求与设备安装必须由用户主动触发。应用只在自有私有目录工作。不要向诊断写入命令、对话或授权码。
- 构建 `bash scripts/build.sh`，测试 `bash scripts/test.sh`，Linux ARM64 可追加 `--live`。测试 APK 交付前校验签名、实际包名、权限白名单（INTERNET、FOREGROUND_SERVICE、FOREGROUND_SERVICE_SPECIAL_USE）、APK 内部摘要；说明模拟和真机测试边界。
- 在用户已挂载的手机工作区交付时，把验证通过的 APK 复制到共享目录 RikkaHub，保持版本文件名；复制后核对 SHA-256，不覆盖不同内容的旧包、不在共享目录创建硬链接或软链接。
- 正式工作台使用 `ai.codexia`（10 个 ASCII 字节）和端口 9797，不得改回 14 字节验证包名。只对固定的 Termux 网关文件执行前缀等长替换。Codex、Code Mode Host、bwrap 在另一条链路中逐字节校验和打包，禁止重定位。
- 不增加防截图、阻止最近任务预览等限制。以原项目 Android 原生工作台和本地网关为基础维护，不另做一套测试界面。
- 终端只供用户手动操作。用户明确同意才把指定项目文件交给模型；编辑提案只做预览，用户确认后才写盘。不得把 CLI 受限的 Shell 转给用户终端自动执行。定时任务默认关闭订阅调用。
