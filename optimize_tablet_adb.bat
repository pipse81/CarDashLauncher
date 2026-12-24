@echo off
echo =========================================================
echo   CarDash Pro v5.1 - Clean Fullscreen + 2GB RAM Optimizer
echo =========================================================
adb devices
echo.
echo [1/4] Disabling leftover Freeform grey title bars...
adb shell settings put global enable_freeform_support 0

echo [2/4] Disabling system animations for instant speed...
adb shell settings put global window_animation_scale 0.0
adb shell settings put global transition_animation_scale 0.0
adb shell settings put global animator_duration_scale 0.0

echo [3/4] Granting Day/Night sync permission (optional)...
adb shell pm grant com.cardash.launcher android.permission.WRITE_SECURE_SETTINGS

echo [4/4] Disabling heavy background Google apps (safe & reversible)...
adb shell pm disable-user --user 0 com.google.android.gm
adb shell pm disable-user --user 0 com.android.chrome
adb shell pm disable-user --user 0 com.google.android.apps.docs
adb shell pm disable-user --user 0 com.google.android.apps.photos
adb shell pm disable-user --user 0 com.google.android.videos

echo Done! Rebooting tablet...
adb reboot
pause
