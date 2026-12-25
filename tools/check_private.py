#!/usr/bin/env python3
"""Stops a push that holds private details.

    python3 tools/check_private.py --install    run it before every push from this clone
    python3 tools/check_private.py              check what a push would send now, and files not committed yet
    python3 tools/check_private.py --all        check every file as it is and all of the history

Looks for the home position, station ids, home airports and keys (read from a hyperlocal .env beside this repository, or the file named in
PRIVATE_ENV), the other test places (log/places.json beside it), names listed one per line in ~/.config/private_terms.txt, email addresses, home folder
paths, key-shaped text, and files such as databases and signing keys. None of those values are in this script, and only file names are printed.
Without the .env it still checks the rest. `git push --no-verify` skips it."""
import json, os, re, subprocess, sys

ROOT = subprocess.run(['git', 'rev-parse', '--show-toplevel'], capture_output=True, text=True, cwd=os.path.dirname(os.path.abspath(__file__))).stdout.strip()
ENV = os.environ.get('PRIVATE_ENV') or os.path.join(os.path.dirname(ROOT), 'hyperlocal', '.env')
TERMS = os.path.expanduser('~/.config/private_terms.txt')
FILES = re.compile(r'(^|/)(\.env|local\.cfg|signing\.properties|places\.json|private_terms\.txt)$|\.(db|sqlite3?|jks|keystore|p12|pem)$', re.I)
EMAIL = re.compile(r'[\w.%+-]+@[\w-]+(?:\.[\w-]+)*\.[A-Za-z]{2,}')
EMAIL_OK = re.compile(r'noreply|@example\.|@\w+x\.png|^git@', re.I)
KEY = re.compile(r'\b(?:sk-[\w-]{20,}|AKIA[0-9A-Z]{16}|gh[pousr]_\w{30,}|[0-9a-f]{64})\b|-----BEGIN [A-Z ]*PRIVATE KEY')
CHECKSUM = re.compile(r'sha-?\d|checksum|digest|integrity', re.I)
HOME = re.compile(r'/(?:home|Users)/(?!runner\b|user\b|you\b|name\b)[A-Za-z][\w.-]*/|C:\\+Users\\+(?!runner)[A-Za-z][\w.-]*\\')


def git(*a): return subprocess.run(['git', '-C', ROOT, *a], capture_output=True).stdout.decode('utf-8', 'replace')


def number(x, places):
    """The number to that many decimals, rounded or cut, whatever digits follow."""
    a = abs(float(x)); cut = int(a * 10 ** places) / 10 ** places
    return '(?:' + '|'.join(sorted({re.escape(f'{v:.{places}f}') for v in (a, cut)})) + ')'


def rules():
    out, env = [], {}
    if os.path.exists(ENV):
        for m in re.finditer(r'^\s*(?:export\s+)?(\w+)=(.*)$', open(ENV).read(), re.M): env[m[1]] = m[2].strip().strip('"\'')
    spots = [(env.get('WEATHER_LAT'), env.get('WEATHER_LON'))]
    try: spots += [(p['lat'], p['lon']) for p in json.load(open(os.path.join(os.path.dirname(ENV), 'log', 'places.json'))).values()]
    except (OSError, ValueError, KeyError, TypeError): pass
    for i, (la, lo) in enumerate(spots):
        if not la or not lo: continue
        what = 'another place' if i else 'home position'
        for x in (la, lo): out.append((what, re.compile(r'(?<![\d.])' + number(x, 3) + r'\d*(?![\d.])')))
        near = [r'(?<![\d.])' + number(x, 1) + r'\d*(?!\d)' for x in (la, lo)]          # one decimal is private when both are on a line
        out.append((what, re.compile(f'{near[0]}.*{near[1]}|{near[1]}.*{near[0]}')))
    codes = {c for k, v in env.items() if 'AIRPORT' in k or 'STATION' in k for c in re.split(r'[\s,;]+', v) if len(c) >= 3}
    for c in codes: out.append(('station or airport', re.compile(rf'\b{"K?" if len(c) == 3 else ""}{re.escape(c)}\b')))
    for k, v in env.items():
        if re.search('KEY|TOKEN|SECRET|PASS|MAC', k) and len(v) >= 8: out.append(('key', re.compile(re.escape(v), re.I)))
    if os.path.exists(TERMS):
        for t in open(TERMS):
            if t.strip() and t[0] != '#': out.append(('private name', re.compile(rf'\b{re.escape(t.strip())}\b', re.I)))
    return out


