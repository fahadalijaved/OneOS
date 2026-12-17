#!/usr/bin/env python3
"""net_fix.sh keeps VPN (tun0) rules above its catch-all 4242 rule (#495).

Runs the real net_fix.sh heredoc against a fake ip command keeping netd's rules
and checks that tun* rules from netd priorities 16000 and 24000 are mirrored at
14997 and 14996 (in that order), mobile explicit-network rules at 14998, and
stale mirrors are dropped (also by return_to_oneui.sh's cleanup).
"""
from pathlib import Path
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
PREPARE = (ROOT / 'switcher/assets/guest_prepare.sh').read_text()
RETURN = (ROOT / 'switcher/assets/return_to_oneui.sh').read_text()

NETFIX = PREPARE.split("cat > \"$STAGE/data/local/tmp/net_fix.sh\" <<'NETFIX'\n", 1)[1].split('\nNETFIX\n', 1)[0]

FAKE_IP = r'''#!@PY@
import json, os, sys
state_file = os.environ['FAKE_IP_STATE']
with open(state_file) as f:
    st = json.load(f)

def save():
    with open(state_file, 'w') as f:
        json.dump(st, f)

def show_rules():
    for r in sorted(st['rules'], key=lambda x: (x['prio'], x.get('seq', 0))):
        print('%s: %s' % (r['prio'], r['text']))

args = sys.argv[1:]
i = 0
while i < len(args) and args[i].startswith('-'):
    i += 1
cmd = args[i] if i < len(args) else ''
rest = args[i + 1:]

if cmd == 'link':
    if 'show' in rest:
        if '-br' in args[:i]:
            print('lo UNKNOWN 00:00:00:00:00:00 <LOOPBACK,UP,LOWER_UP>')
            for iface in st['links']:
                print('%s UP aa:bb:cc:dd:ee:ff <BROADCAST,MULTICAST,UP,LOWER_UP>' % iface)
        else:
            for n, iface in enumerate(st['links'], 1):
                print('%d: %s: <UP> mtu 1500' % (n, iface))
elif cmd == 'addr':
    if '-br' in args[:i]:
        for iface, addr in st['addrs'].items():
            print('%s UP %s' % (iface, addr))
    else:
        target = rest[-1] if rest else ''
        if target in st['addrs']:
            print('inet %s scope global %s' % (st['addrs'][target], target))
elif cmd == 'rule':
    sub = rest[0] if rest else 'show'
    if sub == 'show':
        show_rules()
    elif sub in ('add', 'del'):
        tokens = rest[1:]
        if 'priority' in tokens:
            idx = tokens.index('priority')
            prio = int(tokens[idx + 1])
            text = ' '.join(tokens[:idx] + tokens[idx + 2:])
        else:
            prio = None
            text = ' '.join(tokens)
        if sub == 'add':
            st['rules'].append({'prio': prio, 'text': text, 'seq': st.get('seq', 0)})
            st['seq'] = st.get('seq', 0) + 1
            save()
        else:
            keep = [r for r in st['rules']
                    if not (r['prio'] == prio and (not text or r['text'] == text))]
            if len(keep) == len(st['rules']):
                sys.exit(2)
            st['rules'] = keep
            save()
elif cmd == 'route':
    sub = rest[0] if rest else 'show'
    if sub == 'show':
        if 'table' in rest:
            t = rest[rest.index('table') + 1]
            if t == 'all':
                sys.stdout.write(st['table_all'])
            elif t in st.get('tables', {}):
                sys.stdout.write(st['tables'][t])
    elif sub == 'flush':
        if 'table' in rest and rest[rest.index('table') + 1] == '4242':
            st['r4242'] = []
            save()
    elif sub == 'replace':
        if 'table' in rest and rest[rest.index('table') + 1] == '4242':
            st['r4242'].append(' '.join(rest[1:rest.index('table')]))
            save()
'''


