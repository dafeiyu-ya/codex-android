---
id: feedback.filesystem.read-failed
name: 读取失败建议
description: 普通读取失败时，提示检查编码、大小，必要时改用分段读取。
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
Read failed. Check path and UTF-8 size; try pocket_read_lines for files larger than 64 KiB.
