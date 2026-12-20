---
id: drafts.git.ru.resolve-divergence
name: 处理 Git 分叉 · ru
description: Git 拉取分叉后的可编辑草稿。遵循项目策略；遇到冲突或策略不明时停止确认，不自动推送。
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
Текущая ветка в {{target}} разошлась с удалённой. Выполнить git fetch и перечислить уникальные коммиты каждой стороны. Интегрировать изменения по правилам проекта. При неясности или конфликте остановиться и запросить подтверждение. Сообщить результат. Не выполнять push.
