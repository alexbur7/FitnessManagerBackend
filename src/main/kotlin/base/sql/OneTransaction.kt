package ru.alexbur.backend.base.sql

import io.ktor.server.application.Application
import ru.alexbur.backend.db.getConnection
import java.sql.Connection

fun <T> Application.transaction(action: (Connection) -> T): T {
    getConnection(embedded = false).use { connection ->
        try {
            connection.autoCommit = false
            val result = action(connection)
            connection.commit()
            return result
        } catch (e: Throwable) {
            connection.rollback()
            throw e
        }
    }
}
