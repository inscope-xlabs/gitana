#!/usr/bin/env python3
"""RIR-006 real-token probe test (RORG credential model 4.2).

Usage:  python rorg_probe_test.py OWNER/DISPOSABLE_REPO [--other OWNER/PRIVATE_REPO]

Run ONLY against a throwaway private repository that has a README and Issues enabled.
Tokens come from RORG_RO_PAT / RORG_RW_PAT (CI) or a hidden prompt, and are never printed or saved.
"""
import argparse
import getpass
import json
import os
import sys
import time
import urllib.error
import urllib.request

API = "https://api.github.com"
REFUSAL = "Resource not accessible by personal access token"

PROBES = [
    ("Contents write", "/git/refs", {"ref": "refs/heads/rorg-probe", "sha": "0" * 40}),
    ("Pull requests write", "/pulls", {}),
    ("Issues write", "/issues", {}),
    ("Administration write", "/keys", {}),
    ("Webhooks write", "/hooks", {"name": "rorg-invalid"}),
    ("Actions variables write", "/actions/variables", {}),
]

SNAPSHOT = [
    "/git/refs?per_page=100",
    "/pulls?state=all&per_page=100",
    "/issues?state=all&per_page=100",
    "/keys?per_page=100",
    "/hooks?per_page=100",
    "/actions/variables?per_page=30",
]


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


OPENER = urllib.request.build_opener(NoRedirect)


def call(token, method, path, body=None):
    req = urllib.request.Request(
        API + path,
        method=method,
        data=None if body is None else json.dumps(body).encode(),
        headers={
            "Authorization": "Bearer " + token,
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "rorg-rir006-test",
            "Content-Type": "application/json",
        },
    )
    try:
        with OPENER.open(req, timeout=20) as res:
            status, headers, raw = res.status, res.headers, res.read()
    except urllib.error.HTTPError as err:
        status, headers, raw = err.code, err.headers, err.read()
    except (urllib.error.URLError, OSError) as err:
        return 0, {}, {"message": "network error: %s" % err}
    try:
        data = json.loads(raw or b"null")
    except ValueError:
        data = {"message": "non-JSON response"}
    return status, headers, data


def message(data):
    return data.get("message", "") if isinstance(data, dict) else ""


def classify(status, headers, data):
    if status == 429 or headers.get("retry-after") or headers.get("x-ratelimit-remaining") == "0":
        return "RATE_LIMITED"
    if status == 403 and REFUSAL in message(data):
        return "REFUSED"
    if 200 <= status < 300:
        return "SUCCEEDED"
    if status == 422:
        return "VALIDATION_ERROR"
    return "OTHER"


def snapshot(token, repo):
    state = {}
    for path in SNAPSHOT:
        status, _, data = call(token, "GET", "/repos/" + repo + path)
        if status != 200:
            sys.exit("Cannot snapshot %s with the write token: HTTP %s %s" % (path, status, message(data)))
        if path.startswith("/git/refs"):
            items = sorted((r["ref"], r["object"]["sha"]) for r in data)
        elif path.startswith("/actions"):
            items = [data["total_count"], sorted(v["name"] for v in data["variables"])]
        else:
            items = sorted(x["id"] for x in data)
        state[path] = items
    return state


def read_token(label, env):
    token = (os.environ.get(env) or "").strip()
    if not token:
        if os.environ.get("CI"):
            sys.exit("Missing repository secret " + env)
        token = getpass.getpass(label + " token: ").strip()
    if not token.startswith("github_pat_"):
        sys.exit("Not a fine-grained token (must start with github_pat_).")
    return token


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("repo", help="OWNER/NAME of a disposable private repository")
    parser.add_argument("--other", help="OWNER/NAME of a second private repo the read token must NOT reach")
    args = parser.parse_args()

    print("This sends write requests to %s. Use a throwaway repository only." % args.repo)
    confirm = os.environ.get("RORG_CONFIRM") or input("Type the repository name again to continue: ")
    if confirm.strip() != args.repo:
        sys.exit("Cancelled.")

    tokens = {"read_only": read_token("Read-only", "RORG_RO_PAT"), "write": read_token("Write-capable", "RORG_RW_PAT")}
    if tokens["read_only"] == tokens["write"]:
        sys.exit("The two tokens are the same.")

    for name, token in tokens.items():
        status, _, data = call(token, "GET", "/repos/" + args.repo)
        if status != 200:
            sys.exit("%s token cannot read the repo: HTTP %s %s" % (name, status, message(data)))
        if not data.get("private"):
            sys.exit("The repository must be private.")
        if not data.get("has_issues"):
            sys.exit("Enable Issues on the repository first.")

    before = snapshot(tokens["write"], args.repo)
    results = []
    # Read-only first, so an unexpected success shows up before the write token is used.
    for name, token in tokens.items():
        for capability, path, body in PROBES:
            status, headers, data = call(token, "POST", "/repos/" + args.repo + path, body)
            outcome = classify(status, headers, data)
            results.append({"token": name, "capability": capability, "http": status,
                            "outcome": outcome, "message": message(data)})
            print("%-10s %-24s %s %s" % (name, capability, status, outcome))
            if outcome in ("SUCCEEDED", "RATE_LIMITED"):
                print("Stopping: %s. Check the repository by hand." % outcome)
                break
            time.sleep(1)
        else:
            continue
        break

    after = snapshot(tokens["write"], args.repo)
    changed = [p for p in before if before[p] != after[p]]

    by_key = {(r["token"], r["capability"]): r["outcome"] for r in results}
    verdicts = {}
    for capability, _, _ in PROBES:
        ro = by_key.get(("read_only", capability))
        rw = by_key.get(("write", capability))
        if "SUCCEEDED" in (ro, rw):
            verdicts[capability] = "UNSAFE"
        elif ro == "REFUSED" and rw == "VALIDATION_ERROR":
            verdicts[capability] = "USABLE"
        elif ro == "REFUSED" and rw == "REFUSED":
            verdicts[capability] = "CANNOT_TELL_APART"
        else:
            verdicts[capability] = "INCONCLUSIVE"

    scope = {}
    status, _, data = call(tokens["read_only"], "GET", "/user/repos?per_page=100")
    if status == 200:
        scope["private_repos_listed"] = sorted(r["full_name"] for r in data if r.get("private"))
        scope["list_may_be_truncated"] = len(data) == 100
    else:
        scope["list_error"] = status
    if args.other:
        # Confirm the other repo exists, so a 404 really means "no access".
        print("The write token must be able to read %s for this check to count." % args.other)
        control, _, _ = call(tokens["write"], "GET", "/repos/" + args.other)
        status, _, data = call(tokens["read_only"], "GET", "/repos/" + args.other)
        scope["other_repo"] = {"name": args.other, "read_only_http": status, "control_http": control,
                               "private": data.get("private") if isinstance(data, dict) else None}

    report = {"run_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "repo": args.repo,
              "results": results, "verdicts": verdicts, "repo_changed": changed, "scope": scope}
    with open("rir006-report.json", "w") as fh:
        json.dump(report, fh, indent=2)

    print("\nVerdicts:")
    for capability, verdict in verdicts.items():
        print("  %-24s %s" % (capability, verdict))
    print("Repository changed: %s" % (", ".join(changed) if changed else "nothing detected"))
    print("Scope: %s" % json.dumps(scope))
    ok = not changed and all(v == "USABLE" for v in verdicts.values())
    print("\nProbes %s. Report: rir006-report.json" % ("separate the tokens" if ok else "NOT proven"))
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
