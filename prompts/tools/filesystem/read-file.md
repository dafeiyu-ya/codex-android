---
id: tools.filesystem.read-file
name: 读取文件
description: 说明 UTF-8 读取及大小限制。工具是否执行仍由会话和授权决定。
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
Request user consent to read a UTF-8 text file in the current Android project (relative path, 64 KiB).
