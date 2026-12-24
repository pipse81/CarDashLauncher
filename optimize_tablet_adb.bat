@echo off
echo =========================================================
echo   CarDash Pro v3 - Freeform Multi-Window + 2GB Optimizer
echo =========================================================
adb devices
echo.
echo [1/4] Enabling Freeform Multi-Window Mode...
adb shell settings put global enable_freeform_support 1
adb shell settings put global force_resizable_activities 1
adb shell settings put global enable_non_resizable_multi_window 1

echo [2/4] Disabling system animations for instant speed...
adb shell settings put global window_animation_scale 0.0
adb shell settings put global transition_animation_scale 0.0
adb shell settings put global animator_duration_scale 0.0

echo [3/4] Disabling heavy background Google apps (safe & reversible)...
adb shell pm disable-user --user 0 com.google.android.gm
adb shell pm disable-user --user 0 com.android.chrome
adb shell pm disable-user --user 0 com.google.android.apps.docs
adb shell pm disable-user --user 0 com.google.android.apps.photos
adb shell pm disable-user --user 0 com.google.android.videos

echo [4/4] Rebooting tablet to apply Freeform Multi-Window mode...
adb reboot
pause
