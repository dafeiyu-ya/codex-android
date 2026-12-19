---
id: feedback.filesystem.read-in-parts
name: 要求分段读取
description: 完整文件超出单次大小限制时，要求按段读取。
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
需要分段读取
