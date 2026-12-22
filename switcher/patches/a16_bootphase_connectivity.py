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

0.5.57 (evox_a16_r1, owner 12-03: "add evox to s22 this build"): Evolution X 17's SystemServiceManager is AOSP's,
with no init-pool lambda: startBootPhase calls each service's onBootPhase in its own loop and its catch throws the
RuntimeException. The same guard goes into that catch: for ConnectivityServiceInitializer it logs, ends the
service's trace, puts the phase back in p2 (the catch reused it for the exception) and goes on with the next
service. One UI 8's Nearby against Evolution X's own Android 17 Bluetooth module is oneui95-a16 r6's case (S22
Ultra 64adde45: "Missing attribution tag for system component"). A tree with neither shape still fails.

0.5.62 (pixel18_a16 r1, Pixel 18 on One UI 8, testing): Android 18's SystemServiceManager has both: the serial loop in
startBootPhase (.locals 12, the service in v7, the exception in p2) and a public lambda$startBootPhase$0 for the
services it runs in parallel (ro.system_settings.service.disable_parallelize_onbootphase unset). The guard goes into
both catches: the loop's as in the AOSP form (traceEnd, p2 back to the phase, next service), the lambda's logs and
returns.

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


AOSP_HEAD = '.method public startBootPhase(Lcom/android/server/utils/TimingsTraceAndSlog;I)V'
AOSP_CATCH = """    :catch_0
    move-exception p2

"""


def patch_aosp(text):
    """Evolution X 17 (AOSP): the guard in startBootPhase's own catch (see the module docstring)."""
    if MARK in text:
        raise ValueError('already patched')
    i = text.find('\n' + AOSP_HEAD + '\n')
    if i < 0:
        raise ValueError('startBootPhase not found')
    end = text.find('\n.end method\n', i)
    body = text[i:end]
    hdr = body[:len(AOSP_HEAD) + 20]
    if '\n    .locals 8\n' in hdr:
        for must in ('    invoke-virtual {v3, v6}, Lcom/android/server/SystemService;->onBootPhase(I)V\n',
                     '    .catch Ljava/lang/Exception; {:try_start_1 .. :try_end_1} :catch_0\n',
                     '    invoke-virtual {p1}, Landroid/util/TimingsTraceLog;->traceEnd()V\n\n    add-int/lit8 v2, v2, 0x1\n\n    goto :goto_0\n',
                     'Failed to boot service '):
            if must not in body:
                raise ValueError('startBootPhase not in the expected A16 form: ' + must.strip())
        if body.count(AOSP_CATCH) != 1:
            raise ValueError('startBootPhase catch not as expected (A16 form)')
        guard = '\n'.join([
            f'    # {MARK}: One UI Nearby vs an Android 16 guest (patches/a16_bootphase_connectivity.py, A16 form)',
            '    invoke-virtual {v3}, Ljava/lang/Object;->getClass()Ljava/lang/Class;',
            '    move-result-object v4',
            '    invoke-virtual {v4}, Ljava/lang/Class;->getName()Ljava/lang/String;',
            '    move-result-object v4',
            '    const-string v5, "com.android.server.ConnectivityServiceInitializer"',
            '    invoke-virtual {v5, v4}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z',
            '    move-result v5',
            '    if-eqz v5, :oneos_bootphase_rethrow',
            '    const-string v4, "SystemServiceManager"',
            f'    const-string v5, "{MARK} failed, continuing (One UI Nearby vs an Android 16 guest)"',
            '    invoke-static {v4, v5, p2}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I',
            '    invoke-virtual {p1}, Landroid/util/TimingsTraceLog;->traceEnd()V',
            '    iget p2, p0, Lcom/android/server/SystemServiceManager;->mCurrentPhase:I',
            '    add-int/lit8 v2, v2, 0x1',
            '    goto :goto_0',
            '',
            '    :oneos_bootphase_rethrow',
            '',
        ])
        body = body.replace(AOSP_CATCH, AOSP_CATCH + guard, 1)
        return text[:i] + body + text[end:]
    if '\n    .locals 9\n' not in hdr:
        raise ValueError('unexpected .locals in startBootPhase')
    for must in ('    invoke-virtual {v4, v7}, Lcom/android/server/SystemService;->onBootPhase(I)V\n',
                 '    .catch Ljava/lang/Exception; {:try_start_1 .. :try_end_1} :catch_0\n',
                 '    invoke-virtual {p1}, Landroid/util/TimingsTraceLog;->traceEnd()V\n\n    goto :goto_1\n',
                 'Failed to boot service '):
        if must not in body:
            raise ValueError('startBootPhase not in the expected form: ' + must.strip())
    if body.count(AOSP_CATCH) != 1:
        raise ValueError('startBootPhase catch not as expected')
    guard = '\n'.join([
        f'    # {MARK}: One UI 8 Nearby vs an Android 17 guest (patches/a16_bootphase_connectivity.py, AOSP form)',
        '    invoke-virtual {v4}, Ljava/lang/Object;->getClass()Ljava/lang/Class;',
        '    move-result-object v5',
        '    invoke-virtual {v5}, Ljava/lang/Class;->getName()Ljava/lang/String;',
        '    move-result-object v5',
        '    const-string v6, "com.android.server.ConnectivityServiceInitializer"',
        '    invoke-virtual {v6, v5}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z',
        '    move-result v6',
        '    if-eqz v6, :oneos_bootphase_rethrow',
        '    const-string v5, "SystemServiceManager"',
        f'    const-string v6, "{MARK} failed, continuing (One UI 8 Nearby vs an Android 17 guest)"',
        '    invoke-static {v5, v6, p2}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I',
        '    invoke-virtual {p1}, Landroid/util/TimingsTraceLog;->traceEnd()V',
        '    iget p2, p0, Lcom/android/server/SystemServiceManager;->mCurrentPhase:I',
        '    goto :goto_1',
        '',
        '    :oneos_bootphase_rethrow',
        '',
    ])
    body = body.replace(AOSP_CATCH, AOSP_CATCH + guard, 1)
    return text[:i] + body + text[end:]


