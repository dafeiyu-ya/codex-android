---
id: feedback.filesystem.review-before-staging
name: 草稿超限提醒
description: 旧暂存总量超过限制时，提示先审核当前改动。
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
草稿总量已达限制，请先审核当前修改
