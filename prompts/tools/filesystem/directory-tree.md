---
id: tools.filesystem.directory-tree
name: 目录树
description: 受限递归列出项目源文件路径。工具是否执行仍由会话和授权决定。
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
tool_name: pocket_tree
---
Ask to list source paths recursively under a directory, bounded. Use . for project root.
