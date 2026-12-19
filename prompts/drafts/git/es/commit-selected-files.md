---
id: drafts.git.es.commit-selected-files
name: 提交所选文件 · es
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
locale: es
translation_of: drafts.git.commit-selected-files
---
Revisa los cambios de estos archivos en {{repo_path}}, escribe un mensaje de commit breve y haz commit solo de ellos: {{selected_files}}
