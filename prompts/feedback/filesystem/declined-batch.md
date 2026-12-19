---
id: feedback.filesystem.declined-batch
name: 禁止重试已拒绝的批次
description: 旧草稿流程中用户已拒绝时，阻止模型本轮再次暂存。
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
The user declined the previous batch; do not stage again this turn.
