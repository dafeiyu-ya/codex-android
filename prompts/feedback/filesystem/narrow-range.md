---
id: feedback.filesystem.narrow-range
name: 缩小读取范围
description: 按行读取的结果超出字节预算时，要求缩小范围。
type: tool-feedback
status: active
applies_to:
- tool-response
injection:
  stage: item/tool/call
  field: result.contentItems[].text
  strategy: replace
variables: []
references:
- android/java/ai/codexia/ProjectReview.java
---
所选区间超过 64 KiB。缩小行号范围。
