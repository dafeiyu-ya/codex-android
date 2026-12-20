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
Open UI only; never auto-send. Pass parameters as a JSON string. Fields by kind: url(url), map(query), dial(number), email(to,subject,body), sms(number,body), calendar_event(title,description,location,start,end,all_day), share_text(text), app(package).
