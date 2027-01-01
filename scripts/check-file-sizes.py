#!/usr/bin/env python3
"""Gitana source file size & modularity ratchet checker (FSZ-001..FSZ-005, FSZ-010)."""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import re
import sys
import tempfile
from dataclasses import dataclass
from pathlib import Path
from typing import Any

EXCLUDE_DIRS = {".git", ".gradle", "build", "node_modules", ".build-outputs", ".aistudio", "schemas", "generated"}
IN_SCOPE_ROOTS = {"app", "bbranch", "bridge", "gitclient", "pcsd", "relay", "rorg", "task", "web", "modules", "scripts"}
CODE_EXTS = {".kt", ".kts", ".java", ".js", ".mjs", ".cjs", ".ts", ".tsx", ".jsx", ".py", ".sh", ".sql", ".html", ".css"}
DEFAULT_THRESHOLDS = {
    "targetLines": 350, "warnLines": 400, "maxNewFileLines": 600,
    "warnBytes": 25600, "maxNewFileBytes": 40960,
    "maxViewModelLines": 500, "maxViewModelConstructorParams": 8,
}
BASELINE_PATH = Path("config/file-size-baseline.json")


@dataclass(frozen=True)
class FileMetrics:
    path: str
    lines: int
    size_bytes: int
    is_viewmodel: bool
    ctor_params: int | None
    is_test: bool


def count_lines(data: bytes) -> int:
    return 0 if not data else data.count(b"\n") + (0 if data.endswith(b"\n") else 1)


def strip_kotlin_comments(text: str) -> str:
    """Strips // and /* */ comments while preserving string literals."""
    out: list[str] = []
    i, n = 0, len(text)
    in_str = in_triple = False
    while i < n:
        if in_triple:
            if text.startswith('"""', i):
                out.append('"""'); i += 3; in_triple = False
            else:
                out.append(text[i]); i += 1
        elif in_str:
            step = 2 if text[i] == "\\" and i + 1 < n else 1
            out.append(text[i : i + step])
            if step == 1 and text[i] == '"':
                in_str = False
            i += step
        elif text.startswith("//", i):
            nl = text.find("\n", i); i = n if nl == -1 else nl
        elif text.startswith("/*", i):
            end = text.find("*/", i + 2); i = n if end == -1 else end + 2
        elif text.startswith('"""', i):
            out.append('"""'); i += 3; in_triple = True
        elif text[i] == '"':
            out.append('"'); i += 1; in_str = True
        else:
            out.append(text[i]); i += 1
    return "".join(out)


def count_kt_constructor_params(text: str, class_name: str) -> int | None:
    cleaned = strip_kotlin_comments(text)
    m = re.search(rf"\bclass\s+{re.escape(class_name)}\s*(?:<[^>]*>\s*)?\(", cleaned)
    if not m:
        return None
    i, depth, buf = m.end(), 1, []
    while i < len(cleaned) and depth > 0:
        ch = cleaned[i]
        depth += 1 if ch == "(" else (-1 if ch == ")" else 0)
        if depth > 0:
            buf.append(ch)
        i += 1
    raw = "".join(buf).replace("->", "  ")
    d, parts, cur, in_str, j = 0, [], [], False, 0
    while j < len(raw):
        ch = raw[j]
        if in_str:
            step = 2 if ch == "\\" and j + 1 < len(raw) else 1
            cur.append(raw[j : j + step])
            if step == 1 and ch == '"':
                in_str = False
            j += step; continue
        if ch == '"':
            in_str = True; cur.append(ch); j += 1; continue
        if ch in "(<[{": d += 1
        elif ch in ")>]}": d -= 1
        if ch == "," and d == 0:
            if (tok := "".join(cur).strip()): parts.append(tok)
            cur = []
        else:
            cur.append(ch)
        j += 1
    if (tail := "".join(cur).strip()): parts.append(tail)
    return len(parts)


def scan_repo(root: Path) -> list[FileMetrics]:
    metrics: list[FileMetrics] = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = sorted(d for d in dirnames if d not in EXCLUDE_DIRS)
        rel_dir = os.path.relpath(dirpath, root)
        top = rel_dir.split(os.sep)[0] if rel_dir != "." else "."
        for fn in sorted(filenames):
            rel_path = os.path.normpath(os.path.join(rel_dir, fn)).replace(os.sep, "/")
            ext = os.path.splitext(fn)[1].lower()
            if not ((top in IN_SCOPE_ROOTS or top == ".") and ext in CODE_EXTS):
                continue
            try:
                data = (Path(dirpath) / fn).read_bytes()
            except OSError:
                continue
            if b"\x00" in data[:8192]:
                continue
            is_test = "/test/" in rel_path or "/src/test" in rel_path or "/tests/" in rel_path
            is_vm = ext == ".kt" and fn.endswith("ViewModel.kt") and not is_test
            params = count_kt_constructor_params(data.decode("utf-8", "replace"), fn[:-3]) if is_vm else None
            metrics.append(FileMetrics(rel_path, count_lines(data), len(data), is_vm, params, is_test))
    return sorted(metrics, key=lambda m: m.path)


