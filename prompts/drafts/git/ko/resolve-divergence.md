---
id: drafts.git.ko.resolve-divergence
name: 处理 Git 分叉 · ko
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
locale: ko
translation_of: drafts.git.resolve-divergence
---
{{target}}의 현재 브랜치와 원격 브랜치가 갈라졌다. git fetch 후 양쪽에만 있는 커밋을 각각 나열한다. 프로젝트 정책에 따라 원격 변경 사항을 통합하되 정책이 불명확하거나 충돌이 발생하면 중지하고 확인을 요청한다. 결과를 보고하고 푸시하지 않는다.
