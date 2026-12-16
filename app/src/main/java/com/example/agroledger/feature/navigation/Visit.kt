package com.example.agroledger.feature.navigation

import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.serialization.NavKeySerializer
import java.util.UUID
import kotlinx.serialization.Serializable

// Two opens of the same form must never share a contentKey during the exit animation.
@Serializable
internal data class Visit(
    @Serializable(with = RouteSerializer::class) val route: NavKey,
    val id: String = UUID.randomUUID().toString(),
) : NavKey

internal object RouteSerializer : NavKeySerializer<NavKey>()
