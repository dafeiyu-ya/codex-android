---
id: tools.filesystem.propose-edit
name: 拟议编辑
description: 对本轮已读文本提出修改。保留旧接口及测试，正式新线程过滤此工具。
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
tool_name: pocket_propose_edit
---
Stage a unique exact replacement in text read this turn. Use current draft for further edits. No write until review.
