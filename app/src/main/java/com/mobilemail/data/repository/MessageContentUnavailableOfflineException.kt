package com.mobilemail.data.repository

import java.io.IOException

class MessageContentUnavailableOfflineException(cause: Throwable? = null) : IOException(
    "Содержимое письма недоступно без подключения к сети",
    cause
)
