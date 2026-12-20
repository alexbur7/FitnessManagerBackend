package ru.alexbur.backend.auth.service

import jakarta.mail.Message
import jakarta.mail.MessagingException
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import ru.alexbur.backend.base.validators.isLoginEmail
import java.util.Base64
import java.util.Properties
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal fun interface OtpSender {
    fun send(
        email: String,
        otp: String,
    ): Boolean
}

internal class EmailOtpDelivery(
    secret: ByteArray,
    val sender: OtpSender,
) {
    private val macKey = SecretKeySpec(secret, "HmacSHA256")

    fun codeMac(
        challengeId: UUID,
        otp: String,
    ): ByteArray =
        Mac
            .getInstance(macKey.algorithm)
            .apply { init(macKey) }
            .doFinal("$challengeId:$otp".toByteArray(Charsets.US_ASCII))
}

internal fun emailOtpFromEnvironment(env: (String) -> String? = System::getenv): EmailOtpDelivery? {
    val secret =
        try {
            Base64.getDecoder().decode(env("FM_OTP_SECRET") ?: return null)
        } catch (_: IllegalArgumentException) {
            return null
        }
    if (secret.size < 32) return null

    val implicitTls =
        when (env("FM_SMTP_TLS") ?: "implicit") {
            "implicit" -> true
            "starttls" -> false
            else -> return null
        }
    val defaultPort = if (implicitTls) 465 else 587
    val port = (env("FM_SMTP_PORT") ?: "$defaultPort").toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    val host = env("FM_SMTP_HOST")?.takeIf { it.isNotBlank() } ?: return null
    val username = env("FM_SMTP_USERNAME")?.takeIf { it.isNotBlank() } ?: return null
    val password = env("FM_SMTP_PASSWORD")?.takeIf { it.isNotBlank() } ?: return null
    val from = env("FM_SMTP_FROM")?.trim()?.takeIf(::isLoginEmail) ?: return null

    val properties =
        Properties().apply {
            setProperty("mail.smtp.auth", "true")
            setProperty("mail.smtp.ssl.enable", "$implicitTls")
            setProperty("mail.smtp.ssl.checkserveridentity", "true")
            setProperty("mail.smtp.ssl.protocols", "TLSv1.3 TLSv1.2")
            setProperty("mail.smtp.starttls.enable", "${!implicitTls}")
            setProperty("mail.smtp.starttls.required", "${!implicitTls}")
            setProperty("mail.smtp.connectiontimeout", "5000")
            setProperty("mail.smtp.timeout", "5000")
            setProperty("mail.smtp.writetimeout", "5000")
            setProperty("mail.debug", "false")
        }
    val session = Session.getInstance(properties)
    val sender =
        OtpSender { email, otp ->
            try {
                val message =
                    MimeMessage(session).apply {
                        setFrom(InternetAddress(from, "FitnessManager", "UTF-8"))
                        setRecipient(Message.RecipientType.TO, InternetAddress(email))
                        setSubject("Код входа в FitnessManager", "UTF-8")
                        setText(
                            "Ваш код входа в FitnessManager:\n\n$otp\n\n" +
                                "Код действует 5 минут. Если вы не запрашивали код, проигнорируйте это письмо.",
                            "UTF-8",
                        )
                        saveChanges()
                    }
                session.getTransport("smtp").use { transport ->
                    transport.connect(host, port, username, password)
                    transport.sendMessage(message, message.allRecipients)
                }
                true
            } catch (_: MessagingException) {
                false
            }
        }
    return EmailOtpDelivery(secret, sender)
}
