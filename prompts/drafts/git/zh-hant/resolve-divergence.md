---
id: drafts.git.zh-hant.resolve-divergence
name: 处理 Git 分叉 · zh-Hant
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
locale: zh-Hant
translation_of: drafts.git.resolve-divergence
---
{{target}} 的目前分支已與遠端分歧。先執行 git fetch 並列出雙方獨有的提交。依專案策略整合遠端變更；策略不明或發生衝突時停止並要求確認。回報結果，不推送。
