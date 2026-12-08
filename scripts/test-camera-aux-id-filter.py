#!/usr/bin/env python3
import importlib.util
import os
import tempfile
import unittest


ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PATCHER = os.path.join(ROOT, "switcher", "patches", "camera_aux_id_filter.py")
SPEC = importlib.util.spec_from_file_location("camera_aux_id_filter", PATCHER)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


METHOD = """.class public final Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;
.super Ljava/lang/Object;

.method private blacklist extractCameraIdListLocked(II)[Ljava/lang/String;
    .locals 7

    invoke-static {}, Landroid/hardware/Camera;->shouldExposeAuxCamera()Z

    move-result v1

    .line 2518
    const/4 v2, 0x2

    if-eqz v1, :cond_0

    iget-object v1, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v1}, Landroid/util/ArrayMap;->size()I

    move-result v1

    goto :goto_0

    :cond_0
    move v1, v2

    .line 2519
    :goto_0
    const/4 v3, 0x0

    move v4, v3

    :goto_1
    if-ge v4, v1, :cond_4

    iget-object v5, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v5, v4}, Landroid/util/ArrayMap;->valueAt(I)Ljava/lang/Object;

    move-result-object v5

    check-cast v5, Ljava/lang/Integer;

    iget-object v6, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v6, v4}, Landroid/util/ArrayMap;->keyAt(I)Ljava/lang/Object;

    move-result-object v6

    check-cast v6, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;

    if-eqz v5, :cond_3

    if-eq v5, v2, :cond_3

    invoke-direct {p0, p1, p2, v6}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->shouldHideCamera(IILandroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;)Z

    move-result v5

    if-eqz v5, :cond_2

    goto :goto_2

    :cond_2
    invoke-static {v6}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;->-$$Nest$fgetmCameraId(Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;)Ljava/lang/String;

    move-result-object v5

    invoke-interface {v0, v5}, Ljava/util/List;->add(Ljava/lang/Object;)Z

    :cond_3
    :goto_2
    add-int/lit8 v4, v4, 0x1

    goto :goto_1

    :cond_4
    return-object p1
.end method
"""

HYPEROS_METHOD = """.class public final Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;
.super Ljava/lang/Object;

.method private extractCameraIdListLocked(II)[Ljava/lang/String;
    .locals 8

    invoke-direct {p0, p1, p2}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->isVirtualCameraPolicy(II)Z

    move-result v1

    invoke-static {}, Landroid/app/ActivityThread;->currentOpPackageName()Ljava/lang/String;

    move-result-object v2

    invoke-static {v2}, Landroid/hardware/camera2/impl/CameraExtStub;->isAuxCameraClient(Ljava/lang/String;)Z

    move-result v3

    const/4 v4, 0x0

    :goto_0
    iget-object v5, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v5}, Landroid/util/ArrayMap;->size()I

    move-result v5

    if-ge v4, v5, :cond_3

    const/4 v5, 0x2

    if-nez v1, :cond_0

    if-nez v3, :cond_0

    if-ne v4, v5, :cond_0

    goto :goto_2

    .line 2638
    :cond_0
    iget-object v6, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v6, v4}, Landroid/util/ArrayMap;->valueAt(I)Ljava/lang/Object;

    move-result-object v6

    check-cast v6, Ljava/lang/Integer;

    iget-object v7, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v7, v4}, Landroid/util/ArrayMap;->keyAt(I)Ljava/lang/Object;

    move-result-object v7

    check-cast v7, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;

    if-eqz v6, :cond_2

    if-eq v6, v5, :cond_2

    invoke-direct {p0, p1, p2, v7}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->shouldHideCamera(IILandroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;)Z

    move-result v5

    if-eqz v5, :cond_1

    goto :goto_1

    :cond_1
    invoke-static {v7}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;->-$$Nest$fgetmCameraId(Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;)Ljava/lang/String;

    move-result-object v5

    invoke-interface {v0, v5}, Ljava/util/List;->add(Ljava/lang/Object;)Z

    :cond_2
    :goto_1
    add-int/lit8 v4, v4, 0x1

    goto :goto_0

    :cond_3
    :goto_2
    return-object p1
.end method
"""


