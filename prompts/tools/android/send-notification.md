---
id: tools.android.send-notification
name: 本机通知
description: 向模型说明“本机通知”的用途及参数；仅开启基础设备工具和对应单项后注册。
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
tool_name: notify
---
Post a local notification after confirmation. Supply title and text; at least one must be non-empty.
