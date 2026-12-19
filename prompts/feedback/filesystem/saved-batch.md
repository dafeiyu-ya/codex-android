---
id: feedback.filesystem.saved-batch
name: 批量保存完成
description: 明确保存数量，并提示尚未执行命令。
type: tool-feedback
status: compatibility
applies_to:
- legacy-drafts
injection:
  stage: item/tool/call
  field: result.contentItems[].text
  strategy: replace
variables:
- file_count
references:
- android/java/ai/codexia/ProjectReview.java
---
Saved with user authorization: {{file_count}} file(s). No commands were run.
