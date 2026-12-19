---
id: drafts.git.ko.resolve-divergence
name: 处理 Git 分叉 · ko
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
locale: ko
translation_of: drafts.git.resolve-divergence
---
{{target}}의 현재 브랜치가 원격과 갈라졌습니다. 먼저 git fetch를 하고 양쪽에 어떤 커밋이 있는지 설명한 다음, 원격 커밋을 합쳐 주세요(가능하면 리베이스, 충돌이 있으면 멈추고 먼저 물어볼 것). 마지막으로 결과를 알려 주세요. 푸시는 하지 마세요.
