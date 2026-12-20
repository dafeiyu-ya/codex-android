---
id: drafts.git.ja.resolve-divergence
name: 处理 Git 分叉 · ja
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
locale: ja
translation_of: drafts.git.resolve-divergence
---
{{target}} の現在のブランチはリモートと分岐している。git fetch の後、双方に固有のコミットを列挙する。プロジェクトの方針に従って変更を統合する。方針が不明な場合や競合が生じた場合は中止して確認を求める。結果を報告し、プッシュはしない。
