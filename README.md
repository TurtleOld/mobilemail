# MobileMail

Мобильный почтовый клиент для Stalwart (JMAP) для Android. Приложение рассчитано на один активный аккаунт: вход по OAuth 2.0, чтение и отправка писем, локальный кэш, офлайн-очередь и защита входа PIN-кодом с биометрией.

## Возможности

- Вход на сервер Stalwart через OAuth 2.0 Device Flow или Authorization Code + PKCE.
- Папки и список писем с пагинацией, локальным кэшем Room/SQLCipher и офлайн-просмотром.
- Просмотр HTML и текста письма с блокировкой удалённого контента, вложения и их безопасное открытие.
- Написание писем, черновики, вложения, мягкое удаление в Корзину и восстановление.
- Офлайн-очередь операций и экран «Очередь синхронизации».
- Поиск по серверу и локальному кэшу с фильтрами.
- PIN-код, биометрия, экран блокировки и настройки конфиденциальности уведомлений.
- Самообновление APK через GitHub Releases.
- Push-уведомления через настраиваемый прокси и ntfy-совместимый сервис.

## Технологии

- Kotlin 2.3, Jetpack Compose (Material 3)
- JMAP (Stalwart), OkHttp
- Room + SQLCipher, DataStore, WorkManager, Paging
- Navigation Compose, ViewModel, Kotlin Coroutines
- Firebase Messaging SDK (google-services), ntfy-совместимый push-прокси

## Требования

- JDK 17
- Android SDK: compileSdk/targetSdk 37 (minor 1), minSdk 31
- Подключение к серверу Stalwart с поддержкой JMAP и OAuth 2.0

## Настройка

1. Скопируйте `.env.example` в `.env` и заполните `OAUTH_CLIENT_ID` (обязательно). Остальные переменные нужны только для push-прокси и подписи релизной сборки.
2. Разместите `app/google-services.json` для пакета `app.turtleold.mobilemail` (файл в `.gitignore`).
3. Откройте проект в Android Studio или соберите из командной строки:

```bash
ANDROID_HOME=/path/to/Android/Sdk OAUTH_CLIENT_ID=test ./gradlew --no-daemon --build-cache :app:assembleDebug
```

Настройки OAuth и push-прокси читаются из переменных окружения или `.env`; список переменных приведён в `.env.example`. `VERSION_NAME` и `VERSION_CODE` можно переопределить через Gradle properties `-PVERSION_NAME=... -PVERSION_CODE=...`.

## Проверка качества

Обязательная команда перед коммитом:

```bash
./gradlew --no-daemon --build-cache :app:lintDebug :app:detekt :app:testDebugUnitTest :app:assembleDebug
```

Или через Makefile:

```bash
make check
```

## Структура проекта

```text
app/
├── build.gradle.kts
└── src/
    ├── main/java/com/mobilemail/
    │   ├── data/          # JMAP, OAuth, Room, DataStore, репозитории, обновления
    │   ├── domain/        # модели, общие Result/утилиты, use-case'ы
    │   ├── notifications/ # push-уведомления и ntfy-клиент
    │   ├── ui/            # Compose-экраны и ViewModel по фичам
    │   └── util/          # общие утилиты
    ├── main/res/values/   # строковые ресурсы (strings.xml)
    └── test/              # JVM-юнит-тесты
baseline-profile/          # генератор baseline profile для релизной сборки
```

## Документация

- [AGENTS.md](AGENTS.md) — правила веток, коммитов и качества.
- [DOCUMENTATION.md](DOCUMENTATION.md) — архитектура, сборка, CI и релизный процесс.
- [CONTEXT.md](CONTEXT.md) — глоссарий пользовательских сценариев обновления.

## Лицензия

Проект создан для личного использования.