def active_waiver_for(waivers: list[dict[str, Any]], path: str, today: dt.date) -> tuple[dict[str, Any] | None, str | None]:
    for w in waivers:
        if w.get("path") != path:
            continue
        if exp := w.get("expiresAt"):
            try:
                if dt.date.fromisoformat(exp) < today:
                    return None, f"Expired waiver ({exp}) for {path}"
            except ValueError:
                return None, f"Invalid waiver expiry date '{exp}' for {path}"
        return w, None
    return None, None


def build_baseline(metrics: list[FileMetrics], thresholds: dict[str, int]) -> dict[str, Any]:
    today = dt.date.today().isoformat()
    entries = []
    for m in metrics:
        if not (m.lines > thresholds["warnLines"] or m.size_bytes > thresholds["warnBytes"]
                or (m.is_viewmodel and (m.ctor_params or 0) > thresholds["maxViewModelConstructorParams"])):
            continue
        entry: dict[str, Any] = {"path": m.path, "maxLines": m.lines, "maxBytes": m.size_bytes, "recordedAt": today}
        if m.is_viewmodel and m.ctor_params is not None:
            entry["maxConstructorParams"] = m.ctor_params
        entries.append(entry)
    entries.sort(key=lambda e: (-e["maxLines"], e["path"]))
    return {"schemaVersion": 1, "updatedAt": today, "thresholds": thresholds, "grandfathered": entries, "waivers": []}


def evaluate_repo(metrics: list[FileMetrics], baseline: dict[str, Any], today: dt.date | None = None) -> tuple[list[str], list[str], list[str]]:
    today = today or dt.date.today()
    t = {**DEFAULT_THRESHOLDS, **baseline.get("thresholds", {})}
    gf_map = {e["path"]: e for e in baseline.get("grandfathered", [])}
    waivers = baseline.get("waivers", [])
    seen = {m.path for m in metrics}
    errors: list[str] = []
    warnings: list[str] = []
    notes: list[str] = []

    for m in metrics:
        waiver, werr = active_waiver_for(waivers, m.path, today)
        if werr:
            errors.append(f"FSZ-010: {werr}")
        if m.path in gf_map:
            cap = gf_map[m.path]
            ml = waiver.get("maxLines", cap["maxLines"]) if waiver else cap["maxLines"]
            mb = waiver.get("maxBytes", cap["maxBytes"]) if waiver else cap["maxBytes"]
            mp = waiver.get("maxConstructorParams", cap.get("maxConstructorParams")) if waiver else cap.get("maxConstructorParams")
            if m.lines > ml:
                errors.append(f"FSZ-005: {m.path} grew from baseline {ml} to {m.lines} lines")
            if m.size_bytes > mb:
                errors.append(f"FSZ-005: {m.path} grew from baseline {mb} to {m.size_bytes} bytes")
            if mp is not None and (m.ctor_params or 0) > mp:
                errors.append(f"FSZ-005/FSZ-002: {m.path} constructor grew from {mp} to {m.ctor_params} params")
            if m.lines < cap["maxLines"] or m.size_bytes < cap["maxBytes"]:
                notes.append(f"SHRUNK: {m.path} ({m.lines}/{cap['maxLines']} lines, {m.size_bytes}/{cap['maxBytes']} bytes) — run --update-downward")
            continue

        ml = waiver.get("maxLines", t["maxNewFileLines"]) if waiver else t["maxNewFileLines"]
        mb = waiver.get("maxBytes", t["maxNewFileBytes"]) if waiver else t["maxNewFileBytes"]
        if m.lines > ml:
            errors.append(f"FSZ-001: {m.path} has {m.lines} lines (limit {ml})")
        elif m.size_bytes > mb:
            errors.append(f"FSZ-001: {m.path} is {m.size_bytes} bytes (limit {mb})")
        elif m.is_viewmodel:
            vml = waiver.get("maxLines", t["maxViewModelLines"]) if waiver else t["maxViewModelLines"]
            vmp = waiver.get("maxConstructorParams", t["maxViewModelConstructorParams"]) if waiver else t["maxViewModelConstructorParams"]
            if m.lines > vml:
                errors.append(f"FSZ-002: {m.path} has {m.lines} lines (ViewModel limit {vml})")
            if (m.ctor_params or 0) > vmp:
                errors.append(f"FSZ-002: {m.path} has {m.ctor_params} constructor params (limit {vmp})")
        elif m.lines > t["warnLines"] or m.size_bytes > t["warnBytes"]:
            warnings.append(f"FSZ-001 WARN: {m.path} has {m.lines} lines ({m.size_bytes} bytes) — split before extending")

    for path in sorted(set(gf_map) - seen):
        notes.append(f"REMOVED: {path} is no longer present — run --update-downward")
    return errors, warnings, notes


