---
id: modes.full-access
name: 完全访问
description: 完全访问未获特权命令授权，禁止请求额外系统身份。
type: developer-instructions
status: active
applies_to:
- full-access
injection:
  stage: thread/start | thread/resume
  field: developerInstructions
  strategy: append
variables: []
references:
- android/java/ai/codexia/Session.java
---
No privileged command authorization. Do not use android_exec or request elevated OS privileges.
