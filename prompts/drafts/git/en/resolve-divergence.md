---
id: drafts.git.en.resolve-divergence
name: 处理 Git 分叉 · en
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
locale: en
translation_of: drafts.git.resolve-divergence
---
The current branch in {{target}} has diverged. Run git fetch and list commits unique to each side. Integrate upstream changes per project policy. Stop for confirmation if policy is unclear or conflicts arise. Report the result. Do not push.
