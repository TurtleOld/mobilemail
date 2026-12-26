package com.mobilemail.domain.usecase

import com.mobilemail.data.preferences.SavedSession

class ResolveValidSessionUseCase {
    operator fun invoke(
        session: SavedSession?,
        hasUsableToken: (SavedSession) -> Boolean
    ): SavedSession? {
        return session?.takeIf(hasUsableToken)
    }
}
