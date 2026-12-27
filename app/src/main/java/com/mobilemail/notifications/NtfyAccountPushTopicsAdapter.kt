package com.mobilemail.notifications

import com.mobilemail.domain.port.AccountPushTopicsPort

class NtfyAccountPushTopicsAdapter : AccountPushTopicsPort {
    override fun subscribe(accountId: String) = Unit

    override fun unsubscribe(accountId: String) = Unit
}
