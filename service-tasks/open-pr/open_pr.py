#!/usr/bin/env python3
"""Promote the validated work of a Build Branch task to a clean branch and open a pull request.

The task branch is never the PR head. Safe to run again after any failure: all state is
read back from the remote. Standard library only; needs git.
"""
import argparse, json, os, re, shutil, subprocess, sys, tempfile, time
import urllib.error, urllib.parse, urllib.request

TRAILER = "Promoted-From: "
SHA = re.compile(r"^[0-9a-f]{40}$")
RETRIES = 4


class Stop(Exception):
    def __init__(self, code, message, fix):
        super().__init__(message)
        self.code, self.fix = code, fix


def git(repo, *args, check=True, data=None):
    run = subprocess.run(["git", "-C", repo, "-c", "core.quotePath=false", *args],
                         input=data, capture_output=True)
    if check and run.returncode:
        raise Stop("GIT_FAILED", f"git {args[0]}: {run.stderr.decode(errors='replace').strip()}",
                   "Fix the reported git problem and run again.")
    return run


def out(repo, *args):
    return git(repo, *args).stdout.decode(errors="replace").strip()


def retrying(action):
    """Run action, waiting 2, 4, 8 seconds between transient failures."""
    for attempt in range(RETRIES):
        try:
            return action()
        except Transient as err:
            if attempt == RETRIES - 1:
                raise Stop("NETWORK", str(err), "Check the connection and run again.")
            time.sleep(float(os.environ.get("OPEN_PR_BACKOFF", "2")) * 2 ** attempt)


class Transient(Exception):
    pass


def read_config(path):
    config = {"base_branch": "main", "exclude": "", "draft": "yes"}
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            match = re.match(r"^\s*([a-z_]+)\s*:\s*(.*?)\s*$", line)
            if match and match.group(2):
                config[match.group(1)] = match.group(2)
    for key in ("source_branch", "validated_head", "title"):
        if not config.get(key) or "<" in config.get(key, ""):
            raise Stop("CONFIG", f"run-config is missing '{key}'.", "Fill in run-config.md and run again.")
    if not re.match(r"^bbranch/task-[a-z0-9]+$", config["source_branch"]):
        raise Stop("CONFIG", "source_branch must look like bbranch/task-<id>.", "Correct source_branch.")
    if not SHA.match(config["validated_head"]):
        raise Stop("CONFIG", "validated_head must be the full 40-character commit SHA.", "Copy the full SHA.")
    return config


def fetch(repo, branch, required=True):
    def once():
        run = git(repo, "fetch", "--quiet", "--no-tags", "origin",
                  f"+refs/heads/{branch}:refs/remotes/origin/{branch}", check=False)
        if not run.returncode:
            return out(repo, "rev-parse", f"refs/remotes/origin/{branch}")
        error = run.stderr.decode(errors="replace")
        if "couldn't find remote ref" in error:
            if required:
                raise Stop("MISSING_BRANCH", f"Branch {branch} is not on origin.", "Check the branch name.")
            return None
        raise Transient(error.strip())
    return retrying(once)


def matches(path, rules):
    return any(path == r or path.startswith(r.rstrip("/") + "/") for r in rules if r)


def select_files(repo, config, base, head):
    """The task's changed files, checked against the scope its own contract grants."""
    task_id = config["source_branch"].split("/", 1)[1]
    raw = git(repo, "show", f"{head}:.bbranch/tasks/{task_id}/contract.json", check=False)
    if raw.returncode:
        raise Stop("NO_CONTRACT", "The source branch has no task contract.", "Use a Build Branch task branch.")
    contract = json.loads(raw.stdout)
    artifacts = contract.get("delivery", {}).get("required_artifacts", [])
    policy = contract.get("policy", {})
    scope = [a["path"] for a in artifacts] + policy.get("approved_write_paths", [])
    exclude = [p.strip() for p in config["exclude"].split(",") if p.strip()]

    merge_base = out(repo, "merge-base", base, head)
    changed = git(repo, "diff", "--name-only", "--no-renames", "-z", merge_base, head).stdout
    changed = [p for p in changed.decode().split("\0") if p]
    files = [p for p in changed if not p.startswith(".bbranch/") and not matches(p, exclude)]

    outside = [p for p in files if not matches(p, scope) or matches(p, policy.get("denied_paths", []))]
    if outside:
        raise Stop("OUT_OF_SCOPE", "Changes outside the task's approved paths: " + ", ".join(outside),
                   "Review them. To leave them out of the PR, add them to 'exclude'.")
    missing = [a["path"] for a in artifacts if a.get("required", True)
               and git(repo, "cat-file", "-e", f"{head}:{a['path']}", check=False).returncode]
    if missing:
        raise Stop("MISSING_DELIVERABLE", "Required deliverables are absent: " + ", ".join(missing),
                   "Finish the source task, validate it and update validated_head.")
    return merge_base, files


