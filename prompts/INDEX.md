# Pocket CLI 内置提示词索引

由 `python3 scripts/prompts.py index` 生成。请修改对应的 Markdown，不要直接改此表。见 [维护说明](README.md)。

共 **78** 份，含翻译：生效 63，兼容路径 14，仅测试 1。不是单次请求的注入数量。

## 会话组合顺序

实际顺序来自 [manifest.yaml](manifest.yaml)；条件项仅在变量非空时追加。

- **完全访问** `full-access`：[core.native-development](core/native-development.md) → [modes.full-access](modes/full-access.md) → [context.installed-tools](context/installed-tools.md) → [core.tool-usage](core/tool-usage.md) → [context.additional-directories](context/additional-directories.md)（可选）
- **疯狂模式** `insane`：[core.native-development](core/native-development.md) → [context.privileged-identity](context/privileged-identity.md) → [modes.insane-mode](modes/insane-mode.md) → [context.installed-tools](context/installed-tools.md) → [core.tool-usage](core/tool-usage.md) → [context.additional-directories](context/additional-directories.md)（可选）
- **代码审查** `review`：[modes.review-mode](modes/review-mode.md)
- **单轮计划** `plan`：[modes.plan-mode](modes/plan-mode.md)
- **安全模式分析** `safe`：[modes.safe-mode](modes/safe-mode.md)
- **仅对话兼容分支** `conversation-only`：[modes.conversation-only](modes/conversation-only.md)

## attachments

| 文件 | 中文用途 | 类型 / 工具 | 生效条件 | 变量 | 代码 | 状态 |
|---|---|---|---|---|---|---|
| [attachments.large-file-reference](attachments/large-file-reference.md) | 大附件路径提示 | `user-input` | attachment | file_path, file_size | [ComposerTextUtil.java](../android/java/ai/codexia/ui/model/ComposerTextUtil.java) | 生效 |
| [attachments.pdf-document](attachments/pdf-document.md) | PDF 页图 | `user-input` | attachment | file_path, page_count | [CodexTurn.java](../android/java/ai/codexia/CodexTurn.java) | 生效 |
| [attachments.text-file](attachments/text-file.md) | 文本文件 | `user-input` | attachment | file_path, file_content | [CodexTurn.java](../android/java/ai/codexia/CodexTurn.java) | 生效 |

## context

| 文件 | 中文用途 | 类型 / 工具 | 生效条件 | 变量 | 代码 | 状态 |
|---|---|---|---|---|---|---|
| [context.additional-directories](context/additional-directories.md) | 用户附加目录 | `developer-instructions` | full-access, insane | additional_directories | [Session.java](../android/java/ai/codexia/Session.java) | 生效 |
| [context.installed-tools](context/installed-tools.md) | 本机工具列表 | `developer-instructions` | full-access, insane | installed_tools | [Session.java](../android/java/ai/codexia/Session.java) | 生效 |
| [context.privileged-identity](context/privileged-identity.md) | 授权执行身份 | `developer-instructions` | insane | device_source | [Session.java](../android/java/ai/codexia/Session.java) | 生效 |

## conversation

| 文件 | 中文用途 | 类型 / 工具 | 生效条件 | 变量 | 代码 | 状态 |
|---|---|---|---|---|---|---|
| [conversation.continue-interrupted](conversation/continue-interrupted.md) | 中断后继续 | `user-input` | continue | — | [NativeWorkspaceController.java](../android/java/ai/codexia/ui/shell/NativeWorkspaceController.java) | 生效 |

## core

| 文件 | 中文用途 | 类型 / 工具 | 生效条件 | 变量 | 代码 | 状态 |
|---|---|---|---|---|---|---|
| [core.native-development](core/native-development.md) | 原生项目开发 | `developer-instructions` | full-access, insane | — | [Session.java](../android/java/ai/codexia/Session.java) | 生效 |
| [core.tool-usage](core/tool-usage.md) | 工具使用与验证 | `developer-instructions` | full-access, insane | — | [Session.java](../android/java/ai/codexia/Session.java) | 生效 |

## drafts

