---
id: drafts.git.resolve-divergence
name: 处理 Git 分叉 · zh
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
locale: zh
---
{{target}} 的当前分支与远端已分叉。先执行 git fetch 并列出双方独有提交。按项目策略整合远端改动；策略不明或出现冲突时停止并请求确认。报告结果，不推送。
