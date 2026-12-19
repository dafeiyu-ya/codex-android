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
请看一下 {{repo_path}} 里这些文件的改动，写一句简洁的提交说明，然后只提交它们：{{selected_files}}
