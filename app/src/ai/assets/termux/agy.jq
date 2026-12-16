(if .event == "init" then ["session", (.conversation_id // .init.conversation_id // "")]
elif .event == "step_update" then
  (.step_update |
    if .step_type == "agent_response" and ((.text_delta // "") != "") then ["delta", .text_delta]
    elif .step_type == "tool" and .state == "ACTIVE" and (.tool_info != null or .tool_name != null) then
      ["tool", ((.tool_name // .tool_info.name // "tool") + " " +
        ((.tool_info.parameters // {}) | (.description // .Description // .command // .CommandLine // .query // .url // "") | tostring))]
    else empty end)
elif .event == "result" then
  (if .result.status == "SUCCESS" then ["done", "ok"]
   else ["done", ("error: " + ((.result.error.message // .result.status // "failed") | tostring))] end)
else empty end) | @tsv
