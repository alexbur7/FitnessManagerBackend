package ru.alexbur.backend.mobile

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest
import java.sql.Connection
import java.sql.PreparedStatement

internal fun Connection.createReceipts() {
    createStatement().use { statement ->
        statement.executeUpdate(
            """
            CREATE TABLE IF NOT EXISTS api_idempotency (
                user_id INT NOT NULL REFERENCES users(id), role INT NOT NULL,
                operation VARCHAR(160) NOT NULL, request_key VARCHAR(255) NOT NULL,
                request_hash BYTEA NOT NULL, response TEXT, expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
                PRIMARY KEY (user_id, role, operation, request_key)
            )""",
        )
        statement.executeUpdate("CREATE INDEX IF NOT EXISTS api_idempotency_expiry ON api_idempotency(expires_at)")
    }
}

private fun JsonElement.canonical(): JsonElement =
    when (this) {
        is JsonObject -> JsonObject(toSortedMap().mapValues { it.value.canonical() })
        is JsonArray -> JsonArray(map { it.canonical() })
        else -> this
    }

// Reservation and result use the caller's transaction. A rollback also releases the key.
internal fun Connection.once(
    me: MobileUser,
    operation: String,
    key: String?,
    body: JsonObject,
    execute: () -> JsonElement,
): JsonElement {
    if (key.isNullOrBlank()) fail(400, "MISSING_IDEMPOTENCY_KEY", "Не указан ключ запроса. Повторите попытку.")
    if (key.length > 255) invalid("Слишком длинный ключ запроса.")
    val hash = MessageDigest.getInstance("SHA-256").digest(body.canonical().toString().toByteArray())

    fun PreparedStatement.bindKey() {
        setLong(1, me.id)
        setInt(2, me.role.value)
        setString(3, operation)
        setString(4, key)
    }

    val filter = "user_id = ? AND role = ? AND operation = ? AND request_key = ?"
    // ON CONFLICT locks the matching row even if it is still live. Only expired keys can be reused.
    val inserted =
        prepareStatement(
            """
        INSERT INTO api_idempotency (user_id, role, operation, request_key, request_hash, expires_at)
        VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP + INTERVAL '24 hours')
        ON CONFLICT (user_id, role, operation, request_key) DO UPDATE SET
            request_hash = EXCLUDED.request_hash, expires_at = EXCLUDED.expires_at, response = NULL
        WHERE api_idempotency.expires_at <= CURRENT_TIMESTAMP
    """,
        ).use {
            it.bindKey()
            it.setBytes(5, hash)
            it.executeUpdate() == 1
        }
    if (!inserted) {
        prepareStatement("SELECT request_hash, response FROM api_idempotency WHERE $filter FOR UPDATE").use {
            it.bindKey()
            it.executeQuery().use { rows ->
                check(rows.next())
                if (!rows.getBytes(1).contentEquals(hash)) {
                    fail(409, "IDEMPOTENCY_CONFLICT", "Этот ключ уже использован для другого запроса.")
                }
                return Json.parseToJsonElement(rows.getString(2))
            }
        }
    }
    val result = execute()
    prepareStatement("UPDATE api_idempotency SET response = ? WHERE $filter").use {
        it.setString(1, result.toString())
        it.setLong(2, me.id)
        it.setInt(3, me.role.value)
        it.setString(4, operation)
        it.setString(5, key)
        check(it.executeUpdate() == 1)
    }
    // Bound the cleanup work per successful write and skip keys owned by concurrent transactions.
    createStatement().use { stmt ->
        stmt.executeUpdate(
            """
            DELETE FROM api_idempotency WHERE (user_id, role, operation, request_key) IN (
                SELECT user_id, role, operation, request_key FROM api_idempotency
                WHERE expires_at <= CURRENT_TIMESTAMP ORDER BY expires_at LIMIT 100 FOR UPDATE SKIP LOCKED
            )
        """,
        )
    }
    return result
}
