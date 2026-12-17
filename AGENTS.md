# Pocket CLI 工程约定

- 唯一开发分支 `codex-dev`，唯一推送目标 `codex` = `https://github.com/dafeiyu-ya/codex-android.git`。推送前核对目标，不改写远程历史，不触碰旧应用仓库。
- **绝不修改 Codex CLI。** 仅固定的 OpenAI 官方发布物；严禁改写 ELF、重新编译、重新打补丁、伪装身份、解密或更改官方服务通信、绕过审批/沙箱。遇到不支持的环境停下并报告，不自动降权防护。升级要重新验证原始资产、SHA-256 和 schema。
- 原生 Android Java + 官方 app-server stdio，无其它代理、ACP 兼容层、第三方登录和模型转发层。禁止默认代理、遥测、静默提权、打包账号或签名信息。
- 登录、外部模型请求与设备安装必须由用户主动触发。应用只在自有私有目录工作。不要向诊断写入命令、对话或授权码。
- 构建 `bash scripts/build.sh`，测试 `bash scripts/test.sh`，Linux ARM64 可追加 `--live`。测试 APK 交付前校验签名、实际包名、唯一权限、APK 内部摘要；说明模拟和真机测试边界。
- 在用户已挂载的手机工作区交付时，把验证通过的 APK 复制到共享目录 RikkaHub，保持版本文件名；复制后核对 SHA-256，不覆盖不同内容的旧包、不在共享目录创建硬链接或软链接。
