---
id: drafts.git.fr.resolve-divergence
name: 处理 Git 分叉 · fr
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
locale: fr
translation_of: drafts.git.resolve-divergence
---
La branche actuelle de {{target}} a divergé du dépôt distant. Lance d’abord git fetch, explique quels commits chaque côté possède, puis intègre les commits distants (rebase si possible ; en cas de conflit, arrête-toi et demande-moi), et dis-moi le résultat. Ne pousse pas.
