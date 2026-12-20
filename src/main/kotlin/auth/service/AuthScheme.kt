package ru.alexbur.backend.auth.service

import java.sql.Connection
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

internal const val OTP_TTL = 300L
internal const val OTP_RESEND_AFTER = 60L
internal const val OTP_ATTEMPTS = 5
private const val REQUESTS_PER_HOUR = 5
private const val RATE_WINDOW = 3_600

internal fun Connection.createEmailOtpTable() {
    createStatement().use {
        it.executeUpdate("""
            CREATE TABLE IF NOT EXISTS email_otp (
                email VARCHAR(254) PRIMARY KEY,
                challenge_id UUID NOT NULL UNIQUE,
                code_mac BYTEA,
                expires_at TIMESTAMP WITH TIME ZONE,
                attempts INTEGER NOT NULL DEFAULT 0,
                last_request_at TIMESTAMP WITH TIME ZONE NOT NULL,
                window_start TIMESTAMP WITH TIME ZONE NOT NULL,
                request_count INTEGER NOT NULL
            )
        """.trimIndent())
    }
}

internal fun Connection.reserveEmailOtp(email: String, id: UUID): Boolean {
    val sql = """
        INSERT INTO email_otp (email, challenge_id, last_request_at, window_start, request_count)
        VALUES (?, ?, clock_timestamp(), clock_timestamp(), 1)
        ON CONFLICT (email) DO UPDATE
        SET challenge_id = EXCLUDED.challenge_id,
            code_mac = NULL,
            expires_at = NULL,
            attempts = 0,
            last_request_at = EXCLUDED.last_request_at,
            window_start = CASE
                WHEN email_otp.window_start <= EXCLUDED.last_request_at - make_interval(secs => $RATE_WINDOW)
                THEN EXCLUDED.last_request_at ELSE email_otp.window_start END,
            request_count = CASE
                WHEN email_otp.window_start <= EXCLUDED.last_request_at - make_interval(secs => $RATE_WINDOW)
                THEN 1 ELSE email_otp.request_count + 1 END
        WHERE email_otp.last_request_at <= EXCLUDED.last_request_at - make_interval(secs => $OTP_RESEND_AFTER)
            AND (email_otp.window_start <= EXCLUDED.last_request_at - make_interval(secs => $RATE_WINDOW)
                OR email_otp.request_count < $REQUESTS_PER_HOUR)
    """.trimIndent()
    return prepareStatement(sql).use {
        it.setString(1, email)
        it.setObject(2, id)
        it.executeUpdate() == 1
    }
}

internal fun Connection.activateEmailOtp(id: UUID, mac: ByteArray): Boolean {
    val sql = """
        UPDATE email_otp SET code_mac = ?, expires_at = clock_timestamp() + make_interval(secs => $OTP_TTL)
        WHERE challenge_id = ?
    """.trimIndent()
    return prepareStatement(sql).use {
        it.setBytes(1, mac)
        it.setObject(2, id)
        it.executeUpdate() == 1
    }
}

internal class EmailOtpChallenge(val email: String, val mac: ByteArray?, val expiresAt: Instant?, val attempts: Int)

internal fun Connection.lockEmailOtp(id: UUID): EmailOtpChallenge? =
    prepareStatement("SELECT email, code_mac, expires_at, attempts FROM email_otp WHERE challenge_id = ? FOR UPDATE").use {
        it.setObject(1, id)
        it.executeQuery().use { rows ->
            if (!rows.next()) return null
            EmailOtpChallenge(
                rows.getString("email"),
                rows.getBytes("code_mac"),
                rows.getObject("expires_at", OffsetDateTime::class.java)?.toInstant(),
                rows.getInt("attempts"),
            )
        }
    }

internal fun Connection.consumeEmailOtp(id: UUID) {
    prepareStatement("UPDATE email_otp SET code_mac = NULL WHERE challenge_id = ?").use {
        it.setObject(1, id)
        it.executeUpdate()
    }
}

internal fun Connection.recordFailedOtpAttempt(id: UUID) {
    prepareStatement("UPDATE email_otp SET attempts = attempts + 1 WHERE challenge_id = ?").use {
        it.setObject(1, id)
        it.executeUpdate()
    }
}
