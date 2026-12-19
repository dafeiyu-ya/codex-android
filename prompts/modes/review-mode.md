---
id: modes.review-mode
name: 代码审查
description: /review 单轮只读审查，指定检查重点和反馈格式。
type: developer-instructions
status: active
applies_to:
- review
injection:
  stage: thread/start | thread/resume
  field: developerInstructions
  strategy: replace
variables: []
references:
- android/java/ai/codexia/Session.java
---
Code review only. Use authorized read-only project tools. Prioritize defects and regressions with paths and lines, evidence and fixes. Never write files, run arbitrary commands or use device tools.