class CameraAuxIdFilterTest(unittest.TestCase):
    def fixture(self, text=METHOD):
        temp = tempfile.TemporaryDirectory()
        directory = os.path.join(temp.name, "smali_classes2", "android", "hardware", "camera2")
        os.makedirs(directory)
        path = os.path.join(directory, "CameraManager$CameraManagerGlobal.smali")
        with open(path, "w", encoding="utf-8", newline="") as output:
            output.write(text)
        return temp, path

    def test_filters_ids_instead_of_truncating_map(self):
        temp, path = self.fixture()
        self.addCleanup(temp.cleanup)
        self.assertEqual("smali_classes2", MODULE.patch(temp.name))
        with open(path, encoding="utf-8") as source:
            patched = source.read()
        self.assertIn(".locals 10", patched)
        self.assertIn("move-result v7", patched)
        # The policy is forced off for every caller: a third-party app must not
        # take the first map entry (a wide or aux camera) as its default.
        self.assertNotIn("currentOpPackageName", patched)
        self.assertNotIn("com.android.systemui", patched)
        self.assertIn("const/4 v7, 0x0", patched)
        self.assertIn('const-string v9, "0"', patched)
        self.assertIn('const-string v9, "1"', patched)
        self.assertIn("if-eqz v9, :goto_2", patched)
        self.assertNotIn("move v1, v2", patched)

    def test_is_idempotent(self):
        temp, path = self.fixture()
        self.addCleanup(temp.cleanup)
        MODULE.patch(temp.name)
        with open(path, encoding="utf-8") as source:
            once = source.read()
        self.assertIsNone(MODULE.patch(temp.name))
        with open(path, encoding="utf-8") as source:
            twice = source.read()
        self.assertEqual(once, twice)

    def test_filters_hyperos_camera_ext_shape_by_id(self):
        temp, path = self.fixture(HYPEROS_METHOD)
        self.addCleanup(temp.cleanup)
        self.assertEqual("smali_classes2", MODULE.patch(temp.name))
        with open(path, encoding="utf-8") as source:
            patched = source.read()
        self.assertIn(".locals 10", patched)
        self.assertIn(MODULE.MARKER, patched)
        self.assertIn('const-string v9, "0"', patched)
        self.assertIn('const-string v9, "1"', patched)
        self.assertIn("if-eqz v9, :goto_1", patched)
        self.assertNotIn("if-ne v4, v5, :cond_0", patched)
        self.assertNotIn("goto :goto_2\n\n    .line 2638", patched)

    def test_hyperos_shape_is_idempotent(self):
        temp, path = self.fixture(HYPEROS_METHOD)
        self.addCleanup(temp.cleanup)
        MODULE.patch(temp.name)
        with open(path, encoding="utf-8") as source:
            once = source.read()
        self.assertIsNone(MODULE.patch(temp.name))
        with open(path, encoding="utf-8") as source:
            twice = source.read()
        self.assertEqual(once, twice)

    def test_refuses_unknown_shape(self):
        temp, _ = self.fixture(METHOD.replace("move v1, v2", "const/4 v1, 0x2"))
        self.addCleanup(temp.cleanup)
        with self.assertRaises(SystemExit):
            MODULE.patch(temp.name)


# PixelOS 17 (onyx): the loop asks shouldHideAuxCamera(id) per camera; only its allowlist question goes.
PIXELOS = """.class public final Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;
.super Ljava/lang/Object;

.method private blacklist extractCameraIdListLocked(II)[Ljava/lang/String;
    .locals 6

    invoke-static {v4}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;->-$$Nest$fgetmCameraId(Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;)Ljava/lang/String;

    move-result-object v5

    invoke-static {v5}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->shouldHideAuxCamera(Ljava/lang/String;)Z

    move-result v5

    return-object p1
.end method

.method private static blacklist shouldHideAuxCamera(Ljava/lang/String;)Z
    .locals 2

    .line 2401
    invoke-static {}, Landroid/hardware/Camera;->shouldExposeAuxCamera()Z

    move-result v0

    const/4 v1, 0x0

    if-eqz v0, :cond_0

    return v1

    :cond_0
    invoke-static {p0}, Ljava/lang/Integer;->parseInt(Ljava/lang/String;)I

    move-result p0

    const/4 v0, 0x2

    if-lt p0, v0, :cond_1

    const/4 v1, 0x1

    :cond_1
    return v1
.end method
"""


class PixelOsShape(unittest.TestCase):
    def test_the_allowlist_no_longer_exposes_aux_ids(self):
        with tempfile.TemporaryDirectory() as root:
            d = os.path.join(root, "smali_classes2", "android", "hardware", "camera2")
            os.makedirs(d)
            path = os.path.join(d, "CameraManager$CameraManagerGlobal.smali")
            with open(path, "w", encoding="utf-8") as f:
                f.write(PIXELOS)
            self.assertEqual("smali_classes2", MODULE.patch(root))
            text = open(path, encoding="utf-8").read()
            helper = text.split("shouldHideAuxCamera(Ljava/lang/String;)Z\n", 2)[2]
            self.assertNotIn("shouldExposeAuxCamera", helper)
            self.assertIn(MODULE.MARKER + "\n    const/4 v0, 0x0\n", helper)
            self.assertIn("if-lt p0, v0, :cond_1", helper)
            self.assertIsNone(MODULE.patch(root))


