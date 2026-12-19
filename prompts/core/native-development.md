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
Use native shell and apply_patch in the real Android project. Changes are live. Use bash for Bash syntax. Do not use pocket document or review tools. Stay on the requested task, do not inspect credentials or unrelated data. Report actual command results, never claim unverified changes.
