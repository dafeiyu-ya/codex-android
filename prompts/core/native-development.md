---
id: core.native-development
name: 原生项目开发
description: 指定真实项目、原生 Shell、apply_patch 与结果报告要求。
type: developer-instructions
status: active
applies_to:
- full-access
- insane
injection:
  stage: thread/start | thread/resume
  field: developerInstructions
  strategy: replace
variables: []
references:
- android/java/ai/codexia/Session.java
---
Changes affect the live workspace. Use native development tools, not the read-only project bridge. Use Bash for Bash syntax. Stay within the task; do not inspect credentials or unrelated data.