def build_commit(repo, config, base, head, merge_base, files):
    """Replay the selected changes onto the latest base in a throwaway worktree."""
    patch = git(repo, "diff", "--binary", "--full-index", "--no-renames", merge_base, head, "--", *files).stdout
    folder = tempfile.mkdtemp(prefix="open-pr-")
    tree = os.path.join(folder, "tree")
    try:
        git(repo, "worktree", "prune")
        git(repo, "worktree", "add", "--quiet", "--detach", tree, base)
        if git(tree, "apply", "--3way", "--index", "--whitespace=nowarn", "-", check=False, data=patch).returncode:
            conflicts = out(tree, "diff", "--name-only", "--diff-filter=U") or ", ".join(files)
            raise Stop("CONFLICT", "The work no longer applies to the base: " + conflicts.replace("\n", ", "),
                       "Update the task branch from the base, validate again and set the new validated_head.")
        if not git(tree, "diff", "--cached", "--quiet", check=False).returncode:
            return None
        identity = [] if git(tree, "config", "user.email", check=False).stdout else [
            "-c", "user.name=Build Branch", "-c", "user.email=build-branch@users.noreply.github.com"]
        message = f"{config['title']}\n\n{TRAILER}{config['source_branch']}@{head}\n"
        git(tree, *identity, "commit", "--quiet", "--no-verify", "-m", message)
        commit = out(tree, "rev-parse", "HEAD")
        extra = set(out(tree, "diff", "--name-only", "--no-renames", base, commit).split("\n")) - set(files)
        if extra:
            raise Stop("IMPURE", "Unexpected files in the new commit: " + ", ".join(sorted(extra)), "Report this.")
        return commit
    finally:
        git(repo, "worktree", "remove", "--force", tree, check=False)
        shutil.rmtree(folder, ignore_errors=True)


def choose_branch(repo, config, base):
    """Pick pr/<task-id>. Never overwrite a branch that holds anyone else's commit."""
    stem = "pr/" + config["source_branch"].split("/", 1)[1]
    for number in range(1, 10):
        name = stem if number == 1 else f"{stem}-{number}"
        tip = fetch(repo, name, required=False)
        if tip is None:
            return name, None, False
        messages = git(repo, "log", "--format=%B%x00", f"{base}..{tip}").stdout.decode(errors="replace")
        commits = [m for m in messages.split("\0") if m.strip()]
        marker = TRAILER + config["source_branch"] + "@"
        if commits and all(marker in m for m in commits):
            return name, tip, marker + config["validated_head"] in commits[0]
    raise Stop("BRANCH_BUSY", f"{stem} and its variants are all in use.", "Delete old pr/ branches.")


def push(repo, commit, branch, old_tip):
    def once():
        lease = f"--force-with-lease=refs/heads/{branch}:{old_tip or ''}"
        run = git(repo, "push", "--quiet", lease, "origin", f"{commit}:refs/heads/{branch}", check=False)
        if run.returncode:
            error = run.stderr.decode(errors="replace").strip()
            if "stale info" in error or "rejected" in error:
                raise Stop("PUSH_REJECTED", error, "The remote branch changed or is protected. Run again.")
            raise Transient(error)
    retrying(once)


class GitHub:
    def __init__(self, slug):
        self.slug = slug
        self.api = os.environ.get("GITHUB_API_URL", "https://api.github.com")
        self.token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")

    def call(self, path, body=None):
        def once():
            headers = {"Accept": "application/vnd.github+json", "User-Agent": "bbranch-open-pr"}
            if self.token:
                headers["Authorization"] = "Bearer " + self.token
            data = None if body is None else json.dumps(body).encode()
            request = urllib.request.Request(f"{self.api}/repos/{self.slug}{path}", data, headers)
            try:
                with urllib.request.urlopen(request, timeout=30) as response:
                    return response.status, json.load(response)
            except urllib.error.HTTPError as err:
                if err.code == 429 or err.code >= 500:
                    raise Transient(f"GitHub answered {err.code}")
                return err.code, {}
            except (urllib.error.URLError, TimeoutError, ValueError) as err:
                raise Transient(f"GitHub unreachable: {err}")
        return retrying(once)

    def pulls(self, branch):
        """Pull requests from this branch, newest first, or None when they cannot be listed."""
        head = urllib.parse.quote(f"{self.slug.split('/')[0]}:{branch}", safe="")
        status, body = self.call(f"/pulls?state=all&head={head}")
        return body if status == 200 else None


def slug_of(repo, config):
    if config.get("repository"):
        return config["repository"]
    match = re.search(r"([\w.-]+)/([\w.-]+?)(?:\.git)?/?$", out(repo, "remote", "get-url", "origin"))
    if not match:
        raise Stop("CONFIG", "Cannot tell the repository from origin.", "Add 'repository: owner/name'.")
    return f"{match.group(1)}/{match.group(2)}"


