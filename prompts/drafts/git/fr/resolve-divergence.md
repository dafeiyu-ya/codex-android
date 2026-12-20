---
id: drafts.git.fr.resolve-divergence
name: 处理 Git 分叉 · fr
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
locale: fr
translation_of: drafts.git.resolve-divergence
---
La branche courante de {{target}} a divergé. Exécuter git fetch et lister les commits propres à chaque côté. Intégrer les changements distants selon les règles du projet. En cas de doute ou de conflit, suspendre et demander confirmation. Présenter le résultat sans effectuer de push.
