package relationships.models.response

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class RelationshipClientsResponse(
    @SerialName("total") val totalCount: Int,
    @SerialName("clients") val clients: List<ClientProfileResponse>,
)
