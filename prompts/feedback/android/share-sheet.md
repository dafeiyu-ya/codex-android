---
id: feedback.android.share-sheet
name: 分享未确认
description: 仅打开了分享面板，不得宣称接收方已收到文件。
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
已打开系统分享面板，未确认发送
