---
id: tools.filesystem.review-changes
name: 批量审核
description: 送审并依据结果判断是否保存。保留旧接口及测试，正式新线程过滤此工具。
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
tool_name: pocket_review
---
Submit all staged changes as a batch. The Android client checks project grants or requests review. Wait for the save result. Do not retry if declined.
