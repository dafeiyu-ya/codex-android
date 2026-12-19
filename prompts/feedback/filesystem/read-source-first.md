---
id: feedback.filesystem.read-source-first
name: 先读取原文
description: 旧编辑工具没有本轮精确原文时，要求先读目标区段。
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
Read the exact source region in this turn first
