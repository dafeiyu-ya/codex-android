# Pocket CLI 提示词维护指南

**想看全貌，先读 [INDEX.md](INDEX.md)。想改文字，打开相应的 `.md`。想改拼接顺序，编辑 [manifest.yaml](manifest.yaml)。** 这些文件只管理 Pocket CLI 自己提供的文字，不是官方 Codex CLI 的内部提示词。

## 通用写作规则

使用中性任务描述，不把特定个人、设备型号、仓库分支、沟通方式或历史操作习惯固化为通用提示词。保留不可替代的协议标识、动态参数与真实能力边界。工具名存在不代表已获授权。Git 草稿由当前项目策略决定，不为所有仓库预设变基、打标签或推送。

- 新线程可声明跨模式工具；正式执行时仍检查当前模式、审核桥、开关与授权。`thread/resume` 不能覆盖 `dynamicTools`。新旧线程可能使用不同的工具说明，需用新对话验证改动。
- 旧大附件文本仅供历史和草稿兼容。超出发送限制时保留输入，不将绝对路径自动作为替代请求。统一读取失败指引见 [read-failed](feedback/filesystem/read-failed.md)，分段超限见 [narrow-range](feedback/filesystem/narrow-range.md)。
- 自定义指令对原模板中的 `$ARGUMENTS`、`$1` 到 `$9` 只扫描一次，插入的内容不作为新占位符。项目指令仍优先于用户级指令。

## 从哪里开始改

| 想检查的行为 | 文件或目录 |
| --- | --- |
| 为什么模型在项目里使用原生 Shell 和 `apply_patch` | [原生开发](core/native-development.md) |
| 如何区分工具已安装、能运行和已经登录 | [工具使用](core/tool-usage.md) |
| 完全访问和疯狂模式的差别 | [完全访问](modes/full-access.md)、[疯狂模式](modes/insane-mode.md)、[身份说明](context/privileged-identity.md) |
| `/plan`、`/review`、安全分析、旧会话仅对话 | [工作方式](modes/) |
| 哪些路径和程序名会加入上下文 | [动态上下文](context/) |
| 模型如何认识 `android_exec` | [工具说明](tools/android/execute-privileged-command.md)，另看上面的模式和身份说明 |
| 文件读取、目录、设备工具、询问用户 | [文件工具](tools/filesystem/)、[设备工具](tools/android/)、[交互工具](tools/interaction/) |
| 失败、拒绝或暂存后给模型的下一步建议 | [工具反馈](feedback/) |
| 附件、Git 草稿、中断续写和技能注入 | [附件](attachments/)、[Git](drafts/git/)、[继续](conversation/continue-interrupted.md)、[扩展](extensions/) |
| 只被旧协议测试引用的内容 | [测试指南](legacy/workspace-guide.md) |

`active` 表示存在生效路径，不是每轮都发。`compatibility` 是保留的旧接口或草稿反馈，不代表当前正式线程注册写入工具。`test-only` 仅生成到测试目录。`drafts/git/` 顶层是简体中文，两份 Git 草稿各有另外九种语言版本；修改时请留意 `locale` 和 `translation_of`。

## 修改一条提示词

1. 通过索引找到文件，先确认 `applies_to`、`injection` 和 `references`。`references` 指向调用代码；组合片段由 `Session.java` 经生成方法间接引用。
2. **只改第二个 `---` 之后的正文即可改措辞。** 不必加标题、引号或代码围栏；加上就会原样发出。YAML 说明不会发给模型。UTF-8，统一 LF，文件末尾的一次换行作为 Markdown 文件结束标志，不参与正文；显式 `trailing_newline: true` 可补回一个结尾换行。其他空格与空行都保留。
3. 不能随意改 `{{变量名}}`。变量仅按名称插入一次，内容不会再当成此模板的指令或变量求值。`{{installed_tools}}`、`{{additional_directories}}` 是调用端构造的 JSON 字符串。不要写真实凭据、私有目录或对话样本。
4. 用下面的离线预览确认内容。构建后覆盖安装才会生效。更改动态工具说明后，建议用新对话验证；恢复旧线程不重新注册 `dynamicTools`。

