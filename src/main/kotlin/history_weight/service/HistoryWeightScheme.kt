package ru.alexbur.backend.history_weight.service

import kotlinx.coroutines.withContext
import ru.alexbur.backend.base.utils.DispatcherProvider
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.Statement
import java.sql.Timestamp

data class HistoryWeightCreate(
    val weightGm: Int,
    val clientId: Long,
    val date: Timestamp,
)

data class HistoryWeight(
    val id: Long,
    val weightGm: Int,
    val date: Timestamp,
    val clientId: Long,
)

data class HistoryWeights(
    val totalCount: Int,
    val weights: List<HistoryWeight>,
)

class HistoryWeightService(
    private val dispatcherProvider: DispatcherProvider,
    private val getConnection: () -> Connection,
) {
    companion object {
        private const val CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS HISTORY_WEIGHT (
                id SERIAL PRIMARY KEY,
                weight_gm INT NOT NULL,
                client_id INT NOT NULL REFERENCES USERS(id),
                date TIMESTAMP NOT NULL,
                measurement_date DATE NOT NULL,
                UNIQUE (client_id, measurement_date)
            )
        """
        private const val INSERT =
            "INSERT INTO HISTORY_WEIGHT (weight_gm, client_id, date, measurement_date) VALUES (?, ?, ?, ?)"
        private const val SELECT_BY_ID = "SELECT * FROM HISTORY_WEIGHT WHERE id = ?"
        private const val UPDATE = "UPDATE HISTORY_WEIGHT SET weight_gm = ? WHERE id = ?"
        private const val DELETE = "DELETE FROM HISTORY_WEIGHT WHERE id = ?"
    }

    init {
        getConnection().use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(CREATE_TABLE)
            }
        }
    }

    fun create(
        data: HistoryWeightCreate,
        connection: Connection,
    ): Long {
        connection.prepareStatement(INSERT, Statement.RETURN_GENERATED_KEYS).use { statement: PreparedStatement ->
            statement.setInt(1, data.weightGm)
            statement.setLong(2, data.clientId)
            statement.setTimestamp(3, data.date)
            statement.setObject(4, data.date.toLocalDateTime().toLocalDate())
            statement.executeUpdate()
            val generatedKeys = statement.generatedKeys
            return if (generatedKeys.next()) {
                generatedKeys.getLong(1)
            } else {
                throw IllegalStateException("Unknown error")
            }
        }
    }

    suspend fun getById(id: Long): HistoryWeight? =
        withContext(dispatcherProvider.io()) {
            getConnection().use { connection ->
                connection.prepareStatement(SELECT_BY_ID).use { statement: PreparedStatement ->
                    statement.setLong(1, id)
                    val resultSet = statement.executeQuery()

                    if (resultSet.next()) {
                        HistoryWeight(
                            id = resultSet.getLong("id"),
                            weightGm = resultSet.getInt("weight_gm"),
                            date = resultSet.getTimestamp("date"),
                            clientId = resultSet.getLong("client_id"),
                        )
                    } else {
                        null
                    }
                }
            }
        }

    suspend fun getWeightByClientId(
        clientId: Long,
        limit: Int,
        offset: Int,
    ): HistoryWeights =
        withContext(dispatcherProvider.io()) {
            val sql =
                """
                WITH filtered_data AS (
                    SELECT id, weight_gm, date, client_id
                    FROM HISTORY_WEIGHT
                    WHERE client_id = ?
                ), total_count AS (
                    SELECT COUNT(*) AS count FROM filtered_data
                )
                SELECT *, (SELECT count FROM total_count) AS total_records
                FROM filtered_data
                ORDER BY date DESC
                LIMIT ? OFFSET ?;
                """.trimIndent()

            getConnection().use { connection ->
                connection.prepareStatement(sql).use { statement ->
                    statement.setLong(1, clientId)
                    statement.setInt(2, limit)
                    statement.setInt(3, offset)
                    val resultSet = statement.executeQuery()

                    val clients = mutableListOf<HistoryWeight>()
                    var totalCount = 0

                    while (resultSet.next()) {
                        if (totalCount == 0) {
                            totalCount = resultSet.getInt("total_records")
                        }
                        clients.add(
                            HistoryWeight(
                                id = resultSet.getLong("id"),
                                weightGm = resultSet.getInt("weight_gm"),
                                date = resultSet.getTimestamp("date"),
                                clientId = resultSet.getLong("client_id"),
                            ),
                        )
                    }

                    HistoryWeights(
                        totalCount = totalCount,
                        weights = clients.toList(),
                    )
                }
            }
        }

    suspend fun update(
        id: Long,
        weightGm: Int,
    ): Boolean =
        withContext(dispatcherProvider.io()) {
            getConnection().use { connection ->
                connection.prepareStatement(UPDATE, Statement.RETURN_GENERATED_KEYS).use { statement: PreparedStatement ->
                    statement.setInt(1, weightGm)
                    statement.setLong(2, id)
                    val updatedCount = statement.executeUpdate()
                    updatedCount > 0
                }
            }
        }

    suspend fun delete(id: Long) =
        withContext(dispatcherProvider.io()) {
            getConnection().use { connection ->
                connection.prepareStatement(DELETE).use { statement: PreparedStatement ->
                    statement.setLong(1, id)
                    val deleteCount = statement.executeUpdate()
                    deleteCount > 0
                }
            }
        }
}
