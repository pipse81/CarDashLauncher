#!/usr/bin/env bash
echo "=================================================="
echo "  CarDash Pro - 2GB RAM Tablet Optimizer (ADB)"
echo "=================================================="
adb devices

echo "[1/3] Disabling animations..."
adb shell settings put global window_animation_scale 0.0
adb shell settings put global transition_animation_scale 0.0
adb shell settings put global animator_duration_scale 0.0

echo "[2/3] Enabling forced Split-Screen..."
adb shell settings put global force_resizable_activities 1

echo "[3/3] Disabling heavy background apps (reversible)..."
adb shell pm disable-user --user 0 com.google.android.gm || true
adb shell pm disable-user --user 0 com.android.chrome || true
adb shell pm disable-user --user 0 com.google.android.apps.docs || true
adb shell pm disable-user --user 0 com.google.android.apps.photos || true
adb shell pm disable-user --user 0 com.google.android.videos || true

echo "Done! Reboot tablet and select CarDash Pro as Default Home App."
