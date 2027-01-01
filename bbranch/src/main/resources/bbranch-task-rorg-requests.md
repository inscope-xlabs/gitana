# Requests

| Need | Open |
|---|---|
| Scope and end time | LINK/info |
| Folder listing | LINK/tree?path=<folder> |
| Next page of a listing | add &cursor=<nextCursor> |
| One file | LINK/file?path=<file>&format=json |

## Using a file in a patch

- The text is in the "content" field. Turn each \n into a line break.
- The first line is line 1. Count lines from there for hunk headers.
- Copy context lines exactly, including spaces.
- If the text looks rewrapped or shortened, do not patch it. Report it.
- Files over 1 MiB are refused as JSON.
