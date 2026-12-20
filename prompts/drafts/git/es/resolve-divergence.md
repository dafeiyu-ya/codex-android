---
id: drafts.git.es.resolve-divergence
name: 处理 Git 分叉 · es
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
locale: es
translation_of: drafts.git.resolve-divergence
---
La rama actual de {{target}} ha divergido. Ejecutar git fetch y listar los commits exclusivos de cada lado. Integrar los cambios remotos según la política del proyecto. Ante dudas o conflictos, detenerse y solicitar confirmación. Informar del resultado sin hacer push.
