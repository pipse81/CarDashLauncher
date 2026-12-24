#!/usr/bin/env bash
echo "========================================================="
echo "  CarDash Pro v6 - Bezel Frame + Dark Maps + 2GB Optimizer"
echo "========================================================="
adb devices

echo "[1/5] Enabling Freeform Multi-Window Mode..."
adb shell settings put global enable_freeform_support 1
adb shell settings put global force_resizable_activities 1
adb shell settings put global enable_non_resizable_multi_window 1

echo "[2/5] Granting Bezel Overlay & System Dark Mode permissions..."
adb shell appops set com.cardash.launcher SYSTEM_ALERT_WINDOW allow || true
adb shell pm grant com.cardash.launcher android.permission.WRITE_SECURE_SETTINGS || true

echo "[3/5] Activating System Dark Mode (applies Dark Theme to Google Maps)..."
adb shell cmd uimode night yes || true

echo "[4/5] Disabling animations & heavy background apps..."
adb shell settings put global window_animation_scale 0.0
adb shell settings put global transition_animation_scale 0.0
adb shell settings put global animator_duration_scale 0.0
adb shell pm disable-user --user 0 com.google.android.gm || true
adb shell pm disable-user --user 0 com.android.chrome || true
adb shell pm disable-user --user 0 com.google.android.apps.docs || true
adb shell pm disable-user --user 0 com.google.android.apps.photos || true
adb shell pm disable-user --user 0 com.google.android.videos || true

echo "[5/5] Rebooting tablet..."
adb reboot
