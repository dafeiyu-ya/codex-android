---
id: drafts.git.ru.resolve-divergence
name: 处理 Git 分叉 · ru
description: 拉取遇到分叉时，用户选择继续后填入输入框，要求先检查分叉、处理冲突且不推送。
type: user-draft
status: active
applies_to:
- git-panel
injection:
  stage: composer
  field: draft
  strategy: render
variables:
- target
references:
- android/java/ai/codexia/ui/files/WorkspaceGitDiffView.java
locale: ru
translation_of: drafts.git.resolve-divergence
---
Текущая ветка в {{target}} разошлась с удалённой. Сначала сделай git fetch, расскажи, какие коммиты есть с каждой стороны, затем влей удалённые коммиты (по возможности через rebase; при конфликтах остановись и спроси меня) и сообщи результат. Не отправляй.
