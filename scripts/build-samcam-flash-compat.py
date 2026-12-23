#!/usr/bin/env python3
"""Build OneOSCamFlashCompat-<compat_sha12>.jar & switcher/assets/samcam_flash_compat.txt.

Extracts the transitive closure of Loneos/semcompat/Sem; from each Samsung Camera
oneos-camera-compat.jar (provided as CLI args or inside *.tar), rewrites Sem's 4
flash/brightness no-op stubs to delegate to OneOSLcdFlash (using dexlib2), and
bundles everything into a small bootclasspath-prepend JAR chained ahead of
worker_wrapper_compat in guest_prepare.sh.
"""

import argparse
import glob
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parents[1]
SRC_JAVA = ROOT / "switcher" / "overlays" / "samcam_flash_compat" / "OneOSLcdFlash.java"
ASSETS = ROOT / "switcher" / "assets"
MANIFEST = ASSETS / "samcam_flash_compat.txt"


REWRITER_JAVA = r'''
import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.iface.Annotation;
import com.android.tools.smali.dexlib2.iface.AnnotationElement;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.DexFile;
import com.android.tools.smali.dexlib2.iface.ExceptionHandler;
import com.android.tools.smali.dexlib2.iface.Field;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.MethodImplementation;
import com.android.tools.smali.dexlib2.iface.TryBlock;
import com.android.tools.smali.dexlib2.iface.instruction.DualReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.FieldReference;
import com.android.tools.smali.dexlib2.iface.reference.MethodProtoReference;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.reference.Reference;
import com.android.tools.smali.dexlib2.iface.reference.TypeReference;
import com.android.tools.smali.dexlib2.iface.value.EncodedValue;
import com.android.tools.smali.dexlib2.iface.value.EnumEncodedValue;
import com.android.tools.smali.dexlib2.iface.value.FieldEncodedValue;
import com.android.tools.smali.dexlib2.iface.value.MethodEncodedValue;
import com.android.tools.smali.dexlib2.iface.value.TypeEncodedValue;
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef;
import com.android.tools.smali.dexlib2.immutable.ImmutableDexFile;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction10x;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction11x;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction35c;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference;
import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeSet;

public class FlashCompatRewriter {
    private static final String SEM_DESC = "Loneos/semcompat/Sem;";
    private static final String HELPER_DESC = "Loneos/semcompat/OneOSLcdFlash;";

    private static void enqueueType(String desc, Map<String, ClassDef> map, Set<String> seen, Queue<String> q) {
        if (desc == null) return;
        int i = 0;
        while (i < desc.length() && desc.charAt(i) == '[') i++;
        if (i < desc.length() && desc.charAt(i) == 'L') {
            String base = desc.substring(i);
            if (map.containsKey(base) && seen.add(base)) {
                q.add(base);
            }
        }
    }

    private static void inspectRef(Reference ref, Map<String, ClassDef> map, Set<String> seen, Queue<String> q) {
        if (ref instanceof TypeReference) {
            enqueueType(((TypeReference) ref).getType(), map, seen, q);
        } else if (ref instanceof FieldReference) {
            FieldReference fr = (FieldReference) ref;
            enqueueType(fr.getDefiningClass(), map, seen, q);
            enqueueType(fr.getType(), map, seen, q);
        } else if (ref instanceof MethodReference) {
            MethodReference mr = (MethodReference) ref;
            enqueueType(mr.getDefiningClass(), map, seen, q);
            enqueueType(mr.getReturnType(), map, seen, q);
            for (CharSequence pt : mr.getParameterTypes()) {
                enqueueType(pt.toString(), map, seen, q);
            }
        } else if (ref instanceof MethodProtoReference) {
            MethodProtoReference pr = (MethodProtoReference) ref;
            enqueueType(pr.getReturnType(), map, seen, q);
            for (CharSequence pt : pr.getParameterTypes()) {
                enqueueType(pt.toString(), map, seen, q);
            }
        }
    }

    private static void inspectEncoded(EncodedValue ev, Map<String, ClassDef> map, Set<String> seen, Queue<String> q) {
        if (ev instanceof TypeEncodedValue) {
            enqueueType(((TypeEncodedValue) ev).getValue(), map, seen, q);
        } else if (ev instanceof FieldEncodedValue) {
            inspectRef(((FieldEncodedValue) ev).getValue(), map, seen, q);
        } else if (ev instanceof EnumEncodedValue) {
            inspectRef(((EnumEncodedValue) ev).getValue(), map, seen, q);
        } else if (ev instanceof MethodEncodedValue) {
            inspectRef(((MethodEncodedValue) ev).getValue(), map, seen, q);
        }
    }

    private static void inspectAnnotations(Set<? extends Annotation> anns, Map<String, ClassDef> map, Set<String> seen, Queue<String> q) {
        if (anns == null) return;
        for (Annotation a : anns) {
            enqueueType(a.getType(), map, seen, q);
            for (AnnotationElement el : a.getElements()) {
                inspectEncoded(el.getValue(), map, seen, q);
            }
        }
    }

    private static ClassDef rewriteSem(ClassDef orig) {
        Map<String, String> targetName = new HashMap<>();
        targetName.put("android_os_PowerManager__semSetLcdFlashModeEnabled", "setLcdFlashModeEnabled");
        targetName.put("android_os_PowerManager__semSetAutoBrightnessLimit", "setAutoBrightnessLimit");
        targetName.put("android_hardware_display_DisplayManager__semSetBrightness", "setBrightness");
        targetName.put("android_hardware_display_DisplayManager__semGetBrightness", "getBrightness");

        Set<String> rewritten = new HashSet<>();
        List<Method> newDirect = new ArrayList<>();
        for (Method m : orig.getDirectMethods()) {
            String mapped = targetName.get(m.getName());
            if (mapped == null) {
                newDirect.add(ImmutableMethod.of(m));
                continue;
            }
            List<String> params = new ArrayList<>();
            for (CharSequence pt : m.getParameterTypes()) params.add(pt.toString());
            String ret = m.getReturnType();
            MethodReference targetRef = new ImmutableMethodReference(HELPER_DESC, mapped, params, ret);

            int pCount = params.size();
            List<Instruction> insns = new ArrayList<>();
            if ("V".equals(ret) && pCount == 3) {
                insns.add(new ImmutableInstruction35c(Opcode.INVOKE_STATIC, 3, 0, 1, 2, 0, 0, targetRef));
                insns.add(new ImmutableInstruction10x(Opcode.RETURN_VOID));
            } else if ("F".equals(ret) && pCount == 2) {
                insns.add(new ImmutableInstruction35c(Opcode.INVOKE_STATIC, 2, 0, 1, 0, 0, 0, targetRef));
                insns.add(new ImmutableInstruction11x(Opcode.MOVE_RESULT, 0));
                insns.add(new ImmutableInstruction11x(Opcode.RETURN, 0));
            } else {
                throw new IllegalStateException("Unexpected signature for " + m.getName() + ": " + params + " -> " + ret);
            }
            ImmutableMethodImplementation impl = new ImmutableMethodImplementation(pCount, insns, null, null);
            newDirect.add(new ImmutableMethod(
                    m.getDefiningClass(),
                    m.getName(),
                    m.getParameters(),
                    m.getReturnType(),
                    m.getAccessFlags(),
                    m.getAnnotations(),
                    m.getHiddenApiRestrictions(),
                    impl));
            rewritten.add(m.getName());
        }
        if (rewritten.size() != 4) {
            throw new IllegalStateException("Expected 4 rewritten flash methods on Sem, got: " + rewritten);
        }
        List<Method> newVirtual = new ArrayList<>();
        for (Method m : orig.getVirtualMethods()) {
            newVirtual.add(ImmutableMethod.of(m));
        }
        return new ImmutableClassDef(
                orig.getType(),
                orig.getAccessFlags(),
                orig.getSuperclass(),
                orig.getInterfaces(),
                orig.getSourceFile(),
                orig.getAnnotations(),
                orig.getStaticFields(),
                orig.getInstanceFields(),
                newDirect,
                newVirtual);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            System.err.println("usage: FlashCompatRewriter <compat.dex> <flash.dex> <out.dex>");
            System.exit(2);
        }
        Opcodes opcodes = Opcodes.forDexVersion(39);
        DexFile compatDex = DexFileFactory.loadDexFile(new File(args[0]), opcodes);
        DexFile flashDex = DexFileFactory.loadDexFile(new File(args[1]), opcodes);

        Map<String, ClassDef> compatMap = new LinkedHashMap<>();
        for (ClassDef cd : compatDex.getClasses()) {
            compatMap.put(cd.getType(), cd);
        }
        if (!compatMap.containsKey(SEM_DESC)) {
            throw new IllegalStateException("Missing " + SEM_DESC + " in " + args[0]);
        }

        Set<String> closure = new TreeSet<>();
        Queue<String> queue = new ArrayDeque<>();
        closure.add(SEM_DESC);
        queue.add(SEM_DESC);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            ClassDef cd = compatMap.get(cur);
            if (cd == null) continue;
            enqueueType(cd.getSuperclass(), compatMap, closure, queue);
            for (String itf : cd.getInterfaces()) {
                enqueueType(itf, compatMap, closure, queue);
            }
            inspectAnnotations(cd.getAnnotations(), compatMap, closure, queue);
            for (Field f : cd.getFields()) {
                enqueueType(f.getType(), compatMap, closure, queue);
                inspectAnnotations(f.getAnnotations(), compatMap, closure, queue);
                inspectEncoded(f.getInitialValue(), compatMap, closure, queue);
            }
            for (Method m : cd.getMethods()) {
                enqueueType(m.getReturnType(), compatMap, closure, queue);
                for (CharSequence pt : m.getParameterTypes()) {
                    enqueueType(pt.toString(), compatMap, closure, queue);
                }
                inspectAnnotations(m.getAnnotations(), compatMap, closure, queue);
                MethodImplementation impl = m.getImplementation();
                if (impl != null) {
                    for (Instruction insn : impl.getInstructions()) {
                        if (insn instanceof ReferenceInstruction) {
                            inspectRef(((ReferenceInstruction) insn).getReference(), compatMap, closure, queue);
                        }
                        if (insn instanceof DualReferenceInstruction) {
                            inspectRef(((DualReferenceInstruction) insn).getReference2(), compatMap, closure, queue);
                        }
                    }
                    for (TryBlock<? extends ExceptionHandler> tb : impl.getTryBlocks()) {
                        for (ExceptionHandler eh : tb.getExceptionHandlers()) {
                            enqueueType(eh.getExceptionType(), compatMap, closure, queue);
                        }
                    }
                }
            }
        }

        List<ClassDef> outClasses = new ArrayList<>();
        for (String desc : closure) {
            ClassDef cd = compatMap.get(desc);
            outClasses.add(SEM_DESC.equals(desc) ? rewriteSem(cd) : ImmutableClassDef.of(cd));
        }
        for (ClassDef cd : flashDex.getClasses()) {
            outClasses.add(ImmutableClassDef.of(cd));
        }
        DexFileFactory.writeDexFile(args[2], ImmutableDexFile.of(new ImmutableDexFile(opcodes, outClasses)));
        System.out.println("closure=" + closure.size() + " flashClasses=" + flashDex.getClasses().size() + " outClasses=" + outClasses.size());
    }
}
'''


