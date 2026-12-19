---
id: drafts.git.es.resolve-divergence
name: 处理 Git 分叉 · es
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
locale: es
translation_of: drafts.git.resolve-divergence
---
La rama actual de {{target}} se ha separado del remoto. Primero ejecuta git fetch, explica qué commits tiene cada lado, luego integra los commits del remoto (rebase si se puede; si hay conflictos, para y pregúntame) y al final dime el resultado. No subas nada.