def update_downward(baseline: dict[str, Any], metrics: list[FileMetrics]) -> tuple[dict[str, Any], int]:
    t = {**DEFAULT_THRESHOLDS, **baseline.get("thresholds", {})}
    by_path = {m.path: m for m in metrics}
    changes, new_gf = 0, []
    for entry in baseline.get("grandfathered", []):
        m = by_path.get(entry["path"])
        if m is None:
            changes += 1; continue
        upd = dict(entry)
        if m.lines < upd["maxLines"]: upd["maxLines"] = m.lines; changes += 1
        if m.size_bytes < upd["maxBytes"]: upd["maxBytes"] = m.size_bytes; changes += 1
        if "maxConstructorParams" in upd and m.ctor_params is not None and m.ctor_params < upd["maxConstructorParams"]:
            upd["maxConstructorParams"] = m.ctor_params; changes += 1
        if (upd["maxLines"] <= t["targetLines"] and upd["maxBytes"] <= t["warnBytes"]
                and (not m.is_viewmodel or (m.ctor_params or 0) <= t["maxViewModelConstructorParams"])):
            changes += 1; continue
        new_gf.append(upd)
    new_gf.sort(key=lambda e: (-e["maxLines"], e["path"]))
    return {**baseline, "updatedAt": dt.date.today().isoformat(), "grandfathered": new_gf}, changes


def run_self_test() -> int:
    today = dt.date(2027, 1, 1)
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        mod = root / "app" / "src"; mod.mkdir(parents=True)
        gf = mod / "Legacy.kt"
        gf.write_text("\n".join(f"// line {i}" for i in range(650)) + "\n")
        vm = mod / "SampleViewModel.kt"
        vm_src = lambda p: f"class SampleViewModel({', '.join(f'val p{i}: Int' for i in range(p))}) {{\n" + "\n".join(f"val f{i} = {i}" for i in range(420)) + "\n}\n"
        vm.write_text(vm_src(9))
        baseline = build_baseline(scan_repo(root), DEFAULT_THRESHOLDS)
        assert not evaluate_repo(scan_repo(root), baseline, today)[0]
        gf.write_text(gf.read_text() + "// extra\n")
        assert any("FSZ-005" in e for e in evaluate_repo(scan_repo(root), baseline, today)[0])
        gf.write_text("\n".join(f"// line {i}" for i in range(600)) + "\n")
        errs, _, notes = evaluate_repo(scan_repo(root), baseline, today)
        assert not errs and any("SHRUNK" in n for n in notes)
        big = mod / "NewBig.kt"; big.write_text("\n".join(f"// line {i}" for i in range(601)) + "\n")
        assert any("FSZ-001" in e for e in evaluate_repo(scan_repo(root), baseline, today)[0])
        big.unlink()
        vm.write_text(vm_src(10))
        assert any("constructor grew" in e for e in evaluate_repo(scan_repo(root), baseline, today)[0])
        baseline["waivers"] = [{"path": "app/src/SampleViewModel.kt", "maxLines": 500, "maxBytes": 10000, "maxConstructorParams": 10, "expiresAt": "2027-02-01"}]
        assert not evaluate_repo(scan_repo(root), baseline, today)[0]
        baseline["waivers"][0]["expiresAt"] = "2026-12-31"
        assert any("FSZ-010" in e for e in evaluate_repo(scan_repo(root), baseline, today)[0])
        gf.write_text("\n".join(f"// line {i}" for i in range(340)) + "\n")
        upd, changes = update_downward(baseline, scan_repo(root))
        assert changes > 0 and all(e["path"] != "app/src/Legacy.kt" for e in upd["grandfathered"])
    print("check-file-sizes self-test: PASS (7/7 assertions)")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description="Gitana file-size ratchet checker")
    ap.add_argument("--root", type=Path, default=Path("."))
    ap.add_argument("--baseline", type=Path, default=BASELINE_PATH)
    ap.add_argument("--generate-baseline", action="store_true")
    ap.add_argument("--update-downward", action="store_true")
    ap.add_argument("--self-test", action="store_true")
    args = ap.parse_args()
    if args.self_test:
        return run_self_test()
    metrics = scan_repo(args.root)
    if args.generate_baseline:
        baseline = build_baseline(metrics, DEFAULT_THRESHOLDS)
        args.baseline.parent.mkdir(parents=True, exist_ok=True)
        args.baseline.write_text(json.dumps(baseline, indent=2) + "\n")
        print(f"Generated {args.baseline}: {len(baseline['grandfathered'])} grandfathered entries across {len(metrics)} scanned files.")
        return 0
    if not args.baseline.exists():
        print(f"ERROR: Baseline manifest missing at {args.baseline}", file=sys.stderr)
        return 2
    baseline = json.loads(args.baseline.read_text())
    if args.update_downward:
        updated, changes = update_downward(baseline, metrics)
        args.baseline.write_text(json.dumps(updated, indent=2) + "\n")
        print(f"Updated {args.baseline}: {changes} downward adjustment(s); {len(updated['grandfathered'])} entries remaining.")
        return 0
    errors, warnings, notes = evaluate_repo(metrics, baseline)
    for w in warnings: print(f"::warning::{w}")
    for n in notes: print(f"NOTE: {n}")
    for e in errors: print(f"::error::{e}", file=sys.stderr)
    print(f"Scanned {len(metrics)} files | grandfathered={len(baseline.get('grandfathered', []))} | errors={len(errors)} | warnings={len(warnings)} | notes={len(notes)}")
    return 1 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
