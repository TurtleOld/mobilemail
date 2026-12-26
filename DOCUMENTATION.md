# Документация проекта

## Архитектура

Проект состоит из двух Gradle-модулей:

- `app` — Android-приложение (`namespace com.mobilemail`, `applicationId app.turtleold.mobilemail`).
- `baseline-profile` — генерация baseline profile для ускорения запуска релизной сборки (SDK и `applicationId` выровнены с `app`).

Основные слои `app/src/main/java/com/mobilemail`:

- `data/jmap` — JMAP-клиент, работа с сессией, письмами, вложениями и отправкой.
- `data/oauth` — OAuth Discovery, Device Flow, Authorization Code + PKCE, обновление и отзыв токенов.
- `data/local` — Room/SQLCipher-база, сущности и DAO.
- `data/preferences` — DataStore-настройки, сессия единственного аккаунта, подпись, приватность уведомлений и жесты.
- `data/security` — PIN-менеджер и хранилище секретов на Android Keystore.
- `data/repository` — репозитории писем, папок, поиска, черновиков и вложений.
- `data/paging` — источники пагинации списка писем и поиска.
- `data/sync` — офлайн-очередь операций и воркеры синхронизации.
- `data/update` — проверка релизов GitHub, скачивание и безопасная установка APK.
- `notifications` — push-уведомления через прокси и ntfy-совместимый сервис.
- `domain` — модели, `Result`, use-case'ы и правила для папок писем.
- `ui` — Compose-экраны и ViewModel: вход, письма, просмотр письма, поиск, редактор, очередь, настройки, безопасность.
- `util` — валидация и нормализация URL, JSON-хелперы, работа с файлами и редактирование логов.

Приложение работает с одним активным аккаунтом. Мультиаккаунт удалён; хранение сессии и переключение аккаунта не возвращаются.

## Сборка и конфигурация

Требования: JDK 17, Android SDK с `compileSdk`/`targetSdk` 37 (minor 1), `minSdk` 31.

Переменные окружения или файл `.env` в корне:

| Переменная | Обязательна | Назначение |
|---|---|---|
| `OAUTH_CLIENT_ID` | да | OAuth client ID для входа и тестов |
| `MOBILE_PUSH_PROXY_URL` | нет | HTTPS-адрес push-прокси |
| `NTFY_TOPIC_PATTERN` | нет | Шаблон темы ntfy, например `mobilemail/{accountId}` |
| `KEYSTORE_PASSWORD` | нет | Пароль хранилища `.keystore/release.jks` |
| `KEY_ALIAS` | нет | Алиас ключа подписи |
| `KEY_PASSWORD` | нет | Пароль ключа подписи |

Без переменных подписи релизная сборка остаётся неподписанной. Для сборки с Google Services нужен `app/google-services.json` для пакета `app.turtleold.mobilemail`; он не хранится в репозитории.

Версия по умолчанию читается из `version.txt` (`MAJOR.MINOR.PATCH`), а `versionCode` вычисляется по формуле релизного workflow `major * 10000 + minor * 100 + patch`. Переопределение: `-PVERSION_NAME=... -PVERSION_CODE=...`. `version.txt`, `.release-please-manifest.json` и `CHANGELOG.md` обновляет Release Please, если явно не требуется ручная правка.

Команды:

```bash
./gradlew --no-daemon --build-cache :app:lintDebug :app:detekt :app:testDebugUnitTest :app:assembleDebug
./gradlew --no-daemon --build-cache :app:assembleRelease
make check
```

## Тесты и локализация

JVM-тесты запускаются через `:app:testDebugUnitTest` и покрывают ключевые ViewModel, `PinManager`, `TokenStore`, `PreferencesManager`, мапперы, пагинацию и работу с офлайн-очередью.

Пользовательские строки Compose-экранов находятся в `app/src/main/res/values/strings.xml`. Форматирование чисел и размеров выполняется через строковые ресурсы с учётом текущей локали.

## CI и релизы

Workflow в `.github/workflows`:

- `android-ci.yml` — проверка секретов (Gitleaks), lint, detekt, юнит-тесты и debug-сборка на push/PR и `workflow_dispatch`.
- `android-apk-release.yml` — запускается по тегам `v*` и вручную (`workflow_dispatch`). Сначала выполняет lint, detekt, юнит-тесты и R8-сборку `assembleRelease`, затем собирает подписанный APK, публикует артефакт, а для тега загружает APK и `update-metadata.json` в GitHub Release.
- `baseline-profile.yml` — генерирует baseline profile по тегу `v*` или вручную.
- `release-please.yml` — обновляет версию и `CHANGELOG.md` после изменений в `main`.

Для тегов `v*` workflow `android-apk-release.yml` требует секреты `GOOGLE_SERVICES_JSON_BASE64`, `ANDROID_KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`, `OAUTH_CLIENT_ID` и `RELEASE_PLEASE_TOKEN` (для Release Please). При ручном запуске допускается тестовая подпись и заглушка `google-services.json`: публикация в GitHub Release выполняется только для тега.

Версия APK для тега берётся из имени тега `vX.Y.Z`; `versionCode` вычисляется как `major * 10000 + minor * 100 + patch`.

## Правила работы

- Ветки создаются от `main` в формате `<type>/<short-kebab-description>`.
- Коммиты — Conventional Commits; изменения, которые не должны попадать в `CHANGELOG.md`, помечаются типами `docs` или `chore`.
- Обязательный quality gate перед коммитом указан в `AGENTS.md`.
