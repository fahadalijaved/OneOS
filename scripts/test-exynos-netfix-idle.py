#!/usr/bin/env python3
"""Regression tests for Exynos/multi-SoC net_fix.sh routing & OneOS idle polling optimizations."""

import glob
import json
import os
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / 'switcher' / 'assets'
PATCHES = ROOT / 'switcher' / 'patches'
GUEST_PREPARE = ASSETS / 'guest_prepare.sh'
ONEOS_SWITCH = ASSETS / 'oneos_switch.sh'
EDM_DEX = ASSETS / 'OneOSEdmStub.dex'
SCREENWATCH_JAVA = PATCHES / 'OneOSScreenWatch.java'
SOUNDFX_JAVA = PATCHES / 'OneOSSoundFx.java'
AUDIOPARAM_JAVA = PATCHES / 'OneOSAudioParam.java'


def slice_block(text: str, start: str, end: str) -> str:
    i = text.find(start)
    if i < 0:
        raise AssertionError(f'missing start marker: {start!r}')
    j = text.find(end, i + len(start))
    if j < 0:
        raise AssertionError(f'missing end marker: {end!r}')
    return text[i:j]


def extract_net_fix() -> str:
    gp = GUEST_PREPARE.read_text(encoding='utf-8')
    start_m = 'cat > "$STAGE/data/local/tmp/net_fix.sh" <<\'NETFIX\'\n'
    i = gp.find(start_m)
    if i < 0:
        raise AssertionError('missing net_fix.sh heredoc start')
    i += len(start_m)
    j = gp.find('\nNETFIX\n', i)
    if j < 0:
        raise AssertionError('missing net_fix.sh heredoc end')
    return gp[i:j] + '\n'


def extract_bring_watch() -> str:
    gp = GUEST_PREPARE.read_text(encoding='utf-8')
    start_m = 'cat > "$STAGE/bring_watch.sh" <<\'BWEOF\'\n'
    i = gp.find(start_m)
    if i < 0:
        raise AssertionError('missing bring_watch.sh heredoc start')
    i += len(start_m)
    j = gp.find('\nBWEOF\n', i)
    if j < 0:
        raise AssertionError('missing bring_watch.sh heredoc end')
    return gp[i:j] + '\n'


def find_android_jar() -> Path | None:
    candidates = [
        os.environ.get('ANDROID_HOME', ''),
        os.environ.get('ANDROID_SDK_ROOT', ''),
    ]
    local_app = os.environ.get('LOCALAPPDATA', '')
    if local_app:
        candidates.append(os.path.join(local_app, 'Android', 'Sdk'))
    candidates.extend([
        os.path.expanduser('~/AppData/Local/Android/Sdk'),
        '/opt/android-sdk',
        os.path.expanduser('~/Android/Sdk'),
    ])
    for sdk in candidates:
        if not sdk:
            continue
        jars = sorted(glob.glob(os.path.join(sdk, 'platforms', '*', 'android.jar')))
        if jars:
            return Path(jars[-1])
    return None


def find_java_tools() -> tuple[str, str] | None:
    javac = shutil.which('javac')
    java = shutil.which('java')
    if javac and java:
        return javac, java
    for base_glob in (
        'C:/Program Files/Java/jdk-*/bin',
        '/mnt/c/Program Files/Java/jdk-*/bin',
    ):
        for bindir in sorted(glob.glob(base_glob), reverse=True):
            for ext in ('', '.exe'):
                jc = os.path.join(bindir, 'javac' + ext)
                jv = os.path.join(bindir, 'java' + ext)
                if os.path.isfile(jc) and os.path.isfile(jv):
                    return jc, jv
    return None


def to_tool_path(p: Path | str, tool: str) -> str:
    s = str(p)
    if tool.lower().endswith('.exe') and os.name != 'nt':
        res = subprocess.run(['wslpath', '-w', s], check=True, capture_output=True, text=True)
        return res.stdout.strip()
    return s


