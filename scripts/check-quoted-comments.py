#!/usr/bin/env python3
"""Flag '#' lines with a bare double quote that sit INSIDE a double-quoted shell string.

oneos_switch.sh builds several scripts as one big "..." string (the UI activator, the heat cap loop, ...). A line
there that looks like a comment is not a comment for the outer shell: a bare " in it ends the string, the rest runs
as commands and the built script comes out short or empty (0.5.57 colorosfp6: ui_activator.sh was 1 byte, so no
camera worker and no sound effects, and the switch log showed "full: inaccessible or not found").

Follows the shell's quoting: single quotes, double quotes, $( ... ) nesting (also inside double quotes), backslash
escapes, comments, and here-documents (skipped). Usage: check-quoted-comments.py <script>...  Exit 1 on findings.
"""
import re
import sys

HEREDOC = re.compile(r"<<-?\s*(['\"]?)([A-Za-z_][A-Za-z0-9_]*)\1")


def check(path):
    findings = []
    lines = open(path, encoding='utf-8').read().split('\n')
    stack = ['top']          # top | cmd | dq | sq
    heredoc = None
    for n, line in enumerate(lines, 1):
        if heredoc:
            if line.strip() == heredoc:
                heredoc = None
            continue
        if stack[-1] == 'dq' and line.lstrip().startswith('#') and '"' in line.replace('\\"', ''):
            findings.append((n, line.strip()))
        i = 0
        pending_heredoc = None
        while i < len(line):
            c = line[i]
            ctx = stack[-1]
            if ctx in ('top', 'cmd'):
                if c == '\\':
                    i += 2
                    continue
                if c == '#' and (i == 0 or line[i - 1] in ' \t;(|&'):
                    break
                if c == "'":
                    stack.append('sq')
                elif c == '"':
                    stack.append('dq')
                elif line.startswith('$(', i) and not line.startswith('$((', i):
                    stack.append('cmd')
                    i += 2
                    continue
                elif c == ')' and ctx == 'cmd':
                    stack.pop()
                elif c == '<' and ctx == 'top':
                    m = HEREDOC.match(line, i)
                    if m:
                        pending_heredoc = m.group(2)
                        i = m.end()
                        continue
            elif ctx == 'sq':
                if c == "'":
                    stack.pop()
            elif ctx == 'dq':
                if c == '\\':
                    i += 2
                    continue
                if c == '"':
                    stack.pop()
                elif line.startswith('$(', i) and not line.startswith('$((', i):
                    stack.append('cmd')
                    i += 2
                    continue
            i += 1
        if pending_heredoc and stack[-1] == 'top':
            heredoc = pending_heredoc
    return findings


bad = 0
for p in sys.argv[1:]:
    for n, text in check(p):
        print(f'{p}:{n}: bare " in a "#" line inside a double-quoted string: {text[:120]}')
        bad += 1
sys.exit(1 if bad else 0)
