@echo off
echo ==================================================
echo   CarDash Pro - 2GB RAM Tablet Optimizer (ADB)
echo ==================================================
echo Make sure USB Debugging is enabled on the tablet...
adb devices
echo.
echo [1/3] Disabling system animations for instant speed...
adb shell settings put global window_animation_scale 0.0
adb shell settings put global transition_animation_scale 0.0
adb shell settings put global animator_duration_scale 0.0

echo [2/3] Forcing Split-Screen support for Google Maps + CarDash...
adb shell settings put global force_resizable_activities 1

echo [3/3] Disabling heavy background Google bloatware (safe & reversible)...
adb shell pm disable-user --user 0 com.google.android.gm
adb shell pm disable-user --user 0 com.android.chrome
adb shell pm disable-user --user 0 com.google.android.apps.docs
adb shell pm disable-user --user 0 com.google.android.apps.photos
adb shell pm disable-user --user 0 com.google.android.videos

echo.
echo Done! Please reboot the tablet and set CarDash Pro as your Default Home App.
pause
