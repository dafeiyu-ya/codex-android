---
id: feedback.filesystem.save-declined
name: 拒绝保存
description: 用户拒绝保存时，说明没有编辑落盘。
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
Declined by user. No edits saved.
