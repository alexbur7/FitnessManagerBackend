package ru.alexbur.backend.profile.service

import kotlinx.coroutines.withContext
import ru.alexbur.backend.base.utils.DispatcherProvider
import ru.alexbur.backend.profile.data.ProfileType
import java.sql.Connection

internal class ProfileService(
    private val dispatcherProvider: DispatcherProvider,
    private val getConnection: () -> Connection,
) {
    companion object {
        private const val CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS profile (
                id SERIAL PRIMARY KEY,
                user_id BIGINT NOT NULL UNIQUE REFERENCES users(id),
                first_name TEXT, second_name TEXT, middle_name TEXT, date_birthday DATE,
                type_profile INT CHECK (type_profile IN (0,1)),
                notifications_enabled BOOLEAN NOT NULL DEFAULT TRUE,
                time_zone TEXT NOT NULL DEFAULT 'Europe/Moscow',
                height_cm INT CHECK (height_cm > 0),
                specialty TEXT,
                experience_years INT CHECK (experience_years >= 0),
                goal_tenths INT CHECK (goal_tenths BETWEEN 1 AND 9999)
            )
        """

        private const val SELECT_TYPE = "SELECT type_profile FROM PROFILE WHERE user_id = ?;"
    }

    init {
        getConnection().use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(CREATE_TABLE)
            }
        }
    }

    suspend fun getTypeProfile(userId: Long): ProfileType =
        withContext(dispatcherProvider.io()) {
            getConnection().use { connection ->
                connection.prepareStatement(SELECT_TYPE).use { statement ->
                    statement.setLong(1, userId)
                    val resultSet = statement.executeQuery()
                    if (resultSet.next()) {
                        ProfileType.fromInt(resultSet.getObject("type_profile") as? Int ?: -1)
                    } else {
                        ProfileType.UNKNOWN
                    }
                }
            }
        }
}
