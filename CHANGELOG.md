# Changelog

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
