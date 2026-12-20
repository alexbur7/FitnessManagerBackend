package ru.alexbur.backend.profile.service

import ru.alexbur.backend.mobile.DEFAULT_ZONE
import ru.alexbur.backend.mobile.MobileUser
import ru.alexbur.backend.mobile.fail
import ru.alexbur.backend.mobile.invalid
import ru.alexbur.backend.mobile.parseDay
import ru.alexbur.backend.profile.data.ProfileType
import ru.alexbur.backend.profile.models.request.AccountPatch
import ru.alexbur.backend.profile.models.response.AccountResponse
import java.sql.Connection
import java.time.LocalDate

private val roles = mapOf("trainer" to ProfileType.COACH, "client" to ProfileType.CLIENT)

internal fun Connection.account(userId: Long): AccountResponse {
    val sql = """SELECT u.email, p.* FROM users u LEFT JOIN profile p ON u.id = p.user_id WHERE u.id = ?"""
    prepareStatement(sql).use { stmt ->
        stmt.setLong(1, userId)
        stmt.executeQuery().use { rs ->
            if (!rs.next()) fail(401, "UnknownUser", "Войдите в приложение заново.")
            val type = rs.getObject("type_profile") as? Int
            val name = listOfNotNull(rs.getString("second_name"), rs.getString("first_name"), rs.getString("middle_name"))
            return AccountResponse(
                "person-$userId",
                name.joinToString(" "),
                rs.getString("email").orEmpty(),
                rs.getObject("date_birthday", LocalDate::class.java)?.toString(),
                roles.keys.toList(),
                roles.entries.firstOrNull { it.value.value == type }?.key,
                rs.getObject("notifications_enabled") as? Boolean ?: true,
                rs.getString("time_zone") ?: DEFAULT_ZONE,
            )
        }
    }
}

internal fun Connection.patchAccount(
    me: MobileUser,
    patch: AccountPatch,
) {
    val changes = linkedMapOf<String, Any?>()
    patch.role?.let { role ->
        changes["type_profile"] = roles[role]?.value ?: fail(403, "ROLE_UNAVAILABLE", "Роль недоступна.")
    }
    patch.name?.let {
        val parts = it.trim().split(Regex("\\s+"))
        if (parts.size < 2 || parts.joinToString(" ").length > 100) {
            fail(422, "INVALID_FULL_NAME", "Укажите фамилию и имя, не более 100 символов.")
        }
        changes["second_name"] = parts[0]
        changes["first_name"] = parts[1]
        changes["middle_name"] = parts.drop(2).joinToString(" ").ifEmpty { null }
    }
    patch.birthday?.let {
        changes["date_birthday"] = parseDay(it)?.takeIf { day -> day.year >= 1900 && day <= LocalDate.now(me.zone) }
            ?: fail(422, "INVALID_BIRTH_DATE", "Проверьте дату рождения. Укажите дату с 1900 года по сегодняшний день.")
    }
    patch.notifications?.let { changes["notifications_enabled"] = it }
    if (changes.isEmpty()) invalid("Укажите хотя бы одно поле профиля.")

    // Serialize first-time profile creation and only write fields supplied by this request.
    prepareStatement("SELECT id FROM users WHERE id = ? FOR UPDATE").use { stmt ->
        stmt.setLong(1, me.id)
        stmt.executeQuery().use { if (!it.next()) fail(401, "UnknownUser", "Войдите в приложение заново.") }
    }
    prepareStatement("INSERT INTO profile(user_id) SELECT ? WHERE NOT EXISTS (SELECT 1 FROM profile WHERE user_id = ?)").use {
        it.setLong(1, me.id)
        it.setLong(2, me.id)
        it.executeUpdate()
    }
    val updates = changes.keys.joinToString { "$it = ?" }
    prepareStatement("UPDATE profile SET $updates WHERE user_id = ?").use { stmt ->
        changes.values.forEachIndexed { index, value -> stmt.setObject(index + 1, value) }
        stmt.setLong(changes.size + 1, me.id)
        check(stmt.executeUpdate() == 1)
    }
}
