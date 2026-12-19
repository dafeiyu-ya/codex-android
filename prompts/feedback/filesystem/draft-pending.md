---
id: feedback.filesystem.draft-pending
name: 草稿待审核
description: 旧草稿暂存成功后，提醒尚未落盘，应在需要时提交审核。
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
Draft pending user review. Nothing saved. Group related edits then call pocket_review if available. Do not claim a write.
