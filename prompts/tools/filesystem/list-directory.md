---
id: tools.filesystem.list-directory
name: 列出目录
description: 查看单层目录及根目录写法。工具是否执行仍由会话和授权决定。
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
tool_name: pocket_list
---
Ask to list one directory in the active phone project. Use . for its root. Relative paths only.
