---
id: extensions.skill-injection
name: Skills 参考内容
description: 用户明确选择 /skill 后，拼接请求、技能目录和技能正文。
type: gateway-template
status: active
applies_to:
- extensions
injection:
  stage: before-enqueue
  field: message
  strategy: render
variables:
- user_request
- skill_name
- skill_content
references:
- gateway/gw/extensions.mjs
---
{{user_request}}

用户所选的参考文档 {{skill_name}}/SKILL.md：
{{skill_content}}