def find_sdk_tools():
    candidates = [os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"), os.path.join(os.environ.get("LOCALAPPDATA", "/opt"), "Android", "Sdk"), "/opt/android-sdk"]
    for sdk in candidates:
        if not sdk or not os.path.isdir(sdk):
            continue
        ajs = sorted(glob.glob(os.path.join(sdk, "platforms", "*", "android.jar")))
        d8_pat = "d8.bat" if os.name == "nt" else "d8"
        d8s = sorted(glob.glob(os.path.join(sdk, "build-tools", "*", d8_pat)))
        if ajs and d8s:
            return Path(ajs[-1]), Path(d8s[-1])
    raise RuntimeError("Android SDK (android.jar + d8) not found")


def find_dexlib2_cp() -> str:
    roots = [
        Path.home() / ".gradle" / "caches" / "modules-2" / "files-2.1",
        Path("/root/.gradle/caches/modules-2/files-2.1"),
    ]
    jars = []
    patterns = (
        ("com.android.tools.smali", "smali-dexlib2", "3.0.10"),
        ("com.google.guava", "guava", "33.8.0-jre"),
        ("com.google.guava", "failureaccess", "1.0.3"),
    )
    for g, a, v in patterns:
        found = None
        for r in roots:
            hits = sorted(glob.glob(str(r / g / a / v / "*" / f"{a}-{v}.jar")))
            if hits:
                found = hits[-1]
                break
        if not found:
            # Fallback to any version under gradle cache
            for r in roots:
                hits = sorted(p for p in glob.glob(str(r / g / a / "*" / "*" / "*.jar")) if not p.endswith("-sources.jar") and not p.endswith("-javadoc.jar"))
                if hits:
                    found = hits[-1]
                    break
        if not found:
            raise RuntimeError(f"Required jar not found in Gradle cache: {g}:{a}:{v}")
        jars.append(found)
    return os.pathsep.join(jars)


def compile_lcd_flash(aj: Path, d8: Path, work: Path) -> Path:
    cls_dir = work / "flash_cls"
    dex_dir = work / "flash_dex"
    cls_dir.mkdir()
    dex_dir.mkdir()
    subprocess.run(["javac", "-nowarn", "--release", "17", "-classpath", str(aj), "-d", str(cls_dir), str(SRC_JAVA)], check=True)
    class_files = sorted(str(p) for p in cls_dir.rglob("*.class"))
    subprocess.run([str(d8), "--release", "--min-api", "31", "--lib", str(aj), "--output", str(dex_dir)] + class_files, check=True)
    return dex_dir / "classes.dex"


def extract_compat_jars(inputs: list[Path]) -> dict[str, tuple[bytes, str]]:
    out: dict[str, tuple[bytes, str]] = {}
    for inp in inputs:
        if inp.suffix == ".tar":
            with tarfile.open(inp) as tf:
                for m in tf.getmembers():
                    if m.name.endswith("oneos-camera-compat.jar"):
                        raw = tf.extractfile(m).read()
                        h = hashlib.sha256(raw).hexdigest()
                        out[h] = (raw, f"{inp.name}:{m.name}")
        else:
            raw = inp.read_bytes()
            h = hashlib.sha256(raw).hexdigest()
            out[h] = (raw, str(inp))
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("inputs", nargs="*", type=Path, help="samcam*.tar or oneos-camera-compat.jar paths")
    args = parser.parse_args()

    inputs = args.inputs
    if not inputs:
        raise SystemExit("No input samcam*.tar or oneos-camera-compat.jar specified")

    aj, d8 = find_sdk_tools()
    dexlib_cp = find_dexlib2_cp()
    compat_map = extract_compat_jars(inputs)

    with tempfile.TemporaryDirectory() as td:
        work = Path(td)
        flash_dex = compile_lcd_flash(aj, d8, work)
        rw_src = work / "FlashCompatRewriter.java"
        rw_cls = work / "rw_cls"
        rw_cls.mkdir()
        rw_src.write_text(REWRITER_JAVA, encoding="utf-8", newline="\n")
        subprocess.run(["javac", "-nowarn", "--release", "17", "-classpath", dexlib_cp, "-d", str(rw_cls), str(rw_src)], check=True)

        entries: list[tuple[str, str]] = []
        for idx, (full_sha, (compat_jar_bytes, label)) in enumerate(sorted(compat_map.items())):
            sha12 = full_sha[:12]
            in_dex = work / f"compat_{idx}.dex"
            out_dex = work / f"out_{idx}.dex"
            with zipfile.ZipFile(work / f"compat_{idx}.jar", "wb" if False else "w") as _:
                pass
            compat_jar_path = work / f"compat_{idx}.jar"
            compat_jar_path.write_bytes(compat_jar_bytes)
            with zipfile.ZipFile(compat_jar_path) as zf:
                in_dex.write_bytes(zf.read("classes.dex"))

            subprocess.run(
                ["java", "-cp", f"{rw_cls}{os.pathsep}{dexlib_cp}", "FlashCompatRewriter", str(in_dex), str(flash_dex), str(out_dex)],
                check=True,
            )
            jar_name = f"OneOSCamFlashCompat-{sha12}.jar"
            dst_jar = ASSETS / jar_name
            with zipfile.ZipFile(dst_jar, "w", compression=zipfile.ZIP_STORED) as zf:
                zf.write(out_dex, "classes.dex")
            entries.append((full_sha, sha12))
            print(f"built {dst_jar.relative_to(ROOT)} ({dst_jar.stat().st_size} bytes) from {label} ({full_sha})")

        lines = [
            "# <sha256 of oneos-camera-compat.jar> <12-char id>: flash compat shims (scripts/build-samcam-flash-compat.py)"
        ]
        for h, sid in entries:
            lines.append(f"{h} {sid}")
        MANIFEST.write_bytes(("\n".join(lines) + "\n").encode("utf-8"))
        print(f"wrote {MANIFEST.relative_to(ROOT)}: {len(entries)} entries")


if __name__ == "__main__":
    main()
