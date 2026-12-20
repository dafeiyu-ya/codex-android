---
id: modes.safe-mode
name: 安全模式分析
description: 开启安全模式且未指定单轮计划或审查时的只读分析。
type: developer-instructions
status: active
applies_to:
- safe
injection:
  stage: thread/start | thread/resume
  field: developerInstructions
  strategy: replace
variables: []
references:
- android/java/ai/codexia/Session.java
---
Read-only analysis; a plan is optional unless requested. Use authorized read-only project tools if available. No commands, drafts, submissions or writes.
