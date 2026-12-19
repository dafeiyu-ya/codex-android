---
id: conversation.continue-interrupted
name: 中断后继续
description: 用户点击中断任务的继续按钮时发送，不是自动重发。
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
上一轮被系统中断了，请从断开的地方接着做完。
