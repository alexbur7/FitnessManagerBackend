package ru.alexbur.backend.auth

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.request.contentType
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.withContext
import ru.alexbur.backend.auth.jwt.JwtHelper
import ru.alexbur.backend.auth.jwt.generateAccessToken
import ru.alexbur.backend.auth.jwt.generateRefreshToken
import ru.alexbur.backend.auth.jwt.isTokenExpired
import ru.alexbur.backend.auth.jwt.verifyTokenIgnoreExpiry
import ru.alexbur.backend.auth.models.requests.GetOtpRequest
import ru.alexbur.backend.auth.models.requests.LoginRequest
import ru.alexbur.backend.auth.models.responses.GetOtpResponse
import ru.alexbur.backend.auth.models.responses.LoginResponse
import ru.alexbur.backend.auth.models.responses.RefreshTokenResponse
import ru.alexbur.backend.auth.service.EmailOtpDelivery
import ru.alexbur.backend.auth.service.OTP_ATTEMPTS
import ru.alexbur.backend.auth.service.OTP_RESEND_AFTER
import ru.alexbur.backend.auth.service.OTP_TTL
import ru.alexbur.backend.auth.service.SessionService
import ru.alexbur.backend.auth.service.activateEmailOtp
import ru.alexbur.backend.auth.service.consumeEmailOtp
import ru.alexbur.backend.auth.service.createSession
import ru.alexbur.backend.auth.service.findOrCreateUser
import ru.alexbur.backend.auth.service.lockEmailOtp
import ru.alexbur.backend.auth.service.recordFailedOtpAttempt
import ru.alexbur.backend.auth.service.reserveEmailOtp
import ru.alexbur.backend.base.errors.FitnessManagerErrors
import ru.alexbur.backend.base.errors.createBadRequestError
import ru.alexbur.backend.base.sql.transaction
import ru.alexbur.backend.base.success.toSuccess
import ru.alexbur.backend.base.utils.getUserAgent
import ru.alexbur.backend.base.validators.normalizeLoginEmail
import ru.alexbur.backend.di.BaseModule
import ru.alexbur.backend.mobile.fail
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID

private val secureRandom = SecureRandom()