A18_LAMBDA_HEAD = '.method public final synthetic lambda$startBootPhase$0(Lcom/android/server/SystemService;)V'
A18_LAMBDA_CATCH = """    :catch_0
    move-exception v0

"""
A18_LOOP_CATCH = """    :catch_0
    move-exception p2

"""


def patch_a18(text):
    """Android 18 (Pixel 18): the serial loop's catch and the parallel lambda's catch (see the module docstring)."""
    if MARK in text:
        raise ValueError('already patched')
    i = text.find('\n' + AOSP_HEAD + '\n')
    if i < 0:
        raise ValueError('startBootPhase not found')
    end = text.find('\n.end method\n', i)
    body = text[i:end]
    if '\n    .locals 12\n' not in body[:len(AOSP_HEAD) + 20]:
        raise ValueError('unexpected .locals in startBootPhase (Android 18 form)')
    for must in ('    invoke-virtual {v7, v6}, Lcom/android/server/SystemService;->onBootPhase(I)V\n',
                 '    .catch Ljava/lang/Exception; {:try_start_2 .. :try_end_2} :catch_0\n',
                 '    invoke-virtual {p1}, Landroid/util/TimingsTraceLog;->traceEnd()V\n\n    goto :goto_2\n',
                 'Failed to boot service '):
        if must not in body:
            raise ValueError('startBootPhase not in the Android 18 form: ' + must.strip())
    if body.count(A18_LOOP_CATCH) != 1:
        raise ValueError('startBootPhase catch not as expected (Android 18 form)')
    guard = '\n'.join([
        f'    # {MARK}: One UI 8 Nearby vs an Android 18 guest (patches/a16_bootphase_connectivity.py, Android 18 form)',
        '    invoke-virtual {v7}, Ljava/lang/Object;->getClass()Ljava/lang/Class;',
        '    move-result-object v8',
        '    invoke-virtual {v8}, Ljava/lang/Class;->getName()Ljava/lang/String;',
        '    move-result-object v8',
        '    const-string v9, "com.android.server.ConnectivityServiceInitializer"',
        '    invoke-virtual {v9, v8}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z',
        '    move-result v9',
        '    if-eqz v9, :oneos_bootphase_rethrow',
        '    const-string v8, "SystemServiceManager"',
        f'    const-string v9, "{MARK} failed, continuing (One UI 8 Nearby vs an Android 18 guest)"',
        '    invoke-static {v8, v9, p2}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I',
        '    invoke-virtual {p1}, Landroid/util/TimingsTraceLog;->traceEnd()V',
        '    iget p2, p0, Lcom/android/server/SystemServiceManager;->mCurrentPhase:I',
        '    goto :goto_2',
        '',
        '    :oneos_bootphase_rethrow',
        '',
    ])
    body = body.replace(A18_LOOP_CATCH, A18_LOOP_CATCH + guard, 1)
    text = text[:i] + body + text[end:]
    j = text.find('\n' + A18_LAMBDA_HEAD + '\n')
    if j < 0:
        raise ValueError('lambda$startBootPhase$0 not found (Android 18 form)')
    lend = text.find('\n.end method\n', j)
    lb = text[j:lend]
    if '\n    .locals 4\n' not in lb[:len(A18_LAMBDA_HEAD) + 20] or lb.count(A18_LAMBDA_CATCH) != 1 or 'Failed to boot service ' not in lb:
        raise ValueError('lambda$startBootPhase$0 not in the Android 18 form')
    lguard = '\n'.join([
        f'    # {MARK}: parallel boot phase (patches/a16_bootphase_connectivity.py, Android 18 form)',
        '    invoke-virtual {p1}, Ljava/lang/Object;->getClass()Ljava/lang/Class;',
        '    move-result-object v1',
        '    invoke-virtual {v1}, Ljava/lang/Class;->getName()Ljava/lang/String;',
        '    move-result-object v1',
        '    const-string v2, "com.android.server.ConnectivityServiceInitializer"',
        '    invoke-virtual {v2, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z',
        '    move-result v2',
        '    if-eqz v2, :oneos_bootphase_lambda_rethrow',
        '    const-string v1, "SystemServiceManager"',
        f'    const-string v2, "{MARK} failed, continuing (One UI 8 Nearby vs an Android 18 guest)"',
        '    invoke-static {v1, v2, v0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I',
        '    return-void',
        '',
        '    :oneos_bootphase_lambda_rethrow',
        '',
    ])
    lb = lb.replace(A18_LAMBDA_CATCH, A18_LAMBDA_CATCH + lguard, 1)
    return text[:j] + lb + text[lend:]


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
            elif '\n' + AOSP_HEAD + '\n' in t and '\n' + A18_LAMBDA_HEAD + '\n' in t:
                with open(p, 'w') as f:
                    f.write(patch_a18(t))
                hits.append(d)
            elif '\n' + AOSP_HEAD + '\n' in t:
                with open(p, 'w') as f:
                    f.write(patch_aosp(t))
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
