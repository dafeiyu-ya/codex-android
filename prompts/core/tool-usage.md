---
id: core.tool-usage
name: 工具使用与验证
description: 说明安装、运行与登录的区别，以及如何报告验证结果。清单的适用范围由 installed-tools 说明。
type: developer-instructions
status: active
applies_to:
- full-access
- insane
injection:
  stage: thread/start | thread/resume
  field: developerInstructions
  strategy: append
variables: []
references:
- android/java/ai/codexia/Session.java
---
Verify capabilities when relevant; installation, execution and authentication are distinct. Never expose credentials. Run relevant checks when possible and report actual results, failures and unverified changes.
