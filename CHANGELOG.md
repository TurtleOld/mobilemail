# Changelog

## [1.8.3](https://github.com/TurtleOld/mobilemail/compare/v1.8.2...v1.8.3) (2026-12-27)


### Bug Fixes

* **push:** показывать уведомления о новых входящих письмах после MailSyncWorker ([#253](https://github.com/TurtleOld/mobilemail/issues/253)) ([864a7c8](https://github.com/TurtleOld/mobilemail/commit/864a7c8c4b6ffcc99a036e9091b17eda37ac0099))

## [1.8.2](https://github.com/TurtleOld/mobilemail/compare/v1.8.1...v1.8.2) (2026-12-27)


### Bug Fixes

* **push:** убрать рефлексию FirebaseApp для совместимости с R8 и показывать причину ошибки подписки ([#251](https://github.com/TurtleOld/mobilemail/issues/251)) ([9b006ee](https://github.com/TurtleOld/mobilemail/commit/9b006ee4729d899e66e854a2e8bf70d24c37a157))

## [1.8.1](https://github.com/TurtleOld/mobilemail/compare/v1.8.0...v1.8.1) (2026-12-27)


### Bug Fixes

* **oauth:** выбирать почтовые скоупы из scopes_supported для Stalwart v1 ([#249](https://github.com/TurtleOld/mobilemail/issues/249)) ([037caa4](https://github.com/TurtleOld/mobilemail/commit/037caa45d6c285c170dc1052c49eef21cd34d00b))

## [1.8.0](https://github.com/TurtleOld/mobilemail/compare/v1.7.1...v1.8.0) (2026-12-27)


### Features

* **push:** добавить режим Google Push (FCM) через релей mailclient ([#246](https://github.com/TurtleOld/mobilemail/issues/246)) ([6b68532](https://github.com/TurtleOld/mobilemail/commit/6b68532b5003befa6b6f27541e87950a204096ee))


### Bug Fixes

* **jmap:** запрашивать заголовки Email/get в raw-форме по RFC 8621 ([#248](https://github.com/TurtleOld/mobilemail/issues/248)) ([79af7d6](https://github.com/TurtleOld/mobilemail/commit/79af7d6f0a8988d2218a6deb39c0a17c858504ee))

## [1.7.1](https://github.com/TurtleOld/mobilemail/compare/v1.7.0...v1.7.1) (2026-12-27)


### Bug Fixes

* **ui:** исправить вёрстку настроек и начальную позицию списка писем ([#244](https://github.com/TurtleOld/mobilemail/issues/244)) ([9a01a4e](https://github.com/TurtleOld/mobilemail/commit/9a01a4e5f4d424360cb135929f75facf4b08c036))

## [1.7.0](https://github.com/TurtleOld/mobilemail/compare/v1.6.3...v1.7.0) (2026-12-27)


### Features

* **compose:** добавить CC/BCC, редактирование черновиков и пересылку вложений ([#236](https://github.com/TurtleOld/mobilemail/issues/236)) ([7c714cb](https://github.com/TurtleOld/mobilemail/commit/7c714cb67023ca67612cceaedbf2e8626e55f2a2))
* **mail:** add Mailbox/set folders, nested tree, and Identity/get sender selection ([#240](https://github.com/TurtleOld/mobilemail/issues/240)) ([ea92dbc](https://github.com/TurtleOld/mobilemail/commit/ea92dbc4cb47f371666bab69a6269c5c90fba7e3))
* **mail:** расширенный поиск, продуктивность и системные интеграции Android ([#242](https://github.com/TurtleOld/mobilemail/issues/242)) ([69f4a79](https://github.com/TurtleOld/mobilemail/commit/69f4a79789d0ba74fa9b3f01ef0dbd33634e38a2))
* **mail:** цепочки писем (Thread/get) и встроенные cid-изображения ([#239](https://github.com/TurtleOld/mobilemail/issues/239)) ([e922c29](https://github.com/TurtleOld/mobilemail/commit/e922c2964997a38c198e00bfe89326b298c29b81)), refs [#199](https://github.com/TurtleOld/mobilemail/issues/199)
* **oauth:** поддержка Authorization Code + PKCE, DCR и пользовательского client_id ([#238](https://github.com/TurtleOld/mobilemail/issues/238)) ([06b12ca](https://github.com/TurtleOld/mobilemail/commit/06b12ca517dd889c77d17d2f1aff71f00ad4de73))
* **push:** добавить real-time JMAP EventSource, UnifiedPush и прямой ntfy без Firebase ([#241](https://github.com/TurtleOld/mobilemail/issues/241)) ([c9f6f3d](https://github.com/TurtleOld/mobilemail/commit/c9f6f3dd9bc6499235198717d1d2e67b483b2b46))


### Bug Fixes

* **app:** исправить находки сквозного аудита после эпика [#183](https://github.com/TurtleOld/mobilemail/issues/183) ([#243](https://github.com/TurtleOld/mobilemail/issues/243)) ([cd56245](https://github.com/TurtleOld/mobilemail/commit/cd56245a29c30290dbfa2f8fb545e417abf36e92))
* **auth:** сбрасывать PIN и сохранять адрес сервера при выходе ([#235](https://github.com/TurtleOld/mobilemail/issues/235)) ([6dbcbaa](https://github.com/TurtleOld/mobilemail/commit/6dbcbaa655ab34929807afc4243a274fe1c77c57))


### Performance Improvements

* **sync:** ускорить загрузку и синхронизацию почты ([#232](https://github.com/TurtleOld/mobilemail/issues/232)) ([7b71826](https://github.com/TurtleOld/mobilemail/commit/7b718265af85c4a4afe6b320bc83eae0e6bde7b6)), refs [#196](https://github.com/TurtleOld/mobilemail/issues/196)


### Refactoring

* **app:** улучшить жизненный цикл, локализацию и CI ([#234](https://github.com/TurtleOld/mobilemail/issues/234)) ([6ee105f](https://github.com/TurtleOld/mobilemail/commit/6ee105f7938144ed5bf306bfc2902543ab047c15)), refs [#195](https://github.com/TurtleOld/mobilemail/issues/195)

## [1.6.3](https://github.com/TurtleOld/mobilemail/compare/v1.6.2...v1.6.3) (2026-12-26)


### Bug Fixes

* **jmap:** разрешить same-origin редиректы для JMAP-сессии ([#233](https://github.com/TurtleOld/mobilemail/issues/233)) ([98e4a96](https://github.com/TurtleOld/mobilemail/commit/98e4a96ad99ef786bb6c9dc416414754f7adaa68))


### Performance Improvements

* update baseline profile ([#230](https://github.com/TurtleOld/mobilemail/issues/230)) ([a629fba](https://github.com/TurtleOld/mobilemail/commit/a629fbae533af19034cc78d2c516bc1fd4217906))

## [1.6.2](https://github.com/TurtleOld/mobilemail/compare/v1.6.1...v1.6.2) (2026-12-26)


### Bug Fixes

* **attachments:** загружать входящие вложения потоком ([#208](https://github.com/TurtleOld/mobilemail/issues/208)) ([7c79025](https://github.com/TurtleOld/mobilemail/commit/7c7902554fca220434c3e71d105743585c0a6c12)), refs [#169](https://github.com/TurtleOld/mobilemail/issues/169)
* **auth:** restore single-account sessions on startup ([#221](https://github.com/TurtleOld/mobilemail/issues/221)) ([2a25799](https://github.com/TurtleOld/mobilemail/commit/2a257996c462e1823298650685d7e8f54e90279c)), refs [#189](https://github.com/TurtleOld/mobilemail/issues/189)
* **cache:** сохранять содержимое писем для офлайн-просмотра ([#207](https://github.com/TurtleOld/mobilemail/issues/207)) ([b88cc3d](https://github.com/TurtleOld/mobilemail/commit/b88cc3d989e3e187e5f714684afb2dc7878f503c)), refs [#168](https://github.com/TurtleOld/mobilemail/issues/168)
* **cache:** удалять устаревшие письма из локального кеша ([#206](https://github.com/TurtleOld/mobilemail/issues/206)) ([1163a94](https://github.com/TurtleOld/mobilemail/commit/1163a944b4d4b88104adb603fdadfa54579320ad))
* **compose:** сохранять изменения вложений в черновике ([#182](https://github.com/TurtleOld/mobilemail/issues/182)) ([159d35a](https://github.com/TurtleOld/mobilemail/commit/159d35af9fd6538b052e0635e9e44801fce22124)), refs [#165](https://github.com/TurtleOld/mobilemail/issues/165)
* **deps:** update all non-major dependencies ([#177](https://github.com/TurtleOld/mobilemail/issues/177)) ([c7e237b](https://github.com/TurtleOld/mobilemail/commit/c7e237bec992a82498f9acdb66d9a8af5f146df4))
* **deps:** update dependency androidx.compose:compose-bom to v2026.12.00 ([#181](https://github.com/TurtleOld/mobilemail/issues/181)) ([e12cdb5](https://github.com/TurtleOld/mobilemail/commit/e12cdb5095f01b51700274d221895890aa4fc1b5))
* **deps:** update dependency com.google.firebase:firebase-bom to v35.3.0 ([#180](https://github.com/TurtleOld/mobilemail/issues/180)) ([9f42e05](https://github.com/TurtleOld/mobilemail/commit/9f42e05fda86ecfe0e29bb421a4752011c2b82d8))
* **jmap:** привести клиент к RFC 8620/8621 для Stalwart ([#225](https://github.com/TurtleOld/mobilemail/issues/225)) ([754989a](https://github.com/TurtleOld/mobilemail/commit/754989aac129cec847d430ff92956fc1e7a1a907)), refs [#193](https://github.com/TurtleOld/mobilemail/issues/193)
* **notifications:** подтверждать ntfy-события после публикации ([#212](https://github.com/TurtleOld/mobilemail/issues/212)) ([58f8d1c](https://github.com/TurtleOld/mobilemail/commit/58f8d1c2c6221a086c1acefb9b3db6285fbafc38)), refs [#174](https://github.com/TurtleOld/mobilemail/issues/174)
* **oauth:** protect Stalwart refresh token rotation ([#226](https://github.com/TurtleOld/mobilemail/issues/226)) ([52b1823](https://github.com/TurtleOld/mobilemail/commit/52b18238dbce462e109ebd078bd2589e1c86eba6)), refs [#194](https://github.com/TurtleOld/mobilemail/issues/194)
* **outbox:** expose queue and make retries safe ([#222](https://github.com/TurtleOld/mobilemail/issues/222)) ([8106d56](https://github.com/TurtleOld/mobilemail/commit/8106d563a30a563ae3c42ee6d38e906bb3fd2e17)), refs [#190](https://github.com/TurtleOld/mobilemail/issues/190)
* **search:** исправить границу фильтра «Сегодня» ([#209](https://github.com/TurtleOld/mobilemail/issues/209)) ([a730617](https://github.com/TurtleOld/mobilemail/commit/a730617b22a5df8e041eb7adb40fcf11411f5148))
* **security:** защитить HTML WebView, вложения и отображение адреса отправителя ([#219](https://github.com/TurtleOld/mobilemail/issues/219)) ([6a37cc8](https://github.com/TurtleOld/mobilemail/commit/6a37cc87d7c4ee14db34241b6c60ae7346474194)), refs [#187](https://github.com/TurtleOld/mobilemail/issues/187)
* **security:** защитить push-навигацию, приватность уведомлений, D2D-бэкап и релизные логи ([#220](https://github.com/TurtleOld/mobilemail/issues/220)) ([f565057](https://github.com/TurtleOld/mobilemail/commit/f5650577272e9d223e15f0b981bc075d2e1524a5))
* **security:** очищать локальные данные до удаления PIN ([#216](https://github.com/TurtleOld/mobilemail/issues/216)) ([8322401](https://github.com/TurtleOld/mobilemail/commit/832240178c77df0b11105669626ddc759b8074e0)), refs [#184](https://github.com/TurtleOld/mobilemail/issues/184)
* **security:** привязать OAuth-токены к доверенному origin ([#218](https://github.com/TurtleOld/mobilemail/issues/218)) ([86738a8](https://github.com/TurtleOld/mobilemail/commit/86738a80a5598f666dce92cf54819a8f15597fb9)), refs [#186](https://github.com/TurtleOld/mobilemail/issues/186)
* **security:** сохранять PIN-блокировку при ошибке чтения ([#213](https://github.com/TurtleOld/mobilemail/issues/213)) ([726c434](https://github.com/TurtleOld/mobilemail/commit/726c4349cadd3fde484bcc7d32fdbb76ecccdb24)), refs [#175](https://github.com/TurtleOld/mobilemail/issues/175)
* **ui:** исправить удаление писем, черновики, поиск и настройки ([#224](https://github.com/TurtleOld/mobilemail/issues/224)) ([c1d17e8](https://github.com/TurtleOld/mobilemail/commit/c1d17e8c225d437e6cb28a0148e52f3fecde82d7)), refs [#191](https://github.com/TurtleOld/mobilemail/issues/191)
* **update:** защитить установку APK и обработать завершение загрузки ([#223](https://github.com/TurtleOld/mobilemail/issues/223)) ([1b65954](https://github.com/TurtleOld/mobilemail/commit/1b65954b4c482c000c1b59179ea1035b22791522)), refs [#192](https://github.com/TurtleOld/mobilemail/issues/192)

## [1.6.1](https://github.com/TurtleOld/mobilemail/compare/v1.6.0...v1.6.1) (2026-11-04)


### Bug Fixes

* **attachments:** освобождать локальные копии вложений ([#151](https://github.com/TurtleOld/mobilemail/issues/151)) ([dd23355](https://github.com/TurtleOld/mobilemail/commit/dd23355ee0d27fa239eb46fac0704043133119d6)), closes [#145](https://github.com/TurtleOld/mobilemail/issues/145)
* **auth:** serialize OAuth token refresh through JmapOAuthClient ([#132](https://github.com/TurtleOld/mobilemail/issues/132)) ([9bd17c5](https://github.com/TurtleOld/mobilemail/commit/9bd17c5f7513c7e2c63100387b17ff48b822a69d)), closes [#115](https://github.com/TurtleOld/mobilemail/issues/115)
* **auth:** различать временный сбой сети и терминальный отказ токена при обновлении ([#104](https://github.com/TurtleOld/mobilemail/issues/104)) ([344570c](https://github.com/TurtleOld/mobilemail/commit/344570c71fce97c55eb486cc22e43d976ea2a739))
* **ci:** запускать Android CI после автообновления PR ([#161](https://github.com/TurtleOld/mobilemail/issues/161)) ([a2fa9f9](https://github.com/TurtleOld/mobilemail/commit/a2fa9f92433cc9c34a71438d6679aadcad104bfe))
* **ci:** надёжные обновления PR и полный Android gate ([#162](https://github.com/TurtleOld/mobilemail/issues/162)) ([b367838](https://github.com/TurtleOld/mobilemail/commit/b36783819a030bca62c28d14abe582c441744770))
* **compose:** serialize draft autosave and send for one message ([#157](https://github.com/TurtleOld/mobilemail/issues/157)) ([24d0284](https://github.com/TurtleOld/mobilemail/commit/24d02843000493240ce8f7919af3478fc78f35dd)), closes [#141](https://github.com/TurtleOld/mobilemail/issues/141)
* **compose:** ограничивать чтение вложения при добавлении ([#150](https://github.com/TurtleOld/mobilemail/issues/150)) ([96042c8](https://github.com/TurtleOld/mobilemail/commit/96042c839b404739079d0db8c66f2fb652873479))
* **compose:** сохранять текст редактора при повороте и выходе ([#156](https://github.com/TurtleOld/mobilemail/issues/156)) ([12d1302](https://github.com/TurtleOld/mobilemail/commit/12d1302c58c8221be3fe2ff5a9082f7d9fae660b)), closes [#140](https://github.com/TurtleOld/mobilemail/issues/140)
* **database:** recreate encrypted db only on wrong passphrase ([#122](https://github.com/TurtleOld/mobilemail/issues/122)) ([63017f6](https://github.com/TurtleOld/mobilemail/commit/63017f67fcbcf4e753305e3fe490f599781b0ae6)), closes [#116](https://github.com/TurtleOld/mobilemail/issues/116)
* **data:** isolate local mail by account and server ([#159](https://github.com/TurtleOld/mobilemail/issues/159)) ([8b9e9a3](https://github.com/TurtleOld/mobilemail/commit/8b9e9a357a3d2df3c66d18c8ba3bc26e16685436))
* **data:** preserve encrypted database and outbox queue on open error ([#152](https://github.com/TurtleOld/mobilemail/issues/152)) ([fcfe8e4](https://github.com/TurtleOld/mobilemail/commit/fcfe8e40ca0c2e15bce013c95f8659d972c26f72)), closes [#148](https://github.com/TurtleOld/mobilemail/issues/148)
* **deps:** update all non-major dependencies ([#106](https://github.com/TurtleOld/mobilemail/issues/106)) ([97cc3eb](https://github.com/TurtleOld/mobilemail/commit/97cc3eb72ba7edc16de8b79d95cdce3ffa8bb57f))
* **deps:** update dependency com.google.firebase:firebase-bom to v35 ([#136](https://github.com/TurtleOld/mobilemail/issues/136)) ([94a1173](https://github.com/TurtleOld/mobilemail/commit/94a11737db49b13d4a3c199ffe1cc8a40689c482))
* **deps:** update dependency com.squareup.okhttp3:mockwebserver to v5.5.1 ([#134](https://github.com/TurtleOld/mobilemail/issues/134)) ([9dc70c1](https://github.com/TurtleOld/mobilemail/commit/9dc70c13071158840b03c2953887161745778bf5))
* **deps:** update dependency com.squareup.okhttp3:okhttp to v5 ([#108](https://github.com/TurtleOld/mobilemail/issues/108)) ([d102593](https://github.com/TurtleOld/mobilemail/commit/d102593843c17f9a8866cbcc45f0e1fedf75c5a4))
* **deps:** update dependency org.json:json to v20231013 ([#109](https://github.com/TurtleOld/mobilemail/issues/109)) ([642d0f8](https://github.com/TurtleOld/mobilemail/commit/642d0f8304365e79f6d0be402de2c3de96506ef5))
* **drafts:** сохранять старую версию черновика при отказе создания новой ([#155](https://github.com/TurtleOld/mobilemail/issues/155)) ([73c81a4](https://github.com/TurtleOld/mobilemail/commit/73c81a435d15c344ffa1172d8876376d65c42bb6)), closes [#139](https://github.com/TurtleOld/mobilemail/issues/139)
* **jmap:** move email via mailboxIds patch without reading ([#131](https://github.com/TurtleOld/mobilemail/issues/131)) ([e7ae5bc](https://github.com/TurtleOld/mobilemail/commit/e7ae5bcbd98d7a6eb1e47e852e1ddbe219d8effc)), closes [#114](https://github.com/TurtleOld/mobilemail/issues/114)
* **jmap:** patch only the changed keyword on Email/set ([#164](https://github.com/TurtleOld/mobilemail/issues/164)) ([5a0b05a](https://github.com/TurtleOld/mobilemail/commit/5a0b05a30427e25298d9dc0caa9f526c92b5113f)), closes [#137](https://github.com/TurtleOld/mobilemail/issues/137)
* **jmap:** не повторять JMAP POST вслепую при таймауте ответа ([#125](https://github.com/TurtleOld/mobilemail/issues/125)) ([7a6aa83](https://github.com/TurtleOld/mobilemail/commit/7a6aa8300e5463dc14700eb6691c649ff4a405c3)), closes [#113](https://github.com/TurtleOld/mobilemail/issues/113)
* **mail:** load message bodies only when a message is opened ([#149](https://github.com/TurtleOld/mobilemail/issues/149)) ([dd5271d](https://github.com/TurtleOld/mobilemail/commit/dd5271d0a733e8e509b61d6cc13f296e56b651da)), closes [#146](https://github.com/TurtleOld/mobilemail/issues/146)
* **mail:** очищать кэш папки при пустом ответе Email/query ([#153](https://github.com/TurtleOld/mobilemail/issues/153)) ([c37516a](https://github.com/TurtleOld/mobilemail/commit/c37516add69a1f1d1605e9bd4debbd2bfd44a8c2)), closes [#142](https://github.com/TurtleOld/mobilemail/issues/142)
* **messagedetail:** require user gesture for external navigation ([#124](https://github.com/TurtleOld/mobilemail/issues/124)) ([6cf12f3](https://github.com/TurtleOld/mobilemail/commit/6cf12f36ef67639211e7e126dff2b1d0a0fec60e))
* **sync:** reconcile read status with server unless a local action is pending ([#154](https://github.com/TurtleOld/mobilemail/issues/154)) ([e156b25](https://github.com/TurtleOld/mobilemail/commit/e156b258352fcd3dfd6994869ec5051393cc353a))
* **sync:** retry offline queue operations after execution errors ([#112](https://github.com/TurtleOld/mobilemail/issues/112)) ([19a7ab7](https://github.com/TurtleOld/mobilemail/commit/19a7ab7a9cf7de58de5fc0b517f76af5ba100501))
* **sync:** не повторять отправку при неизвестном результате ([#158](https://github.com/TurtleOld/mobilemail/issues/158)) ([280a5ab](https://github.com/TurtleOld/mobilemail/commit/280a5abb7fd9defb181d7f6fd4df22d643914ca3)), closes [#138](https://github.com/TurtleOld/mobilemail/issues/138)


### Refactoring

* **data:** удалить обёртки Result и ErrorMapper ([#130](https://github.com/TurtleOld/mobilemail/issues/130)) ([3ad0eef](https://github.com/TurtleOld/mobilemail/commit/3ad0eefa97199e4b03511dacdbc5cbbfe158b69b)), closes [#121](https://github.com/TurtleOld/mobilemail/issues/121)
* **jmap:** вынести выбор accountId в resolveAccountId ([#129](https://github.com/TurtleOld/mobilemail/issues/129)) ([41a648e](https://github.com/TurtleOld/mobilemail/commit/41a648ea71c9492fc5c005c96a487f2759902765)), closes [#118](https://github.com/TurtleOld/mobilemail/issues/118)
* **jmap:** удалить мёртвый TTL-кеш сессии и задержку первого запроса ([#128](https://github.com/TurtleOld/mobilemail/issues/128)) ([b57c9ac](https://github.com/TurtleOld/mobilemail/commit/b57c9ac4d74c3158f61db9372ed6d7baca3c620f)), closes [#119](https://github.com/TurtleOld/mobilemail/issues/119)
* **update:** убрать ветки Android &lt; 9 в ApkContractVerifier ([#123](https://github.com/TurtleOld/mobilemail/issues/123)) ([7bb4f50](https://github.com/TurtleOld/mobilemail/commit/7bb4f50df54c50c559f3c950e197a5f82783f4bb)), closes [#120](https://github.com/TurtleOld/mobilemail/issues/120)

## [1.6.0](https://github.com/TurtleOld/mobilemail/compare/v1.5.5...v1.6.0) (2026-09-20)


### Features

* **ci:** публикация update-metadata.json рядом с релизным APK ([#103](https://github.com/TurtleOld/mobilemail/issues/103)) ([fe54e67](https://github.com/TurtleOld/mobilemail/commit/fe54e674a72a95cd450e7ecd920fa510300a2e5e))
* **update:** add manual GitHub Releases update check in Settings ([40e5897](https://github.com/TurtleOld/mobilemail/commit/40e5897e3511ca1cc2d60e1a033e1636e13b6bc2))
* **update:** add manual GitHub Releases update check in Settings ([#85](https://github.com/TurtleOld/mobilemail/issues/85)) ([33e6209](https://github.com/TurtleOld/mobilemail/commit/33e6209b845b4dc9ff21c37b3a0d2f9fdf1ba8cc))
* **update:** download APK with progress, cancel and integrity checks ([#94](https://github.com/TurtleOld/mobilemail/issues/94)) ([dff7915](https://github.com/TurtleOld/mobilemail/commit/dff791550113bced08558359b9650a0a476a602a))
* **update:** истечение срока и очистка скачанного APK ([#101](https://github.com/TurtleOld/mobilemail/issues/101)) ([97dc86e](https://github.com/TurtleOld/mobilemail/commit/97dc86ed5d411af80549cd3cb8da48bd72de5782))
* **update:** проверка и предложение обновления через GitHub Releases ([#93](https://github.com/TurtleOld/mobilemail/issues/93)) ([7c595ed](https://github.com/TurtleOld/mobilemail/commit/7c595ed00db4e986ee2fabb344e60dd5bfac1cfe))
* **update:** продолжение обновления после фона и завершения процесса ([#100](https://github.com/TurtleOld/mobilemail/issues/100)) ([485358d](https://github.com/TurtleOld/mobilemail/commit/485358d82e591ebf2b1d3eb28b7a91f5429794d6))
* **update:** установка проверенного APK через Android с сохранением PIN ([#99](https://github.com/TurtleOld/mobilemail/issues/99)) ([c39b6f8](https://github.com/TurtleOld/mobilemail/commit/c39b6f8f3ea03db6d99286d842649c2b62b6c4bb))


### Bug Fixes

* **deps:** update all non-major dependencies ([#88](https://github.com/TurtleOld/mobilemail/issues/88)) ([634b4ab](https://github.com/TurtleOld/mobilemail/commit/634b4ab74c13d3bad96ba586259d4045d5dd5a34))
* **deps:** update dependency androidx.compose:compose-bom to v2026.09.00 ([#89](https://github.com/TurtleOld/mobilemail/issues/89)) ([8e59f0f](https://github.com/TurtleOld/mobilemail/commit/8e59f0f0e09507d8989a0cc261e5330cf058460b))
* **deps:** update dependency androidx.room:room-testing to v2.8.5 ([#87](https://github.com/TurtleOld/mobilemail/issues/87)) ([e62bc81](https://github.com/TurtleOld/mobilemail/commit/e62bc81bf8f27de7205bb61f4381d90af9718cd3))
* **deps:** update dependency com.google.firebase:firebase-bom to v34.19.0 ([#90](https://github.com/TurtleOld/mobilemail/issues/90)) ([caaf340](https://github.com/TurtleOld/mobilemail/commit/caaf3408b34641ba8f01c788944f3f851d20762a))
* **deps:** update dependency com.squareup.okhttp3:mockwebserver to v5 ([#92](https://github.com/TurtleOld/mobilemail/issues/92)) ([56c5cac](https://github.com/TurtleOld/mobilemail/commit/56c5caca10c79eb441c6ad862c84fe7e51e1f362))


### Refactoring

* **update:** access update coordinators directly instead of via ViewModel wrappers ([#95](https://github.com/TurtleOld/mobilemail/issues/95)) ([384ae3d](https://github.com/TurtleOld/mobilemail/commit/384ae3db337c09efc834cdee975974f0e5e55793))
* **update:** drop UpdateCheckUiState, use UpdateCheckResult directly ([#97](https://github.com/TurtleOld/mobilemail/issues/97)) ([b8d3822](https://github.com/TurtleOld/mobilemail/commit/b8d3822fb371db71830c821fb3367f4f1c8f6c17))
* **update:** expose consistency failure reasons and self-synchronize the ETag cache ([#98](https://github.com/TurtleOld/mobilemail/issues/98)) ([7e2fe98](https://github.com/TurtleOld/mobilemail/commit/7e2fe9803abfccdabd2f996124a17273a327a271))

## [1.5.5](https://github.com/TurtleOld/mobilemail/compare/v1.5.4...v1.5.5) (2026-09-06)


### Bug Fixes

* **app:** change applicationId to app.turtleold.mobilemail ([85c0061](https://github.com/TurtleOld/mobilemail/commit/85c006104b0a37c6452f1c5e459cc4954b7f6035))
* **deps:** update all non-major dependencies ([b9edcd4](https://github.com/TurtleOld/mobilemail/commit/b9edcd461843e7cd378d7db6569332778330a87f))
* **deps:** update all non-major dependencies ([#75](https://github.com/TurtleOld/mobilemail/issues/75)) ([da97035](https://github.com/TurtleOld/mobilemail/commit/da97035878339df641c6f0c57a18d79baec481c4))
* **deps:** update dependency androidx.compose:compose-bom to v2026.08.00 ([17cbb0f](https://github.com/TurtleOld/mobilemail/commit/17cbb0f97593fb5f5fcfcae437cc4a201bfa0d4a))
* **deps:** update dependency androidx.compose:compose-bom to v2026.08.00 ([#74](https://github.com/TurtleOld/mobilemail/issues/74)) ([74e6ed4](https://github.com/TurtleOld/mobilemail/commit/74e6ed46fa31b2993ac5d7a27d36b512f4020410))
* **deps:** update dependency com.google.firebase:firebase-bom to v34.18.0 ([7df9cb3](https://github.com/TurtleOld/mobilemail/commit/7df9cb3cb54870480a9c409f800097406af16edc))
* **deps:** update dependency com.google.firebase:firebase-bom to v34.18.0 ([#76](https://github.com/TurtleOld/mobilemail/issues/76)) ([94ca263](https://github.com/TurtleOld/mobilemail/commit/94ca26344183d2e587cd0cb7e7ed945cc208d60a))

## [1.5.4](https://github.com/TurtleOld/mobilemail/compare/v1.5.3...v1.5.4) (2026-06-24)


### Bug Fixes

* **deps:** update all non-major dependencies ([#66](https://github.com/TurtleOld/mobilemail/issues/66)) ([cf3bf76](https://github.com/TurtleOld/mobilemail/commit/cf3bf761196d78f79f2b6c4915aef8dacb69fc7c))
* **deps:** update compose bom ([9d31d5e](https://github.com/TurtleOld/mobilemail/commit/9d31d5efb7066a7f0e8c98a756e00a8dc54ffdae))
* **deps:** update compose bom ([#67](https://github.com/TurtleOld/mobilemail/issues/67)) ([af89d82](https://github.com/TurtleOld/mobilemail/commit/af89d826bebb45372f075102c0e4cfca6039abf3))
* **deps:** update firebase bom ([#65](https://github.com/TurtleOld/mobilemail/issues/65)) ([2322c8c](https://github.com/TurtleOld/mobilemail/commit/2322c8c0965814a5a1c05a914b68f0b4479321fe))

## [1.5.3](https://github.com/TurtleOld/mobilemail/compare/v1.5.2...v1.5.3) (2026-06-24)


### Bug Fixes

* **message-body:** dark mode for email HTML content ([70d9982](https://github.com/TurtleOld/mobilemail/commit/70d9982356604ebcef15de8d727e9ac8a359cdae))
* **message-body:** dark mode for email HTML content ([#71](https://github.com/TurtleOld/mobilemail/issues/71)) ([404abf9](https://github.com/TurtleOld/mobilemail/commit/404abf9e2c948ac0a98260700f777a1b1d7e5a61))
* **message-body:** shrink-to-fit HTML rendering instead of clipping/laddering ([5413dcf](https://github.com/TurtleOld/mobilemail/commit/5413dcf74c2f9cccca8efc7d5864381bd201cf6b))
* **message-body:** shrink-to-fit HTML rendering instead of clipping/laddering ([#69](https://github.com/TurtleOld/mobilemail/issues/69)) ([06e44bd](https://github.com/TurtleOld/mobilemail/commit/06e44bdb5606b693cb132497debec92ce3c037b7))

## [1.5.2](https://github.com/TurtleOld/mobilemail/compare/v1.5.1...v1.5.2) (2026-06-11)


### Bug Fixes

* **notifications:** run ntfy payload fetch in WorkManager ([5ffc662](https://github.com/TurtleOld/mobilemail/commit/5ffc662df5eef0d5c659ea8e959bee6747c77d87))
* **notifications:** run ntfy payload fetch in WorkManager ([#62](https://github.com/TurtleOld/mobilemail/issues/62)) ([40a5030](https://github.com/TurtleOld/mobilemail/commit/40a5030e43930196a5c2de03c343c287a8f7d6e8))

## [1.5.1](https://github.com/TurtleOld/mobilemail/compare/v1.5.0...v1.5.1) (2026-06-09)


### Bug Fixes

* **oauth:** open browser for device login ([31af414](https://github.com/TurtleOld/mobilemail/commit/31af414c2903046464c6987dbc9b10dc1ef6d9f5))
* **oauth:** share okhttp client and refresh auth ([5ac4178](https://github.com/TurtleOld/mobilemail/commit/5ac4178f739609cf67ca4e6a9e4c3f005c6934a1))
* **oauth:** share okhttp client and refresh auth ([#61](https://github.com/TurtleOld/mobilemail/issues/61)) ([d42d3a8](https://github.com/TurtleOld/mobilemail/commit/d42d3a88d198078656e58b836e7a6eab73cbba91))
* **security:** delay repeated PIN attempts and auto-lock lifecycle ([8e376cc](https://github.com/TurtleOld/mobilemail/commit/8e376cca56de5b6ea84dc84ac5093e8a482f507e))
* **security:** delay repeated PIN attempts and auto-lock lifecycle ([#60](https://github.com/TurtleOld/mobilemail/issues/60)) ([efcee75](https://github.com/TurtleOld/mobilemail/commit/efcee75c6153235bc361871eeca10ed463d67504))
* **webview:** clarify remote content policy ([ec6bcfe](https://github.com/TurtleOld/mobilemail/commit/ec6bcfee9a2136a6d699d94a420868d9e51896b2))
* **webview:** clarify remote content policy ([#58](https://github.com/TurtleOld/mobilemail/issues/58)) ([1e53cda](https://github.com/TurtleOld/mobilemail/commit/1e53cda60a11f1788df6513235db6877d703b966))

## [1.5.0](https://github.com/TurtleOld/mobilemail/compare/v1.4.3...v1.5.0) (2026-06-08)


### Features

* **search:** add offline FTS message search ([f09b7e9](https://github.com/TurtleOld/mobilemail/commit/f09b7e92b6e5146ee25f55312ad45518646d0c0e))


### Bug Fixes

* **deps:** update all non-major dependencies ([4623af0](https://github.com/TurtleOld/mobilemail/commit/4623af084b02cdbec3adf61d0ae3bb36f7239848))
* **deps:** update all non-major dependencies ([#54](https://github.com/TurtleOld/mobilemail/issues/54)) ([99a2517](https://github.com/TurtleOld/mobilemail/commit/99a2517c7fbaf65036310fd9bf4769c7c8fb394f))
* **notifications:** add lock screen privacy modes ([8e39b72](https://github.com/TurtleOld/mobilemail/commit/8e39b7290d93a1966db417dcde659bf1a39180cc))
* **notifications:** add lock screen privacy modes ([#56](https://github.com/TurtleOld/mobilemail/issues/56)) ([cc5243a](https://github.com/TurtleOld/mobilemail/commit/cc5243a6cf072dcdbb0a8bc20d5fc5138f33530d))
* **push:** proxy ntfy polling through backend ([89ad37f](https://github.com/TurtleOld/mobilemail/commit/89ad37fa5247d8d8c6a36288c34aa25b0b060b1a))
* **security:** encrypt Room cache and clear it on logout ([b30cfb1](https://github.com/TurtleOld/mobilemail/commit/b30cfb1a09c1a69165674a37a317d986dfef76a9))
* **sync:** add periodic mail sync fallback ([ceb0323](https://github.com/TurtleOld/mobilemail/commit/ceb0323d988b237b8f22d9ace9a4cf6d77af4d46))
* **sync:** add periodic mail sync fallback ([#55](https://github.com/TurtleOld/mobilemail/issues/55)) ([0a00ce8](https://github.com/TurtleOld/mobilemail/commit/0a00ce8e096149ad5e61c494f459af8164d4fdbc))
* усилить локальный кэш писем и поиск ([#52](https://github.com/TurtleOld/mobilemail/issues/52)) ([713e4d3](https://github.com/TurtleOld/mobilemail/commit/713e4d344afdb99cd818628ba8aa0767e84fa7c7))


### Performance Improvements

* **auth:** add proactive token refresh worker ([2823cb7](https://github.com/TurtleOld/mobilemail/commit/2823cb7abaffa51cc921960c5f4935ddeb9e554c))
* **database:** add message paging indexes ([044a837](https://github.com/TurtleOld/mobilemail/commit/044a8370e238df24522a7d1cc65db91fb7b05f6c))

## [1.4.3](https://github.com/TurtleOld/mobilemail/compare/v1.4.2...v1.4.3) (2026-06-07)


### Bug Fixes

* **messages:** синхронизировать прочтение и удаление писем со Stalwart, добавить отмену удаления ([b41e497](https://github.com/TurtleOld/mobilemail/commit/b41e4975d3c2f5e99bbfd7be197c79e3a9d186fb))
* **messages:** синхронизировать прочтение и удаление писем со Stalwart, добавить отмену удаления ([#50](https://github.com/TurtleOld/mobilemail/issues/50)) ([cb5abfb](https://github.com/TurtleOld/mobilemail/commit/cb5abfbe97ab7280c7ea0f18897d5c51a493ec6d))

## [1.4.2](https://github.com/TurtleOld/mobilemail/compare/v1.4.1...v1.4.2) (2026-06-07)


### Bug Fixes

* **messages:** interleave date headers with messages and fix stuck swipe ([589a4de](https://github.com/TurtleOld/mobilemail/commit/589a4de14273337e0ff2e41978a3ee43607b2b63))
* **messages:** interleave date headers with messages and fix stuck swipe ([#48](https://github.com/TurtleOld/mobilemail/issues/48)) ([71819d5](https://github.com/TurtleOld/mobilemail/commit/71819d5df7e9429c3c6d66b33d4d287e01188152))

## [1.4.1](https://github.com/TurtleOld/mobilemail/compare/v1.4.0...v1.4.1) (2026-06-06)


### Bug Fixes

* **messages:** correct swipe and detail backgrounds ([de23b82](https://github.com/TurtleOld/mobilemail/commit/de23b82344dc74194f687edca03315866e4282d2))
* **messages:** correct swipe and detail backgrounds ([#46](https://github.com/TurtleOld/mobilemail/issues/46)) ([5540dd6](https://github.com/TurtleOld/mobilemail/commit/5540dd6c22346a7817c223548499e081e72c4808))
* **messages:** remove thread detail UI ([58af770](https://github.com/TurtleOld/mobilemail/commit/58af7703acbda667304f7635e8a237ad102d7af2))

## [1.4.0](https://github.com/TurtleOld/mobilemail/compare/v1.3.0...v1.4.0) (2026-06-06)


### Features

* **drawer:** fix folder order and remove unused Queue menu item ([6ac765f](https://github.com/TurtleOld/mobilemail/commit/6ac765f9789953bdb3bfa95908bb4d5728e45984))
* **login:** countdown timer and retry for expired device auth code ([#38](https://github.com/TurtleOld/mobilemail/issues/38)) ([80aa9dc](https://github.com/TurtleOld/mobilemail/commit/80aa9dc1cc3e5ec6d78ce2fbd402ff3b10d451ec))
* **login:** show countdown timer and retry button for expired device code ([8b28332](https://github.com/TurtleOld/mobilemail/commit/8b2833201402b85ea39b321096f3306fffad3139))
* **messagedetail:** compact screen layout ([f7cac7b](https://github.com/TurtleOld/mobilemail/commit/f7cac7bf97571d313e0aa9fed6e00233155e8cb3))
* **messages:** redesign inbox list to flat rows with date section headers ([9ee99f5](https://github.com/TurtleOld/mobilemail/commit/9ee99f5a5d60b0e4b3c122b617baedb9e98c4ad0))
* **notifications:** add notification privacy mode for lock screen ([23a2c08](https://github.com/TurtleOld/mobilemail/commit/23a2c08f3ec93149c34a1b0642cc191dd6c8cf92))
* **notifications:** add notification privacy mode for lock screen ([#36](https://github.com/TurtleOld/mobilemail/issues/36)) ([7060faf](https://github.com/TurtleOld/mobilemail/commit/7060faf2323474ddde423f36eea25251faa71473))
* **settings:** configurable swipe actions per direction ([9a9683a](https://github.com/TurtleOld/mobilemail/commit/9a9683a314a4da28cdc3ea45ffbdf875a7fd47e4))
* **ui:** add auth-expired banner and suppress its snackbar duplicate ([e3eb7de](https://github.com/TurtleOld/mobilemail/commit/e3eb7de99a4ff938922ca2b172777c77c52f9a79))
* **ui:** add offline banner with connectivity monitoring ([e2c4fea](https://github.com/TurtleOld/mobilemail/commit/e2c4fea8877587570f788db5524027a231857e8a))
* **ui:** add pull-to-refresh in messages, search and outbox screens ([90910b6](https://github.com/TurtleOld/mobilemail/commit/90910b657d66118f6f530da766b1583875e78417))
* **ui:** replace initial-load spinners with shimmer skeleton ([90c62b5](https://github.com/TurtleOld/mobilemail/commit/90c62b55cc4a57ea2eadbf49af6f05211c399cd9))
* **ui:** replace manual screenWidthDp check with WindowSizeClass adaptive API ([3ba5551](https://github.com/TurtleOld/mobilemail/commit/3ba5551076c132b9de4839b2a2c89f609713c911))
* **ui:** skeleton loaders, pull-to-refresh, offline/auth banners, adaptive layout ([#30](https://github.com/TurtleOld/mobilemail/issues/30)) ([c8c7cc3](https://github.com/TurtleOld/mobilemail/commit/c8c7cc3e0f63ff0d99484d2be90229201c6b14ba))


### Bug Fixes

* **auth:** clear PIN and Room database on full logout ([f9be432](https://github.com/TurtleOld/mobilemail/commit/f9be432868022c22c62b68d551b2372a19cd01eb))
* **auth:** clear PIN and Room database on full logout ([#35](https://github.com/TurtleOld/mobilemail/issues/35)) ([de44331](https://github.com/TurtleOld/mobilemail/commit/de443310b2fe97b641c2af63685a00f7c09062b2))
* **auth:** prevent double token refresh on concurrent 401 responses ([15a1af7](https://github.com/TurtleOld/mobilemail/commit/15a1af77aa845bf455b4a9c0fb8ddab9930eb6c6))
* **auth:** prevent double token refresh on concurrent 401 responses ([#34](https://github.com/TurtleOld/mobilemail/issues/34)) ([dda552c](https://github.com/TurtleOld/mobilemail/commit/dda552c5757aa5c525d3e2f567458250013a053c))
* **auth:** validate URI scheme before opening OAuth authorization page ([5716f7c](https://github.com/TurtleOld/mobilemail/commit/5716f7c8318d1206002596f256d66ad6973948a9))
* **files:** prevent path traversal in attachment filename handling ([a7f20f3](https://github.com/TurtleOld/mobilemail/commit/a7f20f313606600120dd361c63318950a7f8cee0))
* **messages:** persist mark-as-read on refresh and fallback archive to trash ([4f21f69](https://github.com/TurtleOld/mobilemail/commit/4f21f690f0d2f74fdaa89c2e1188a54d6a5a3078))
* **messages:** persist mark-as-read on refresh and fallback archive to trash ([#28](https://github.com/TurtleOld/mobilemail/issues/28)) ([cb5e128](https://github.com/TurtleOld/mobilemail/commit/cb5e12887cb940b97c097304d1ee025fd63d7ab7))
* **nav:** hide login form during session check, show spinner instead ([f5329f3](https://github.com/TurtleOld/mobilemail/commit/f5329f39f884f6a3df51bae5598ffef698959179))
* **notifications:** validate server URL scheme from incoming intent extras ([1c75b9a](https://github.com/TurtleOld/mobilemail/commit/1c75b9aa30e764d81689add120c7942f1c98cbf2))
* **security:** address URI redirect, path traversal, intent hijacking and timing side-channel ([#32](https://github.com/TurtleOld/mobilemail/issues/32)) ([9cb4600](https://github.com/TurtleOld/mobilemail/commit/9cb46003e73043af375b069773f2ed63351bc7a0))
* **security:** block unsafe URI schemes in WebView (data:, file:, intent://) ([9d9b53b](https://github.com/TurtleOld/mobilemail/commit/9d9b53b640494ee6f638d8eae8ae6d3f8800b4f1))
* **security:** block unsafe URI schemes in WebView (data:, file:, intent://) ([#37](https://github.com/TurtleOld/mobilemail/issues/37)) ([b0f45d0](https://github.com/TurtleOld/mobilemail/commit/b0f45d0e9e1d0086bceeb605089a09317b4f4f37))
* **security:** eliminate timing side-channel in PIN PBKDF2 verification ([589b5d3](https://github.com/TurtleOld/mobilemail/commit/589b5d33d8fa0a85077f1b136b9ad939c1cfe23b))
* **ui:** replace collectAsState with collectAsStateWithLifecycle across all screens ([93ee8ba](https://github.com/TurtleOld/mobilemail/commit/93ee8baf1f672b256969a8ee3d69510da8abee41))
* **vm:** move MailClientFactory.create out of runBlocking into viewModelScope ([9229926](https://github.com/TurtleOld/mobilemail/commit/922992620a724efc2ca73dbaf647b32b95d7addf))
* **vm:** move MailClientFactory.create out of runBlocking into viewModelScope ([#31](https://github.com/TurtleOld/mobilemail/issues/31)) ([22489ae](https://github.com/TurtleOld/mobilemail/commit/22489ae396aa1aaaf63df9d7b80248c3711e4b9c))

## [1.3.0](https://github.com/TurtleOld/mobilemail/compare/v1.2.0...v1.3.0) (2026-06-06)


### Features

* **auth:** revoke OAuth tokens on logout via RFC 7009 ([d706766](https://github.com/TurtleOld/mobilemail/commit/d7067666bfa1e4c0e974d9793fe2bb76001286cc))
* **auth:** revoke OAuth tokens on logout via RFC 7009 ([#20](https://github.com/TurtleOld/mobilemail/issues/20)) ([47af83e](https://github.com/TurtleOld/mobilemail/commit/47af83e1bac96d8f23facb9c355ce45291d443f5))
* **compose:** replace OutlinedTextField with borderless fields and dividers ([ba29f4e](https://github.com/TurtleOld/mobilemail/commit/ba29f4ed9ae7bac517eaf4af3ae908055e097bf1))
* **jmap:** batch Email/query + Email/get with back-reference #ids ([625dbca](https://github.com/TurtleOld/mobilemail/commit/625dbca8b9a46b3569710dacdab22060a5bd2bc5))
* **jmap:** batch Email/query + Email/get with back-reference #ids ([#25](https://github.com/TurtleOld/mobilemail/issues/25)) ([dea65ac](https://github.com/TurtleOld/mobilemail/commit/dea65ac04fc59a63e817ae45fcbc1a958a8b362b))
* **jmap:** batch Email/query + Email/get with back-reference #ids ([#27](https://github.com/TurtleOld/mobilemail/issues/27)) ([3aa8a2e](https://github.com/TurtleOld/mobilemail/commit/3aa8a2ed7882bc8859977ae95da9f965186c87a4))
* **messagedetail:** apply expressive design tokens and add reply/forward bar ([755a0ff](https://github.com/TurtleOld/mobilemail/commit/755a0ff14215dba3d5411ad0c2ad0b29face93ed))
* **messages:** adopt new components and add multi-select read actions ([fce5a8b](https://github.com/TurtleOld/mobilemail/commit/fce5a8b9ccec9e1dcb1205f2b8a2fd44866feaf9))
* **search,outbox:** migrate to standard MaterialTheme tokens ([f063c4a](https://github.com/TurtleOld/mobilemail/commit/f063c4ae10aba76a6441f12f49ab7a58b0a4b106))
* **theme:** migrate to Material 3 Expressive with teal/cyan palette ([15b9dc1](https://github.com/TurtleOld/mobilemail/commit/15b9dc1f06c45c3a0758449a064c2c6dd3e8e720))
* **theme:** migrate to Material 3 Expressive with teal/cyan palette ([#24](https://github.com/TurtleOld/mobilemail/issues/24)) ([cbe6e34](https://github.com/TurtleOld/mobilemail/commit/cbe6e34cddf9f7b20a0991ba0a287355ea24da1e))
* **ui:** add MonogramAvatar and new email list components ([fc41999](https://github.com/TurtleOld/mobilemail/commit/fc419998681434ba6068a98bb4a60a71b8f402b9))


### Bug Fixes

* **auth:** fix OAuthServerMetadata constructor calls and discovery retry logic ([5004dfb](https://github.com/TurtleOld/mobilemail/commit/5004dfb2d56193d4f21a8760c255258f176ee9f7))
* **auth:** replace RuntimeException with IOException in revocation tests ([b73a131](https://github.com/TurtleOld/mobilemail/commit/b73a1310c0507d06e0c80fb8ee0e4ef8add46d52))
* **auth:** validate device_code grant support during OAuth discovery ([68457e4](https://github.com/TurtleOld/mobilemail/commit/68457e491b30d9cf774ba315ebf9ed3b237f5745))
* resolve all compiler warnings ([b8ada92](https://github.com/TurtleOld/mobilemail/commit/b8ada92c0ea70bd815515f0b3f2f7495a3ac5fc7))


### Performance Improvements

* **jmap:** enable HTTP/2 with HTTP/1.1 fallback in JMAP client ([e3d04b4](https://github.com/TurtleOld/mobilemail/commit/e3d04b4f69a7f6650e363003f3ab1201b6bc5c78))
* **jmap:** enable HTTP/2 with HTTP/1.1 fallback in JMAP client ([#23](https://github.com/TurtleOld/mobilemail/issues/23)) ([b0554fa](https://github.com/TurtleOld/mobilemail/commit/b0554fa12509be4bbe67c4655ee8e6c2dd1505e4))


### Refactoring

* **auth:** remove unused OAuth login example ([8c5fd1b](https://github.com/TurtleOld/mobilemail/commit/8c5fd1b312e3b3d8aed170abf39439b50393fdb2))

## [1.2.0](https://github.com/TurtleOld/mobilemail/compare/v1.1.4...v1.2.0) (2026-05-31)


### Features

* **data:** implement domain repository interfaces in data layer ([c138ddb](https://github.com/TurtleOld/mobilemail/commit/c138ddb28e29bd916ca3f1c5f17bf76e40061856))
* **domain:** add domain/model, domain/repository, domain/error layers ([09994ea](https://github.com/TurtleOld/mobilemail/commit/09994ead6e4970db1b9ba961704f83fc41111a9e))
* **domain:** add domain/model, domain/repository, domain/error layers ([7505398](https://github.com/TurtleOld/mobilemail/commit/7505398a66c3f8759f5ab8fc788dccae524ed14c))


### Bug Fixes

* **detekt:** resolve LongParameterList and TooManyFunctions violations ([8774b59](https://github.com/TurtleOld/mobilemail/commit/8774b596913a9a35cdf9bfb945c51e722a7c6827))
* **ui:** inject repositories through view model factories ([6d28a22](https://github.com/TurtleOld/mobilemail/commit/6d28a2299884a08a1f7b80f7c3af9951a19a69ca))
* **ui:** inject repositories through view model factories ([241b6eb](https://github.com/TurtleOld/mobilemail/commit/241b6ebde72a6837648a116b1c62aae8921b3367))


### Refactoring

* **data:** move JMAP mapping logic into repository mappers ([11c82f2](https://github.com/TurtleOld/mobilemail/commit/11c82f272cdaaf7b2c4e3bcabf989e14d795b6ac))
* **data:** move JMAP mapping logic into repository mappers ([27206e8](https://github.com/TurtleOld/mobilemail/commit/27206e8f20bd93b13b95f07d3bd18243a02c67e6))
* **data:** remove redundant *Data wrapper methods and move DateRange to domain ([973bafc](https://github.com/TurtleOld/mobilemail/commit/973bafcf810af7e109943130ba639b424cd51a56))
* **domain:** move Result to domain.common, remove data dependency from interfaces ([5944b54](https://github.com/TurtleOld/mobilemail/commit/5944b54d9ad135527c0251059124362f72f10e42))
* **ui:** migrate UI layer to domain.model types ([e8f332b](https://github.com/TurtleOld/mobilemail/commit/e8f332b8d9d31fffe2b006e94299b390b119975d))

## [1.1.4](https://github.com/TurtleOld/mobilemail/compare/v1.1.3...v1.1.4) (2026-05-31)


### Bug Fixes

* **release:** enable Release Please tag creation and upload APK to existing release ([80179b3](https://github.com/TurtleOld/mobilemail/commit/80179b3c4d24180e30f55cdf89365faa0cae21c4))
* **release:** enable Release Please tag creation and upload APK to existing release ([da1da2f](https://github.com/TurtleOld/mobilemail/commit/da1da2f4caa50107fc4bb8d9601c93e18687b3a5))

## [1.1.3](https://github.com/TurtleOld/mobilemail/compare/v1.1.2...v1.1.3) (2026-05-31)


### Bug Fixes

* **detekt:** resolve all static analysis violations and remove legacy JmapClient ([70b31b2](https://github.com/TurtleOld/mobilemail/commit/70b31b2e97ae9d001af771d5758f3deb172d2acb))
* **detekt:** resolve all static analysis violations and remove legacy JmapClient ([20bea6e](https://github.com/TurtleOld/mobilemail/commit/20bea6ec707ce5e5ee3f9325a350b2bd00f65616))
