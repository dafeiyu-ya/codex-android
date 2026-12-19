---
id: drafts.git.zh-hant.resolve-divergence
name: 处理 Git 分叉 · zh-Hant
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
locale: zh-Hant
translation_of: drafts.git.resolve-divergence
---
{{target}} 的目前分支和遠端分叉了。請先 git fetch，說明兩邊各有哪些提交，然後把遠端的提交合併進來（能變基就變基，有衝突先停下來問我），最後告訴我結果，不要推送。
