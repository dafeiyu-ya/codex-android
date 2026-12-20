---
id: drafts.git.commit-selected-files
name: 提交所选文件 · zh
description: Git 面板点击「让 Codex 写说明并提交」时填入输入框，限定文件范围；需用户手动发送。
type: user-draft
status: active
applies_to:
- git-panel
injection:
  stage: composer
  field: draft
  strategy: render
variables:
- repo_path
- selected_files
references:
- android/java/ai/codexia/ui/files/WorkspaceGitPanel.java
locale: zh
---
检查 {{repo_path}} 中所列文件的改动，编写简洁的提交说明，仅提交以下文件：{{selected_files}}
