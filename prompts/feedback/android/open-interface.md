---
id: feedback.android.open-interface
name: 打开不等于发出
description: 仅打开系统界面，不得将其报告为已发送或保存。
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
- android/java/ai/codexia/DeviceTools.java
---
已打开系统界面，不表示已发送或保存
