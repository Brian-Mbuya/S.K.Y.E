#!/usr/bin/env python3
"""Skye prototype parity gate.

Run from the repo root:
    python3 docs/design/prototype-v3/check_prototype_parity.py            # fails unless everything is done
    python3 docs/design/prototype-v3/check_prototype_parity.py --progress # prints progress, never fails

It checks, deterministically:
  1. Every prototype item and every requirement ID has exactly one row in docs/design/PROTOTYPE_GAP.md.
  2. A row is DONE only when it is ✅ and its code path exists, its test name is found in a test
     source file, and its screenshot file exists. BLOCKED needs "approved by Brian" in the note.
  3. Every reference state in reference/INDEX.md has an app render with the same file name in
     docs/design/screens/v3/app/, and every board has a phone screenshot in docs/design/screens/v3/phone/.
  4. A parity test reads prototype_items.json (so no literal text can be skipped by hand).
  5. No TODO / FIXME / "coming soon" / NotImplementedError / lorem in main sources.
It also prints how far each app render is from its reference (mean pixel difference) as a hint.
"""
import json, os, re, sys, glob

HERE = os.path.dirname(os.path.abspath(__file__))
GAP = 'docs/design/PROTOTYPE_GAP.md'
APP_SHOTS = 'docs/design/screens/v3/app'
PHONE_SHOTS = 'docs/design/screens/v3/phone'
REQUIREMENTS = (
    [f'T{i}' for i in range(1, 8)] + [f'G{i}' for i in range(1, 9)] + [f'H{i}' for i in range(1, 7)]
    + [f'K{i}' for i in range(1, 6)] + [f'M{i}' for i in range(1, 8)] + [f'B{i}' for i in range(1, 7)]
    + [f'D{i}' for i in range(1, 4)] + ['S1', 'S2', 'L1', 'L2', 'X1'] + [f'U{i}' for i in range(1, 7)]
)
PHONE_BOARDS = ['Main', 'HomeLearning', 'Body', 'BodyOff', 'Tasks', 'Money', 'MoneyOff', 'MoneySetup',
                'AppDrawer', 'AppDrawerLarge', 'TellSkye', 'Settings', 'Welcome', 'LockScreen', 'Widget',
                'HomeDark', 'BodyDark', 'TasksDark', 'MoneyDark', 'AppDrawerDark', 'TellSkyeDark',
                'SettingsDark', 'WelcomeDark', 'LockScreenDark', 'WidgetDark', 'BodyOffDark', 'MoneyOffDark',
                'MoneySetupDark', 'BodyNoWatch', 'BodyWatchLost']
FORBIDDEN = [r'\bTODO\b', r'\bFIXME\b', r'(?i)coming soon', r'NotImplementedError', r'(?i)lorem ipsum']


def sources(kind):
    pats = {'main': ['**/src/main/**/*.kt', '**/src/main/**/*.java', '**/src/main/res/**/*.xml'],
            'test': ['**/src/test*/**/*.kt', '**/src/androidTest/**/*.kt', '**/src/test*/**/*.java']}[kind]
    out = []
    for p in pats:
        out += [f for f in glob.glob(p, recursive=True) if '/build/' not in f and 'node_modules' not in f]
    return out


