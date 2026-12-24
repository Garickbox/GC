# Архитектура GC (Gaze & Overlay Control)

Для быстрого и надёжного MVP использован **один Gradle-модуль (`:app`) с жёстким разделением по пакетам**, которые при росте легко выносятся в отдельные Gradle-модули:

```text
com.garickbox.gc/
├── core/
│   ├── model/      # CursorPoint, ControlCommand, ModeConfig, GazeCalibration
│   ├── control/    # ControlSource, ModeRegistry, OneEuroFilter
│   ├── data/       # GcPreferences (DataStore)
│   ├── overlay/    # CursorView, OverlayRenderer (TYPE_ACCESSIBILITY_OVERLAY)
│   ├── inject/     # GcAccessibilityService (dispatchGesture + ACTION_CLICK fallback)
│   └── service/    # GcForegroundService (specialUse | dynamic camera type)
├── feature/
│   ├── mode1/      # TouchpadControlSource + TouchpadOverlay (отдельное touchable-окно)
│   ├── mode2/      # GazeControlSource, GazeCalibrator (least-squares), GazeTrackerBackend
│   └── mode3/      # ExternalStubControlSource (точка расширения)
└── ui/             # MainActivity, OnboardingScreen, ControlDashboardScreen, CalibrationScreen
```

## Поток данных

```text
ControlSource (Mode 1 / 2 / 3)
        │  ControlCommand (MoveDelta, MoveTo, Click, DoubleClick, LongClick, Scroll, Swipe...)
        ▼
GcAccessibilityService (ядро)
   ├──► OverlayRenderer (TYPE_ACCESSIBILITY_OVERLAY, FLAG_NOT_TOUCHABLE)
   │        └── рисует CursorView с OneEuroFilter и dwell-кольцом
   └──► GestureInjector
            ├── primary: dispatchGesture() в реальных координатах окна (WindowMetrics)
            └── fallback: AccessibilityNodeInfo → ACTION_CLICK (canRetrieveWindowContent=true)
```

## Ключевые инженерные решения

1. **Два независимых overlay-окна:** курсор всегда `FLAG_NOT_TOUCHABLE` и никогда не блокирует нажатия; тачпад — отдельное touchable-окно, которое временно скрывается на ~90 мс только если курсор оказался прямо над ним в момент клика.
2. **Единая система координат:** используются физические границы экрана (`WindowMetrics.bounds` на API 30+) и `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`, чтобы курсор и `dispatchGesture()` не разъезжались на статус-баре и вырезе камеры.
3. **Калибровка взгляда (Режим 2):** вместо `Matrix.setPolyToPoly` (лимит 4 точки) реализована гребневая регрессия (ridge least-squares) по **5–9 точкам** с признаками `[1, irisX, irisY, headYaw, headPitch]`.
4. **Безопасный Foreground Service (Android 14+):** `FOREGROUND_SERVICE_TYPE_CAMERA` передаётся в `startForeground()` **только** когда Режим 2 активен и выдано разрешение `CAMERA`. В остальных случаях используется `specialUse` с обязательным `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`.
5. **Расширяемость без переписывания ядра:** чтобы добавить новый режим, реализуй `ControlSource` и зарегистрируй его в `ModeRegistry`.
