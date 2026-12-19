---
id: feedback.android.single-command
name: 要求直接调用系统工具
description: 命令程序名或路径不被支持时，要求直接调用单个 Android 系统工具。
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
- android/java/ai/codexia/AndroidCommand.java
---
请直接指定 /system/bin 下的单个系统工具，不使用解释器或二次提权
