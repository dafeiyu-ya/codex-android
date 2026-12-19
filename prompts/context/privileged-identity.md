---
id: context.privileged-identity
name: 授权执行身份
description: 填入已核验的 Shizuku 或 Root 身份及 UID，仅说明身份，不授予权限。
type: developer-instructions
status: active
applies_to:
- insane
injection:
  stage: thread/start | thread/resume
  field: developerInstructions
  strategy: append
variables:
- device_source
references:
- android/java/ai/codexia/Session.java
---
Privileged command execution is authorized via {{device_source}}.
