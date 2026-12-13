package relationships.models.response

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class ClientProfileResponse(
    @SerialName("relationships_id") val id: String,
    @SerialName("first_name") val firstName: String,
    @SerialName("last_name") val lastName: String,
    @SerialName("remaining_workouts") val remaining: Int,
    @SerialName("workouts_status") val status: String?,
    @SerialName("weight_kg") val weightKg: Double? = null,
    @SerialName("height_cm") val heightCm: Int? = null,
    @SerialName("age") val age: Int? = null,
    @SerialName("client_since") val since: String? = null,
)
