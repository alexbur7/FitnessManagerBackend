package ru.alexbur.backend

import java.io.File
import java.sql.DriverManager
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class MigrationTest {
    @Test
    fun migrationRollsBackOnInvalidDataAndPreservesLegacyRowsOnRetry() =
        postgresSchema { url, user, password ->
            val migration = File("db/migrations/001_mobile_api.sql").readText()
            val emailMigration = File("db/migrations/002_email_otp.sql").readText()
            DriverManager.getConnection(url, user, password).use { db ->
                db.createStatement().use { stmt ->
                    fun value(query: String) =
                        stmt.executeQuery(query).use {
                            check(it.next())
                            it.getString(1)
                        }
                    stmt.execute(
                        """
                    CREATE TABLE users(id SERIAL PRIMARY KEY, phone CHAR(11) NOT NULL UNIQUE);
                    CREATE TABLE sessions(id SERIAL PRIMARY KEY, user_id INT NOT NULL,
                        refresh_token VARCHAR(255) NOT NULL, user_agent VARCHAR(255) NOT NULL,
                        UNIQUE(user_id, user_agent));
                    CREATE TABLE auth(user_id INT NOT NULL, code CHAR(6) NOT NULL);
                    INSERT INTO auth VALUES (1,'000000');
                    INSERT INTO sessions(user_id,refresh_token,user_agent) VALUES (1,'legacy-fixture','DefaultAgent');
                    CREATE TABLE profile(id SERIAL PRIMARY KEY, user_id BIGINT NOT NULL UNIQUE, first_name TEXT,
                        second_name TEXT, date_birthday DATE, type_profile INT NOT NULL DEFAULT 0);
                    CREATE TABLE relationships(id SERIAL PRIMARY KEY, coach_id BIGINT NOT NULL, client_id BIGINT NOT NULL,
                        created_at TIMESTAMP NOT NULL DEFAULT NOW(), is_deleted BOOLEAN NOT NULL DEFAULT FALSE);
                    CREATE TABLE events(id SERIAL PRIMARY KEY, start_time TIMESTAMP NOT NULL, end_time TIMESTAMP NOT NULL,
                        is_cancelled BOOLEAN DEFAULT FALSE, comment TEXT, relationship_id BIGINT NOT NULL);
                    CREATE TABLE history_weight(id SERIAL PRIMARY KEY, weight_gm INT NOT NULL,
                        client_id INT NOT NULL, date TIMESTAMP NOT NULL);
                    CREATE TABLE training_purchases(id SERIAL PRIMARY KEY, relationships_id BIGINT NOT NULL,
                        event_counts INT NOT NULL, purchase_date TIMESTAMP NOT NULL DEFAULT NOW());
                    INSERT INTO users(phone) VALUES ('70000000001'), ('70000000002');
                    INSERT INTO profile(user_id, first_name, type_profile) VALUES (1,'Анна',1);
                    INSERT INTO relationships(coach_id,client_id) VALUES (1,2);
                    INSERT INTO training_purchases(relationships_id,event_counts) VALUES (1,5);
                    INSERT INTO events(start_time,end_time,relationship_id) VALUES ('2025-03-01 10:00','2025-03-01 11:00',1);
                    INSERT INTO history_weight(weight_gm,client_id,date)
                        VALUES (69000,2,'2025-03-01 08:00'), (68450,2,'2025-03-01 09:00');
                """,
                    )
                    assertFailsWith<SQLException> { stmt.execute(migration) }
                    stmt.execute("ROLLBACK")
                    stmt.execute("SET fitness.legacy_zone = 'Europe/Moscow'")
                    stmt.execute("UPDATE events SET end_time = start_time")
                    assertFailsWith<SQLException> { stmt.execute(migration) }
                    stmt.execute("ROLLBACK")
                    assertEquals("2", value("SELECT count(*) FROM history_weight"))
                    assertEquals("1", value("SELECT count(*) FROM profile"))
                    stmt.execute("UPDATE events SET end_time = start_time + interval '1 hour'")
                    repeat(2) { stmt.execute(migration) }
                    assertEquals("2025-03-01 07:00:00", value("SELECT start_time AT TIME ZONE 'UTC' FROM events"))
                    assertEquals("Тренировка", value("SELECT title FROM events"))
                    assertEquals("Анна", value("SELECT first_name FROM profile WHERE type_profile=1"))
                    assertNull(value("SELECT type_profile FROM profile WHERE user_id=2"))
                    assertEquals("5", value("SELECT event_counts FROM training_purchases WHERE relationships_id=1"))
                    assertEquals("68450", value("SELECT weight_gm FROM history_weight WHERE measurement_date='2025-03-01'"))
                    assertEquals("69000", value("SELECT weight_gm FROM history_weight_archive WHERE id=1"))
                    assertFailsWith<SQLException> { stmt.execute("INSERT INTO relationships(coach_id,client_id) VALUES (1,2)") }
                    repeat(2) { stmt.execute(emailMigration) }
                    assertEquals("2", value("SELECT count(*) FROM users"))
                    assertNull(value("SELECT email FROM users WHERE id=1"))
                    assertEquals("legacy-fixture", value("SELECT refresh_token FROM sessions WHERE user_id=1"))
                    assertNull(value("SELECT to_regclass('auth')"))
                    assertFailsWith<SQLException> { stmt.execute("SELECT phone FROM users") }
                    assertFailsWith<SQLException> { stmt.execute("INSERT INTO users DEFAULT VALUES") }
                }
            }
            fixtureTest(url, user, password, seed = false) {
                assertEquals(1L, number("SELECT count(*) FROM events"))
                api("GET /relationships/clients", coach)
                val legacyAccount = api("GET /me", coach)
                assertEquals(kotlinx.serialization.json.JsonPrimitive(""), legacyAccount["email"])
                assertFalse("phone" in legacyAccount)
                api("PATCH /me", clientId, """{"active_role":"client"}""")
                api("GET /progress", clientId)
                api("POST /relationships/invitations", coach, "{}", "migrated")
            }
        }

    @Test
    fun emailMigrationSupportsEmptyLegacyDatabase() =
        postgresSchema { url, user, password ->
            val migration = File("db/migrations/002_email_otp.sql").readText()
            DriverManager.getConnection(url, user, password).use { db ->
                db.createStatement().use { stmt ->
                    stmt.execute("CREATE TABLE users(id SERIAL PRIMARY KEY, phone CHAR(11) NOT NULL UNIQUE)")
                    stmt.execute(migration)
                    stmt.execute("INSERT INTO users(email) VALUES ('fixture@example.com')")
                    assertFailsWith<SQLException> { stmt.execute("INSERT INTO users(email) VALUES ('fixture@example.com')") }
                }
            }
        }
}
