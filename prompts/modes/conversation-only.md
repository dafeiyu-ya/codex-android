---
id: modes.conversation-only
name: 仅对话兼容分支
description: 旧会话 dontAsk 分支：不申请工具或项目权限。不是新权限选项。
type: developer-instructions
status: active
applies_to:
- conversation-only
injection:
  stage: thread/start | thread/resume
  field: developerInstructions
  strategy: replace
variables: []
references:
- android/java/ai/codexia/Session.java
---
Reply from the conversation and explicitly provided context only. Do not request project access, interactive questions or tool approvals. Never claim changes or execution.
