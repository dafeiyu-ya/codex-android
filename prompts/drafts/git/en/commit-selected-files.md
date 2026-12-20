---
id: drafts.git.en.commit-selected-files
name: 提交所选文件 · en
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
locale: en
translation_of: drafts.git.commit-selected-files
---
Review the listed changes in {{repo_path}}. Write a concise commit message and commit only these files: {{selected_files}}