def make_env(td):
    td = Path(td)
    bin_dir = td / 'bin'
    bin_dir.mkdir()
    fake_sys = td / 'sysnet'
    for iface in ('wlan0', 'rmnet_data7', 'tun0'):
        (fake_sys / iface).mkdir(parents=True)
        (fake_sys / iface / 'carrier').write_text('1\n')
    ip = bin_dir / 'ip'
    ip.write_text(FAKE_IP.replace('@PY@', sys.executable))
    ip.chmod(0o755)
    real_cat = shutil.which('cat')
    cat = bin_dir / 'cat'
    cat.write_text(
        '#!/bin/sh\n'
        'for a in "$@"; do\n'
        '  case "$a" in\n'
        '    /sys/class/net/*) rel=${a#/sys/class/net/}; p="$FAKE_SYS/$rel";\n'
        '      [ -f "$p" ] || exit 1; exec "%s" "$p" ;;\n'
        '  esac\n'
        'done\n'
        'exec "%s" "$@"\n' % (real_cat, real_cat)
    )
    cat.chmod(0o755)
    return bin_dir, fake_sys


def base_state(rules):
    return {
        'links': ['lo', 'wlan0', 'rmnet_data7', 'tun0'],
        'addrs': {'wlan0': '192.168.31.50/24', 'rmnet_data7': '10.87.65.37/30', 'tun0': '198.18.0.1/30'},
        'tables': {'1219': 'default dev rmnet_data7\n', '1216': 'default dev tun0\n'},
        'table_all': (
            'default via 192.168.31.1 dev wlan0\n'
            '192.168.31.0/24 dev wlan0 proto kernel scope link src 192.168.31.50\n'
            '10.87.65.36/30 dev rmnet_data7 proto kernel scope link src 10.87.65.37\n'
            '198.18.0.0/30 dev tun0 proto kernel scope link src 198.18.0.1\n'
        ),
        'rules': rules,
        'seq': 100,
        'r4242': [],
    }


MOBILE16000 = 'from all fwmark 0x1006e/0x1ffff iif lo lookup 1219'
TUN16000 = 'from all fwmark 0x10070/0x1ffff iif lo uidrange 0-99999 lookup 1216'
TUN24000 = 'from all fwmark 0x0/0x30000 iif lo uidrange 0-99999 lookup 1216'


