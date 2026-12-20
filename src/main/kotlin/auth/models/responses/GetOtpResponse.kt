package ru.alexbur.backend.auth.models.responses

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal class GetOtpResponse(
    @SerialName("challenge_id") val challengeId: String,
    @SerialName("expires_in") val expiresIn: Long,
    @SerialName("resend_after") val resendAfter: Long,
)
