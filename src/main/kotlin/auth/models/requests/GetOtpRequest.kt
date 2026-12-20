package ru.alexbur.backend.auth.models.requests

import kotlinx.serialization.Serializable

@Serializable
internal class GetOtpRequest(
    val email: String,
)
