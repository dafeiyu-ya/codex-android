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
Read failed. Check the project path, UTF-8 encoding and file size. For files over 64 KiB and up to 1 MiB, use pocket_read_lines.
