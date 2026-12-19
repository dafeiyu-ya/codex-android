---
id: feedback.filesystem.deferred-review
name: 审核延后
description: 旧审核流程推迟到本轮结束时，告知模型未保存。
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
Deferred to user review after the turn; not saved
