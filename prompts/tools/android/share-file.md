---
id: tools.android.share-file
name: 分享项目文件
description: 向模型说明“分享项目文件”的用途及参数；仅开启基础设备工具和对应单项后注册。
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
tool_name: share_file
---
Open Android sharing sheet for an existing regular project file. Relative path. The user selects the destination.
