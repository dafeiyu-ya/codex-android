---
id: drafts.git.ko.commit-selected-files
name: 提交所选文件 · ko
description: Git 面板点击「让 Codex 写说明并提交」时填入输入框，限定文件范围；需用户手动发送。
type: user-draft
status: active
applies_to:
- git-panel
injection:
  stage: composer
  field: draft
  strategy: render
variables:
- repo_path
- selected_files
references:
- android/java/ai/codexia/ui/files/WorkspaceGitPanel.java
locale: ko
translation_of: drafts.git.commit-selected-files
---
{{repo_path}}에 있는 이 파일들의 변경을 보고 간결한 커밋 메시지를 써서 이것들만 커밋해 주세요: {{selected_files}}
