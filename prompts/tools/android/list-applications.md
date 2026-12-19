---
id: tools.android.list-applications
name: 可启动应用列表
description: 向模型说明“可启动应用列表”的用途及参数；仅开启基础设备工具和对应单项后注册。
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
tool_name: app_list
---
List visible launchable apps by package or label substring. Use empty query for all visible apps.
