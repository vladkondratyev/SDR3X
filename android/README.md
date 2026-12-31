# SDR3X для Android
Нативный клиент OpenWebRX и KiwiSDR на Kotlin, Android 8.0 и новее, без сторонних библиотек, кроме OkHttp.

Сборка: `./gradlew testDebugUnitTest assembleRelease` (JDK 17, Android SDK 34).
Без папки `keystore/` (в репозитории её нет) APK получится неподписанным: положите туда свой `release.jks` с ключом `websdr` и `keystore.properties` со строкой `password=…`.

Перед выпуском увеличить `versionCode` в `app/build.gradle.kts` и обновить список `NEWS` в `Updater.kt`.
