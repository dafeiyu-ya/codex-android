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
Revisar los cambios en {{repo_path}}, redactar un mensaje breve y crear un commit solo con estos archivos: {{selected_files}}
