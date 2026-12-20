---
id: drafts.git.ru.commit-selected-files
name: 提交所选文件 · ru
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
locale: ru
translation_of: drafts.git.commit-selected-files
---
Проверить изменения в {{repo_path}}, составить краткое сообщение и включить в коммит только эти файлы: {{selected_files}}
