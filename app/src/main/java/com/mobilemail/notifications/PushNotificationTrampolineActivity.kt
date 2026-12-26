package com.mobilemail.notifications

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.mobilemail.MainActivity

/**
 * Non-exported trampoline for notification taps so [MainActivity] (exported launcher activity)
 * never trusts raw push extras supplied by external apps.
 *
 * Using an Activity (rather than a BroadcastReceiver or Service) complies with Android 12+
 * notification trampoline restrictions and continues to work after process death.
 */
class PushNotificationTrampolineActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = PushNotificationParser.fromIntent(intent)
        if (target != null) {
            val token = PushIntentTokenStore.issue(target)
            val mainIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(PushIntentTokenStore.EXTRA_TOKEN, token)
            }
            startActivity(mainIntent)
        }
        finish()
    }
}
