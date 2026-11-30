"""ColorOS 17 on One UI 8 (A17_ON_A16): a failed boot phase of ConnectivityServiceInitializer no longer stops the system.

coloros22test11, Exynos S22 (Homak a07f75d2): at boot phase 1000 One UI 8's NearbyService (in the phone's own
connectivity module, which this set keeps) asks Bluetooth to enable BLE scanning
(DiscoveryProviderManagerLegacy.setBleScanEnabled -> BluetoothAdapter.enableBLE), and One UI 8's Bluetooth server
refuses a system caller without an attribution tag (ServerBinder.getCallerIdentity: IllegalArgumentException "System
generic caller must set the Attribution tag"); the identity comes from ColorOS's Android 17 framework. Stock
SystemServiceManager wraps it in a RuntimeException and system_server died about a minute in, every session.

SystemServiceManager.lambda$startBootPhase$0 now logs and continues when that one service class
(com.android.server.ConnectivityServiceInitializer) throws; every other service keeps the stock behaviour. Nearby's
BLE scanning stays off for the session; connectivity itself started in the earlier phases.

Usage: a16_bootphase_connectivity.py <smali root dir>
Prints the smali_* directories (dex files) it changed, one per line.
"""
import os
import sys

REL = 'com/android/server/SystemServiceManager.smali'
HEAD = '.method private synthetic lambda$startBootPhase$0(Lcom/android/server/SystemService;)V'
MARK = 'OneOS: ConnectivityServiceInitializer boot phase'


def patch(text):
    if MARK in text:
        raise ValueError('already patched')
    lines = text.split('\n')
    try:
        i = lines.index(HEAD)
    except ValueError:
        raise ValueError('lambda$startBootPhase$0 not found')
    end = lines.index('.end method', i)
    body = lines[i:end]
    if not any(l.strip() == '.locals 6' for l in body[:3]):
        raise ValueError('unexpected .locals in lambda$startBootPhase$0')
    idx = [k for k in range(i, end) if lines[k].strip() == 'move-exception v2']
    if len(idx) != 1 or ':catch_0' not in '\n'.join(lines[idx[0] - 3:idx[0]]):
        raise ValueError('catch block not as expected')
    if 'Failed to boot service ' not in '\n'.join(body):
        raise ValueError('not the boot phase wrapper')
    k = idx[0] + 1
    lines[k:k] = [
        '',
        f'    # {MARK}: One UI 8 Nearby vs ColorOS 17 (patches/a16_bootphase_connectivity.py)',
        '    invoke-virtual {p1}, Ljava/lang/Object;->getClass()Ljava/lang/Class;',
        '    move-result-object v3',
        '    invoke-virtual {v3}, Ljava/lang/Class;->getName()Ljava/lang/String;',
        '    move-result-object v3',
        '    const-string v4, "com.android.server.ConnectivityServiceInitializer"',
        '    invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z',
        '    move-result v4',
        '    if-eqz v4, :oneos_bootphase_rethrow',
        '    const-string v3, "SystemServiceManager"',
        f'    const-string v4, "{MARK} failed, continuing (One UI 8 Nearby vs ColorOS 17)"',
        '    invoke-static {v3, v4, v2}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I',
        '    return-void',
        '',
        '    :oneos_bootphase_rethrow',
    ]
    return '\n'.join(lines)


def main():
    root = sys.argv[1]
    hits = []
    for d in sorted(os.listdir(root)):
        if not d.startswith('smali'):
            continue
        p = os.path.join(root, d, REL)
        if os.path.isfile(p):
            with open(p) as f:
                t = f.read()
            if HEAD in t:
                with open(p, 'w') as f:
                    f.write(patch(t))
                hits.append(d)
    if len(hits) != 1:
        sys.exit(f'SystemServiceManager with the boot phase lambda found in {len(hits)} dex folders')
    print('a16_bootphase_connectivity: SystemServiceManager boot phase guard for ConnectivityServiceInitializer', file=sys.stderr)
    for h in hits:
        print(h)


if __name__ == '__main__':
    try:
        main()
    except ValueError as e:
        sys.exit(str(e))
