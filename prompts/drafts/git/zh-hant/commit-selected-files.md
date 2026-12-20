---
id: drafts.git.zh-hant.commit-selected-files
name: 提交所选文件 · zh-Hant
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
locale: zh-Hant
translation_of: drafts.git.commit-selected-files
---
檢查 {{repo_path}} 中所列檔案的變更，撰寫簡潔的提交說明，僅提交以下檔案：{{selected_files}}
