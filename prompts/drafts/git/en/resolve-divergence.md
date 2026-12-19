---
id: drafts.git.en.resolve-divergence
name: 处理 Git 分叉 · en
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
locale: en
translation_of: drafts.git.resolve-divergence
---
The current branch in {{target}} has diverged from the remote. Please run git fetch first, tell me which commits each side has, then bring the remote commits in (rebase if you can; if there are conflicts, stop and ask me first), and finally tell me the result. Don't push.
