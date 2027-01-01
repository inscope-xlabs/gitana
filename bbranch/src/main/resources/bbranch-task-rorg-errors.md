# When a request fails

| You see | Do |
|---|---|
| A blank or generic failure | Add &soft_errors=1 and open it again |
| GATEWAY_TOKEN_UNAVAILABLE | Tell the operator the gateway's GitHub token needs setting |
| "retryable": true | Open it again once |
| GRANT_EXPIRED | Ask the operator to copy the handoff again |
| GRANT_SUSPENDED | Stop and tell the operator |
| PATH_FORBIDDEN | Check the path against LINK/info, then ask |
| NOT_FOUND | Check the spelling with LINK/tree |
| 429 | Wait one minute, then continue |
| The link will not open | Say so and ask for the files to be pasted |

A blocked run still delivers the register entry and the run report, when the task asks for them.
