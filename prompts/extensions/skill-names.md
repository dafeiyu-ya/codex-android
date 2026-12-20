---
id: extensions.skill-names
name: 仅按名称展示的技能
description: 只暴露明确设为只显示名称的技能 ID，不包含技能描述、正文或路径。
type: developer-supplement
status: active
applies_to:
- full-access
- insane
injection:
  stage: thread/start | thread/resume
  field: developerInstructions
  strategy: append
variables:
- skill_names
references:
- android/java/ai/codexia/Session.java
---
Additional skills listed by name only (explicit selection required): {{skill_names}}.
