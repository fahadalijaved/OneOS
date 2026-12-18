#!/usr/bin/env python3
"""net_fix.sh mirrors netd's tun* VPN rules alongside rmnet_data* at priority 14998 (Issue #495).

Without mirroring 16000/24000 tun* rules before 14999 (from all iif lo lookup 4242),
non-HttpProxy app traffic (such as Telegram or Clash Fake-IPs) hits table 4242's
physical default route before reaching netd's VPN rules.
"""
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PREPARE = (ROOT / 'switcher/assets/guest_prepare.sh').read_text()
RETURN = (ROOT / 'switcher/assets/return_to_oneui.sh').read_text()


def extract_net_fix():
    body = PREPARE.split('cat > "$STAGE/data/local/tmp/net_fix.sh" <<\'NETFIX\'\n', 1)[1]
    body = body.split('\nNETFIX\n', 1)[0] + '\n'
    return body.replace('/sys/class/net/', '$FAKE_SYS/')


FAKE_IP = r'''#!/usr/bin/env python3
import json, os, sys
state = json.loads(open(os.environ['FAKE_IP_STATE']).read())
args = sys.argv[1:]
family = 'v4'
if args and args[0] == '-4':
    args = args[1:]
elif args and args[0] == '-6':
    family = 'v6'
    args = args[1:]
if args == ['addr', 'show', 'wlan0'] or (len(args) == 3 and args[:2] == ['addr', 'show']):
    print(state['addrs'].get(args[2], ''), end='')
elif args[:2] == ['rule', 'show']:
    print(state['rules'], end='')
elif args[:2] == ['rule', 'add'] or args[:2] == ['rule', 'del']:
    with open(os.environ['FAKE_IP_LOG'], 'a') as f:
        f.write(' '.join(args) + '\n')
elif args[:3] == ['route', 'show', 'table']:
    tbl = args[3]
    key = 'tables6' if family == 'v6' else 'tables'
    print(state.get(key, {}).get(tbl, ''), end='')
elif args[:2] == ['route', 'replace'] or args[:2] == ['route', 'del'] or args[:2] == ['route', 'flush']:
    pass
elif args[:2] == ['-br', 'link'] or args[:2] == ['-br', 'addr']:
    pass
elif args[:2] == ['-o', 'link']:
    print(state.get('links', ''), end='')
'''