def promote(repo, config, dry_run, facts):
    if out(repo, "rev-parse", "--is-shallow-repository") == "true":
        retrying(lambda: None if not git(repo, "fetch", "--quiet", "--unshallow", "origin",
                                         check=False).returncode else _raise(Transient("unshallow failed")))
    source, base_name = config["source_branch"], config["base_branch"]
    base = fetch(repo, base_name)
    head = fetch(repo, source)
    facts.update(source=source, base=base_name, base_sha=base, source_head=head)
    if head != config["validated_head"]:
        raise Stop("NOT_VALIDATED", f"{source} is at {head}, not the validated {config['validated_head']}.",
                   "Validate the new commits in Build Branch, then update validated_head.")
    if base_name.startswith(("bbranch/", "pr/")):
        raise Stop("CONFIG", "base_branch cannot be a task or PR branch.", "Use the branch to merge into.")

    merge_base, files = select_files(repo, config, base, head)
    facts["files"] = files
    commit = build_commit(repo, config, base, head, merge_base, files) if files else None
    if commit is None:
        return "NOTHING_TO_PROMOTE", "The base already holds this work."

    branch, old_tip, current = choose_branch(repo, config, base)
    facts.update(pr_branch=branch, commit=old_tip if current else commit)
    if dry_run:
        return "DRY_RUN", "Checks passed. Nothing was pushed."

    slug = slug_of(repo, config)
    github = GitHub(slug)
    existing = github.pulls(branch) or []
    open_pr = next((p for p in existing if p.get("state") == "open"), None)
    if current:
        done = next((p for p in existing if p.get("merged_at")), None)
        if done:
            facts["pr_url"] = done["html_url"]
            return "ALREADY_MERGED", "This validated work was already merged."
        if existing and not open_pr:
            facts["pr_url"] = existing[0]["html_url"]
            raise Stop("PR_CLOSED", "The PR for this work was closed without merging.",
                       "Reopen it on GitHub if that was a mistake.")
    else:
        push(repo, commit, branch, old_tip)
    if open_pr:
        facts["pr_url"] = open_pr["html_url"]
        return ("PR_EXISTS" if current else "PR_UPDATED"), "The pull request is open."

    body = (f"Validated work promoted from `{source}` (audit reference only; not the PR head).\n\n"
            f"- Validated commit: `{head}`\n- Files: {len(files)}\n")
    status, created = 0, {}
    if github.token:
        status, created = github.call("/pulls", {"title": config["title"], "head": branch, "base": base_name,
                                                 "body": body, "draft": config["draft"].lower() == "yes"})
    if status == 201:
        facts["pr_url"] = created["html_url"]
        return "PR_OPENED", "Opened the pull request."
    found = next((p for p in github.pulls(branch) or [] if p.get("state") == "open"), None)
    if found:
        facts["pr_url"] = found["html_url"]
        return "PR_EXISTS", "The pull request is open."
    facts["pr_url"] = f"https://github.com/{slug}/compare/{base_name}...{branch}?expand=1"
    why = f"GitHub answered {status}" if github.token else "No GITHUB_TOKEN or GH_TOKEN is set"
    return "PR_PENDING", f"{why}. The branch is pushed; open the link to finish, or run again with a token."


def _raise(error):
    raise error


def write_report(path, status, message, fix, facts):
    lines = ["# Open PR run report", "", f"**Status:** {status}", "", message, ""]
    if fix:
        lines += [f"**Next step:** {fix}", ""]
    for label, key in (("PR", "pr_url"), ("PR branch", "pr_branch"), ("PR commit", "commit"),
                       ("Source task branch", "source"), ("Validated source commit", "source_head"),
                       ("Base branch", "base"), ("Base commit", "base_sha")):
        if facts.get(key):
            lines.append(f"- {label}: {facts[key]}")
    if facts.get("files"):
        lines += ["", "## Files", ""] + [f"- `{f}`" for f in facts["files"]]
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    with open(path, "w", encoding="utf-8") as handle:
        handle.write("\n".join(lines) + "\n")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", required=True)
    parser.add_argument("--report", required=True)
    parser.add_argument("--repo", default=".")
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args(argv)
    facts, fix, code = {}, "", 0
    try:
        status, message = promote(args.repo, read_config(args.config), args.dry_run, facts)
    except Stop as stop:
        status, message, fix, code = "BLOCKED_" + stop.code, str(stop), stop.fix, 2
    except Exception as error:  # a report is owed on every outcome
        status, message, fix, code = "BLOCKED_UNEXPECTED", repr(error), "Run again; report if it repeats.", 2
    write_report(args.report, status, message, fix, facts)
    print(f"{status}: {message}" + (f"\n{facts['pr_url']}" if facts.get("pr_url") else ""))
    return code


if __name__ == "__main__":
    sys.exit(main())