# Evolution X (A34 garnet build, R1494): Math.min(size, 2) unless shouldExposeAuxCamera.
EVOX = """.class public final Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;
.super Ljava/lang/Object;

.method private blacklist extractCameraIdListLocked(II)[Ljava/lang/String;
    .locals 8

    :try_start_0
    new-instance v0, Ljava/util/ArrayList;

    invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V

    invoke-static {}, Landroid/hardware/Camera;->shouldExposeAuxCamera()Z

    move-result v1
    :try_end_0
    .catch Ljava/lang/ArrayIndexOutOfBoundsException; {:try_start_0 .. :try_end_0} :catch_0

    .line 2532
    .local v1, "exposeAuxCamera":Z
    iget-object v2, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    const/4 v3, 0x2

    if-eqz v1, :cond_0

    :try_start_1
    invoke-virtual {v2}, Landroid/util/ArrayMap;->size()I

    move-result v2

    goto :goto_0

    :cond_0
    invoke-virtual {v2}, Landroid/util/ArrayMap;->size()I

    move-result v2

    invoke-static {v2, v3}, Ljava/lang/Math;->min(II)I

    move-result v2

    :goto_0
    const/4 v4, 0x0

    :goto_1
    if-ge v4, v2, :cond_4

    iget-object v5, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v5, v4}, Landroid/util/ArrayMap;->valueAt(I)Ljava/lang/Object;

    move-result-object v5

    check-cast v5, Ljava/lang/Integer;

    invoke-virtual {v5}, Ljava/lang/Integer;->intValue()I

    move-result v5

    iget-object v6, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v6, v4}, Landroid/util/ArrayMap;->keyAt(I)Ljava/lang/Object;

    move-result-object v6

    check-cast v6, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;

    if-eqz v5, :cond_3

    if-eq v5, v3, :cond_3

    invoke-direct {p0, p1, p2, v6}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->shouldHideCamera(IILandroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;)Z

    move-result v7

    if-eqz v7, :cond_2

    goto :goto_2

    :cond_2
    invoke-static {v6}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;->-$$Nest$fgetmCameraId(Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;)Ljava/lang/String;

    move-result-object v7

    invoke-interface {v0, v7}, Ljava/util/List;->add(Ljava/lang/Object;)Z

    :cond_3
    :goto_2
    add-int/lit8 v4, v4, 0x1

    goto :goto_1

    :cond_4
    const/4 v3, 0x0

    new-array v3, v3, [Ljava/lang/String;

    invoke-interface {v0, v3}, Ljava/util/List;->toArray([Ljava/lang/Object;)[Ljava/lang/Object;

    move-result-object v3

    check-cast v3, [Ljava/lang/String;
    :try_end_1
    .catch Ljava/lang/ArrayIndexOutOfBoundsException; {:try_start_1 .. :try_end_1} :catch_0

    return-object v3

    :catch_0
    move-exception v0

    throw v0
.end method
"""


class EvolutionXShape(unittest.TestCase):
    def patched(self, text=EVOX):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        d = os.path.join(root.name, "smali_classes2", "android", "hardware", "camera2")
        os.makedirs(d)
        path = os.path.join(d, "CameraManager$CameraManagerGlobal.smali")
        with open(path, "w", encoding="utf-8") as f:
            f.write(text)
        self.assertEqual("smali_classes2", MODULE.patch(root.name))
        with open(path, encoding="utf-8") as f:
            once = f.read()
        self.assertIsNone(MODULE.patch(root.name))
        with open(path, encoding="utf-8") as f:
            self.assertEqual(once, f.read())
        return once

    def test_walks_whole_map_and_keeps_ids_0_and_1(self):
        text = self.patched()
        self.assertIn(".locals 10", text)
        self.assertNotIn("move-result v1\n    :try_end_0", text)
        self.assertIn("shouldExposeAuxCamera()Z\n\n    # OneOS: walk the whole status map; the IDs are filtered below.\n    const/4 v1, 0x1\n    :try_end_0", text)
        key = "check-cast v6, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;\n\n    " + MODULE.MARKER
        self.assertIn(key, text)
        self.assertIn('const-string v9, "0"', text)
        self.assertIn('const-string v9, "1"', text)
        self.assertIn("if-eqz v9, :goto_2", text)
        # No gate on the policy register: the filter runs for every caller.
        self.assertNotIn("if-nez v1, :oneos_camera_aux_allowed", text)

    def test_refuses_other_continue_label(self):
        with tempfile.TemporaryDirectory() as root:
            d = os.path.join(root, "smali_classes2", "android", "hardware", "camera2")
            os.makedirs(d)
            with open(os.path.join(d, "CameraManager$CameraManagerGlobal.smali"), "w", encoding="utf-8") as f:
                f.write(EVOX.replace(":goto_2", ":goto_9"))
            with self.assertRaises(SystemExit):
                MODULE.patch(root)



