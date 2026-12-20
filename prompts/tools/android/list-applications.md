---
id: tools.android.list-applications
name: 可启动应用列表
description: 按包名或标签筛选系统可见且可启动的应用，返回上限 150；达到上限时 limited 为真。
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
List up to 150 visible launchable apps. Filter by package or label substring; empty query disables filtering. Check limited.
