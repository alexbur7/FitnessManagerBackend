package ru.alexbur.backend.auth.service

import kotlinx.coroutines.withContext
import ru.alexbur.backend.base.utils.DispatcherProvider
import java.sql.Connection

data class UserInfo(
    val userId: Long,
)

class UserService(
    private val dispatcherProvider: DispatcherProvider,
    private val getConnection: () -> Connection,
) {
    init {
        getConnection().use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    """
                    CREATE TABLE IF NOT EXISTS users (
                        id SERIAL PRIMARY KEY,
                        email VARCHAR(254) NOT NULL UNIQUE
                    )
                    """.trimIndent(),
                )
            }
        }
    }

    suspend fun read(userId: Long): UserInfo? =
        withContext(dispatcherProvider.io()) {
            getConnection().use { connection ->
                connection.prepareStatement("SELECT id FROM users WHERE id = ?").use { statement ->
                    statement.setLong(1, userId)
                    statement.executeQuery().use { if (it.next()) UserInfo(userId) else null }
                }
            }
        }
}

internal fun Connection.findOrCreateUser(email: String): Long {
    prepareStatement("INSERT INTO users (email) VALUES (?) ON CONFLICT (email) DO NOTHING").use {
        it.setString(1, email)
        it.executeUpdate()
    }
    return prepareStatement("SELECT id FROM users WHERE email = ?").use {
        it.setString(1, email)
        it.executeQuery().use { rows ->
            check(rows.next())
            rows.getLong("id")
        }
    }
}
