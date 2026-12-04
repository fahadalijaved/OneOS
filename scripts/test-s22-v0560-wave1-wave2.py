#!/usr/bin/env python3
"""Tests for Galaxy S22 Wave 1 + Wave 2 improvements on OneOS v0.5.60:
- Generalized SoundBooster version matching for all One UI guests + kernel 5.10 farm_dir fallback
- Hide crash-looping OplusCamera on OxygenOS 16 when Samsung Camera is not installed
- Skip duplicate OneOSSoundFx on all One UI guests (preserving v0.5.57 SFX_RUNNING guard)
- Preserve One UI guest secure refresh_rate_mode (preserving v0.5.56 oneos_dm_refresh)
- Enable GUEST_THERMAL_MAP for One UI guests
- SM8450 GPU clock cap (overflow-safe awk, preserving v0.5.59 dex2oat64 guard) + adaptive cool-idle polling
- return_to_oneui.sh GPU max clock restoration and batched xargs -n 64 lazy unmount
"""
from pathlib import Path
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[1]
GUEST_PREPARE = ROOT / 'switcher/assets/guest_prepare.sh'
ONEOS_SWITCH = ROOT / 'switcher/assets/oneos_switch.sh'
RETURN_TO_ONEUI = ROOT / 'switcher/assets/return_to_oneui.sh'