MOCK_IP_PY = r"""#!/usr/bin/env python3
import json
import os
import sys

state_path = os.environ['MOCK_IP_STATE']
log_path = os.environ['MOCK_IP_LOG']
with open(state_path, 'r', encoding='utf-8') as f:
    st = json.load(f)


def save():
    with open(state_path, 'w', encoding='utf-8') as f:
        json.dump(st, f)


def log_op(args):
    with open(log_path, 'a', encoding='utf-8') as f:
        f.write(' '.join(args) + '\n')


args = sys.argv[1:]
v6 = False
brief = False
oneline = False
while args and args[0].startswith('-'):
    flag = args.pop(0)
    if flag == '-6':
        v6 = True
    elif flag == '-4':
        v6 = False
    elif flag == '-br':
        brief = True
    elif flag == '-o':
        oneline = True

if not args:
    sys.exit(1)

obj = args[0]
action = args[1] if len(args) > 1 else 'show'
rest = args[2:]

if obj == 'link' and action == 'show':
    if brief:
        for iface, info in st['ifaces'].items():
            state = 'UP' if info.get('carrier') == 1 else 'DOWN'
            print(f'{iface:<16} {state}')
    else:
        for idx, (iface, info) in enumerate(st['ifaces'].items(), 1):
            flags = 'UP,LOWER_UP' if info.get('carrier') == 1 else 'DOWN'
            print(f'{idx}: {iface}: <{flags}> mtu 1500 qdisc mq state UNKNOWN')
    sys.exit(0)

if obj == 'addr' and action == 'show':
    target = rest[0] if rest and not rest[0].startswith('scope') else None
    if brief:
        for iface, info in st['ifaces'].items():
            if target and iface != target:
                continue
            state = 'UP' if info.get('carrier') == 1 else 'DOWN'
            v4 = info.get('inet4', '')
            print(f'{iface:<16} {state:<14} {v4}')
    else:
        for iface, info in st['ifaces'].items():
            if target and iface != target:
                continue
            v4 = info.get('inet4', '')
            if v4:
                print(f'2: {iface}: <UP>')
                print(f'    inet {v4} scope global {iface}')
    sys.exit(0)

if obj == 'rule':
    if action == 'show':
        for prio in sorted(int(k) for k in st['rules']):
            for rule in st['rules'][str(prio)]:
                print(f'{prio}:\t{rule} ')
        sys.exit(0)
    if action in ('add', 'del'):
        log_op(['rule', action] + rest)
        prio = None
        toks = list(rest)
        if 'priority' in toks:
            idx = toks.index('priority')
            if idx + 1 < len(toks):
                prio = str(toks[idx + 1])
                del toks[idx:idx + 2]
        if prio is None:
            prio = '32766'
        rule_str = ' '.join(toks)
        if rule_str and not rule_str.startswith('from '):
            rule_str = 'from all ' + rule_str
        rules = st['rules'].setdefault(prio, [])
        if action == 'add':
            if rule_str and rule_str not in rules:
                rules.append(rule_str)
            save()
            sys.exit(0)
        if action == 'del':
            if not rule_str:
                if rules:
                    rules.pop(0)
                    save()
                    sys.exit(0)
                sys.exit(2)
            if rule_str in rules:
                rules.remove(rule_str)
                save()
                sys.exit(0)
            sys.exit(2)

if obj == 'route':
    if action == 'show':
        tbl = 'main'
        if 'table' in rest:
            idx = rest.index('table')
            if idx + 1 < len(rest):
                tbl = str(rest[idx + 1])
        key = 'routes6' if v6 else 'routes4'
        tbl_map = st.get(key, {})
        if tbl == 'all':
            for tname, lines in tbl_map.items():
                for ln in lines:
                    if tname == 'main':
                        print(ln)
                    elif ' table ' in ln:
                        print(ln)
                    else:
                        print(f'{ln} table {tname}')
        else:
            for ln in tbl_map.get(tbl, []):
                print(ln)
        sys.exit(0)
    if action in ('flush', 'replace', 'del'):
        log_op(['route', action] + rest)
        tbl = 'main'
        toks = list(rest)
        if 'table' in toks:
            idx = toks.index('table')
            if idx + 1 < len(toks):
                tbl = str(toks[idx + 1])
                del toks[idx:idx + 2]
        tbls = st['routes6' if v6 else 'routes4']
        lines = tbls.setdefault(tbl, [])
        if action == 'flush':
            tbls[tbl] = []
            save()
            sys.exit(0)
        if action == 'replace':
            route_str = ' '.join(toks)
            head = toks[0] if toks else ''
            if head == 'throw' and len(toks) >= 2:
                prefix = 'throw ' + toks[1]
                lines[:] = [l for l in lines if not l.startswith(prefix)]
            elif head == 'default':
                lines[:] = [l for l in lines if not l.startswith('default ')]
            elif head:
                lines[:] = [l for l in lines if not l.startswith(head + ' ')]
            lines.append(route_str)
            save()
            sys.exit(0)
        if action == 'del':
            route_str = ' '.join(toks)
            if route_str in lines:
                lines.remove(route_str)
            elif len(toks) >= 2 and toks[0] == 'throw':
                prefix = 'throw ' + toks[1]
                lines[:] = [l for l in lines if not l.startswith(prefix)]
            save()
            sys.exit(0)

sys.stderr.write(f'unsupported mock ip call: {sys.argv[1:]}\n')
sys.exit(1)
"""