# LineageOS (lineage24 r21): the loop breaks at index 2 unless the caller is on the aux allowlist (SystemUI is).
LINEAGE = """.class public final Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;
.super Ljava/lang/Object;

.method private blacklist extractCameraIdListLocked(II)[Ljava/lang/String;
    .locals 7

    :try_start_0
    new-instance v0, Ljava/util/ArrayList;

    invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V

    invoke-static {}, Landroid/hardware/Camera;->shouldExposeAuxCamera()Z

    move-result v1

    const/4 v2, 0x0

    move v3, v2

    :goto_0
    iget-object v4, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v4}, Landroid/util/ArrayMap;->size()I

    move-result v4

    if-ge v3, v4, :cond_3

    const/4 v4, 0x2

    if-nez v1, :cond_0

    if-ne v3, v4, :cond_0

    goto :goto_2

    :cond_0
    iget-object v5, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v5, v3}, Landroid/util/ArrayMap;->valueAt(I)Ljava/lang/Object;

    move-result-object v5

    check-cast v5, Ljava/lang/Integer;

    invoke-virtual {v5}, Ljava/lang/Integer;->intValue()I

    move-result v5

    iget-object v6, p0, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->mDeviceStatus:Landroid/util/ArrayMap;

    invoke-virtual {v6, v3}, Landroid/util/ArrayMap;->keyAt(I)Ljava/lang/Object;

    move-result-object v6

    check-cast v6, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;

    if-eqz v5, :cond_2

    if-eq v5, v4, :cond_2

    invoke-direct {p0, p1, p2, v6}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal;->shouldHideCamera(IILandroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;)Z

    move-result v4

    if-eqz v4, :cond_1

    goto :goto_1

    :cond_1
    invoke-static {v6}, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;->-$$Nest$fgetmCameraId(Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;)Ljava/lang/String;

    move-result-object v4

    invoke-interface {v0, v4}, Ljava/util/List;->add(Ljava/lang/Object;)Z

    :cond_2
    :goto_1
    add-int/lit8 v3, v3, 0x1

    goto :goto_0

    :cond_3
    :goto_2
    new-array p1, v2, [Ljava/lang/String;

    invoke-interface {v0, p1}, Ljava/util/List;->toArray([Ljava/lang/Object;)[Ljava/lang/Object;

    move-result-object p1

    check-cast p1, [Ljava/lang/String;
    :try_end_0
    .catch Ljava/lang/ArrayIndexOutOfBoundsException; {:try_start_0 .. :try_end_0} :catch_0

    return-object p1

    :catch_0
    move-exception p1

    throw p1
.end method
"""


class LineageShape(unittest.TestCase):
    def write(self, root, text):
        d = os.path.join(root, "smali_classes2", "android", "hardware", "camera2")
        os.makedirs(d)
        path = os.path.join(d, "CameraManager$CameraManagerGlobal.smali")
        with open(path, "w", encoding="utf-8") as f:
            f.write(text)
        return path

    def test_walks_whole_map_and_keeps_ids_0_and_1(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        path = self.write(root.name, LINEAGE)
        self.assertEqual("smali_classes2", MODULE.patch(root.name))
        with open(path, encoding="utf-8") as f:
            text = f.read()
        self.assertIn(".locals 9", text)
        self.assertIn("shouldExposeAuxCamera()Z\n\n    # OneOS: walk the whole status map; the IDs are filtered below.\n    const/4 v1, 0x1\n", text)
        self.assertNotIn("move-result v1\n", text)
        key = "check-cast v6, Landroid/hardware/camera2/CameraManager$CameraManagerGlobal$DeviceCameraInfo;\n\n    " + MODULE.MARKER
        self.assertIn(key, text)
        self.assertIn("move-result-object v7", text)
        self.assertIn('const-string v8, "0"', text)
        self.assertIn('const-string v8, "1"', text)
        self.assertIn("if-eqz v8, :goto_1", text)
        # The status checks after the filter still compare with the 2 the break block loads.
        self.assertIn("const/4 v4, 0x2", text)
        self.assertIsNone(MODULE.patch(root.name))
        with open(path, encoding="utf-8") as f:
            self.assertEqual(text, f.read())

    def test_refuses_other_continue_label(self):
        with tempfile.TemporaryDirectory() as root:
            self.write(root, LINEAGE.replace("    :goto_1\n    add-int", "    :goto_9\n    nop\n    add-int"))
            with self.assertRaises(SystemExit):
                MODULE.patch(root)

    def test_refuses_policy_register_used_again(self):
        with tempfile.TemporaryDirectory() as root:
            self.write(root, LINEAGE.replace("    new-array p1, v2,", "    if-eqz v1, :cond_3\n\n    new-array p1, v2,"))
            with self.assertRaises(SystemExit):
                MODULE.patch(root)


if __name__ == "__main__":
    unittest.main()
