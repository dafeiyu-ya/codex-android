---
id: drafts.git.ar.resolve-divergence
name: 处理 Git 分叉 · ar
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
locale: ar
translation_of: drafts.git.resolve-divergence
---
انفصل الفرع الحالي في {{target}} عن البعيد. نفّذ أولًا git fetch، واشرح ما لدى كل طرف من إيداعات، ثم أدمج الإيداعات البعيدة (استخدم rebase إن أمكن؛ وإن ظهرت تعارضات فتوقف واسألني)، ثم أخبرني بالنتيجة. لا تدفع.
