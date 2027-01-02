#!/usr/bin/env python3
"""Keeps the files of the languages in step with the texts in the code.

    scripts/words.py          says what is missing, and fails if anything is
    scripts/words.py --new    writes en.txt anew, and keeps the lines of the other languages with their texts.
                              A line without a translation then starts with "??".
"""
import glob
import os
import re
import sys

os.chdir(os.path.dirname(os.path.abspath(__file__)) + '/..')
JAVA = 'android/java/io/github/retrothenoobie/tidelight/'
WORDS = 'android/assets/words/'
TEXT = r'"(?:[^"\\]|\\.)*"'
# Texts that stand in lists, and are given to t() from there.
LISTS = {'Looks': ['PARTS', 'BUTTONS', 'names'], 'Keys': ['ALL'], 'VaultPanel': ['NAMES', 'FIELDS'], 'Checkup': ['STEPS'], 'YourData': ['TIMES']}


def joined(code):
    """Each text in the code, put together where it is written in parts."""
    for found in re.finditer(TEXT + r'(?:\s*\+\s*' + TEXT + ')*', code):
        yield ''.join(re.findall(r'"((?:[^"\\]|\\.)*)"', found[0])).replace('\\"', '"').replace("\\'", "'")


def argument(code, start):
    """What stands between the brackets that open before `start`."""
    depth, at = 1, start
    while depth:
        quoted = re.compile(TEXT).match(code, at)
        if quoted:
            at = quoted.end()
            continue
        depth += {'(': 1, ')': -1}.get(code[at], 0)
        at += 1
    return code[start:at - 1]


def texts():
    found = {}
    for file in sorted(glob.glob(JAVA + '*.java')):
        code = open(file, encoding='utf-8').read()
        for call in re.finditer(r'(?<![\w.])t\(', code):
            inside = argument(code, call.end())
            # Only the answers of a question, and not what it compares with.
            inside = re.sub(r'(equals|get)\(' + TEXT + r'(, ' + TEXT + r')?\)', '', inside)
            for text in joined(inside):
                found[text] = True
        for name in LISTS.get(os.path.basename(file)[:-5], []):
            inside = re.search(r'\b' + name + r' = \{(.*?)\};', code, re.S)[1]
            for text in joined(inside):
                if re.match(r'[A-Z].*[a-z]', text) and '+' not in text:
                    found[text] = True
    return [text for text in found if re.search('[a-z]{2}', text)]


def lines(language):
    path = WORDS + language + '.txt'
    return open(path, encoding='utf-8').read().split('\n')[:-1] if os.path.exists(path) else []


now = texts()
old = lines('en')
others = [os.path.basename(f)[:-4] for f in glob.glob(WORDS + '*.txt') if not f.endswith('en.txt')]
if '--new' in sys.argv:
    os.makedirs(WORDS, exist_ok=True)
    for language in others:
        known = dict(zip(old, lines(language)))
        with open(WORDS + language + '.txt', 'w', encoding='utf-8') as out:
            out.writelines(known.get(text, '??' + text) + '\n' for text in now)
    with open(WORDS + 'en.txt', 'w', encoding='utf-8') as out:
        out.writelines(text + '\n' for text in now)
    sys.exit()

wrong = []
if sorted(now) != sorted(old):
    wrong += ['en.txt lacks: ' + t for t in now if t not in old] + ['en.txt has too much: ' + t for t in old if t not in now]
for language in others:
    other = lines(language)
    if len(other) != len(old):
        wrong.append('%s has %d lines instead of %d' % (language, len(other), len(old)))
    for english, text in zip(old, other):
        if not text or text.startswith('??') or english.count('%s') != text.count('%s') or english.count('\\n') != text.count('\\n'):
            wrong.append('%s: %s' % (language, english))
print('\n'.join(wrong) or 'The texts of all languages are there: %d' % len(old))
sys.exit(bool(wrong))
