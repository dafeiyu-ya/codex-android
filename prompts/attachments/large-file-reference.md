---
id: attachments.large-file-reference
name: 大附件路径提示
description: 输入框构造大附件的路径引用；是否接受附件由原有大小检查决定。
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
- file_size
references:
- android/java/ai/codexia/ui/model/ComposerTextUtil.java
---
[附件：{{file_path}} · {{file_size}}，文件较大没有直接读入，需要时按路径读取]
