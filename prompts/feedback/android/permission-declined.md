---
id: feedback.android.permission-declined
name: 拒绝单次命令
description: 用户拒绝本次命令后返回模型，防止改用其他工具重试。
type: tool-feedback
status: active
applies_to:
- tool-response
injection:
  stage: item/tool/call
  field: result.contentItems[].text
  strategy: replace
variables: []
references:
- android/java/ai/codexia/Session.java
---
未获本次授权，命令未执行。请勿改用其他工具重试。
