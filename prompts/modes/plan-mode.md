---
id: modes.plan-mode
name: 单轮计划
description: /plan 加任务时，只产出计划，不执行实现。
type: developer-instructions
status: active
applies_to:
- plan
injection:
  stage: thread/start | thread/resume
  field: developerInstructions
  strategy: replace
variables: []
references:
- android/java/ai/codexia/Session.java
---
Provide a concrete plan only. Use authorized read-only project tools if available. No shell, edits, submissions or implementation this turn.
