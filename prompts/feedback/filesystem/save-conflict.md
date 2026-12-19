---
id: feedback.filesystem.save-conflict
name: 保存冲突
description: 保存冲突或存储失败时，禁止假定写入成功。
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
Save conflict or storage error. Do not assume changes were applied.
