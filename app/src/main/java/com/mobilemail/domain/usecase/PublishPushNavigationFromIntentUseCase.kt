package com.mobilemail.domain.usecase

import android.content.Intent
import com.mobilemail.notifications.PushMessageTarget
import com.mobilemail.notifications.PushNavigationStore
import com.mobilemail.notifications.PushNotificationParser

class PublishPushNavigationFromIntentUseCase(
    private val extractTarget: (Intent?) -> PushMessageTarget? = { PushNotificationParser.fromTrustedIntent(it) },
    private val publishTarget: (PushMessageTarget?) -> Unit = PushNavigationStore::publish,
) {
    operator fun invoke(intent: Intent?) {
        val target = extractTarget(intent) ?: return
        publishTarget(target)
    }
}
