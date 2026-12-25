#!/usr/bin/env python3
"""Renames the app everywhere under an android/ tree: application id, namespace and Kotlin packages
(app.<old> -> app.<new>), source directories, the launcher label, the theme, file prefixes, the log tag.

  rename-app.py <android-root> <old> <new> <Label>     e.g.  rename-app.py /path/android proyavka darkslide Darkslide

Left alone on purpose: the emulator's AVD name and its log directory (resources of this machine), the storage
key '<old>.v1' (it must equal the mockup's, the model's test vectors depend on it), build outputs. Lines that
still carry the old name afterwards are printed for a human to judge."""
import io, os, re, sys

root, old, new, label = sys.argv[1:5]
root = os.path.abspath(root)
SKIP = {'build', '.gradle', 'dist', '.idea', '.kotlin', 'fonts-src', 'node_modules'}
TEXT = ('.kt', '.kts', '.xml', '.mjs', '.js', '.sh', '.py', '.md', '.toml', '.properties', '.pro', '.gradle', '.txt')
KEEP = [old + '_api', old + '-emulator', old + '.v1']            # AVD, log directory, storage key


def walk():
    for d, dirs, files in os.walk(root):
        dirs[:] = [x for x in dirs if x not in SKIP]
        yield d, dirs, files


# 1. source directories: .../kotlin/app/<old> -> .../kotlin/app/<new>
moved = 0
for d, dirs, files in list(walk()):
    if os.path.basename(d) == 'app' and os.path.basename(os.path.dirname(d)) in ('kotlin', 'java') and old in dirs:
        os.rename(os.path.join(d, old), os.path.join(d, new)); moved += 1

# 2. text
changed = 0
left = []
for d, dirs, files in walk():
    for f in files:
        p = os.path.join(d, f)
        if not f.endswith(TEXT) or os.path.abspath(p) == os.path.abspath(__file__) or os.path.getsize(p) > 4000000: continue
        try: s = io.open(p, encoding='utf-8').read()
        except UnicodeDecodeError: continue
        t = s
        for i, k in enumerate(KEEP): t = t.replace(k, '\x00%d\x00' % i)
        t = t.replace(old, new).replace(old.capitalize(), new.capitalize()).replace(old.upper(), new.upper())
        t = re.sub(r'(<string name="app_name">)[^<]*(</string>)', lambda m: m.group(1) + label + m.group(2), t)
        if f.endswith('.kt'): t = re.sub(r'(Pictures|DIRECTORY_PICTURES\})/[^"/\s.]+', lambda m: m.group(1) + '/' + label, t)   # the folder of saved photos
        for i, k in enumerate(KEEP): t = t.replace('\x00%d\x00' % i, k)
        if t != s:
            io.open(p, 'w', encoding='utf-8').write(t); changed += 1
        for n, line in enumerate(t.split('\n'), 1):
            low = line.lower()
            if any(k in low for k in KEEP): continue
            if old in low: left.append('%s:%d: %s' % (os.path.relpath(p, root), n, line.strip()[:160]))

print('directories moved: %d, files changed: %d' % (moved, changed))
print('lines still carrying "%s": %d' % (old, len(left)))
for l in left[:40]: print('  ' + l)
