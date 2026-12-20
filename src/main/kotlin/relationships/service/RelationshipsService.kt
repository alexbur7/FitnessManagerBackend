package ru.alexbur.backend.relationships.service

import kotlinx.coroutines.withContext
import ru.alexbur.backend.base.utils.DispatcherProvider
import java.sql.Connection

internal data class RelationshipCreate(
    val coachId: Long,
    val clientId: Long,
)

internal data class CoachProfile(
    val relationshipId: Long,
    val coachId: Long,
    val firstName: String?,
    val lastName: String?,
)

internal class RelationshipsService(
    private val dispatcherProvider: DispatcherProvider,
    private val getConnection: () -> Connection,
) {
    companion object {
        private const val CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS RELATIONSHIPS (
                id SERIAL PRIMARY KEY,
                coach_id BIGINT NOT NULL REFERENCES USERS(id),
                client_id BIGINT NOT NULL REFERENCES USERS(id),
                created_at TIMESTAMP NOT NULL DEFAULT NOW(),
                is_deleted BOOLEAN NOT NULL DEFAULT FALSE,
                CHECK (coach_id <> client_id)
            );
        """
        private const val INSERT = """
            INSERT INTO RELATIONSHIPS (coach_id, client_id) VALUES (?, ?)
            ON CONFLICT DO NOTHING RETURNING id
        """

        fun insert(
            connection: Connection,
            coachId: Long,
            clientId: Long,
        ): Long? =
            connection.prepareStatement(INSERT).use { statement ->
                statement.setLong(1, coachId)
                statement.setLong(2, clientId)
                statement.executeQuery().use { if (it.next()) it.getLong(1) else null }
            }

        private const val SELECT_COACHES =
            "SELECT r.id AS relationship_id, r.coach_id, p.first_name, p.second_name " +
                "FROM RELATIONSHIPS r " +
                "LEFT JOIN PROFILE p ON p.user_id = r.coach_id " +
                "WHERE r.client_id = ? AND r.is_deleted = FALSE " +
                "ORDER BY r.coach_id ASC;"
        private const val SELECT_RELATIONSHIP =
            "SELECT 1 FROM RELATIONSHIPS WHERE coach_id = ? AND client_id = ? AND is_deleted = FALSE LIMIT 1;"
        private const val SELECT_COACH_OF_RELATIONSHIP =
            "SELECT 1 FROM RELATIONSHIPS WHERE id = ? AND coach_id = ? AND is_deleted = FALSE LIMIT 1;"
        private const val SELECT_PARTICIPANT_OF_RELATIONSHIP =
            "SELECT 1 FROM RELATIONSHIPS WHERE id = ? AND (coach_id = ? OR client_id = ?) AND is_deleted = FALSE LIMIT 1;"
    }

    init {
        getConnection().use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(CREATE_TABLE.trimIndent())
                if (connection.metaData.databaseProductName == "PostgreSQL") {
                    statement.executeUpdate(
                        "CREATE UNIQUE INDEX IF NOT EXISTS relationships_active_pair " +
                            "ON relationships(coach_id, client_id) WHERE is_deleted = FALSE",
                    )
                    for (side in listOf("coach", "client")) {
                        statement.executeUpdate(
                            "CREATE INDEX IF NOT EXISTS relationships_${side}_active " +
                                "ON relationships(${side}_id, id) WHERE is_deleted = FALSE",
                        )
                    }
                }
            }
        }
    }

    fun create(
        data: RelationshipCreate,
        connection: Connection,
    ): Long? = insert(connection, data.coachId, data.clientId)

    suspend fun hasRelationship(
        coachId: Long,
        clientId: Long,
    ): Boolean =
        withContext(dispatcherProvider.io()) {
            getConnection().use { connection ->
                connection.prepareStatement(SELECT_RELATIONSHIP).use { statement ->
                    statement.setLong(1, coachId)
                    statement.setLong(2, clientId)
                    statement.executeQuery().next()
                }
            }
        }

    suspend fun isCoachOfRelationship(
        coachId: Long,
        relationshipsId: Long,
    ): Boolean =
        withContext(dispatcherProvider.io()) {
            getConnection().use { connection ->
                connection.prepareStatement(SELECT_COACH_OF_RELATIONSHIP).use { statement ->
                    statement.setLong(1, relationshipsId)
                    statement.setLong(2, coachId)
                    statement.executeQuery().next()
                }
            }
        }

    suspend fun isParticipantOfRelationship(
        userId: Long,
        relationshipsId: Long,
    ): Boolean =
        withContext(dispatcherProvider.io()) {
            getConnection().use { connection ->
                connection.prepareStatement(SELECT_PARTICIPANT_OF_RELATIONSHIP).use { statement ->
                    statement.setLong(1, relationshipsId)
                    statement.setLong(2, userId)
                    statement.setLong(3, userId)
                    statement.executeQuery().next()
                }
            }
        }

    suspend fun getCoachesByClientId(clientId: Long): List<CoachProfile> =
        withContext(dispatcherProvider.io()) {
            getConnection().use { connection ->
                connection.prepareStatement(SELECT_COACHES).use { statement ->
                    statement.setLong(1, clientId)
                    val resultSet = statement.executeQuery()
                    val coaches = mutableListOf<CoachProfile>()
                    while (resultSet.next()) {
                        coaches.add(
                            CoachProfile(
                                relationshipId = resultSet.getLong("relationship_id"),
                                coachId = resultSet.getLong("coach_id"),
                                firstName = resultSet.getString("first_name"),
                                lastName = resultSet.getString("second_name"),
                            ),
                        )
                    }
                    coaches
                }
            }
        }
}
