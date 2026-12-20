package ru.alexbur.backend.relationships.service

import ru.alexbur.backend.profile.data.ProfileType
import java.sql.Connection
import java.time.LocalDate

internal data class RelationshipRow(
    val id: Long,
    val firstName: String?,
    val lastName: String?,
    val since: LocalDate,
    val completed: Int,
    val remaining: Int,
    val heightCm: Int?,
    val birthDate: LocalDate?,
    val weightGrams: Int?,
)

internal data class RelationshipPage(
    val total: Int,
    val rows: List<RelationshipRow>,
)

internal fun Connection.relationships(
    userId: Long,
    role: ProfileType,
    id: Long? = null,
    query: String = "",
    limit: Int = 1,
    offset: Int = 0,
): RelationshipPage {
    val (owner, person) =
        when (role) {
            ProfileType.COACH -> "coach_id" to "client_id"
            ProfileType.CLIENT -> "client_id" to "coach_id"
            else -> error("Role required")
        }
    val healthData =
        if (role == ProfileType.COACH && id != null) {
            """
        p.height_cm, p.date_birthday,
        (SELECT weight_gm FROM history_weight WHERE client_id = r.client_id
         ORDER BY measurement_date DESC, id DESC LIMIT 1) AS weight_gm
        """
        } else {
            "NULL::int AS height_cm, NULL::date AS date_birthday, NULL::int AS weight_gm"
        }

    // Счётчики тренировок нужны только на странице, общее число совпадений — даже за её пределами.
    val sql = """
        WITH matches AS (
            SELECT r.id, r.created_at, p.first_name, p.second_name, $healthData
            FROM relationships r
            LEFT JOIN profile p ON p.user_id = r.$person
            WHERE r.$owner = ? AND r.is_deleted = FALSE
            ${if (id == null) "" else "AND r.id = ?"}
            AND translate(concat_ws(' ', p.first_name, p.second_name),
                'АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ', 'абвгдеёжзийклмнопрстуфхцчшщъыьэюя') ILIKE ? ESCAPE '!'
        ), page AS (
            SELECT * FROM matches ORDER BY id LIMIT ? OFFSET ?
        ), booked AS (
            SELECT e.relationship_id, count(*) AS reserved,
                   count(*) FILTER (WHERE e.end_time <= CURRENT_TIMESTAMP) AS completed
            FROM events e JOIN page ON page.id = e.relationship_id
            WHERE e.is_cancelled = FALSE GROUP BY e.relationship_id
        ), bought AS (
            SELECT t.relationships_id, sum(t.event_counts) AS purchased
            FROM training_purchases t JOIN page ON page.id = t.relationships_id
            GROUP BY t.relationships_id
        )
        SELECT total, page.*, coalesce(booked.completed, 0) AS completed,
               coalesce(bought.purchased, 0) - coalesce(booked.reserved, 0) AS remaining
        FROM (SELECT count(*) AS total FROM matches) totals
        LEFT JOIN page ON TRUE
        LEFT JOIN booked ON booked.relationship_id = page.id
        LEFT JOIN bought ON bought.relationships_id = page.id
        ORDER BY page.id
    """
    return prepareStatement(sql).use { stmt ->
        var index = 1
        stmt.setLong(index++, userId)
        if (id != null) stmt.setLong(index++, id)
        // В локали C оператор ILIKE не меняет регистр кириллицы. Нормализуем обе стороны.
        val term =
            query
                .trim()
                .lowercase()
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_")
        stmt.setString(index++, "%$term%")
        stmt.setInt(index++, limit)
        stmt.setInt(index, offset)
        stmt.executeQuery().use { rs ->
            val rows = mutableListOf<RelationshipRow>()
            var total = 0
            while (rs.next()) {
                total = rs.getInt("total")
                val relationshipId = rs.getLong("id")
                if (rs.wasNull()) break
                rows +=
                    RelationshipRow(
                        relationshipId,
                        rs.getString("first_name"),
                        rs.getString("second_name"),
                        rs.getObject("created_at", java.time.LocalDateTime::class.java).toLocalDate(),
                        rs.getInt("completed"),
                        rs.getInt("remaining"),
                        rs.getObject("height_cm") as Int?,
                        rs.getObject("date_birthday", LocalDate::class.java),
                        rs.getObject("weight_gm") as Int?,
                    )
            }
            RelationshipPage(total, rows)
        }
    }
}