def main():
    progress = '--progress' in sys.argv
    problems = []
    items = json.load(open(os.path.join(HERE, 'prototype_items.json')))['items']
    ids = [i['id'] for i in items] + REQUIREMENTS

    # 1-2. the gap table
    rows = {}
    if not os.path.exists(GAP):
        problems.append(f'{GAP} is missing (start from PROTOTYPE_GAP.template.md)')
    else:
        for line in open(GAP, encoding='utf-8'):
            cells = [c.strip() for c in line.strip().strip('|').split('|')]
            if len(cells) >= 6 and cells[0] in ids:
                if cells[0] in rows:
                    problems.append(f'{cells[0]}: listed twice')
                rows[cells[0]] = cells
    test_text = '\n'.join(open(f, encoding='utf-8', errors='ignore').read() for f in sources('test'))
    done = blocked = 0
    not_done = []
    for i in ids:
        r = rows.get(i)
        if not r:
            not_done.append(f'{i}: no row'); continue
        _, status, code, test, shot, note = r[:6]
        if status.startswith('BLOCKED'):
            if 'approved by brian' in note.lower(): blocked += 1
            else: not_done.append(f'{i}: BLOCKED without "approved by Brian"')
            continue
        if status != '✅':
            not_done.append(f'{i}: {status or "empty"}'); continue
        why = []
        for c in [x.strip() for x in code.split(',') if x.strip()] or ['']:
            if not c or not os.path.exists(c.split(':')[0]): why.append(f'code "{c}" not found')
        tname = test.split('#')[-1].strip() if test else ''
        if not tname or not re.search(r'\b' + re.escape(tname) + r'\b', test_text): why.append(f'test "{test}" not found in test sources')
        for s in [x.strip() for x in shot.split(',') if x.strip()] or ['']:
            if not s or not os.path.exists(s): why.append(f'screenshot "{s}" missing')
        if why: not_done.append(f'{i}: ✅ but ' + '; '.join(why))
        else: done += 1

    # 3. renders and phone shots
    ref_names = re.findall(r'^\| ([^|]+\.png) \|', open(os.path.join(HERE, 'reference', 'INDEX.md')).read(), re.M)
    missing_app = [n for n in ref_names if not os.path.exists(os.path.join(APP_SHOTS, n))]
    missing_phone = [b for b in PHONE_BOARDS if not os.path.exists(os.path.join(PHONE_SHOTS, b + '.png'))]
    if missing_app: problems.append(f'{len(missing_app)}/{len(ref_names)} reference states have no app render in {APP_SHOTS}/ (e.g. {", ".join(missing_app[:5])})')
    if missing_phone: problems.append(f'{len(missing_phone)}/{len(PHONE_BOARDS)} boards have no phone screenshot in {PHONE_SHOTS}/ (e.g. {", ".join(missing_phone[:5])})')

    # 4. the parity test
    if 'prototype_items.json' not in test_text:
        problems.append('no test reads prototype_items.json (PrototypeParityTest)')

    # 5. no stubs
    for f in sources('main'):
        txt = open(f, encoding='utf-8', errors='ignore').read()
        for pat in FORBIDDEN:
            for m in re.finditer(pat, txt):
                ln = txt.count('\n', 0, m.start()) + 1
                problems.append(f'{f}:{ln}: forbidden "{m.group(0)}"')

    # hint: visual distance from the reference
    try:
        from PIL import Image, ImageChops, ImageStat
        dist = []
        for n in ref_names:
            a = os.path.join(APP_SHOTS, n)
            if os.path.exists(a):
                r = Image.open(os.path.join(HERE, 'reference', n)).convert('L')
                x = Image.open(a).convert('L').resize(r.size)
                dist.append((ImageStat.Stat(ImageChops.difference(r, x)).mean[0], n))
        if dist:
            dist.sort(reverse=True)
            print('Furthest from the reference (mean pixel difference 0-255, look at these first):')
            for d, n in dist[:10]: print(f'  {d:5.1f}  {n}')
    except ImportError:
        pass

    total = len(ids)
    print(f'\nPROTOTYPE PARITY: {done}/{total} done ✅, {blocked} blocked (approved), {len(not_done)} open')
    print(f'App renders: {len(ref_names) - len(missing_app)}/{len(ref_names)} · phone screenshots: {len(PHONE_BOARDS) - len(missing_phone)}/{len(PHONE_BOARDS)}')
    for p in problems: print('  ✗ ' + p)
    if not_done:
        print(f'  open rows ({len(not_done)}), first 25:')
        for p in not_done[:25]: print('    · ' + p)
    ok = not problems and not not_done
    print('RESULT: ' + ('PASS' if ok else 'NOT DONE'))
    sys.exit(0 if ok or progress else 1)


if __name__ == '__main__':
    main()
