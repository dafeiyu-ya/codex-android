---
id: tools.diagnostics.read-sample
name: 测试文件读取
description: 临时测试线程的工具说明，不是正式项目文件读取。
type: tool-description
status: active
applies_to:
- diagnostic-thread
injection:
  stage: thread/start
  field: dynamicTools[].description
  strategy: replace
variables: []
references:
- android/java/ai/codexia/SampleRead.java
tool_name: pocket_read_sample
---
Read the Android app's temporary test file. Only use when the user explicitly requests pocket_read_sample. No arguments.
