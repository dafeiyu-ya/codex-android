---
id: drafts.git.ar.resolve-divergence
name: 处理 Git 分叉 · ar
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
locale: ar
translation_of: drafts.git.resolve-divergence
---
تفرع المسار المحلي في {{target}} عن المسار البعيد. تنفيذ git fetch وعرض الالتزامات الخاصة بكل جانب، ثم دمج التغييرات وفق سياسة المشروع. عند غموض السياسة أو حدوث تعارض، يجب التوقف وطلب التأكيد. عرض النتيجة دون تنفيذ push.
