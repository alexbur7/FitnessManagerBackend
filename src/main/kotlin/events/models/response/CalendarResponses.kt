package ru.alexbur.backend.events.models.response

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class AppointmentResponse(
    val id: Long,
    @SerialName("relationships_id") val relationshipId: String,
    val date: String,
    @SerialName("day_number") val day: Int,
    val time: String,
    @SerialName("duration") val endTime: String,
    val title: String,
    @SerialName("client_name") val client: String,
    @SerialName("trainer_name") val trainer: String,
    val status: String,
)

@Serializable
internal data class TrainingResponse(
    val id: Long,
    @SerialName("start_time") val start: String,
    @SerialName("end_time") val end: String,
    @SerialName("duration_minutes") val minutes: Long,
    val title: String,
    val status: String,
)

@Serializable
internal data class CreatedAppointmentsResponse(
    @SerialName("appointment_ids") val ids: List<Long>,
    @SerialName("relationships_id") val relationshipId: String,
    val dates: List<String>,
)
