---
id: feedback.filesystem.plan-read-only
name: 只读分析拒绝改动
description: 分析模式收到修改请求时，告知模型不可编辑或暂存。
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
Planning only. No file changes or proposals allowed.
