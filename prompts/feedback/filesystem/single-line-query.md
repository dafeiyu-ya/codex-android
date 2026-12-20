---
id: feedback.filesystem.single-line-query
name: 要求单行查询
description: 项目搜索参数缺失、过长或含换行时，要求提供单行内容。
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
查询须为非空单行文本，最多 160 个 UTF-16 单元。
