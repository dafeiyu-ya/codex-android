---
id: tools.android.device-status
name: 设备状态
description: 向模型说明“设备状态”的用途及参数；仅开启基础设备工具和对应单项后注册。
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
tool_name: device_status
---
Report battery, screen-on state, power saving, free storage, device and Android version on request.
