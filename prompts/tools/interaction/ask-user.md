---
id: tools.interaction.ask-user
name: 询问项目决策
description: 提问建议 0–6 个选项，客户端声明并校验最多 8 项。拒绝不触发额外授权。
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
Ask only for a needed project decision. Allow refusal. Prefer 0–6 options (maximum 8). Never ask for credentials, tokens or permissions.
