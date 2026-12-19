---
id: feedback.filesystem.read-draft-first
name: 先读取当前草稿
description: 旧编辑工具继续修改未读取的草稿区段时要求先读取。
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
- android/java/ai/codexia/ProjectReview.java
---
Read the current draft region first