class ExynosNetFixTest(unittest.TestCase):
    def _run_netfix(self, state: dict, extra_env: dict[str, str] | None = None) -> tuple[subprocess.CompletedProcess, dict, list[str]]:
        if os.name == 'nt' or not shutil.which('sh'):
            self.skipTest('POSIX /bin/sh net_fix runtime tests require Linux/WSL')

        netfix_src = extract_net_fix()
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            sysnet = root / 'sys_net'
            for iface, info in state['ifaces'].items():
                d = sysnet / iface
                d.mkdir(parents=True, exist_ok=True)
                (d / 'carrier').write_text(str(info.get('carrier', 0)), encoding='utf-8')

            patched = netfix_src.replace('/sys/class/net/', str(sysnet) + '/')
            script = root / 'net_fix.sh'
            script.write_text(patched, encoding='utf-8')
            script.chmod(0o755)

            mockbin = root / 'mockbin'
            mockbin.mkdir()
            ip_path = mockbin / 'ip'
            ip_path.write_text(MOCK_IP_PY, encoding='utf-8')
            ip_path.chmod(0o755)

            state_path = root / 'ip_state.json'
            state_path.write_text(json.dumps(state), encoding='utf-8')
            log_path = root / 'ip_ops.log'
            log_path.write_text('', encoding='utf-8')

            env = os.environ.copy()
            env['PATH'] = f'{mockbin}:{env.get("PATH", "")}'
            env['MOCK_IP_STATE'] = str(state_path)
            env['MOCK_IP_LOG'] = str(log_path)
            env['ONEOS_NETFIX_FULL'] = '1'
            if extra_env:
                env.update(extra_env)

            proc = subprocess.run(['/bin/sh', str(script)], capture_output=True, text=True, env=env)
            final_state = json.loads(state_path.read_text(encoding='utf-8'))
            ops = [ln for ln in log_path.read_text(encoding='utf-8').splitlines() if ln.strip()]
            return proc, final_state, ops

    def test_exynos_wifi_plus_ims_rmnet16_mirrors_16000_and_17000(self):
        state = {
            'ifaces': {
                'dummy0': {'carrier': 1, 'inet4': '192.0.0.2/29'},
                'wlan0': {'carrier': 1, 'inet4': '10.10.0.56/17'},
                'rmnet16': {'carrier': 1, 'inet4': '100.73.151.115/24'},
            },
            'rules': {
                '0': ['from all lookup local'],
                '16000': [
                    'from all fwmark 0x1007e/0x1ffff iif lo lookup wlan0',
                    'from all fwmark 0x1009b/0x1ffff iif lo lookup rmnet16',
                ],
                '17000': [
                    'from all iif lo oif dummy0 lookup dummy0',
                    'from all iif lo oif wlan0 lookup wlan0',
                    'from all iif lo oif rmnet16 lookup rmnet16',
                ],
                '22000': ['from all fwmark 0x0/0xffff iif lo lookup wlan0'],
            },
            'routes4': {
                'wlan0': [
                    'default via 10.10.0.1 dev wlan0',
                    '10.10.0.0/17 dev wlan0 scope link',
                ],
                'rmnet16': [
                    '100.73.151.0/24 dev rmnet16 scope link',
                ],
                'dummy0': [
                    '192.0.0.0/29 dev dummy0 scope link',
                ],
            },
            'routes6': {},
        }
        proc, final_st, _ = self._run_netfix(state)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        # Table 4242 uses wlan0 and throws rmnet16's subnet.
        self.assertIn('default via 10.10.0.1 dev wlan0', final_st['routes4'].get('4242', []))
        self.assertIn('throw 100.73.151.0/24', final_st['routes4'].get('4242', []))
        # Both 16000 fwmark and 17000 oif rules for rmnet16 are mirrored to 14998.
        r14998 = final_st['rules'].get('14998', [])
        self.assertEqual(
            sorted(r14998),
            sorted([
                'from all fwmark 0x1009b/0x1ffff iif lo lookup rmnet16',
                'from all iif lo oif rmnet16 lookup rmnet16',
            ]),
        )
        # wlan0 and dummy0 must never leak into 14998.
        self.assertFalse(any('wlan0' in r or 'dummy0' in r for r in r14998), r14998)
        self.assertIn('from all iif lo lookup 4242', final_st['rules'].get('14999', []))

    def test_guest_numeric_tables_ipv4_ipv6_and_epdg_oif_fallback(self):
        state = {
            'ifaces': {
                'wlan0': {'carrier': 1, 'inet4': '10.10.0.56/17'},
                'rmnet16': {'carrier': 1, 'inet4': '100.73.151.115/24'},
                'epdg1': {'carrier': 1, 'inet4': '10.1.2.3/32'},
            },
            'rules': {
                '16000': [
                    'from all fwmark 0x1009b/0x1ffff iif lo lookup 1031',
                    'from all fwmark 0x1009c/0x1ffff iif lo lookup 1032',
                    'from all fwmark 0x1007e/0x1ffff iif lo lookup 1020',
                ],
                '17000': [
                    'from all iif lo oif rmnet16 lookup 1031',
                    'from all iif lo oif epdg1 lookup 1033',
                    'from all iif lo oif wlan0 lookup 1020',
                ],
            },
            'routes4': {
                '1020': [
                    'default via 10.10.0.1 dev wlan0',
                    '10.10.0.0/17 dev wlan0 scope link',
                ],
                '1031': ['100.73.151.0/24 dev rmnet16 scope link'],
                # Table 1033 intentionally empty to verify oif epdg1 fallback when tdev returns empty.
            },
            'routes6': {
                '1032': ['fe80::/64 dev rmnet17 proto kernel metric 256'],
            },
        }
        proc, final_st, _ = self._run_netfix(state)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        r14998 = final_st['rules'].get('14998', [])
        self.assertEqual(
            sorted(r14998),
            sorted([
                'from all fwmark 0x1009b/0x1ffff iif lo lookup 1031',
                'from all fwmark 0x1009c/0x1ffff iif lo lookup 1032',
                'from all iif lo oif rmnet16 lookup 1031',
                'from all iif lo oif epdg1 lookup 1033',
            ]),
        )

    def test_epdg_excluded_from_default_upstream_even_when_listed_first(self):
        state = {
            'ifaces': {
                'wlan0': {'carrier': 0, 'inet4': ''},
                'rmnet_ipa0': {'carrier': 1, 'inet4': '192.0.0.1/24'},
                'umts_dummy': {'carrier': 1, 'inet4': '192.0.1.1/24'},
                'epdg1': {'carrier': 1, 'inet4': '10.1.2.3/32'},
                'rmnet0': {'carrier': 1, 'inet4': '10.88.1.5/30'},
            },
            'rules': {
                '16000': [
                    'from all fwmark 0x10065/0x1ffff iif lo lookup epdg1',
                    'from all fwmark 0x10066/0x1ffff iif lo lookup rmnet0',
                ],
                '22000': [
                    # Deliberately non-default table order so fallback link loop also gets tested.
                    'from all fwmark 0x0/0xffff iif lo lookup rmnet0',
                ],
            },
            'routes4': {
                'epdg1': ['10.1.2.0/30 dev epdg1 scope link'],
                'rmnet0': ['10.88.1.4/30 dev rmnet0 scope link'],
                'rmnet_ipa0': ['192.0.0.0/24 dev rmnet_ipa0 scope link'],
            },
            'routes6': {},
        }
        # First with default-network rule pointing at rmnet0:
        proc, final_st, _ = self._run_netfix(state)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        t4242 = final_st['routes4'].get('4242', [])
        self.assertIn('default dev rmnet0', t4242)
        self.assertIn('10.88.1.4/30 dev rmnet0', t4242)
        self.assertIn('from all fwmark 0x10065/0x1ffff iif lo lookup epdg1', final_st['rules'].get('14998', []))

        # Second: no 0x0/0xffff default-network rule -> link scan order sees rmnet_ipa0, umts_dummy, epdg1 before rmnet0!
        state_fallback = json.loads(json.dumps(state))
        state_fallback['rules']['22000'] = []
        proc2, final_st2, _ = self._run_netfix(state_fallback)
        self.assertEqual(proc2.returncode, 0, proc2.stderr)
        self.assertIn('default dev rmnet0', final_st2['routes4'].get('4242', []))

    def test_cross_soc_mobile_raw_ip_interfaces(self):
        for ifname, cidr, subnet in (
            ('rmnet0', '10.10.1.2/30', '10.10.1.0/30'),
            ('v4-rmnet0', '192.0.0.4/32', '192.0.0.4/32'),
            ('rmnet_data0', '10.20.1.2/30', '10.20.1.0/30'),
            ('ccmni0', '10.30.1.2/30', '10.30.1.0/30'),
            ('seth_lte0', '10.40.1.2/30', '10.40.1.0/30'),
        ):
            with self.subTest(iface=ifname):
                state = {
                    'ifaces': {
                        'wlan0': {'carrier': 0, 'inet4': ''},
                        ifname: {'carrier': 1, 'inet4': cidr},
                    },
                    'rules': {
                        '16000': [f'from all fwmark 0x10080/0x1ffff iif lo lookup {ifname}'],
                        '22000': [f'from all fwmark 0x0/0xffff iif lo lookup {ifname}'],
                    },
                    'routes4': {
                        ifname: [f'{subnet} dev {ifname} scope link'],
                    },
                    'routes6': {},
                }
                proc, final_st, _ = self._run_netfix(state)
                self.assertEqual(proc.returncode, 0, proc.stderr)
                t4242 = final_st['routes4'].get('4242', [])
                self.assertIn(f'default dev {ifname}', t4242)
                self.assertNotIn('.1 dev', ' '.join(t4242))

    def test_rule_churn_and_empty_want_guard(self):
        # Part A: Stale 14998 deleted, new 14998 added.
        state_churn = {
            'ifaces': {
                'wlan0': {'carrier': 1, 'inet4': '10.10.0.56/17'},
                'rmnet16': {'carrier': 1, 'inet4': '100.73.151.115/24'},
            },
            'rules': {
                '14998': ['from all fwmark 0x1009b/0x1ffff iif lo lookup rmnet16'],
                '14999': ['from all iif lo lookup 4242'],
                '16000': ['from all fwmark 0x1009c/0x1ffff iif lo lookup rmnet16'],
            },
            'routes4': {
                'wlan0': ['default via 10.10.0.1 dev wlan0', '10.10.0.0/17 dev wlan0 scope link'],
                'rmnet16': ['100.73.151.0/24 dev rmnet16 scope link'],
                '4242': ['10.10.0.0/17 dev wlan0', 'default via 10.10.0.1 dev wlan0', 'throw 100.73.151.0/24'],
            },
            'routes6': {},
        }
        proc, final_st, ops = self._run_netfix(state_churn)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertEqual(
            final_st['rules'].get('14998', []),
            ['from all fwmark 0x1009c/0x1ffff iif lo lookup rmnet16'],
        )
        self.assertTrue(any('rule del from all fwmark 0x1009b/0x1ffff iif lo lookup rmnet16 priority 14998' in o for o in ops), ops)
        self.assertTrue(any('rule add from all fwmark 0x1009c/0x1ffff iif lo lookup rmnet16 priority 14998' in o for o in ops), ops)

        # Part B: When netd has no 16000/17000/24000 rules (netd restarting), existing 14998 rules are preserved.
        state_empty = {
            'ifaces': {
                'wlan0': {'carrier': 1, 'inet4': '10.10.0.56/17'},
            },
            'rules': {
                '14998': ['from all fwmark 0x1009c/0x1ffff iif lo lookup 1031'],
                '14999': ['from all iif lo lookup 4242'],
            },
            'routes4': {
                'wlan0': ['default via 10.10.0.1 dev wlan0', '10.10.0.0/17 dev wlan0 scope link'],
                '4242': ['10.10.0.0/17 dev wlan0', 'default via 10.10.0.1 dev wlan0'],
            },
            'routes6': {},
        }
        proc2, final_st2, ops2 = self._run_netfix(state_empty)
        self.assertEqual(proc2.returncode, 0, proc2.stderr)
        self.assertEqual(
            final_st2['rules'].get('14998', []),
            ['from all fwmark 0x1009c/0x1ffff iif lo lookup 1031'],
        )
        self.assertFalse(any('rule del' in o and '14998' in o for o in ops2), ops2)

        # Part C: Wi-Fi-only with live 16000 wlan0 rule cleans stale 14998 rules (0.5.78 VPN/network teardown).
        state_wifi_only = {
            'ifaces': {
                'wlan0': {'carrier': 1, 'inet4': '10.10.0.56/17'},
            },
            'rules': {
                '14998': ['from all fwmark 0x1009c/0x1ffff iif lo lookup 1031'],
                '14999': ['from all iif lo lookup 4242'],
                '16000': ['from all fwmark 0x1007e/0x1ffff iif lo lookup wlan0'],
            },
            'routes4': {
                'wlan0': ['default via 10.10.0.1 dev wlan0', '10.10.0.0/17 dev wlan0 scope link'],
                '4242': ['10.10.0.0/17 dev wlan0', 'default via 10.10.0.1 dev wlan0'],
            },
            'routes6': {},
        }
        proc3, final_st3, ops3 = self._run_netfix(state_wifi_only)
        self.assertEqual(proc3.returncode, 0, proc3.stderr)
        self.assertEqual(final_st3['rules'].get('14998', []), [])
        self.assertTrue(any('rule del from all fwmark 0x1009c/0x1ffff iif lo lookup 1031 priority 14998' in o for o in ops3), ops3)

    def test_exynos_mobile_and_vpn_tun_combined(self):
        state = {
            'ifaces': {
                'wlan0': {'carrier': 1, 'inet4': '10.10.0.56/17'},
                'rmnet16': {'carrier': 1, 'inet4': '100.73.151.115/24'},
                'epdg1': {'carrier': 1, 'inet4': '10.1.2.3/32'},
                'tun0': {'carrier': 1, 'inet4': '10.9.0.2/24'},
            },
            'rules': {
                '16000': [
                    'from all fwmark 0x1007e/0x1ffff iif lo lookup wlan0',
                    'from all fwmark 0x1009b/0x1ffff iif lo lookup rmnet16',
                    'from all fwmark 0x100a0/0x1ffff iif lo uidrange 0-99999 lookup tun0',
                ],
                '17000': [
                    'from all iif lo oif wlan0 lookup wlan0',
                    'from all iif lo oif rmnet16 lookup rmnet16',
                    'from all iif lo oif epdg1 lookup epdg1',
                ],
                '24000': [
                    'from all fwmark 0x0/0x30000 iif lo uidrange 0-99999 lookup tun0',
                    'from all fwmark 0x0/0x30000 iif lo lookup wlan0',
                ],
            },
            'routes4': {
                'wlan0': ['default via 10.10.0.1 dev wlan0', '10.10.0.0/17 dev wlan0 scope link'],
                'rmnet16': ['100.73.151.0/24 dev rmnet16 scope link'],
                'epdg1': ['10.1.2.0/30 dev epdg1 scope link'],
                'tun0': ['default dev tun0 proto static scope link'],
            },
            'routes6': {},
        }
        proc, final_st, _ = self._run_netfix(state)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertEqual(
            sorted(final_st['rules'].get('14998', [])),
            sorted([
                'from all fwmark 0x1009b/0x1ffff iif lo lookup rmnet16',
                'from all fwmark 0x100a0/0x1ffff iif lo uidrange 0-99999 lookup tun0',
                'from all iif lo oif rmnet16 lookup rmnet16',
                'from all iif lo oif epdg1 lookup epdg1',
                'from all fwmark 0x0/0x30000 iif lo uidrange 0-99999 lookup tun0',
            ]),
        )

    def test_bring_watch_and_oneos_switch_watcher(self):
        bw = extract_bring_watch()
        self.assertIn('alive() { [ -f "$STAGE/rootfs/system/build.prop" ]; }', bw)
        self.assertNotIn('/proc/mounts', bw)
        self.assertIn('\n    sleep 5\n', bw)
        sw = ONEOS_SWITCH.read_text(encoding='utf-8')
        self.assertIn('/^1499[89]:/', sw)

    def test_soundfx_screenwatch_idle_backoff_and_dex(self):
        dex = EDM_DEX.read_bytes()
        for sym in (
            b'LOneOSSoundFx;',
            b'LOneOSScreenWatch;',
            b'computeIdleSleepMs',
            b'shouldProbeHealth',
            b'isScreenAwake',
            b'wakeMainLoop',
            b'sleepMain',
        ):
            self.assertIn(sym, dex, f'missing {sym!r} in OneOSEdmStub.dex')

        aj = find_android_jar()
        jt = find_java_tools()
        if aj is None or jt is None:
            self.skipTest('JDK / Android SDK not found for Java unit harness')
        javac, java = jt

        harness = r"""
public class TestIdleBackoff {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        check(OneOSScreenWatch.isScreenAwake(), "default screen awake");
        check(OneOSSoundFx.computeIdleSleepMs(true, 0, false) == 400L, "active -> 400ms");
        check(OneOSSoundFx.computeIdleSleepMs(true, 20, false) == 400L, "active regardless of ticks -> 400ms");
        check(OneOSSoundFx.computeIdleSleepMs(false, 0, false) == 400L, "silent tick 0 -> 400ms");
        check(OneOSSoundFx.computeIdleSleepMs(false, 4, true) == 400L, "silent tick 4 -> 400ms");
        check(OneOSSoundFx.computeIdleSleepMs(false, 5, true) == 800L, "silent awake tick 5 -> 800ms");
        check(OneOSSoundFx.computeIdleSleepMs(false, 5, false) == 2500L, "silent asleep tick 5 -> 2500ms");

        check(OneOSSoundFx.shouldProbeHealth(true, 7), "active always probes");
        check(OneOSSoundFx.shouldProbeHealth(false, 4), "warmup tick 4 probes");
        check(!OneOSSoundFx.shouldProbeHealth(false, 5), "silent tick 5 skips probe");
        check(OneOSSoundFx.shouldProbeHealth(false, 6), "silent tick 6 probes");
        check(!OneOSSoundFx.shouldProbeHealth(false, 7), "silent tick 7 skips probe");
        check(OneOSSoundFx.shouldProbeHealth(false, 12), "silent tick 12 probes");
        System.out.println("JAVA_IDLE_OK");
    }
}
"""
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            hp = d / 'TestIdleBackoff.java'
            hp.write_text(harness, encoding='utf-8')
            srcs = [
                to_tool_path(AUDIOPARAM_JAVA, javac),
                to_tool_path(SCREENWATCH_JAVA, javac),
                to_tool_path(SOUNDFX_JAVA, javac),
                to_tool_path(hp, javac),
            ]
            subprocess.run(
                [javac, '-nowarn', '--release', '17', '-cp', to_tool_path(aj, javac), '-d', to_tool_path(d, javac)] + srcs,
                check=True,
                capture_output=True,
                text=True,
            )
            cp_sep = ';' if java.lower().endswith('.exe') else os.pathsep
            res = subprocess.run(
                [java, '-cp', f'{to_tool_path(d, java)}{cp_sep}{to_tool_path(aj, java)}', 'TestIdleBackoff'],
                check=True,
                capture_output=True,
                text=True,
            )
            self.assertIn('JAVA_IDLE_OK', res.stdout)


if __name__ == '__main__':
    unittest.main()
