#!/usr/bin/env python3
"""Writes latest.json for a release: the build number, the APK's SHA-256 and one line per family of change (the updater shows these lines).

A family is the text before the first colon of a commit subject ("GFS: ...", "Widgets: ..."); a subject without one lands under "Other".
Each family's line is its commits' first clauses (up to the first semicolon outside parentheses), joined, and cut at about 170 characters.
From simplemodelviewer.
usage: release_info.py APK CODE NAME OUT [BASE_REF]   (BASE_REF: the commit or tag the changes are counted from; without it, the last 10 commits)
"""
import hashlib, json, subprocess, sys

apk, code, name, out = sys.argv[1:5]
base = sys.argv[5] if len(sys.argv) > 5 else ""

def git(*args):
    return subprocess.run(["git", *args], capture_output=True, text=True, check=False)

if base and git("cat-file", "-e", base + "^{commit}").returncode == 0:
    log = git("log", f"{base}..HEAD", "--no-merges", "--format=%s")
else:
    log = git("log", "-10", "--no-merges", "--format=%s")
def first_clause(text):
    """Up to the first semicolon that is not inside parentheses."""
    depth = 0
    for i, ch in enumerate(text):
        depth += ch == "("; depth -= ch == ")"
        if ch == ";" and depth <= 0:
            return text[:i]
    return text

SKIPPED = {"Docs", "Ideas"}      # notes for the project, not changes to the app
families = {}
for subject in log.stdout.splitlines():
    head, sep, rest = subject.partition(": ")
    if sep and 0 < len(head) <= 32 and ";" not in head:
        family, text = head.strip(), rest
    else:
        family, text = "Other", subject
    first = first_clause(text).strip().rstrip(".")
    if first and not subject.startswith("Version ") and family not in SKIPPED:
        families.setdefault(family, []).append(first)
changes = []
for family, items in families.items():
    line = "; ".join(reversed(items))      # oldest first: a family's feature, then its tweaks
    if len(line) > 170:
        line = line[:167].rsplit(" ", 1)[0] + "..."
    changes.append(f"{family}: {line}")
digest = hashlib.sha256(open(apk, "rb").read()).hexdigest()
info = {
    "versionCode": int(code), "versionName": name, "sha256": digest,
    "commit": git("rev-parse", "HEAD").stdout.strip(), "apk": apk.rsplit("/", 1)[-1], "changes": changes,
}
json.dump(info, open(out, "w"), indent=2)
print(json.dumps(info, indent=2))