internal fun Application.configureLoginRouting(
    jwtHelper: JwtHelper,
    emailOtpDelivery: EmailOtpDelivery?,
    sessionService: SessionService,
) {
    routing {
        post("/login/get-otp") {
            val request = call.receiveOtpBody<GetOtpRequest>()
            val delivery = emailOtpDelivery ?: deliveryFailed()
            val email = normalizeLoginEmail(request.email)
            val id = UUID.randomUUID()
            val otp = secureRandom.nextInt(1_000_000).toString().padStart(6, '0')
            withContext(BaseModule.dispatcherProvider.io()) {
                if (!transaction { it.reserveEmailOtp(email, id) }) rateLimited()
                // SMTP runs after the reservation commits and without holding a database connection.
                if (!delivery.sender.send(email, otp)) deliveryFailed()
                if (!transaction { it.activateEmailOtp(id, delivery.codeMac(id, otp)) }) otpExpired()
            }

            val response = GetOtpResponse(id.toString(), OTP_TTL, OTP_RESEND_AFTER)
            call.respond(HttpStatusCode.OK, response.toSuccess(GetOtpResponse.serializer()))
        }

        post("/login/send-otp") {
            val request = call.receiveOtpBody<LoginRequest>()
            val id = UUID.fromString(request.challengeId)
            val userAgent = call.getUserAgent()
            val result =
                withContext(BaseModule.dispatcherProvider.io()) {
                    transaction { db ->
                        val challenge = db.lockEmailOtp(id) ?: otpExpired()
                        val expectedMac = challenge.mac ?: otpExpired()
                        if (challenge.expiresAt?.isAfter(Instant.now()) != true) otpExpired()
                        if (challenge.attempts >= OTP_ATTEMPTS) rateLimited()

                        val delivery = emailOtpDelivery ?: deliveryFailed()
                        if (!MessageDigest.isEqual(expectedMac, delivery.codeMac(id, request.otp))) {
                            db.recordFailedOtpAttempt(id)
                            return@transaction OtpVerification.WrongCode(
                                exhausted = challenge.attempts + 1 >= OTP_ATTEMPTS,
                            )
                        }

                        val userId = db.findOrCreateUser(challenge.email)
                        val response =
                            LoginResponse(
                                accessToken = jwtHelper.generateAccessToken(userId),
                                refreshToken = jwtHelper.generateRefreshToken(userId),
                            )
                        db.createSession(userId, response.refreshToken, userAgent)
                        db.consumeEmailOtp(id)
                        OtpVerification.Verified(response)
                    }
                }
            when (result) {
                is OtpVerification.Verified -> {
                    call.respond(
                        HttpStatusCode.OK,
                        result.response.toSuccess(LoginResponse.serializer()),
                    )
                }

                is OtpVerification.WrongCode -> {
                    if (result.exhausted) rateLimited()
                    fail(400, "INVALID_OTP", "Проверьте код из письма.")
                }
            }
        }

        post("/login/refresh") {
            val refreshToken = call.request.headers["Authorization"]?.removePrefix("Bearer ")
            if (refreshToken == null) {
                call.respond(HttpStatusCode.BadRequest, createBadRequestError(FitnessManagerErrors.UNKNOWN_TOKEN))
                return@post
            }
            val userId = jwtHelper.verifyTokenIgnoreExpiry(refreshToken)
            if (userId == null) {
                call.respond(HttpStatusCode.BadRequest, createBadRequestError(FitnessManagerErrors.UNKNOWN_USER))
                return@post
            }
            val session = sessionService.read(userId, call.getUserAgent())
            if (session == null) {
                call.respond(HttpStatusCode.Unauthorized, createBadRequestError(FitnessManagerErrors.SESSION_NOT_FOUND))
                return@post
            }

            if (session.refreshToken != refreshToken) {
                call.respond(
                    HttpStatusCode.Unauthorized,
                    createBadRequestError(FitnessManagerErrors.ERROR_REFRESH_TOKEN),
                )
                return@post
            }

            val accessToken = jwtHelper.generateAccessToken(session.userId)

            if (jwtHelper.isTokenExpired(refreshToken)) {
                val refreshToken = jwtHelper.generateRefreshToken(session.userId)
                sessionService.update(refreshToken, session.id)
                call.respond(
                    HttpStatusCode.OK,
                    RefreshTokenResponse(
                        accessToken = accessToken,
                        refreshToken = refreshToken,
                    ).toSuccess(RefreshTokenResponse.serializer()),
                )
                return@post
            }

            // если refreshToken не истек, то не генерируем его заново и не отправляем клиенту
            call.respond(
                HttpStatusCode.OK,
                RefreshTokenResponse(
                    accessToken = accessToken,
                    refreshToken = null,
                ).toSuccess(RefreshTokenResponse.serializer()),
            )
        }
    }
}

private sealed interface OtpVerification {
    class Verified(
        val response: LoginResponse,
    ) : OtpVerification

    class WrongCode(
        val exhausted: Boolean,
    ) : OtpVerification
}

private suspend inline fun <reified T : Any> RoutingCall.receiveOtpBody(): T {
    if (!request.contentType().match(ContentType.Application.Json)) invalidOtpBody()
    return try {
        receive<T>()
    } catch (_: ContentTransformationException) {
        invalidOtpBody()
    } catch (_: BadRequestException) {
        invalidOtpBody()
    }
}

private fun invalidOtpBody(): Nothing = fail(400, "ValidationError", "Проверьте формат запроса.")

private fun otpExpired(): Nothing = fail(400, "OTP_EXPIRED", "Этот код недействителен. Запросите новый код.")

private fun rateLimited(): Nothing = fail(429, "OTP_RATE_LIMIT", "Слишком много попыток. Повторите позже.")

private fun deliveryFailed(): Nothing = fail(503, "OTP_DELIVERY_FAILED", "Не удалось отправить письмо. Повторите позже.")
