---
id: tools.filesystem.propose-create
name: 拟议新建
description: 暂存新文件，不覆盖现有文件。保留旧接口及测试，正式新线程过滤此工具。
type: tool-description
status: compatibility
applies_to:
- legacy-registration
injection:
  stage: thread/start
  field: dynamicTools[].description
  strategy: replace
variables: []
references:
- android/java/ai/codexia/WorkspaceFiles.java
tool_name: pocket_propose_create
---
Stage a new UTF-8 file including new parent directories. Does not overwrite. No write until review.
