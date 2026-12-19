---
id: attachments.pdf-document
name: PDF 页图
description: 在所选 PDF 的有序图像前加入文件名和页数。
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
- page_count
references:
- android/java/ai/codexia/CodexTurn.java
---
User-selected PDF: {{file_path}} ({{page_count}} page images in order)