| 文件 | 中文用途 | 类型 / 工具 | 生效条件 | 变量 | 代码 | 状态 |
|---|---|---|---|---|---|---|
| [drafts.git.ar.commit-selected-files](drafts/git/ar/commit-selected-files.md) | 提交所选文件 · ar | `user-draft` | git-panel | repo_path, selected_files | [WorkspaceGitPanel.java](../android/java/ai/codexia/ui/files/WorkspaceGitPanel.java) | 生效 |
| [drafts.git.ar.resolve-divergence](drafts/git/ar/resolve-divergence.md) | 处理 Git 分叉 · ar | `user-draft` | git-panel | target | [WorkspaceGitDiffView.java](../android/java/ai/codexia/ui/files/WorkspaceGitDiffView.java) | 生效 |
| [drafts.git.commit-selected-files](drafts/git/commit-selected-files.md) | 提交所选文件 · zh | `user-draft` | git-panel | repo_path, selected_files | [WorkspaceGitPanel.java](../android/java/ai/codexia/ui/files/WorkspaceGitPanel.java) | 生效 |
| [drafts.git.en.commit-selected-files](drafts/git/en/commit-selected-files.md) | 提交所选文件 · en | `user-draft` | git-panel | repo_path, selected_files | [WorkspaceGitPanel.java](../android/java/ai/codexia/ui/files/WorkspaceGitPanel.java) | 生效 |
| [drafts.git.en.resolve-divergence](drafts/git/en/resolve-divergence.md) | 处理 Git 分叉 · en | `user-draft` | git-panel | target | [WorkspaceGitDiffView.java](../android/java/ai/codexia/ui/files/WorkspaceGitDiffView.java) | 生效 |
| [drafts.git.es.commit-selected-files](drafts/git/es/commit-selected-files.md) | 提交所选文件 · es | `user-draft` | git-panel | repo_path, selected_files | [WorkspaceGitPanel.java](../android/java/ai/codexia/ui/files/WorkspaceGitPanel.java) | 生效 |
| [drafts.git.es.resolve-divergence](drafts/git/es/resolve-divergence.md) | 处理 Git 分叉 · es | `user-draft` | git-panel | target | [WorkspaceGitDiffView.java](../android/java/ai/codexia/ui/files/WorkspaceGitDiffView.java) | 生效 |
| [drafts.git.fr.commit-selected-files](drafts/git/fr/commit-selected-files.md) | 提交所选文件 · fr | `user-draft` | git-panel | repo_path, selected_files | [WorkspaceGitPanel.java](../android/java/ai/codexia/ui/files/WorkspaceGitPanel.java) | 生效 |
| [drafts.git.fr.resolve-divergence](drafts/git/fr/resolve-divergence.md) | 处理 Git 分叉 · fr | `user-draft` | git-panel | target | [WorkspaceGitDiffView.java](../android/java/ai/codexia/ui/files/WorkspaceGitDiffView.java) | 生效 |
| [drafts.git.id.commit-selected-files](drafts/git/id/commit-selected-files.md) | 提交所选文件 · id | `user-draft` | git-panel | repo_path, selected_files | [WorkspaceGitPanel.java](../android/java/ai/codexia/ui/files/WorkspaceGitPanel.java) | 生效 |
| [drafts.git.id.resolve-divergence](drafts/git/id/resolve-divergence.md) | 处理 Git 分叉 · id | `user-draft` | git-panel | target | [WorkspaceGitDiffView.java](../android/java/ai/codexia/ui/files/WorkspaceGitDiffView.java) | 生效 |
| [drafts.git.ja.commit-selected-files](drafts/git/ja/commit-selected-files.md) | 提交所选文件 · ja | `user-draft` | git-panel | repo_path, selected_files | [WorkspaceGitPanel.java](../android/java/ai/codexia/ui/files/WorkspaceGitPanel.java) | 生效 |
| [drafts.git.ja.resolve-divergence](drafts/git/ja/resolve-divergence.md) | 处理 Git 分叉 · ja | `user-draft` | git-panel | target | [WorkspaceGitDiffView.java](../android/java/ai/codexia/ui/files/WorkspaceGitDiffView.java) | 生效 |
| [drafts.git.ko.commit-selected-files](drafts/git/ko/commit-selected-files.md) | 提交所选文件 · ko | `user-draft` | git-panel | repo_path, selected_files | [WorkspaceGitPanel.java](../android/java/ai/codexia/ui/files/WorkspaceGitPanel.java) | 生效 |
| [drafts.git.ko.resolve-divergence](drafts/git/ko/resolve-divergence.md) | 处理 Git 分叉 · ko | `user-draft` | git-panel | target | [WorkspaceGitDiffView.java](../android/java/ai/codexia/ui/files/WorkspaceGitDiffView.java) | 生效 |
| [drafts.git.resolve-divergence](drafts/git/resolve-divergence.md) | 处理 Git 分叉 · zh | `user-draft` | git-panel | target | [WorkspaceGitDiffView.java](../android/java/ai/codexia/ui/files/WorkspaceGitDiffView.java) | 生效 |
| [drafts.git.ru.commit-selected-files](drafts/git/ru/commit-selected-files.md) | 提交所选文件 · ru | `user-draft` | git-panel | repo_path, selected_files | [WorkspaceGitPanel.java](../android/java/ai/codexia/ui/files/WorkspaceGitPanel.java) | 生效 |
| [drafts.git.ru.resolve-divergence](drafts/git/ru/resolve-divergence.md) | 处理 Git 分叉 · ru | `user-draft` | git-panel | target | [WorkspaceGitDiffView.java](../android/java/ai/codexia/ui/files/WorkspaceGitDiffView.java) | 生效 |
| [drafts.git.zh-hant.commit-selected-files](drafts/git/zh-hant/commit-selected-files.md) | 提交所选文件 · zh-Hant | `user-draft` | git-panel | repo_path, selected_files | [WorkspaceGitPanel.java](../android/java/ai/codexia/ui/files/WorkspaceGitPanel.java) | 生效 |
| [drafts.git.zh-hant.resolve-divergence](drafts/git/zh-hant/resolve-divergence.md) | 处理 Git 分叉 · zh-Hant | `user-draft` | git-panel | target | [WorkspaceGitDiffView.java](../android/java/ai/codexia/ui/files/WorkspaceGitDiffView.java) | 生效 |

