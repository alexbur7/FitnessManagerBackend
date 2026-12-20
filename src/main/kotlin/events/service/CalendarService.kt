package ru.alexbur.backend.events.service

import ru.alexbur.backend.mobile.MobileUser
import ru.alexbur.backend.mobile.fail
import ru.alexbur.backend.mobile.forbidden
import ru.alexbur.backend.mobile.relationshipMissing
import ru.alexbur.backend.profile.data.ProfileType
import java.sql.Connection
import java.sql.Statement
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class Appointment(
    val id: Long,
    val relationshipId: Long,
    val start: Instant,
    val end: Instant,
    val title: String,
    val client: String,
    val trainer: String,
)

/** Все операции используют соединение текущей транзакции, включая запись ответа Idempotency-Key. */
internal class CalendarService(
    private val db: Connection,
    private val me: MobileUser,
) {
    fun schedule(
        first: LocalDate,
        last: LocalDate,
        zone: ZoneId,
        relationship: Long? = null,
    ): List<Appointment> {
        val owner =
            when (me.role) {
                ProfileType.COACH -> "coach_id"
                ProfileType.CLIENT -> "client_id"
                else -> forbidden()
            }
        // LEFT JOIN сохраняет активную связь даже в день без тренировок.
        val query = """
            SELECT e.id, r.id AS relationship_id, e.start_time, e.end_time, e.title,
                CONCAT_WS(' ', c.first_name, c.second_name) AS client_name,
                CONCAT_WS(' ', t.first_name, t.second_name) AS trainer_name
            FROM relationships r
            LEFT JOIN events e ON e.relationship_id = r.id AND e.is_cancelled = FALSE
                AND e.start_time >= ? AND e.start_time < ?
            LEFT JOIN profile c ON c.user_id = r.client_id
            LEFT JOIN profile t ON t.user_id = r.coach_id
            WHERE r.$owner = ? AND NOT r.is_deleted
                ${if (relationship != null) "AND r.id = ?" else "AND e.id IS NOT NULL"}
            ORDER BY e.start_time, e.id
        """
        return db.prepareStatement(query).use { stmt ->
            stmt.setTimestamp(1, Timestamp.from(first.atStartOfDay(zone).toInstant()))
            stmt.setTimestamp(2, Timestamp.from(last.plusDays(1).atStartOfDay(zone).toInstant()))
            stmt.setLong(3, me.id)
            if (relationship != null) stmt.setLong(4, relationship)
            stmt.executeQuery().use { rs ->
                if (!rs.next()) {
                    if (relationship != null) relationshipMissing(me.role)
                    return emptyList()
                }
                buildList {
                    do {
                        val eventId = rs.getLong("id")
                        if (!rs.wasNull()) {
                            add(
                                Appointment(
                                    id = eventId,
                                    relationshipId = rs.getLong("relationship_id"),
                                    start = rs.getTimestamp("start_time").toInstant(),
                                    end = rs.getTimestamp("end_time").toInstant(),
                                    title = rs.getString("title"),
                                    client = rs.getString("client_name"),
                                    trainer = rs.getString("trainer_name"),
                                ),
                            )
                        }
                    } while (rs.next())
                }
            }
        }
    }

    /** Общая проверка занятости для мобильного календаря и старых POST/PUT. */
    fun save(
        items: List<EventCreate>,
        title: String,
        editId: Long? = null,
    ): List<Long> {
        val relationship = items.first().relationshipId
        require(editId == null || items.size == 1)
        require(items.all { it.relationshipId == relationship })
        val client = lockParticipants(relationship)
        if (editId != null) lockOriginalEvent(editId)
        return items.map { item ->
            if (item.startTime >= item.endTime) {
                fail(400, "InvalidEndTime", "Окончание тренировки должно быть позже начала.")
            }
            if (!item.isCancelled && overlaps(client, item, editId)) {
                fail(409, "TIME_CONFLICT", "У тренера или клиента уже есть тренировка в это время. Выберите другое время.")
            }
            write(item, title, editId)
        }
    }

    private fun clientId(
        relationship: Long,
        lock: Boolean,
    ): Long {
        val query =
            "SELECT client_id FROM relationships WHERE id = ? AND coach_id = ? AND NOT is_deleted" +
                if (lock) " FOR UPDATE" else ""
        return db.prepareStatement(query).use { stmt ->
            stmt.setLong(1, relationship)
            stmt.setLong(2, me.id)
            stmt.executeQuery().use { rs ->
                if (!rs.next()) relationshipMissing(ProfileType.COACH)
                rs.getLong(1)
            }
        }
    }

    private fun lockParticipants(relationship: Long): Long {
        val client = clientId(relationship, lock = false)
        // Одна пара может пересекаться с другими парами по любой стороне.
        // Единый порядок блокировки защищает и от двух вставок в пока пустой интервал.
        // FK из api_idempotency уже удерживает KEY SHARE. Не повышаем его до несовместимого FOR UPDATE.
        val lock = if (db.metaData.databaseProductName == "PostgreSQL") "FOR NO KEY UPDATE" else "FOR UPDATE"
        db.prepareStatement("SELECT id FROM users WHERE id IN (?, ?) ORDER BY id $lock").use { stmt ->
            stmt.setLong(1, me.id)
            stmt.setLong(2, client)
            stmt.executeQuery().use { rs ->
                if (!rs.next() || !rs.next()) relationshipMissing(ProfileType.COACH)
            }
        }
        if (clientId(relationship, lock = true) != client) relationshipMissing(ProfileType.COACH)
        return client
    }

    private fun lockOriginalEvent(id: Long) {
        val query = """
            SELECT e.id FROM events e JOIN relationships r ON r.id = e.relationship_id
            WHERE e.id = ? AND r.coach_id = ? AND NOT r.is_deleted FOR UPDATE
        """
        db.prepareStatement(query).use { stmt ->
            stmt.setLong(1, id)
            stmt.setLong(2, me.id)
            stmt.executeQuery().use { rs ->
                if (!rs.next()) fail(400, "UnknownEvent", "Тренировка недоступна. Обновите расписание.")
            }
        }
    }

    private fun overlaps(
        client: Long,
        event: EventCreate,
        editId: Long?,
    ): Boolean {
        val query = """
            SELECT 1 FROM events e JOIN relationships r ON r.id = e.relationship_id
            WHERE NOT r.is_deleted AND e.is_cancelled = FALSE
              AND (r.coach_id IN (?, ?) OR r.client_id IN (?, ?))
              AND e.start_time < ? AND e.end_time > ?
              ${if (editId != null) "AND e.id <> ?" else ""}
            LIMIT 1
        """
        return db.prepareStatement(query).use { stmt ->
            stmt.setLong(1, me.id)
            stmt.setLong(2, client)
            stmt.setLong(3, me.id)
            stmt.setLong(4, client)
            stmt.setTimestamp(5, event.endTime)
            stmt.setTimestamp(6, event.startTime)
            if (editId != null) stmt.setLong(7, editId)
            stmt.executeQuery().use { it.next() }
        }
    }

    private fun write(
        event: EventCreate,
        title: String,
        editId: Long?,
    ): Long {
        val query =
            if (editId == null) {
                """INSERT INTO events(start_time, end_time, comment, relationship_id, is_cancelled, title)
               VALUES (?, ?, ?, ?, ?, ?)"""
            } else {
                // Старый API не передаёт название. При изменении не перезаписываем его.
                """UPDATE events SET start_time = ?, end_time = ?, comment = ?, relationship_id = ?, is_cancelled = ?
               WHERE id = ?"""
            }
        return db.prepareStatement(query, Statement.RETURN_GENERATED_KEYS).use { stmt ->
            stmt.setTimestamp(1, event.startTime)
            stmt.setTimestamp(2, event.endTime)
            stmt.setString(3, event.comment)
            stmt.setLong(4, event.relationshipId)
            stmt.setBoolean(5, event.isCancelled)
            if (editId == null) stmt.setString(6, title) else stmt.setLong(6, editId)
            check(stmt.executeUpdate() == 1)
            editId ?: stmt.generatedKeys.use { keys ->
                check(keys.next())
                keys.getLong(1)
            }
        }
    }
}
