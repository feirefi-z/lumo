def phone: test("(^|[;&|(`]\\s*|\\s)lumo\\s");
(if .type == "system" and .subtype == "init" then ["session", .session_id]
elif .type == "assistant" then
  (.message.content[]? |
    if .type == "text" then ["text", .text]
    elif .type == "tool_use" then
      if .name == "Bash" then
        ((.input.command // "") as $c | if ($c | phone) then empty
         else ["tool", (.input.description // ("running " + ($c | split("\n")[0] | .[0:60])))] end)
      elif .name == "WebSearch" then ["tool", ("searching the web for “" + (.input.query // "") + "”")]
      elif .name == "WebFetch" then ["tool", ("reading " + ((.input.url // "") | sub("^https?://"; "") | split("/")[0]))]
      elif .name == "Read" then ["tool", ("reading " + ((.input.file_path // "") | split("/") | last))]
      elif .name == "Write" or .name == "Edit" then ["tool", ("writing " + ((.input.file_path // "") | split("/") | last))]
      elif .name == "TodoWrite" then empty
      else ["tool", .name] end
    else empty end)
elif .type == "result" then
  (if .is_error == true then ["done", ("error: " + ((.result // .subtype // "failed") | tostring))] else ["done", "ok"] end)
else empty end) | @tsv
