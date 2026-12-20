package ru.alexbur.backend.base.validators

import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.requestvalidation.RequestValidation
import io.ktor.server.plugins.requestvalidation.ValidationResult
import ru.alexbur.backend.auth.models.requests.GetOtpRequest
import ru.alexbur.backend.auth.models.requests.LoginRequest
import ru.alexbur.backend.linking.LINKING_CODE_LENGTH
import ru.alexbur.backend.linking.models.request.LinkingConnectRequest
import ru.alexbur.backend.linking.models.request.LinkingCreateRequest
import java.util.Locale

private val EMAIL_LOCAL = Regex("[a-zA-Z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[a-zA-Z0-9!#$%&'*+/=?^_`{|}~-]+)*")
private val EMAIL_DOMAIN = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)+")
private val CHALLENGE_ID = Regex("[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-4[a-fA-F0-9]{3}-[89aAbB][a-fA-F0-9]{3}-[a-fA-F0-9]{12}")
private val OTP = Regex("[0-9]{6}")

internal fun normalizeLoginEmail(email: String): String = email.trim().lowercase(Locale.ROOT)

internal fun isLoginEmail(email: String): Boolean {
    val at = email.indexOf('@')
    return email.length <= 254 && at in 1..64 &&
        EMAIL_LOCAL.matches(email.substring(0, at)) && EMAIL_DOMAIN.matches(email.substring(at + 1))
}

fun Application.setupValidators() {
    install(RequestValidation) {
        validate<GetOtpRequest> { request ->
            if (isLoginEmail(request.email.trim())) {
                ValidationResult.Valid
            } else {
                ValidationResult.Invalid("Укажите корректный e-mail.")
            }
        }
        validate<LoginRequest> { request ->
            if (CHALLENGE_ID.matches(request.challengeId) && OTP.matches(request.otp)) {
                ValidationResult.Valid
            } else {
                ValidationResult.Invalid("Проверьте идентификатор запроса и шестизначный код.")
            }
        }

        validate<LinkingCreateRequest> { request ->
            if (request.clientId > 0) {
                ValidationResult.Valid
            } else {
                ValidationResult.Invalid("ClientId must be greater than 0.")
            }
        }

        validate<LinkingConnectRequest> { request ->
            if (request.code.length == LINKING_CODE_LENGTH) {
                ValidationResult.Valid
            } else {
                ValidationResult.Invalid("Code must be length 8 symbol.")
            }
        }
    }
}