## 六条组合路径，不是六档权限

`full-access` 与 `insane` 是两档权限的文字组合。`plan`、`review`、`safe` 是只读工作方式，`conversation-only` 是兼容路径。运行时是否授权、选择何种方式、是否实际注册工具、校验哪些参数，仍由 Android 与网关代码决定。修改 Markdown 或组合清单不会直接赋予任何权限。

`manifest.yaml` 中 `parts` 顺序就是最终顺序。首个片段以 `replace` 建立正文，其余以 `append` 追加，相邻段仅插入 `separator`（默认一个半角空格）。只有 `when: additional_directories` 支持按值非空追加；没有附加目录时不留空格。`applies_to` 要与清单引用一致。预览的开发者指令不包含工具 schema、用户请求、项目 `AGENTS.md`、账户配置或官方 CLI 自己添加的内容。

## 命令（从仓库根目录执行）

需要 Python 3.11+ 和 PyYAML，Ubuntu 安装 `python3-yaml`。仅构建机使用，不向 Android 添加 YAML 依赖。

```bash
# 离线查看各模式；参数都使用示例数据，不启动 Codex、不访问网络
python3 scripts/prompts.py preview
python3 scripts/prompts.py preview insane --with-directories
python3 scripts/prompts.py preview tools.android.execute-privileged-command
python3 scripts/prompts.py preview attachments.text-file --json

# 更新索引、检查引用、用 Java 17 和 Node 比对离线预览
python3 scripts/prompts.py index
python3 scripts/prompts.py check
python3 tests/prompt_contract.py

# 正常编译 APK，自动生成索引、Java 和网关模块
bash scripts/build.sh
```

只调试源目录里的网关时先执行 `python3 scripts/prompts.py dev`，每次修改后重新执行。正常 APK 不读这份开发缓存；构建直接从 Markdown 生成 `out/work/Prompts.java` 和 `out/work/assets/app/gw/prompts.generated.mjs`。后者在网关 `FILES` 和 `TAG` 计算之前写入。不要手改或提交生成的 Java/JS。`INDEX.md` 需要和源码一起提交。

## 新增或移动模板

- 文件路径使用小写英文和短横线；相对 `prompts/` 的路径去掉 `.md`，斜杠改为点，就是 `id`。不要复用其他文件的 ID、方法名或 `tool_name`。元数据字段以现有同类文件为例。`references` 写仓库相对路径，不写可能变动的行号。
- 新的开发者指令要同时列入组合清单。其余模板通过生成的具名方法使用，例如 `Prompts.toolsFilesystemReadFile()`、`prompts.extensionsSkillInjection(...)`。增加动态参数才需要修改 `scripts/prompts.py` 的调用签名 `ARGS`、`PROFILES` 和示例值 `EXAMPLES`，并同步调用端。模板只接受变量，不执行表达式。
- 自定义指令 `$ARGUMENTS` / `$1…$9` 仍由原网关解析；内置模板只负责无占位符时的补参。用户自己的 `SKILL.md`、指令正文与 `AGENTS.md` 不搬进仓库。大附件引用前后缀也被历史消息解析器识别，改格式时要检查 `gateway/gw/ui-blocks.js` 的 `splitUserRefs`。
- UI 授权弹窗、协议字段、数据类型、错误码、原始工具输出和普通状态文字不是行为提示词。不要为集中提示词而更改审核、权限、签名或执行逻辑。
- `python3 tests/prompt_contract.py --baseline` 仅用于与 0.21.0 迁移基线比较；将来有意改正文时与旧基线不同是正常结果。常规构建不锁死正文。此目录不支持手机端热修改。
