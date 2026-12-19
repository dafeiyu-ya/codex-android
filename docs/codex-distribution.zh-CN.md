# Pocket CLI 0.20.0 · 引擎分发核查（2026-12-19）

**结论：当前官方 Linux ARM64 0.179.0 不迁移为私有目录下载执行。** 不把 Android 版 agy 的路径直接套用到 musl 程序。不降 targetSdk，不依赖 Root，不改写 ELF，不引入第二个应用。此结论只针对当前固定的发布物、普通应用 UID 与现有设备加载机制，不外推到更换官方构建后的情形。

## 可重复验证的事实

- 对照 `17df072` 的 `android/assets/scripts/install-agy.mjs`：下载到版本目录，Android 端可调用系统动态链接器。Pocket CLI 用 `RuntimeFiles.java` 从系统安装的 nativeLibraryDir 启动 CLI，Host 与它同目录。
- 对 0.19.1 与 0.20.0 两份实际 APK 分别运行 `python3 scripts/audit-codex-elf.py <apk>`，核对 `scripts/codex-pins.json` 中的 SHA-256，并读取 ELF64 程序头。CLI、Code Mode Host、bwrap 全部为 AArch64 ET_EXEC，无 PT_INTERP 和 PT_DYNAMIC；两版原始摘要一致。脚本不启动程序。
- Android 10 起，对以 API 29 或更高为目标的普通应用，直接 execve 应用可写主目录中的文件受限。Pocket CLI 目标 API 36。AOSP 动态链接器入口检查 ET_DYN，故不能用当前 linker64 方式启动上述 ET_EXEC。
- 原始依据：Android Developers `about/versions/10/behavior-changes-10` 的 Removed execute permission for app home directory；AOSP `platform/system/sepolicy/private/app_neverallows.te` 的 execute_no_trans 规则，`platform/bionic/linker/linker_main.cpp` 与 `linker_phdr.cpp` 的 ELF 类型检查。

## 验收边界

- GitHub 公开查询只读取元数据。核查时项目正式版接口返回 HTTP 404，不能推断仓库本身不存在；没有可用于本次端到端下载的公开新版 APK。没有推送或发布 Release。
- Android 端按用户操作复用固定仓库正式版资产，不从模型输入接受任意下载地址。没有静默安装或后台替换 CLI。系统文件选择器导出和同签名覆盖安装需用后续正式包实测。
