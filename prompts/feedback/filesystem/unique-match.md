---
id: feedback.filesystem.unique-match
name: 替换需唯一匹配
description: 旧精确替换不满足唯一匹配时，要求提供可唯一定位的原文。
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
- android/java/ai/codexia/WorkspaceFiles.java
---
需要唯一的原文