def reasons(line, found):
    if len(line) > 200_000: line = line[:200_000]
    r = {n for n, p in found if p.search(line)}
    if any(not EMAIL_OK.search(m) for m in EMAIL.findall(line)): r.add('email address')
    if KEY.search(line) and not CHECKSUM.search(line): r.add('key-shaped text')
    if HOME.search(line): r.add('home folder path')
    return r


def commits(spec, found, bad):
    """The lines, messages and file names those commits add."""
    path = where = None; message = True
    for l in git('log', '-p', '-U0', '--no-color', '--no-ext-diff', '--format=%x01%h%n%B%x02', *spec).splitlines():
        if l.startswith('\x01'): where = l[1:]; path = 'message'; message = True; continue
        if l == '\x02' or l.endswith('\x02'): message = False
        if message: text = l
        elif l.startswith('diff --git '):
            path = l.rsplit(' b/', 1)[-1]; text = path
            if FILES.search(path): bad.add((path, 'this kind of file', where))
        elif l.startswith('+') and not l.startswith('+++ '): text = l[1:]
        else: continue
        for r in reasons(text, found): bad.add((path, r, where))


def files(names, found, bad):
    for f in names:
        if FILES.search(f): bad.add((f, 'this kind of file', 'not pushed yet'))
        try: b = open(os.path.join(ROOT, f), 'rb').read()
        except OSError: continue
        if b'\0' in b[:8000]: continue
        for l in [f, *b.decode('utf-8', 'replace').splitlines()]:
            for r in reasons(l, found): bad.add((f, r, 'files now'))


def main():
    if '--install' in sys.argv:
        hook = os.path.join(ROOT, git('rev-parse', '--git-path', 'hooks').strip(), 'pre-push')
        if os.path.exists(hook) and 'check_private' not in open(hook).read(): sys.exit(f'{hook} is already used for something else')
        os.makedirs(os.path.dirname(hook), exist_ok=True)
        with open(hook, 'w') as h: h.write('#!/bin/sh\nexec python3 "$(git rev-parse --show-toplevel)/tools/check_private.py" --hook\n')
        os.chmod(hook, 0o755); print('installed'); return
    found, bad = rules(), set()
    if '--hook' in sys.argv:
        for l in sys.stdin:
            sha = l.split()[1]
            if set(sha) != {'0'}: commits([sha, '--not', '--remotes'], found, bad)
    elif '--all' in sys.argv: files(git('ls-files').splitlines(), found, bad); commits(['--all'], found, bad)
    else:
        commits(['HEAD', '--not', '--remotes'], found, bad); path = 'x'
        for l in git('diff', 'HEAD', '-U0', '--no-color', '--no-ext-diff').splitlines():
            if l.startswith('diff --git '): path = l.rsplit(' b/', 1)[-1]
            elif l.startswith('+') and not l.startswith('+++ '):
                for r in reasons(l[1:], found): bad.add((path, r, 'files now'))
        files(git('ls-files', '-o', '--exclude-standard').splitlines(), found, bad)
    if not os.path.exists(ENV): print('private check: no .env, so the home position and station were not looked for')
    if bad:
        print('PRIVATE DETAILS (not shown):')
        for f, r, w in sorted(bad, key=str): print(f'  {f}: {r} ({w})')
        sys.exit(1)
    print('private check: clean')


if __name__ == '__main__': main()
