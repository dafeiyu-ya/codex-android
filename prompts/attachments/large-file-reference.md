---
id: attachments.large-file-reference
name: 大附件路径提示
description: 仅保留旧草稿和大文件历史标记兼容。超限附件不自动改为路径发送。
type: history-reference
status: compatibility
applies_to:
- historical-attachment
injection:
  stage: draft-recovery
  field: attachment-label
  strategy: render
variables:
- file_path
- file_size
references:
- android/java/ai/codexia/ui/model/ComposerTextUtil.java
---
[附件：{{file_path}} · {{file_size}}，文件较大没有直接读入，需要时按路径读取]
