---
id: drafts.git.id.resolve-divergence
name: 处理 Git 分叉 · id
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
locale: id
translation_of: drafts.git.resolve-divergence
---
Cabang saat ini di {{target}} sudah bercabang dari remote. Tolong jalankan git fetch dulu, beri tahu commit apa saja di masing-masing sisi, lalu gabungkan commit dari remote (gunakan rebase jika bisa; jika ada konflik, berhenti dan tanya saya dulu), dan terakhir beri tahu hasilnya. Jangan push.
