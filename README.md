# WinkScroll — управление TikTok подмигиванием (OnePlus 13 / Android 15)

Нативное Android-приложение на **Kotlin + CameraX + MediaPipe Face Landmarker + AccessibilityService**, которое листает видео в TikTok (и любых других приложениях с вертикальной лентой) при намеренном подмигивании одним глазом — **100% оффлайн на устройстве**, без root.

---

## Версии проекта

| Версия | Дата | Описание изменений | Ключевые метрики / проверки |
|---|---|---|---|
| **`v1.0.0`** | `2026-12-11` | Первая рабочая сборка: FSM-фильтр подмигивания (EAR + ARKit blendshapes + yaw guard), `CameraX` foreground service, `AccessibilityService` свайпы, плавающий HUD-индикатор и UI настройки под OxygenOS 15 | `4/4` unit-теста пройдены · APK `59.37 МБ` (`targetSdk 35`, `minSdk 28`) |

Подробная история изменений: [CHANGELOG.md](CHANGELOG.md).

---

## Как устроен алгоритм (защита от ложных срабатываний)

Обычное рефлекторное моргание длится `80–150 мс` обоими глазами сразу. В [`WinkDetector.kt`](app/src/main/java/com/evdokimov/winkscroll/vision/WinkDetector.kt) используется конечный автомат (FSM) из 5 ступеней:

1. **Двойная метрика раскрытия глаза (`score ∈ [0..1]`):** комбинируется **6-точечный EAR (Eye Aspect Ratio)** по контуру век и нейросетевой коэффициент **`eyeBlinkLeft / eyeBlinkRight`** из `MediaPipe Face Landmarker` (`478` точек).
2. **Автокалибровка за ~0.5 с при запуске:** подстраивает базовый $\text{EAR}_0$ под разрез глаз, освещение и очки.
3. **Строгая асимметрия («один закрыт — другой точно открыт»):**
   - Правый глаз закрыт (`≥ 60%`) и левый открыт (`≤ 34%`) $\rightarrow$ **свайп вверх (следующее видео)**.
   - Левый глаз закрыт и правый открыт $\rightarrow$ **свайп вниз (предыдущее видео)** (можно переназначить на лайк ❤️ или отключить).
   - Обычное моргание двумя глазами отбрасывается мгновенно.
4. **Окно удержания (`180 мс` по умолчанию) + фильтр поворота головы (`|yawRatio| ≤ 0.24`):** отсекает случайный тик и не срабатывает, когда пользователь отворачивается от экрана.
5. **Гистерезис + Cooldown (`1100 мс`):** следующий свайп разрешается только после полного открытия обоих глаз и паузы.

---

## Установка и настройка на OnePlus 13 (Android 15 / OxygenOS 15)

1. Скачай [`releases/v1.0.0_2026-12-11/WinkScroll-v1.0.0-debug.apk`](releases/v1.0.0_2026-12-11/WinkScroll-v1.0.0-debug.apk) на смартфон (или установи по USB: `adb install releases\v1.0.0_2026-12-11\WinkScroll-v1.0.0-debug.apk`).
2. Открой **WinkScroll** и выдай **Камеру** + **Уведомления**.
3. **Включи «Специальные возможности»** (при установке APK вручную Android 15 скрывает переключатель):
   - Открой в приложении кнопку **«Сведения о приложении (⋮)»** $\rightarrow$ нажми **`⋮`** в правом верхнем углу $\rightarrow$ **«Разрешить доступ к ограниченным настройкам»** *(при установке через `adb install` этот шаг не требуется)*.
   - Перейди в **Специальные возможности** $\rightarrow$ **WinkScroll** $\rightarrow$ **Включить**.
4. *(По желанию)* Разреши **Поверх других окон**, чтобы видеть компактную перетаскиваемую капсулу статуса поверх TikTok (тап по капсуле — пауза/возобновление).
5. Нажми **«Старт трекинга»**, подожди ~1 секунду автокалибровки, нажми **«TikTok ↗»** и управляй лентой подмигиваниями.

---

## Структура репозитория

```text
wink-scroll-android/
├── README.md
├── CHANGELOG.md
├── .gitignore
├── app/src/main/
│   ├── AndroidManifest.xml
│   ├── assets/face_landmarker.task
│   └── java/com/evdokimov/winkscroll/
│       ├── MainActivity.kt                         # Compose UI, калибровка и разрешения
│       ├── data/TrackerState.kt                    # SharedPreferences + StateFlow шина
│       ├── service/WinkTrackerService.kt           # CameraX ForegroundService + плавающий HUD
│       ├── service/TikTokScrollAccessibilityService.kt # Жесты свайпа и двойного тапа
│       └── vision/
│           ├── EyeMath.kt                          # Геометрический EAR и yaw
│           ├── MediaPipeEyeAnalyzer.kt             # Поток анализа кадров ~20 FPS
│           └── WinkDetector.kt                     # Конечный автомат (FSM)
├── app/src/test/java/.../WinkDetectorTest.kt     # JUnit-тесты FSM
└── releases/v1.0.0_2026-12-11/
    └── WinkScroll-v1.0.0-debug.apk                 # Готовый APK для установки
```

---

## Сборка из исходников

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat testDebugUnitTest assembleDebug
```
