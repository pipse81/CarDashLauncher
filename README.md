# CarDash Pro v8 (Final Polished Edition)

## Fixes Included in v8
1. **Live Online FM Radio Fixed:** Enabled `allowCrossProtocolRedirects(true)` + browser User-Agent in ExoPlayer HTTP DataSource + multi-mirror Radio-Browser refresh + automatic backup stream fallback.
2. **Smart Auto Split-Screen on 2GB RAM:** Event-driven `CarSplitAccessibilityService` waits until Google Maps actually renders before toggling Split-Screen, then docks CarDash Pro on the right with auto-retry.
3. **Permanent Keep-Screen-Awake:** Uses an invisible `TYPE_ACCESSIBILITY_OVERLAY` window with `FLAG_KEEP_SCREEN_ON` so the screen never turns off even when Google Maps or Settings has focus.
4. **Instant '⌂ Dash' Return Button:** Floating corner pill appears automatically whenever you open Settings, Offline FM, or any sidebar app — one tap returns straight to CarDash without closing Google Maps.
5. **Crisp High-Contrast Day & Night Dialogs:** Custom dialog builder fixes washed-out light text in Day Mode.
6. **Flush Split-Screen Alignment:** Removed asymmetric immersive bar hiding and matched status/navigation bar colors and icon contrast.
