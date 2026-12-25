#!/usr/bin/env bash
echo "========================================================="
echo "  CarDash Pro v7 - Native Split-Screen + Dark Maps Setup"
echo "========================================================="
adb devices

echo "[1/4] Disabling Freeform mode & enabling Native Split-Screen..."
adb shell settings put global enable_freeform_support 0
adb shell settings put global force_resizable_activities 1
adb shell settings put global enable_non_resizable_multi_window 1

echo "[2/4] Activating System Dark Mode (for Google Maps)..."
adb shell cmd uimode night yes || true
adb shell pm grant com.cardash.launcher android.permission.WRITE_SECURE_SETTINGS || true

echo "[3/4] Disabling animations & heavy background bloatware..."
adb shell settings put global window_animation_scale 0.0
adb shell settings put global transition_animation_scale 0.0
adb shell settings put global animator_duration_scale 0.0
adb shell pm disable-user --user 0 com.google.android.gm || true
adb shell pm disable-user --user 0 com.android.chrome || true
adb shell pm disable-user --user 0 com.google.android.apps.docs || true
adb shell pm disable-user --user 0 com.google.android.apps.photos || true
adb shell pm disable-user --user 0 com.google.android.videos || true

echo "[4/4] Rebooting tablet..."
adb reboot
