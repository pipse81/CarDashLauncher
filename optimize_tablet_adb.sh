#!/usr/bin/env bash
echo "========================================================="
echo "  CarDash Pro v5.1 - Clean Fullscreen + 2GB RAM Optimizer"
echo "========================================================="
adb devices

echo "[1/4] Disabling leftover Freeform grey title bars..."
adb shell settings put global enable_freeform_support 0

echo "[2/4] Disabling animations..."
adb shell settings put global window_animation_scale 0.0
adb shell settings put global transition_animation_scale 0.0
adb shell settings put global animator_duration_scale 0.0

echo "[3/4] Granting Day/Night sync permission (optional)..."
adb shell pm grant com.cardash.launcher android.permission.WRITE_SECURE_SETTINGS || true

echo "[4/4] Disabling heavy background apps (reversible)..."
adb shell pm disable-user --user 0 com.google.android.gm || true
adb shell pm disable-user --user 0 com.android.chrome || true
adb shell pm disable-user --user 0 com.android.apps.docs || true
adb shell pm disable-user --user 0 com.android.apps.photos || true
adb shell pm disable-user --user 0 com.android.videos || true

echo "Done! Rebooting tablet..."
adb reboot
