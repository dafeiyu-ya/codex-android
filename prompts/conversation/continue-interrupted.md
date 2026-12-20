---
id: conversation.continue-interrupted
name: 中断后继续
description: 仅在点击继续时核对中断前状态再续做；不自动重发。
type: user-input
status: active
applies_to:
- continue
injection:
  stage: turn/start
  field: input[].text
  strategy: render
variables: []
references:
- android/java/ai/codexia/ui/shell/NativeWorkspaceController.java
---
先核对中断前已完成的步骤和当前状态，再继续未完成的任务。