class Wave1Wave2Tests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.gp = GUEST_PREPARE.read_text()
        cls.sw = ONEOS_SWITCH.read_text()
        cls.rt = RETURN_TO_ONEUI.read_text()

    def test_shell_syntax_all_modified_scripts(self):
        for p in (GUEST_PREPARE, ONEOS_SWITCH, RETURN_TO_ONEUI):
            r = subprocess.run(['sh', '-n', str(p)], capture_output=True, text=True)
            self.assertEqual(0, r.returncode, f'{p.name}: {r.stderr}')

    def test_soundbooster_generalized_and_kernel510_fallback(self):
        self.assertIn("if grep -q '^ro.build.version.oneui=' \"$ROOTFS/system/build.prop\" 2>/dev/null; then", self.gp)
        self.assertIn('if [ "$TAB_S9_FE_HOST" = 1 ] && [ "${ONEOS_ONEUI_HOST_VKMANAGER:-1}" = 1 ]', self.gp)
        self.assertIn('VKF="$STAGE/vk_lib64_farm"', self.gp)
        self.assertIn('if farm_dir "$ROOTFS/system/lib64" "$VKF" $vk_extra; then', self.gp)
        self.assertIn('rm -f "$VKF/farm/libsoundboostereq_legacy.so"', self.gp)

    def test_oxygenos_opluscamera_hidden_by_default(self):
        self.assertIn('GUEST_OXYGEN_IMG=0', self.gp)
        self.assertIn('[ "$GUEST_OXYGEN_IMG" = 1 ]', self.gp)

    def test_oneui_refresh_rate_and_dm_refresh_preserved(self):
        self.assertIn('elif [ $GUEST_ONEUI = 1 ]; then', self.sw)
        self.assertIn('settings get secure refresh_rate_mode', self.sw)
        self.assertIn('elif [ -f $STAGE/data/oneos_dm_refresh ]; then', self.sw)
        self.assertLess(
            self.sw.index('elif [ $GUEST_ONEUI = 1 ]; then'),
            self.sw.index('elif [ -f $STAGE/data/oneos_dm_refresh ]; then'),
        )

    def test_oneui_soundfx_dedup_and_sfx_running_preserved(self):
        self.assertIn('SFX_RUNNING=', self.sw)
        self.assertIn('{ [ $GUEST_ONEUI = 0 ] || [ -n \\"${ONEOS_GUEST_DOLBY:-}\\" ]; }', self.sw)

    def test_thermal_map_gpu_cap_and_dex2oat_preserved(self):
        self.assertIn('[ "${ONEOS_GUEST_THERMAL_MAP:-1}" = 1 ] && [ "$GUEST_ONEUI" = 1 ] && GUEST_THERMAL_MAP=1', self.sw)
        self.assertIn('HEAT_CAP_GPU=0; [ $HEAT_CAP = 1 ] && [ "${ONEOS_HEAT_CAP_GPU:-1}" = 1 ] && HEAT_CAP_GPU=1', self.sw)
        self.assertIn('pidof dex2oat64 >/dev/null 2>&1 && warm=0', self.sw)
        self.assertIn('sleep 30', self.sw)
        self.assertIn('sleep 20', self.sw)
        # Must compute GPU ceiling in awk (never 32-bit mksh $((gpu_top * gpct / 100))).
        self.assertIn("awk -v top=\\\"\\$gpu_top\\\" -v p=\\\"\\$gpct\\\" 'BEGIN{max=top*p/100}", self.sw)
        self.assertNotIn('gpu_top * gpct', self.sw)

    def test_gpu_cap_awk_math_overflow_safe_mhz_and_hz(self):
        awk_prog = 'BEGIN{max=top*p/100}{for(i=1;i<=NF;i++){v=$i;if(v<=max&&v>m)m=v}}END{print m+0}'
        # MHz table (SM8450 Adreno 730)
        mhz_table = '818 680 585 491 390 220'
        for pct, want in [(85, '680'), (70, '491'), (55, '390')]:
            r = subprocess.run(['awk', '-v', 'top=818', '-v', f'p={pct}', awk_prog], input=mhz_table, capture_output=True, text=True)
            self.assertEqual(0, r.returncode, r.stderr)
            self.assertEqual(want, r.stdout.strip())
        # Hz table (would overflow 32-bit signed int in mksh if multiplied in shell $((...)))
        hz_table = '818000000 680000000 585000000 491000000 390000000 220000000'
        for pct, want in [(85, '680000000'), (70, '491000000'), (55, '390000000')]:
            r = subprocess.run(['awk', '-v', 'top=818000000', '-v', f'p={pct}', awk_prog], input=hz_table, capture_output=True, text=True)
            self.assertEqual(0, r.returncode, r.stderr)
            self.assertEqual(want, r.stdout.strip())

    def test_gpu_and_skin_thermal_hysteresis_awk(self):
        awk_prog = (
            'BEGIN { t[1] = 45; t[2] = 47; t[3] = 50; u[1] = 70000; u[2] = 75000; u[3] = 80000; '
            'while (l < 3 && (s >= t[l + 1] || (g > 0 && g >= u[l + 1]))) l++; '
            'while (l > 0 && s < t[l] - 2 && (g <= 0 || g < u[l] - 5000)) l--; print l }'
        )
        cases = [
            ('38', '65000', '0', '0'),
            ('40', '71000', '0', '1'),  # GPU trips level 1 even when skin is cool
            ('40', '68000', '1', '1'),  # Hysteresis holds level 1 until GPU < 65000
            ('40', '64000', '1', '0'),  # Drops back to 0 when both skin < 43 and GPU < 65000
            ('50.5', '0', '0', '3'),    # Skin trips level 3 even without GPU sensor
            ('48.5', '0', '3', '3'),    # Hysteresis holds level 3 until skin < 48
            ('47.5', '0', '3', '2'),    # Drops to 2 when skin < 48
        ]
        for s, g, l, want in cases:
            r = subprocess.run(['awk', '-v', f's={s}', '-v', f'g={g}', '-v', f'l={l}', awk_prog], capture_output=True, text=True)
            self.assertEqual(0, r.returncode, r.stderr)
            self.assertEqual(want, r.stdout.strip(), f's={s} g={g} l={l}')

    def test_return_to_oneui_gpu_restore_and_batched_umount(self):
        self.assertIn('GMC=/sys/kernel/gpu/gpu_max_clock', self.rt)
        self.assertIn('gpu_max_clock.capped', self.rt)
        self.assertIn('xargs -n 64 "$BB" umount -l', self.rt)
        self.assertIn('if [ $n -lt 2 ]', self.rt)


if __name__ == '__main__':
    unittest.main()
