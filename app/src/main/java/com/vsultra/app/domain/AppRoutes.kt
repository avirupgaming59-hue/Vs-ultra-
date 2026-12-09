package com.vsultra.app.domain

import kotlinx.serialization.Serializable

@Serializable
sealed interface AppRoute {
    @Serializable
    data object Servers : AppRoute

    @Serializable
    data object Terminal : AppRoute

    @Serializable
    data object Files : AppRoute

    @Serializable
    data object AiChat : AppRoute

    @Serializable
    data object Settings : AppRoute

    @Serializable
    data object Knowledge : AppRoute

    @Serializable
    data class WorkspaceWebView(
        val profileId: String,
        val overrideUrl: String? = null,
    ) : AppRoute
}
