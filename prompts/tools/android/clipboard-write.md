---
id: tools.android.clipboard-write
name: 写入剪贴板
description: 向模型说明“写入剪贴板”的用途及参数；仅开启基础设备工具和对应单项后注册。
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
tool_name: clipboard_write
---
Copy the supplied text to Android clipboard with confirmation.
