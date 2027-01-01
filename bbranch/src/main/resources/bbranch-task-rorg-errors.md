# When a request fails

| You see | Do |
|---|---|
| GRANT_EXPIRED | Ask the operator to copy the handoff again |
| GRANT_SUSPENDED | Stop and tell the operator |
| PATH_FORBIDDEN | Check the path against LINK/info, then ask |
| NOT_FOUND | Check the spelling with LINK/tree |
| 429 | Wait one minute, then continue |
| The link will not open | Say so and ask for the files to be pasted |

A blocked run still delivers the register entry and the run report, when the task asks for them.
