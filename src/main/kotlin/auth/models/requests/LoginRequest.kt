package ru.alexbur.backend.auth.models.requests

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal class LoginRequest(
    @SerialName("challenge_id")
    val challengeId: String,
    @SerialName("otp")
    val otp: String,
)
