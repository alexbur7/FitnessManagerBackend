package ru.alexbur.backend.profile.models.request

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class AccountPatch(
    @SerialName("active_role") val role: String? = null,
    @SerialName("full_name") val name: String? = null,
    @SerialName("birth_date") val birthday: String? = null,
    @SerialName("notifications_enabled") val notifications: Boolean? = null,
)
