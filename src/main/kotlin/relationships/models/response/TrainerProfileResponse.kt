package relationships.models.response

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class TrainerProfileResponse(
    @SerialName("relationships_id") val id: String,
    @SerialName("first_name") val firstName: String,
    @SerialName("last_name") val lastName: String,
    @SerialName("total_workouts") val completed: Int,
    @SerialName("trainer_since") val since: String? = null,
    @SerialName("remaining_workouts") val remaining: Int? = null,
    @SerialName("workouts_status") val status: String? = null,
)

@Serializable
internal data class RelationshipTrainersResponse(
    @SerialName("total") val total: Int,
    @SerialName("trainers") val trainers: List<TrainerProfileResponse>,
)
