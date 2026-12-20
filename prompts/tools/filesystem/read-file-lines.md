---
id: tools.filesystem.read-file-lines
name: 分段读取
description: 描述行号范围、行数及字节限制。工具是否执行仍由会话和授权决定。 新线程可注册，仅只读工作方式接通项目桥。
type: tool-description
status: active
applies_to:
- new-thread
injection:
  stage: thread/start
  field: dynamicTools[].description
  strategy: replace
variables: []
references:
- android/java/ai/codexia/WorkspaceFiles.java
tool_name: pocket_read_lines
---
Request a 1-based inclusive range of lines in a UTF-8 source, up to 400 lines or 64 KiB per request. File limit 1 MiB.