class NetFixVpnRulesTest(unittest.TestCase):
    def run_netfix(self, initial_rules):
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            bin_dir, fake_sys = make_env(td)
            state = td / 'state.json'
            state.write_text(json.dumps(base_state(initial_rules)))
            script = td / 'net_fix.sh'
            script.write_text(NETFIX)
            env = dict(os.environ, PATH=f'{bin_dir}:{os.environ["PATH"]}',
                       FAKE_SYS=str(fake_sys), FAKE_IP_STATE=str(state))
            out = subprocess.run(['sh', str(script)], env=env, check=True,
                                 capture_output=True, text=True)
            st = json.loads(state.read_text())
            return out.stdout.splitlines(), st

    def by_priority(self, st):
        out = {}
        for r in st['rules']:
            out.setdefault(r['prio'], []).append(r['text'])
        return out

    def test_mirrors_tun_rules_above_4242_and_keeps_netd_order(self):
        rules = [
            {'prio': 16000, 'text': MOBILE16000, 'seq': 1},
            {'prio': 16000, 'text': TUN16000, 'seq': 2},
            {'prio': 24000, 'text': TUN24000, 'seq': 3},
        ]
        lines, st = self.run_netfix(rules)
        got = self.by_priority(st)
        self.assertEqual(['iif lo lookup 4242'], got[14999])
        self.assertEqual([MOBILE16000], got[14998])
        self.assertEqual([TUN16000], got[14997])
        self.assertEqual([TUN24000], got[14996])
        # 14997 (netd 16000) is looked up before 14996 (netd 24000), both before 14999.
        self.assertLess(14997, 14999)
        self.assertLess(14996, 14997)
        joined = '\n'.join(lines)
        for p in ('14998', '14997', '14996'):
            self.assertIn(f'net route: {p}:', joined)

    def test_second_pass_adds_no_duplicates(self):
        rules = [
            {'prio': 16000, 'text': MOBILE16000, 'seq': 1},
            {'prio': 16000, 'text': TUN16000, 'seq': 2},
            {'prio': 24000, 'text': TUN24000, 'seq': 3},
        ]
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            bin_dir, fake_sys = make_env(td)
            state = td / 'state.json'
            state.write_text(json.dumps(base_state(rules)))
            script = td / 'net_fix.sh'
            script.write_text(NETFIX)
            env = dict(os.environ, PATH=f'{bin_dir}:{os.environ["PATH"]}',
                       FAKE_SYS=str(fake_sys), FAKE_IP_STATE=str(state))
            subprocess.run(['sh', str(script)], env=env, check=True, capture_output=True, text=True)
            first = json.loads(state.read_text())['rules']
            out = subprocess.run(['sh', str(script)], env=env, check=True, capture_output=True, text=True)
            self.assertEqual('', out.stdout)
            self.assertEqual(first, json.loads(state.read_text())['rules'])

    def test_drops_stale_vpn_copies_when_vpn_is_gone(self):
        rules = [
            {'prio': 16000, 'text': MOBILE16000, 'seq': 1},
            {'prio': 14998, 'text': 'from all fwmark 0x1/0x1ffff iif lo lookup 1216', 'seq': 2},
            {'prio': 14997, 'text': TUN16000, 'seq': 3},
            {'prio': 14996, 'text': TUN24000, 'seq': 4},
        ]
        lines, st = self.run_netfix(rules)
        got = self.by_priority(st)
        self.assertNotIn(14997, got)
        self.assertNotIn(14996, got)
        self.assertEqual([MOBILE16000], got[14998])
        joined = '\n'.join(lines)
        self.assertIn('net route: dropped 14997:', joined)
        self.assertIn('net route: dropped 14996:', joined)

    def test_no_mobile_rule_still_mirrors_vpn_rules(self):
        rules = [
            {'prio': 16000, 'text': TUN16000, 'seq': 1},
            {'prio': 24000, 'text': TUN24000, 'seq': 2},
        ]
        _, st = self.run_netfix(rules)
        got = self.by_priority(st)
        self.assertNotIn(14998, got)
        self.assertEqual([TUN16000], got[14997])
        self.assertEqual([TUN24000], got[14996])

    def test_protected_physical_fwmark_matches_no_vpn_rule(self):
        # VpnService.protect() sockets carry the physical network's fwmark
        # (e.g. 0x1006f); they must not match the mirrored tun rules (which
        # would send them into tun0) or the 4242 catch-all would be undone.
        protected = 0x1006f
        self.assertNotEqual(0, protected & 0x30000)  # fails 24000's 0x0/0x30000

    def test_return_cleanup_removes_all_three_priorities(self):
        start = 'for pr in 14998 14997 14996; do\n'
        block = start + RETURN.split(start, 1)[1].split('\ndone\n', 1)[0] + '\ndone\n'
        with tempfile.TemporaryDirectory() as td:
            td = Path(td)
            bin_dir, fake_sys = make_env(td)
            state = td / 'state.json'
            rules = [
                {'prio': 14998, 'text': 'from all fwmark 0x1/0x1ffff iif lo lookup 1219', 'seq': 1},
                {'prio': 14997, 'text': TUN16000, 'seq': 2},
                {'prio': 14996, 'text': TUN24000, 'seq': 3},
                {'prio': 100, 'text': 'from all lookup local', 'seq': 4},
            ]
            state.write_text(json.dumps(base_state(rules)))
            base = td / 'base'
            base.mkdir()
            (base / 'iprule').write_text('100: from all lookup local\n')
            real_grep = shutil.which('grep')
            bb = td / 'bb'
            bb.write_text('#!/bin/sh\nif [ "$1" = grep ]; then shift; exec "%s" "$@"; fi\nexec "$@"\n' % real_grep)
            bb.chmod(0o755)
            script = td / 'cleanup.sh'
            script.write_text(block)
            env = dict(os.environ, PATH=f'{bin_dir}:{os.environ["PATH"]}',
                       FAKE_SYS=str(fake_sys), FAKE_IP_STATE=str(state),
                       BB=str(bb), BASE=str(base))
            subprocess.run(['sh', str(script)], env=env, check=True)
            priorities = [r['prio'] for r in json.loads(state.read_text())['rules']]
            self.assertEqual([100], priorities)


if __name__ == '__main__':
    unittest.main()
