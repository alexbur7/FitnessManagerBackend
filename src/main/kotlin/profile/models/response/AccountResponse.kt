package ru.alexbur.backend.profile.models.response

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class AccountResponse(
    val id: String,
    @SerialName("full_name") val fullName: String,
    val phone: String,
    @SerialName("birth_date") val birthDate: String?,
    val roles: List<String>,
    @SerialName("active_role") val activeRole: String?,
    @SerialName("notifications_enabled") val notificationsEnabled: Boolean,
    @SerialName("time_zone") val timeZone: String,
)
