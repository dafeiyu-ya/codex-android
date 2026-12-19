---
id: tools.android.clipboard-read
name: 读取剪贴板
description: 向模型说明“读取剪贴板”的用途及参数；仅开启基础设备工具和对应单项后注册。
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
tool_name: clipboard_read
---
Read foreground clipboard plain text with explicit confirmation. Do not request secrets.
