---
id: tools.interaction.ask-user
name: 询问项目决策
description: 描述模型可询问的内容及可选答案限制。
type: tool-description
status: active
applies_to:
- new-thread
injection:
  stage: thread/start
  field: dynamicTools[].description
  strategy: replace
variables: []
references:
- android/java/ai/codexia/TurnQuestion.java
tool_name: pocket_ask
---
Ask for a project decision when necessary. The user can decline. Never ask for credentials, tokens or permissions. Provide 0 to 6 choices.
