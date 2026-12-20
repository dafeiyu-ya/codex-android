---
id: tools.filesystem.search-files
name: 项目搜索
description: 限制搜索范围与字面量匹配。工具是否执行仍由会话和授权决定。 新线程可注册，仅只读工作方式接通项目桥。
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
Search project text under a relative directory (. for root). Case-sensitive single-line literal, up to 160 UTF-16 units and 80 hits.