## extensions

| 文件 | 中文用途 | 类型 / 工具 | 生效条件 | 变量 | 代码 | 状态 |
|---|---|---|---|---|---|---|
| [extensions.custom-command](extensions/custom-command.md) | 自定义指令补参 | `gateway-template` | commands | command_body, arguments_text | [commands.mjs](../gateway/gw/commands.mjs) | 生效 |
| [extensions.skill-injection](extensions/skill-injection.md) | Skills 参考内容 | `gateway-template` | extensions | user_request, skill_name, skill_content | [extensions.mjs](../gateway/gw/extensions.mjs) | 生效 |

## feedback

| 文件 | 中文用途 | 类型 / 工具 | 生效条件 | 变量 | 代码 | 状态 |
|---|---|---|---|---|---|---|
| [feedback.android.invalid-privileged-request](feedback/android/invalid-privileged-request.md) | 特权请求无效 | `tool-feedback` | tool-response | — | [Session.java](../android/java/ai/codexia/Session.java) | 生效 |
| [feedback.android.open-interface](feedback/android/open-interface.md) | 打开不等于发出 | `tool-feedback` | tool-response | — | [DeviceTools.java](../android/java/ai/codexia/DeviceTools.java) | 生效 |
| [feedback.android.permission-declined](feedback/android/permission-declined.md) | 拒绝单次命令 | `tool-feedback` | tool-response | — | [Session.java](../android/java/ai/codexia/Session.java) | 生效 |
| [feedback.android.share-sheet](feedback/android/share-sheet.md) | 分享未确认 | `tool-feedback` | tool-response | — | [DeviceTools.java](../android/java/ai/codexia/DeviceTools.java) | 生效 |
| [feedback.android.single-command](feedback/android/single-command.md) | 要求直接调用系统工具 | `tool-feedback` | tool-response | — | [AndroidCommand.java](../android/java/ai/codexia/AndroidCommand.java) | 生效 |
| [feedback.filesystem.check-path](feedback/filesystem/check-path.md) | 检查项目相对路径 | `tool-feedback` | tool-response | — | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 生效 |
| [feedback.filesystem.declined-batch](feedback/filesystem/declined-batch.md) | 禁止重试已拒绝的批次 | `tool-feedback` | legacy-drafts | — | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 兼容 |
| [feedback.filesystem.deferred-review](feedback/filesystem/deferred-review.md) | 审核延后 | `tool-feedback` | legacy-drafts | — | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 兼容 |
| [feedback.filesystem.draft-pending](feedback/filesystem/draft-pending.md) | 草稿待审核 | `tool-feedback` | legacy-drafts | — | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 兼容 |
| [feedback.filesystem.narrow-range](feedback/filesystem/narrow-range.md) | 缩小读取范围 | `tool-feedback` | tool-response | — | [ProjectScan.java](../android/java/ai/codexia/ProjectScan.java) | 生效 |
| [feedback.filesystem.plan-read-only](feedback/filesystem/plan-read-only.md) | 只读分析拒绝改动 | `tool-feedback` | tool-response | — | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 生效 |
| [feedback.filesystem.read-before-edit](feedback/filesystem/read-before-edit.md) | 修改前读取 | `tool-feedback` | legacy-drafts | — | [WorkspaceFiles.java](../android/java/ai/codexia/WorkspaceFiles.java) | 兼容 |
| [feedback.filesystem.read-draft-first](feedback/filesystem/read-draft-first.md) | 先读取当前草稿 | `tool-feedback` | legacy-drafts | — | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 兼容 |
| [feedback.filesystem.read-failed](feedback/filesystem/read-failed.md) | 读取失败建议 | `tool-feedback` | tool-response | — | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 生效 |
| [feedback.filesystem.read-in-parts](feedback/filesystem/read-in-parts.md) | 要求分段读取 | `tool-feedback` | tool-response | — | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 生效 |
| [feedback.filesystem.read-source-first](feedback/filesystem/read-source-first.md) | 先读取原文 | `tool-feedback` | legacy-drafts | — | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 兼容 |
| [feedback.filesystem.review-before-staging](feedback/filesystem/review-before-staging.md) | 草稿超限提醒 | `tool-feedback` | legacy-drafts | — | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 兼容 |
| [feedback.filesystem.save-conflict](feedback/filesystem/save-conflict.md) | 保存冲突 | `tool-feedback` | legacy-drafts | — | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 兼容 |
| [feedback.filesystem.save-declined](feedback/filesystem/save-declined.md) | 拒绝保存 | `tool-feedback` | legacy-drafts | — | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 兼容 |
| [feedback.filesystem.saved-batch](feedback/filesystem/saved-batch.md) | 批量保存完成 | `tool-feedback` | legacy-drafts | file_count | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 兼容 |
| [feedback.filesystem.single-line-query](feedback/filesystem/single-line-query.md) | 要求单行查询 | `tool-feedback` | tool-response | — | [ProjectReview.java](../android/java/ai/codexia/ProjectReview.java) | 生效 |
| [feedback.filesystem.unique-match](feedback/filesystem/unique-match.md) | 替换需唯一匹配 | `tool-feedback` | legacy-drafts | — | [WorkspaceFiles.java](../android/java/ai/codexia/WorkspaceFiles.java) | 兼容 |

