---
id: extensions.custom-command
name: 自定义指令补参
description: 仅自定义指令没有占位符且带额外参数时使用。用户自己的占位语法仍由原网关处理。
type: gateway-template
status: active
applies_to:
- commands
injection:
  stage: before-enqueue
  field: message
  strategy: render
variables:
- command_body
- arguments_text
references:
- gateway/gw/commands.mjs
---
{{command_body}}

{{arguments_text}}
