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
{{repo_path}}의 변경 사항을 검토하고 간결한 커밋 메시지를 작성한 뒤 다음 파일만 커밋한다: {{selected_files}}