class NetFixVpnTest(unittest.TestCase):
    def run_net_fix(self, rules, tables=None, tables6=None, addrs=None):
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            fake_sys = d / 'sys/wlan0'
            fake_sys.mkdir(parents=True)
            (fake_sys / 'carrier').write_text('1\n')

            bin_dir = d / 'bin'
            bin_dir.mkdir()
            ip_path = bin_dir / 'ip'
            ip_path.write_text(FAKE_IP)
            ip_path.chmod(0o755)
            md5_path = bin_dir / 'md5sum'
            md5_path.write_text('#!/bin/sh\ncksum\n')
            md5_path.chmod(0o755)

            state = {
                'addrs': addrs or {'wlan0': '    inet 192.168.31.10/24 brd 192.168.31.255 scope global wlan0\n'},
                'rules': rules,
                'tables': {
                    'all': (
                        'default via 192.168.31.1 dev wlan0 table wlan0\n'
                        '192.168.31.0/24 dev wlan0 proto kernel scope link src 192.168.31.10 table wlan0\n'
                    ),
                    '4242': (
                        'default via 192.168.31.1 dev wlan0\n'
                        '192.168.31.0/24 dev wlan0 scope link\n'
                    ),
                    **(tables or {}),
                },
                'tables6': tables6 or {},
            }
            state_path = d / 'state.json'
            state_path.write_text(json.dumps(state))
            log_path = d / 'ip.log'

            script = d / 'net_fix.sh'
            script.write_text(extract_net_fix())
            script.chmod(0o755)

            env = {
                **os.environ,
                'PATH': f'{bin_dir}:{os.environ.get("PATH", "")}',
                'FAKE_SYS': str(d / 'sys'),
                'FAKE_IP_STATE': str(state_path),
                'FAKE_IP_LOG': str(log_path),
                'ONEOS_NETFIX_FULL': '1',
            }
            res = subprocess.run(['/bin/sh', str(script)], capture_output=True, text=True, timeout=30, env=env)
            self.assertEqual(res.returncode, 0, res.stderr + res.stdout)
            self.assertEqual(res.stderr, '')
            ops = log_path.read_text().splitlines() if log_path.exists() else []
            return ops, res.stdout

    def test_mirrors_host_named_rmnet_and_tun_rules(self):
        rules = (
            '14998:\tfrom all fwmark 0x1006e/0x1ffff iif lo lookup rmnet_data7 \n'
            '14999:\tfrom all iif lo lookup 4242 \n'
            '16000:\tfrom all fwmark 0x1006e/0x1ffff iif lo lookup rmnet_data7 \n'
            '16000:\tfrom all fwmark 0x1006f/0x1ffff iif lo lookup wlan0 \n'
            '16000:\tfrom all fwmark 0x10070/0x1ffff iif lo uidrange 0-0 lookup tun0 \n'
            '16000:\tfrom all fwmark 0x10070/0x1ffff iif lo uidrange 0-99999 lookup tun0 \n'
            '24000:\tfrom all fwmark 0xc0070/0xcffff lookup tun0 \n'
            '24000:\tfrom all fwmark 0x0/0x30000 iif lo uidrange 0-99999 lookup tun0 \n'
            '24000:\tfrom all fwmark 0x0/0x30000 iif lo lookup wlan0 \n'
        )
        ops, _ = self.run_net_fix(rules)
        self.assertEqual(ops, [
            'rule add from all fwmark 0x10070/0x1ffff iif lo uidrange 0-0 lookup tun0 priority 14998',
            'rule add from all fwmark 0x10070/0x1ffff iif lo uidrange 0-99999 lookup tun0 priority 14998',
            'rule add from all fwmark 0xc0070/0xcffff lookup tun0 priority 14998',
            'rule add from all fwmark 0x0/0x30000 iif lo uidrange 0-99999 lookup tun0 priority 14998',
        ])

    def test_guest_numeric_tables_resolve_past_lo_routes_and_stay_idempotent(self):
        rules = (
            '14998:\tfrom all fwmark 0x1006e/0x1ffff iif lo lookup 1219 \n'
            '14998:\tfrom all fwmark 0x0/0x30000 iif lo uidrange 0-99999 lookup 1142 \n'
            '14999:\tfrom all iif lo lookup 4242 \n'
            '16000:\tfrom all fwmark 0x1006e/0x1ffff iif lo lookup 1219 \n'
            '16000:\tfrom all fwmark 0x1006f/0x1ffff iif lo lookup 1051 \n'
            '16000:\tfrom all fwmark 0x10070/0x1ffff iif lo uidrange 0-99999 lookup 1142 \n'
            '24000:\tfrom all fwmark 0x0/0x30000 iif lo uidrange 0-99999 lookup 1142 \n'
        )
        tables = {
            '1219': 'default dev rmnet_data7 proto static scope link\n',
            '1051': 'default via 192.168.31.1 dev wlan0\n',
            '1142': (
                'unreachable 192.0.2.0/24 dev lo\n'
                'default dev tun0 proto static scope link\n'
            ),
        }
        ops, _ = self.run_net_fix(rules, tables=tables)
        self.assertEqual(ops, [
            'rule add from all fwmark 0x10070/0x1ffff iif lo uidrange 0-99999 lookup 1142 priority 14998',
        ])

    def test_wifi_only_cleans_stale_tun_rules_when_vpn_stops(self):
        rules = (
            '14998:\tfrom all fwmark 0x10070/0x1ffff iif lo uidrange 0-99999 lookup tun0 \n'
            '14998:\tfrom all fwmark 0x0/0x30000 iif lo uidrange 0-99999 lookup tun0 \n'
            '14999:\tfrom all iif lo lookup 4242 \n'
            '16000:\tfrom all fwmark 0x1006f/0x1ffff iif lo lookup wlan0 \n'
        )
        ops, _ = self.run_net_fix(rules)
        self.assertEqual(ops, [
            'rule del from all fwmark 0x10070/0x1ffff iif lo uidrange 0-99999 lookup tun0 priority 14998',
            'rule del from all fwmark 0x0/0x30000 iif lo uidrange 0-99999 lookup tun0 priority 14998',
        ])

    def test_netd_restarting_with_no_16000_or_24000_rules_preserves_14998(self):
        rules = (
            '14998:\tfrom all fwmark 0x1006e/0x1ffff iif lo lookup rmnet_data7 \n'
            '14998:\tfrom all fwmark 0x0/0x30000 iif lo uidrange 0-99999 lookup tun0 \n'
            '14999:\tfrom all iif lo lookup 4242 \n'
        )
        ops, _ = self.run_net_fix(rules)
        self.assertEqual(ops, [])

    def test_guest_ipv6_only_numeric_tables_do_not_drop_14998_rules(self):
        rules = (
            '14998:\tfrom all fwmark 0xd0065/0xdffff iif lo lookup 1119 \n'
            '14998:\tfrom all fwmark 0x0/0x30000 iif lo uidrange 0-99999 lookup 1142 \n'
            '14999:\tfrom all iif lo lookup 4242 \n'
            '16000:\tfrom all fwmark 0xd0065/0xdffff iif lo lookup 1119 \n'
            '16000:\tfrom all fwmark 0x1006f/0x1ffff iif lo lookup 1051 \n'
            '24000:\tfrom all fwmark 0x0/0x30000 iif lo uidrange 0-99999 lookup 1142 \n'
        )
        tables = {
            '1051': 'default via 192.168.31.1 dev wlan0\n',
        }
        tables6 = {
            '1119': 'default via fe80::3 dev rmnet_data1 proto static metric 1024\n',
            '1142': 'default dev tun0 proto static metric 1024\n',
        }
        ops, _ = self.run_net_fix(rules, tables=tables, tables6=tables6)
        self.assertEqual(ops, [])

    def test_return_script_clears_many_14998_rules(self):
        self.assertIn('while [ $n -lt 256 ] && ip rule del priority 14998', RETURN)


if __name__ == '__main__':
    unittest.main()
