---
id: tools.android.open-application
name: 打开系统界面或应用
description: 向模型说明“打开系统界面或应用”的用途及参数；仅开启基础设备工具和对应单项后注册。
type: tool-description
status: active
applies_to:
- new-thread
- device-enabled
injection:
  stage: thread/start
  field: dynamicTools[].description
  strategy: replace
variables: []
references:
- android/java/ai/codexia/DeviceTools.java
tool_name: open
---
Open an Android UI, never auto-send. kind: url, map, dial, email, sms, calendar_event, share_text, app. Supply JSON string in parameters, e.g. {"url":"https://example.org"}. Other fields: query, number, to, body, subject, title, description, location, start, end, all_day, text, package.
