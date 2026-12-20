package ru.alexbur.backend.history_weight.service

import ru.alexbur.backend.history_weight.models.response.MeasurementResponse
import ru.alexbur.backend.history_weight.models.response.ProgressResponse
import java.sql.Connection
import java.time.LocalDate

// Keep the legacy local timestamp and the client's calendar date on the same day.
internal fun Connection.recordWeight(
    clientId: Long,
    date: LocalDate,
    tenths: Int,
) {
    val sql = """
        INSERT INTO history_weight (client_id, measurement_date, date, weight_gm)
        VALUES (?, ?, ?, ?)
        ON CONFLICT (client_id, measurement_date)
        DO UPDATE SET weight_gm = EXCLUDED.weight_gm
    """
    prepareStatement(sql).use { stmt ->
        stmt.setLong(1, clientId)
        stmt.setObject(2, date)
        stmt.setObject(3, date.atStartOfDay())
        stmt.setInt(4, tenths * 100)
        stmt.executeUpdate()
    }
}

internal fun Connection.readProgress(clientId: Long): ProgressResponse {
    // Count once, including sessions with former coaches. No event joins on individual weights.
    val sql = """
        SELECT p.goal_tenths, completed.workouts, w.measurement_date, ROUND(w.weight_gm / 100.0) AS tenths
        FROM profile p
        CROSS JOIN (
            SELECT COUNT(*) AS workouts
            FROM events e JOIN relationships r ON r.id = e.relationship_id
            WHERE r.client_id = ? AND e.is_cancelled = FALSE AND e.end_time <= CURRENT_TIMESTAMP
        ) completed
        LEFT JOIN history_weight w ON w.client_id = p.user_id
        WHERE p.user_id = ?
        ORDER BY w.measurement_date
    """
    prepareStatement(sql).use { stmt ->
        stmt.setLong(1, clientId)
        stmt.setLong(2, clientId)
        stmt.executeQuery().use { rows ->
            check(rows.next())
            val goal = rows.getObject("goal_tenths", Int::class.javaObjectType)
            val workouts = rows.getInt("workouts")
            val history = mutableListOf<MeasurementResponse>()
            do {
                val date = rows.getObject("measurement_date", LocalDate::class.java) ?: break
                history += MeasurementResponse(date.toString(), rows.getInt("tenths"))
            } while (rows.next())
            return ProgressResponse(goal, workouts, history)
        }
    }
}
