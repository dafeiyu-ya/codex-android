---
id: drafts.git.resolve-divergence
name: 处理 Git 分叉 · zh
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
locale: zh
---
{{target}} 的当前分支和远端分叉了。请先 git fetch，说明两边各有哪些提交，然后把远端的提交合并进来（能变基就变基，有冲突先停下来问我），最后告诉我结果，不要推送。
