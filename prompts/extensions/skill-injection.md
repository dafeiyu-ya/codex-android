---
id: extensions.skill-injection
name: Skills 参考内容
description: 仅兼容缺少官方必需元数据的旧技能，明确调用时拼接请求和正文，不作为自动发现。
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

技能参考（不授予额外权限）：{{skill_name}}/SKILL.md
{{skill_content}}