## legacy

| 文件 | 中文用途 | 类型 / 工具 | 生效条件 | 变量 | 代码 | 状态 |
|---|---|---|---|---|---|---|
| [legacy.workspace-guide](legacy/workspace-guide.md) | 旧文件工作流总指南 | `test-guide` | project-protocol | — | [ProjectProtocol.java](../tests/ProjectProtocol.java) | 仅测试 |

## modes

| 文件 | 中文用途 | 类型 / 工具 | 生效条件 | 变量 | 代码 | 状态 |
|---|---|---|---|---|---|---|
| [modes.conversation-only](modes/conversation-only.md) | 仅对话兼容分支 | `developer-instructions` | conversation-only | — | [Session.java](../android/java/ai/codexia/Session.java) | 生效 |
| [modes.full-access](modes/full-access.md) | 完全访问 | `developer-instructions` | full-access | — | [Session.java](../android/java/ai/codexia/Session.java) | 生效 |
| [modes.insane-mode](modes/insane-mode.md) | 疯狂模式命令规则 | `developer-instructions` | insane | — | [Session.java](../android/java/ai/codexia/Session.java) | 生效 |
| [modes.plan-mode](modes/plan-mode.md) | 单轮计划 | `developer-instructions` | plan | — | [Session.java](../android/java/ai/codexia/Session.java) | 生效 |
| [modes.review-mode](modes/review-mode.md) | 代码审查 | `developer-instructions` | review | — | [Session.java](../android/java/ai/codexia/Session.java) | 生效 |
| [modes.safe-mode](modes/safe-mode.md) | 安全模式分析 | `developer-instructions` | safe | — | [Session.java](../android/java/ai/codexia/Session.java) | 生效 |

## tools

