---
id: tools.filesystem.search-files
name: 项目搜索
description: 限制搜索范围与字面量匹配。工具是否执行仍由会话和授权决定。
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
tool_name: pocket_search
---
Request a project text search under a directory (or . for root). Case-sensitive literal query, bounded matching lines.
