"""Failure and recovery scenarios against a local origin and a fake GitHub API."""
import json, os, subprocess, tempfile, threading, unittest
from http.server import BaseHTTPRequestHandler, HTTPServer

import open_pr

PULLS, FAILURES = [], []


class Api(BaseHTTPRequestHandler):
    def reply(self, status, body):
        self.send_response(status)
        self.end_headers()
        self.wfile.write(json.dumps(body).encode())

    def do_GET(self):
        self.reply(200, PULLS)

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if FAILURES:
            return self.reply(FAILURES.pop(0), {})
        PULLS.insert(0, {"state": "open", "merged_at": None, "html_url": "https://pr/1", **body})
        self.reply(201, PULLS[0])

    def log_message(self, *args):
        pass


def run(cwd, *args):
    return subprocess.run(["git", *args], cwd=cwd, check=True, capture_output=True, text=True).stdout.strip()


class OpenPrTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = HTTPServer(("127.0.0.1", 0), Api)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        os.environ.update(GITHUB_API_URL=f"http://127.0.0.1:{cls.server.server_port}",
                          GITHUB_TOKEN="t", OPEN_PR_BACKOFF="0", GIT_AUTHOR_NAME="t",
                          GIT_AUTHOR_EMAIL="t@t", GIT_COMMITTER_NAME="t", GIT_COMMITTER_EMAIL="t@t")

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()

    def setUp(self):
        PULLS.clear()
        FAILURES.clear()
        self.dir = tempfile.mkdtemp()
        self.origin = os.path.join(self.dir, "origin.git")
        self.work = os.path.join(self.dir, "work")
        run(self.dir, "init", "-q", "--bare", "-b", "main", self.origin)
        run(self.dir, "clone", "-q", self.origin, self.work)
        self.commit("main", {"src/a.txt": "one\ntwo\nthree\n", "other.txt": "x\n"})
        run(self.work, "checkout", "-q", "-b", "bbranch/task-abc")
        contract = {"delivery": {"required_artifacts": [{"path": "src/a.txt"}]},
                    "policy": {"approved_write_paths": ["src/"], "denied_paths": [".bbranch/"]}}
        self.head = self.commit("bbranch/task-abc", {".bbranch/tasks/task-abc/contract.json": json.dumps(contract),
                                                     "src/a.txt": "one\nTWO\nthree\n"})

    def commit(self, branch, files):
        run(self.work, "checkout", "-q", "-B", branch)
        for name, text in files.items():
            path = os.path.join(self.work, name)
            os.makedirs(os.path.dirname(path), exist_ok=True)
            with open(path, "w") as handle:
                handle.write(text)
        run(self.work, "add", "-A")
        run(self.work, "commit", "-q", "-m", "c")
        run(self.work, "push", "-q", "origin", branch)
        return run(self.work, "rev-parse", "HEAD")

    def open_pr(self, head=None, extra="", *flags):
        config = os.path.join(self.dir, "config.md")
        with open(config, "w") as handle:
            handle.write(f"source_branch: bbranch/task-abc\nvalidated_head: {head or self.head}\n"
                         f"title: feat: change a\nrepository: o/r\n{extra}\n")
        report = os.path.join(self.dir, "report.md")
        code = open_pr.main(["--repo", self.work, "--config", config, "--report", report, *flags])
        with open(report) as handle:
            return code, handle.read()

    def files_on(self, branch):
        return run(self.origin, "diff", "--name-only", "main", branch).split()

    def test_opens_clean_branch_and_is_idempotent(self):
        code, report = self.open_pr()
        self.assertEqual(code, 0, report)
        self.assertIn("PR_OPENED", report)
        self.assertEqual(PULLS[0]["head"], "pr/task-abc")
        self.assertEqual(self.files_on("pr/task-abc"), ["src/a.txt"])
        tip = run(self.origin, "rev-parse", "pr/task-abc")
        self.assertIn("PR_EXISTS", self.open_pr()[1])
        self.assertEqual(run(self.origin, "rev-parse", "pr/task-abc"), tip)
        self.assertEqual(len(PULLS), 1)
        self.assertEqual(len(run(self.work, "worktree", "list").splitlines()), 1)

    def test_recovers_after_api_failures(self):
        FAILURES.extend([502, 502])
        self.assertIn("PR_OPENED", self.open_pr()[1])

    def test_resumes_after_push_without_pr(self):
        FAILURES.append(403)
        self.assertIn("PR_PENDING", self.open_pr()[1])
        self.assertIn("PR_OPENED", self.open_pr()[1])

    def test_keeps_base_changes(self):
        run(self.work, "checkout", "-q", "main")
        self.commit("main", {"other.txt": "newer\n"})
        self.assertIn("PR_OPENED", self.open_pr()[1])
        self.assertEqual(self.files_on("pr/task-abc"), ["src/a.txt"])

    def test_refuses_unvalidated_commits_then_updates(self):
        self.open_pr()
        run(self.work, "checkout", "-q", "bbranch/task-abc")
        newer = self.commit("bbranch/task-abc", {"src/b.txt": "b\n"})
        code, report = self.open_pr()
        self.assertEqual(code, 2)
        self.assertIn("BLOCKED_NOT_VALIDATED", report)
        self.assertIn("PR_UPDATED", self.open_pr(head=newer)[1])
        self.assertEqual(self.files_on("pr/task-abc"), ["src/a.txt", "src/b.txt"])

    def test_never_overwrites_someone_elses_commit(self):
        self.open_pr()
        run(self.work, "fetch", "-q", "origin")
        run(self.work, "checkout", "-q", "-B", "pr/task-abc", "origin/pr/task-abc")
        theirs = self.commit("pr/task-abc", {"src/review.txt": "fix\n"})
        PULLS.clear()
        self.assertIn("pr/task-abc-2", self.open_pr()[1])
        self.assertEqual(run(self.origin, "rev-parse", "pr/task-abc"), theirs)

    def test_conflict_pushes_nothing(self):
        run(self.work, "checkout", "-q", "main")
        self.commit("main", {"src/a.txt": "one\nDIFFERENT\nthree\n"})
        code, report = self.open_pr()
        self.assertIn("BLOCKED_CONFLICT", report)
        self.assertNotIn("pr/", run(self.origin, "branch"))
        self.assertEqual(PULLS, [])

    def test_out_of_scope_needs_exclude(self):
        run(self.work, "checkout", "-q", "bbranch/task-abc")
        head = self.commit("bbranch/task-abc", {"other.txt": "churn\n"})
        self.assertIn("BLOCKED_OUT_OF_SCOPE", self.open_pr(head=head)[1])
        self.assertIn("PR_OPENED", self.open_pr(head=head, extra="exclude: other.txt")[1])

    def test_closed_pr_is_not_reopened(self):
        self.open_pr()
        PULLS[0]["state"] = "closed"
        self.assertIn("BLOCKED_PR_CLOSED", self.open_pr()[1])

    def test_dry_run_and_shallow_clone(self):
        shallow = os.path.join(self.dir, "shallow")
        run(self.dir, "clone", "-q", "--depth", "1", "file://" + self.origin, shallow)
        self.work = shallow
        self.assertIn("DRY_RUN", self.open_pr(None, "", "--dry-run")[1])
        self.assertNotIn("pr/", run(self.origin, "branch"))


if __name__ == "__main__":
    unittest.main()
