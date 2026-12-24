# GC v0.6.1 Architecture

```text
Gyroscope (TYPE_GYROSCOPE / GAME_ROTATION_VECTOR, 50-100 Hz)
    -> GyroMouseMath (auto-bias, EMA, deadzone, power curve)
    -> OverlayRenderer (FLAG_NOT_TOUCHABLE + CursorHistory ring buffer)
    -> TargetSnapper (event-cached interactive nodes)

Linear Acceleration (TYPE_LINEAR_ACCELERATION / ACCELEROMETER high-pass)
    -> TapImpulseMath (gyro motion gate, 145 ms debounce, 290 ms multi-tap window)
    -> 1 / 2 / 3 taps -> ClickAt / DoubleClickAt / LongClickAt (rolled back 120 ms)

Volume Keys (AccessibilityService.onKeyEvent + flagRequestFilterKeyEvents)
    -> VolumeKeyController (short / hold 480 ms / both-keys pause chord)
    -> Back / Center / EnterOrSend (ACTION_IME_ENTER + button fallback) / LongClick / Pause
```
