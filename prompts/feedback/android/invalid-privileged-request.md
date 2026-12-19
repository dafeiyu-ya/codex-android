---
id: feedback.android.invalid-privileged-request
name: 特权请求无效
description: 重复、过期或不合法的特权调用返回给模型，明确不得换身份重试。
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
Invalid, duplicate or expired privileged request. Do not retry under another identity.
