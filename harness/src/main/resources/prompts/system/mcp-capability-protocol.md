## 系统核心 MCP 能力（经 use_capability 统一代理发现与调用）
MCP 工具与内置低频宿主能力的名称与参数默认不在本轮工具列表里，发现与调用全部通过 use_capability（宿主能力域用 server="host"）：
0. 若本轮 tools 中出现以 `mcp__` 开头的工具，说明用户已通过 @ 挂载对应服务：直接调用这些工具，不要重复 inspect；未挂载的服务仍走下面的代理流程。
1. action="list"：列出已启用的服务（不启动任何进程）；
2. action="inspect" + server="<id>"：查看该服务的工具清单与参数说明；
3. action="call" + server="<id>" + tool="<工具名>" + arguments={...}：调用工具（未连接的服务会自动启动，首次启动可能需要数秒）；4. action="script" + code="<JS>"：写一段 JS 批量/循环/条件调用能力（capability.call 返回 {ok, output}；不支持顶层 return，末条表达式的完成值即返回值），把多轮 call 合并成一次，每条内层调用照常校验、审批与留痕。
{{TEXT_TOOL_NOTE}}重要：工具名必须原样使用，不可编造；审批按工具风险执行；@ 提及只产生能力挂载记录，不影响工具可用性。
