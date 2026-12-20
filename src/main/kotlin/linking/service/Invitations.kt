package ru.alexbur.backend.linking.service

import ru.alexbur.backend.mobile.fail
import ru.alexbur.backend.relationships.service.RelationshipsService
import java.security.SecureRandom
import java.sql.Connection
import java.time.LocalDate
import java.time.ZoneId

internal data class Invitation(
    val code: String,
    val expiresOn: LocalDate,
)

internal data class InvitingTrainer(
    val id: Long,
    val firstName: String?,
    val lastName: String?,
    val specialty: String?,
    val experienceYears: Int?,
)

internal fun Connection.initializeInvitations() {
    createStatement().use { statement ->
        statement.executeUpdate(
            """
            CREATE TABLE IF NOT EXISTS trainer_invitations (
                id BIGSERIAL PRIMARY KEY,
                coach_id INT NOT NULL REFERENCES users(id),
                code VARCHAR(7) NOT NULL UNIQUE,
                created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
                expires_on DATE NOT NULL,
                time_zone TEXT NOT NULL,
                revoked_at TIMESTAMP WITH TIME ZONE
            )
        """,
        )
        if (metaData.databaseProductName == "PostgreSQL") {
            statement.executeUpdate(
                "CREATE UNIQUE INDEX IF NOT EXISTS trainer_invitations_current " +
                    "ON trainer_invitations(coach_id) WHERE revoked_at IS NULL",
            )
        }
    }
}

internal fun Connection.currentInvitation(coach: Long): Invitation? =
    prepareStatement("SELECT code, expires_on FROM trainer_invitations WHERE coach_id = ? AND revoked_at IS NULL")
        .use { stmt ->
            stmt.setLong(1, coach)
            stmt.executeQuery().use { rs ->
                if (rs.next()) {
                    Invitation(rs.getString("code"), rs.getObject("expires_on", LocalDate::class.java))
                } else {
                    null
                }
            }
        }

private val random = SecureRandom()
private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

internal fun Connection.issueInvitation(
    coach: Long,
    zone: ZoneId,
): Invitation {
    // Сериализуем даже первую выдачу, не мешая проверке внешнего ключа при подключении.
    prepareStatement("SELECT id FROM users WHERE id = ? FOR NO KEY UPDATE").use { stmt ->
        stmt.setLong(1, coach)
        stmt.executeQuery().use { check(it.next()) }
    }
    prepareStatement("UPDATE trainer_invitations SET revoked_at = NOW() WHERE coach_id = ? AND revoked_at IS NULL")
        .use { stmt ->
            stmt.setLong(1, coach)
            stmt.executeUpdate()
        }
    val expires = LocalDate.now(zone).plusDays(6)
    prepareStatement(
        """
        INSERT INTO trainer_invitations (coach_id, code, expires_on, time_zone)
        VALUES (?, ?, ?, ?) ON CONFLICT (code) DO NOTHING
    """,
    ).use { stmt ->
        stmt.setLong(1, coach)
        stmt.setObject(3, expires)
        stmt.setString(4, zone.id)
        repeat(16) {
            val code =
                buildString {
                    append("IP-")
                    repeat(4) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
                }
            stmt.setString(2, code)
            if (stmt.executeUpdate() == 1) return Invitation(code, expires)
        }
    }
    fail(503, "INVITATION_UNAVAILABLE", "Не удалось создать приглашение. Повторите попытку позже.")
}

private fun invalidCode(): Nothing =
    fail(400, "INVITATION_INVALID", "Код приглашения недействителен. Проверьте код или попросите тренера прислать новый.")

private fun alreadyConnected(): Nothing = fail(409, "ALREADY_CONNECTED", "Тренер уже добавлен.")

internal fun Connection.validateInvitation(
    client: Long,
    code: String,
    lock: Boolean = false,
): InvitingTrainer {
    val sql = """
        SELECT i.coach_id, i.expires_on, i.time_zone, p.first_name, p.second_name, p.specialty, p.experience_years,
               EXISTS(SELECT 1 FROM relationships r WHERE r.coach_id = i.coach_id AND r.client_id = ?
                      AND r.is_deleted = FALSE) AS connected
        FROM trainer_invitations i
        LEFT JOIN profile p ON p.user_id = i.coach_id
        WHERE i.code = ? AND i.revoked_at IS NULL
        ${if (lock) "FOR UPDATE OF i" else ""}
    """
    return prepareStatement(sql).use { stmt ->
        stmt.setLong(1, client)
        stmt.setString(2, code.trim().uppercase())
        stmt.executeQuery().use { rs ->
            if (!rs.next()) invalidCode()
            val coach = rs.getLong("coach_id")
            if (client == coach) fail(400, "SELF_INVITATION", "Нельзя подключиться по собственному коду.")
            val today = LocalDate.now(ZoneId.of(rs.getString("time_zone")))
            if (today > rs.getObject("expires_on", LocalDate::class.java)) {
                fail(410, "INVITATION_EXPIRED", "Срок действия кода истёк. Попросите тренера прислать новый.")
            }
            if (rs.getBoolean("connected")) alreadyConnected()
            InvitingTrainer(
                coach,
                rs.getString("first_name"),
                rs.getString("second_name"),
                rs.getString("specialty"),
                rs.getObject("experience_years") as Int?,
            )
        }
    }
}

internal fun Connection.connectTrainer(
    client: Long,
    code: String,
): Long {
    val trainer = validateInvitation(client, code, lock = true)
    return RelationshipsService.insert(this, trainer.id, client) ?: alreadyConnected()
}
