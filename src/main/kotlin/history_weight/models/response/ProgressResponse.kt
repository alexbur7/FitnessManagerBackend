package ru.alexbur.backend.history_weight.models.response

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class ProgressResponse(
    @SerialName("goal_tenths") val goalTenths: Int?,
    val workouts: Int,
    val history: List<MeasurementResponse>,
)

@Serializable
internal data class MeasurementResponse(
    val date: String,
    val tenths: Int,
)
