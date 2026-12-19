---
id: drafts.git.ja.resolve-divergence
name: 处理 Git 分叉 · ja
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
locale: ja
translation_of: drafts.git.resolve-divergence
---
{{target}} の現在のブランチがリモートと分岐しました。まず git fetch して、双方にどんなコミットがあるか説明し、リモートのコミットを取り込んでください（できればリベース、コンフリクトがあれば止めて私に聞くこと）。最後に結果を教えてください。プッシュはしないでください。
