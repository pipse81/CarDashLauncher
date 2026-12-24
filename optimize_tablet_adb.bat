@echo off
echo =========================================================
echo   CarDash Pro v5 - 2GB RAM Tablet Speed Optimizer (ADB)
echo =========================================================
adb devices
echo.
echo [1/3] Disabling system animations for instant speed...
adb shell settings put global window_animation_scale 0.0
adb shell settings put global transition_animation_scale 0.0
adb shell settings put global animator_duration_scale 0.0

echo [2/3] Granting Day/Night sync permission (optional)...
adb shell pm grant com.cardash.launcher android.permission.WRITE_SECURE_SETTINGS

echo [3/3] Disabling heavy background Google apps (safe & reversible)...
adb shell pm disable-user --user 0 com.google.android.gm
adb shell pm disable-user --user 0 com.android.chrome
adb shell pm disable-user --user 0 com.google.android.apps.docs
adb shell pm disable-user --user 0 com.google.android.apps.photos
adb shell pm disable-user --user 0 com.google.android.videos

echo Done! Rebooting tablet...
adb reboot
pause
