---
id: feedback.filesystem.read-before-edit
name: 修改前读取
description: 原文件已变化或缺少之前的读取结果时，提醒重新读取。
type: tool-feedback
status: compatibility
applies_to:
- legacy-drafts
injection:
  stage: item/tool/call
  field: result.contentItems[].text
  strategy: replace
variables: []
references:
- android/java/ai/codexia/WorkspaceFiles.java
---
请先读取文件，或文件已变化
