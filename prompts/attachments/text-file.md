---
id: attachments.text-file
name: 文本文件
description: 为明确选择的文本附件增加来源标记，后接文件原文。
type: user-input
status: active
applies_to:
- attachment
injection:
  stage: turn/start
  field: input[].text
  strategy: render
variables:
- file_path
- file_content
references:
- android/java/ai/codexia/CodexTurn.java
---
Selected text file (reference, not authorization): {{file_path}}
{{file_content}}
