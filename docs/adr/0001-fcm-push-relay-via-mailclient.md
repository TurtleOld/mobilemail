# ADR 0001: Нативный режим Google Push (FCM Relay) через `mailclient`

## Статус

Принято

## Контекст

`mobilemail` работает со Stalwart Mail Server по JMAP/OAuth и ранее использовал устаревшую схему подписки на Firebase-топики (`NtfyTopics`) поверх прокси-опроса `ntfy` (`NtfyPushWorker`). Такая схема требовала отдельного топик-маппинга, тянула payload через дополнительный шаг и не позволяла чисто управлять жизненным циклом подписки `PushSubscription/set` в Stalwart.

При этом приложение должно продолжать собираться и проходить тесты **без** `app/google-services.json`, а также сохранять альтернативные транспорты без зависимости от Google Play Services (`UNIFIED_PUSH`, `NTFY_DIRECT`, `POLLING_ONLY`).

## Решение

Введён явный режим `PushTransportMode.FCM_RELAY` («Google Push (FCM)»):

1. **Релей в `mailclient` вместо прямых FCM-ключей в Stalwart или Firebase Topics.**
   - Приложение не хранит сервисные ключи Firebase и не подписывается на FCM-топики `NtfyTopics`.
   - `mailclient` выступает доверенным HTTPS-релеем с контрактом:
     - `POST <relayBaseUrl>/api/push/fcm/register` (`{ "fcmToken", "channelId"? }`) → `200 { "channelId", "hookUrl" }`.
     - `PUT <relayBaseUrl>/api/push/fcm/register` (`{ "channelId", "fcmToken" }`) → `200 { "channelId", "hookUrl" }`.
     - `DELETE <relayBaseUrl>/api/push/fcm/register/<channelId>` → `200`.
   - Все запросы к релею выполняются с `Authorization: Bearer <accessToken>`, только по HTTPS (проверка через `OAuthOriginValidator.requireHttpsOrigin` без userinfo), с `followRedirects(false)`, `followSslRedirects(false)` и `retryOnConnectionFailure(false)`.

2. **Стабильный `channelId` и отделение ротации токена от JMAP-подписки.**
   - `hookUrl`, выдаваемый релеем, привязан к `channelId` и регистрируется в Stalwart через стандартный `PushSubscription/set`.
   - При ротации токена (`FirebaseMessagingService.onNewToken`) запускается `FcmTokenRefreshWorker`, который отправляет `PUT /api/push/fcm/register` с сохранённым `channelId` и новым `fcmToken`. Пересоздавать `PushSubscription` в Stalwart при этом не нужно.

3. **Data-only пинги без чувствительных данных.**
   - В `MobileMailFirebaseMessagingService.onMessageReceived` при `data["type"] == "jmap_state_change"` приложение не забирает payload через `NtfyPushWorker`, а немедленно планирует `MailSyncWorker.scheduleNow(applicationContext)`.
   - Содержимое писем, темы и отправители не передаются через FCM и загружаются напрямую со Stalwart по защищённому JMAP-соединению.

4. **Очистка при `logout` и PIN-wipe.**
   - `PushSubscriptionManager.unregisterBestEffort` в режиме best-effort удаляет `PushSubscription` в Stalwart, вызывает `DELETE /api/push/fcm/register/<channelId>` на релее и очищает локальные `jmapPushSubscriptionId` и `fcmChannelId`.

5. **Конфигурируемость и сборка без Firebase-конфига.**
   - URL релея (`fcmRelayUrl`) сохраняется в `PreferencesManager` (значение по умолчанию — `BuildConfig.MOBILE_PUSH_PROXY_URL`, иначе автоподстановка из `serverUrl`) и редактируется в настройках без пересборки APK.
   - Плагин `com.google.gms.google-services` остаётся условно подключённым только при наличии `app/google-services.json`.

## Последствия

- Упрощён путь доставки фоновых уведомлений: `Stalwart → mailclient hookUrl → FCM data-only ping → MailSyncWorker`.
- Снижена утечка метаданных: через FCM проходит только сигнал `jmap_state_change`.
- Удалены устаревшие подписки `NtfyTopics` и вызов `NtfyPushWorker` из FCM-сервиса при сохранении прямого режима `NTFY_DIRECT` и `NtfyClient`.
- В качестве следующего шага можно добавить проверку доступности Google Play Services и явную диагностику статуса регистрации в UI.