| 文件 | 中文用途 | 类型 / 工具 | 生效条件 | 变量 | 代码 | 状态 |
|---|---|---|---|---|---|---|
| [tools.android.clipboard-read](tools/android/clipboard-read.md) | 读取剪贴板 | `clipboard_read` | new-thread, device-enabled | — | [DeviceTools.java](../android/java/ai/codexia/DeviceTools.java) | 生效 |
| [tools.android.clipboard-write](tools/android/clipboard-write.md) | 写入剪贴板 | `clipboard_write` | new-thread, device-enabled | — | [DeviceTools.java](../android/java/ai/codexia/DeviceTools.java) | 生效 |
| [tools.android.device-status](tools/android/device-status.md) | 设备状态 | `device_status` | new-thread, device-enabled | — | [DeviceTools.java](../android/java/ai/codexia/DeviceTools.java) | 生效 |
| [tools.android.execute-privileged-command](tools/android/execute-privileged-command.md) | 特权命令 | `android_exec` | new-thread | — | [AndroidCommand.java](../android/java/ai/codexia/AndroidCommand.java) | 生效 |
| [tools.android.list-applications](tools/android/list-applications.md) | 可启动应用列表 | `app_list` | new-thread, device-enabled | — | [DeviceTools.java](../android/java/ai/codexia/DeviceTools.java) | 生效 |
| [tools.android.open-application](tools/android/open-application.md) | 打开系统界面或应用 | `open` | new-thread, device-enabled | — | [DeviceTools.java](../android/java/ai/codexia/DeviceTools.java) | 生效 |
| [tools.android.send-notification](tools/android/send-notification.md) | 本机通知 | `notify` | new-thread, device-enabled | — | [DeviceTools.java](../android/java/ai/codexia/DeviceTools.java) | 生效 |
| [tools.android.share-file](tools/android/share-file.md) | 分享项目文件 | `share_file` | new-thread, device-enabled | — | [DeviceTools.java](../android/java/ai/codexia/DeviceTools.java) | 生效 |
| [tools.diagnostics.read-sample](tools/diagnostics/read-sample.md) | 测试文件读取 | `pocket_read_sample` | diagnostic-thread | — | [SampleRead.java](../android/java/ai/codexia/SampleRead.java) | 生效 |
| [tools.filesystem.directory-tree](tools/filesystem/directory-tree.md) | 目录树 | `pocket_tree` | new-thread | — | [WorkspaceFiles.java](../android/java/ai/codexia/WorkspaceFiles.java) | 生效 |
| [tools.filesystem.list-directory](tools/filesystem/list-directory.md) | 列出目录 | `pocket_list` | new-thread | — | [WorkspaceFiles.java](../android/java/ai/codexia/WorkspaceFiles.java) | 生效 |
| [tools.filesystem.propose-create](tools/filesystem/propose-create.md) | 拟议新建 | `pocket_propose_create` | legacy-registration | — | [WorkspaceFiles.java](../android/java/ai/codexia/WorkspaceFiles.java) | 兼容 |
| [tools.filesystem.propose-edit](tools/filesystem/propose-edit.md) | 拟议编辑 | `pocket_propose_edit` | legacy-registration | — | [WorkspaceFiles.java](../android/java/ai/codexia/WorkspaceFiles.java) | 兼容 |
| [tools.filesystem.read-file-lines](tools/filesystem/read-file-lines.md) | 分段读取 | `pocket_read_lines` | new-thread | — | [WorkspaceFiles.java](../android/java/ai/codexia/WorkspaceFiles.java) | 生效 |
| [tools.filesystem.read-file](tools/filesystem/read-file.md) | 读取文件 | `pocket_read` | new-thread | — | [WorkspaceFiles.java](../android/java/ai/codexia/WorkspaceFiles.java) | 生效 |
| [tools.filesystem.review-changes](tools/filesystem/review-changes.md) | 批量审核 | `pocket_review` | legacy-registration | — | [WorkspaceFiles.java](../android/java/ai/codexia/WorkspaceFiles.java) | 兼容 |
| [tools.filesystem.search-files](tools/filesystem/search-files.md) | 项目搜索 | `pocket_search` | new-thread | — | [WorkspaceFiles.java](../android/java/ai/codexia/WorkspaceFiles.java) | 生效 |
| [tools.interaction.ask-user](tools/interaction/ask-user.md) | 询问项目决策 | `pocket_ask` | new-thread | — | [TurnQuestion.java](../android/java/ai/codexia/TurnQuestion.java) | 生效 |
