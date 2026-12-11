# Changelog

## [v1.1.1] — 2026-12-11
### Устойчивость к кросс-засветке blendshape при подмигивании (по реальным логам OnePlus 13)
- По живому снимку `diag/latest_frame.jpg` и логу `WinkDebug` выявлено, что при зажмуривании правого глаза (`ear=0.09`) `eyeBlinkLeft` открытого левого глаза (`ear=0.37`) поднимался до `0.58` из-за мимики щеки.
- Добавлена калибровка базового уровня `baselineBlend`, весовая формула переведена на `72% EAR + 28% relBlend` (чистая геометрия века без перекрёстной наводки), добавлен `minAsymmetryDelta = 0.24`, порог закрытия `0.55`, порог открытого глаза `0.38`, удержание `150 мс`.
- Проверки: `testDebugUnitTest` — `5/5` тестов пройдены (включая регрессионный тест по реальным данным OnePlus 13); собран и установлен по Wi-Fi ADB `releases/v1.1.1_2026-12-11/WinkScroll-v1.1.1-debug.apk` (`59.39 МБ`).

## [v1.1.0] — 2026-12-11
### Исправление портретной ориентации камеры + живая диагностика ADB
- В `MediaPipeEyeAnalyzer.kt` кадр с фронтальной камеры теперь принудительно поворачивается в вертикальную ориентацию (`rotateToUpright`) **до** подачи в `FaceLandmarker` (с `rotation = 0`), что устранило ложное срабатывание `HeadTurned` и искажение EAR в портретном режиме на OnePlus 13.
- Увеличен допуск `maxYawRatio` с `0.24` до `0.30` для комфортного естественного наклона головы.
- Добавлена телеметрия `WinkDebug` (в `logcat` + ротируемый `diag/events.log`) и сохранение аннотированного кадра фронтальной камеры `diag/latest_frame.jpg` с точками глаз, носа и текущими значениями `EAR` / `blendshape` / `yaw`.
- В `MainActivity.kt` добавлен `.systemBarsPadding()` под вырез/статус-бар Android 15 и строка живых метрик `yaw / EAR`.
- Проверки: `testDebugUnitTest` — `4/4` тестов пройдены; собран `releases/v1.1.0_2026-12-11/WinkScroll-v1.1.0-debug.apk` (`59.39 МБ`), установлен и проверен на OnePlus 13 по Wi-Fi ADB.

## [v1.0.1] — 2026-12-11
### Режим управления правым глазом по умолчанию
- В `WinkConfig` и `TrackerBus` действие левого глаза по умолчанию переведено в `DISABLED`, чтобы работал только жест **подмигивания правым глазом** (при желании возврат назад или лайк ❤️ включаются чипами в UI).
- Обновлена версия в `app/build.gradle.kts` (`versionCode = 2`, `versionName = "1.0.1"`).
- Проверки: `testDebugUnitTest` — `4/4` тестов пройдены (`0` ошибок, `0` пропусков); собран `releases/v1.0.1_2026-12-11/WinkScroll-v1.0.1-debug.apk` (`59.37 МБ`).

## [v1.0.0] — 2026-12-11
### Первый релиз WinkScroll для OnePlus 13 (Android 15)
- Реализован `WinkDetector` (EAR + blendshape `eyeBlinkLeft`/`eyeBlinkRight` + автокалибровка + защита от обычного моргания и поворота головы + гистерезис + cooldown).
- Реализован `MediaPipeEyeAnalyzer` на базе `CameraX` (`480×640`, `RGBA_8888`, ~`20 FPS`) и оффлайн-модели `face_landmarker.task`.
- Реализован `WinkTrackerService` (`foregroundServiceType="camera"`) с уведомлением (Пауза/Стоп) и перетаскиваемым плавающим статус-индикатором поверх TikTok.
- Реализован `TikTokScrollAccessibilityService` (`dispatchGesture`) для естественных вертикальных свайпов (`NEXT_VIDEO`, `PREV_VIDEO`) и двойного тапа (`LIKE_DOUBLE_TAP`).
- Создан Compose-интерфейс настроек чувствительности, калибровки, переназначения глаз и пошаговой подсказки для OxygenOS 15 Restricted Settings.
- Проверки:
  - `./gradlew.bat testDebugUnitTest` — `4/4` тестов пройдены (`0` ошибок, `0` пропусков);
  - `./gradlew.bat assembleDebug` — собрано успешно, готовый файл `releases/v1.0.0_2026-12-11/WinkScroll-v1.0.0-debug.apk` (`59.37 МБ`).
