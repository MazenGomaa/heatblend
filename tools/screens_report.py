"""Summarises the ScreenshotTest results: how many screens passed, and each cut-off reported, grouped by phone.
Also the picture guard: on every live screen the picture must sit exactly where that phone row's 1_readings
(full-screen rows: 9_full) has it, so no changing text ever moves or resizes it.

Usage: python tools/screens_report.py    (exit code 1 on any problem, or when no screen was drawn)
"""
import glob
import sys
import xml.etree.ElementTree as ET

drawn = skipped = failed = 0
for f in glob.glob('app/build/test-results/testDebugUnitTest/*ScreenshotTest*.xml'):
    root = ET.parse(f).getroot()
    for tc in root.iter('testcase'):
        if tc.find('skipped') is not None:  # a screen this phone row does not have, or a run without -Pscreens
            skipped += 1
            continue
        drawn += 1
        for fl in list(tc.iter('failure')) + list(tc.iter('error')):
            failed += 1
            msg = fl.get('message', '').strip()
            print(f'--- {tc.get("name")}\n{msg[:600]}')
moved = 0
try:
    rows = [l.rstrip('\n').split('\t') for l in open('app/build/screens/picture-bounds.tsv', encoding='utf-8') if l.strip()]
except FileNotFoundError:
    rows = []
ref = {}
for phone, name, b in rows:
    if name in ('1_readings', '9_full'):
        ref[phone] = b
for phone, name, b in rows:
    if name == '6_keypad' and phone.startswith('split'):
        continue  # half a split screen: the page scrolls to the keypad, on purpose
    if phone in ref and b != ref[phone]:
        moved += 1
        print(f'--- picture moved: {phone} / {name}: {b} (1_readings / 9_full: {ref[phone]})')
print(f'{drawn} screens drawn ({skipped} skipped), {failed} with problems, {moved} with the picture moved')
if drawn == 0:
    print('No screen was drawn: run the tests with -Pscreens first')
sys.exit(1 if failed or moved or drawn == 0 else 0)
