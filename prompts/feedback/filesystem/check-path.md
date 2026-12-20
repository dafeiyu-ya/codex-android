---
id: feedback.filesystem.check-path
name: 检查项目相对路径
description: 访问文件系统失败时给出相对路径提示，不暴露异常原文。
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
路径不可用。检查项目相对路径。
