---
id: drafts.git.id.resolve-divergence
name: 处理 Git 分叉 · id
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
locale: id
translation_of: drafts.git.resolve-divergence
---
Cabang aktif di {{target}} telah menyimpang dari cabang remote. Jalankan git fetch dan tampilkan commit unik di tiap sisi. Integrasikan perubahan sesuai kebijakan proyek. Jika kebijakan tidak jelas atau terjadi konflik, berhenti dan minta konfirmasi. Laporkan hasil tanpa melakukan push.
