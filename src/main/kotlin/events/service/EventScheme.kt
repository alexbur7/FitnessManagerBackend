package ru.alexbur.backend.events.service

import kotlinx.coroutines.withContext
import ru.alexbur.backend.base.utils.DispatcherProvider
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.Timestamp

data class EventCreate(
    val startTime: Timestamp,
    val endTime: Timestamp,
    val comment: String?,
    val relationshipId: Long,
    val isCancelled: Boolean,
)

data class Event(
    val id: Long,
    val startTime: Timestamp,
    val endTime: Timestamp,
    val isCancelled: Boolean,
    val comment: String?,
    val relationshipId: Long,
)

class EventService(
    private val dispatcherProvider: DispatcherProvider,
    private val getConnection: () -> Connection,
) {
    companion object {
        private const val CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS events (
                id SERIAL PRIMARY KEY,
                start_time TIMESTAMP WITH TIME ZONE NOT NULL,
                end_time TIMESTAMP WITH TIME ZONE NOT NULL,
                is_cancelled BOOLEAN NOT NULL DEFAULT FALSE,
                comment TEXT,
                relationship_id BIGINT NOT NULL REFERENCES relationships(id),
                title TEXT NOT NULL DEFAULT 'Тренировка' CHECK (TRIM(title) <> ''),
                CHECK (end_time > start_time)
            )
        """
        private const val SELECT_BY_ID =
            "SELECT e.id, e.relationship_id, e.start_time, e.end_time, e.is_cancelled, e.comment " +
                "FROM EVENTS e " +
                "JOIN RELATIONSHIPS r ON r.id = e.relationship_id " +
                "WHERE e.id = ? AND r.coach_id = ? AND NOT r.is_deleted;"
        private const val SELECT_BY_TIME =
            "SELECT e.id, e.relationship_id, e.start_time, e.end_time, e.is_cancelled, e.comment " +
                "FROM EVENTS e " +
                "JOIN RELATIONSHIPS r ON r.id = e.relationship_id " +
                "WHERE r.coach_id = ? AND NOT r.is_deleted AND e.start_time >= ? AND e.end_time <= ?;"

        private const val DELETE =
            "DELETE FROM EVENTS WHERE id = ? AND relationship_id IN (SELECT id FROM RELATIONSHIPS WHERE coach_id = ? AND NOT is_deleted)"

        private const val SELECT_REMAINING_BY_RELATIONSHIP_IDS = """
            SELECT COALESCE(tp.relationships_id, e.relationship_id) AS relationship_id,
                COALESCE(tp.total_purchased, 0) - COALESCE(e.total_conducted, 0) AS remaining_count
            FROM (
                SELECT relationships_id, SUM(event_counts) AS total_purchased
                FROM TRAINING_PURCHASES
                WHERE relationships_id = ANY(?)
                GROUP BY relationships_id
            ) tp
            FULL OUTER JOIN (
                SELECT relationship_id, COUNT(*) AS total_conducted
                FROM EVENTS
                WHERE relationship_id = ANY(?) AND is_cancelled = FALSE
                GROUP BY relationship_id
            ) e ON e.relationship_id = tp.relationships_id"""
    }

    init {
        getConnection().use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(CREATE_TABLE)
                if (connection.metaData.databaseProductName == "PostgreSQL") {
                    statement.executeUpdate(
                        "CREATE INDEX IF NOT EXISTS events_active_schedule_idx " +
                            "ON events(relationship_id, start_time, id) WHERE is_cancelled = FALSE",
                    )
                }
            }
        }
    }

    suspend fun readById(
        id: Long,
        coachId: Long,
    ): Event? =
        withContext(dispatcherProvider.io()) {
            getConnection().use { connection ->
                connection.prepareStatement(SELECT_BY_ID).use { statement: PreparedStatement ->
                    statement.setLong(1, id)
                    statement.setLong(2, coachId)
                    val resultSet = statement.executeQuery()

                    if (resultSet.next()) {
                        val startTime = resultSet.getTimestamp("start_time")
                        val endTime = resultSet.getTimestamp("end_time")
                        val comment = resultSet.getString("comment")
                        val isCancelled = resultSet.getBoolean("is_cancelled")
                        val relationshipId = resultSet.getLong("relationship_id")
                        Event(
                            id = id,
                            startTime = startTime,
                            endTime = endTime,
                            comment = comment,
                            isCancelled = isCancelled,
                            relationshipId = relationshipId,
                        )
                    } else {
                        null
                    }
                }
            }
        }

    suspend fun readByTime(
        coachId: Long,
        startTime: Timestamp,
        endTime: Timestamp,
    ): List<Event> =
        withContext(dispatcherProvider.io()) {
            getConnection().use { connection ->
                connection.prepareStatement(SELECT_BY_TIME).use { statement: PreparedStatement ->
                    statement.setLong(1, coachId)
                    statement.setTimestamp(2, startTime)
                    statement.setTimestamp(3, endTime)
                    val resultSet = statement.executeQuery()
                    val result = mutableListOf<Event>()

                    while (resultSet.next()) {
                        val id = resultSet.getLong("id")
                        val startTime = resultSet.getTimestamp("start_time")
                        val endTime = resultSet.getTimestamp("end_time")
                        val comment = resultSet.getString("comment")
                        val isCancelled = resultSet.getBoolean("is_cancelled")
                        val relationshipId = resultSet.getLong("relationship_id")
                        result.add(
                            Event(
                                id = id,
                                startTime = startTime,
                                endTime = endTime,
                                comment = comment,
                                isCancelled = isCancelled,
                                relationshipId = relationshipId,
                            ),
                        )
                    }
                    result.toList()
                }
            }
        }

    suspend fun getRemainingCountsByRelationshipIds(relationshipIds: List<Long>): Map<Long, Int> =
        withContext(dispatcherProvider.io()) {
            if (relationshipIds.isEmpty()) return@withContext emptyMap()
            getConnection().use { connection ->
                val array = connection.createArrayOf("bigint", relationshipIds.toTypedArray())
                connection.prepareStatement(SELECT_REMAINING_BY_RELATIONSHIP_IDS).use { statement ->
                    statement.setArray(1, array)
                    statement.setArray(2, array)
                    val rs = statement.executeQuery()
                    val result = mutableMapOf<Long, Int>()
                    while (rs.next()) {
                        result[rs.getLong("relationship_id")] = rs.getInt("remaining_count")
                    }
                    result
                }
            }
        }

    suspend fun delete(
        id: Long,
        coachId: Long,
    ): Boolean =
        withContext(dispatcherProvider.io()) {
            getConnection().use { connection ->
                connection.prepareStatement(DELETE).use { statement: PreparedStatement ->
                    statement.setLong(1, id)
                    statement.setLong(2, coachId)
                    val deletedCount = statement.executeUpdate()
                    deletedCount > 0
                }
            }
        }
}
