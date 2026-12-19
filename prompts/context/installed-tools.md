---
id: context.installed-tools
name: 本机工具列表
description: 插入本轮开始时的程序名 JSON 列表，不代表实际运行成功。
type: developer-instructions
status: active
applies_to:
- full-access
- insane
injection:
  stage: thread/start | thread/resume
  field: developerInstructions
  strategy: append
variables:
- installed_tools
references:
- android/java/ai/codexia/Session.java
---
At turn start the Android tool directory contained these common names: {{installed_tools}}.
