---
id: tools.filesystem.read-file
name: 读取文件
description: 说明 UTF-8 读取及大小限制。工具是否执行仍由会话和授权决定。 新线程可注册，仅只读工作方式接通项目桥。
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
tool_name: pocket_read
---
Read authorized project text (relative path, UTF-8, up to 64 KiB).
