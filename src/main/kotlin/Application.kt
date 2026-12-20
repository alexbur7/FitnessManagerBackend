package ru.alexbur.backend

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.UnauthorizedResponse
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.requestvalidation.RequestValidationException
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.plugins.statuspages.exception
import io.ktor.server.response.header
import io.ktor.server.response.respond
import relationships.configureRelationshipsRouting
import ru.alexbur.backend.auth.configureLoginRouting
import ru.alexbur.backend.auth.configureSecurity
import ru.alexbur.backend.auth.service.EmailOtpDelivery
import ru.alexbur.backend.auth.service.SessionService
import ru.alexbur.backend.auth.service.UserService
import ru.alexbur.backend.auth.service.createEmailOtpTable
import ru.alexbur.backend.auth.service.emailOtpFromEnvironment
import ru.alexbur.backend.base.errors.createBadRequestError
import ru.alexbur.backend.base.validators.setupValidators
import ru.alexbur.backend.db.getConnection
import ru.alexbur.backend.db.initConnectionPool
import ru.alexbur.backend.di.BaseModule
import ru.alexbur.backend.di.MappersModule
import ru.alexbur.backend.events.configureCalendarRouting
import ru.alexbur.backend.events.configureEventRouting
import ru.alexbur.backend.events.service.EventService
import ru.alexbur.backend.history_weight.configureHistoryWeightRouting
import ru.alexbur.backend.history_weight.configureProgressRouting
import ru.alexbur.backend.history_weight.service.HistoryWeightService
import ru.alexbur.backend.linking.configureInvitationsRouting
import ru.alexbur.backend.linking.configureLinkingRouting
import ru.alexbur.backend.linking.service.LinkingService
import ru.alexbur.backend.mobile.ApiFailure
import ru.alexbur.backend.mobile.createReceipts
import ru.alexbur.backend.plugins.configureMonitoring
import ru.alexbur.backend.plugins.configureSerialization
import ru.alexbur.backend.profile.configureProfileRouting
import ru.alexbur.backend.profile.service.ProfileService
import ru.alexbur.backend.relationships.service.RelationshipsService
import ru.alexbur.backend.training_purchases.configureTrainingPurchasesRouting
import training_purchases.service.TrainingPurchasesService

fun main(args: Array<String>) {
    embeddedServer(
        Netty,
        port = 8080,
        module = Application::module,
    ).start(wait = true)
}

fun Application.module() = configureApplication(emailOtpFromEnvironment())

internal fun Application.configureApplication(emailOtpDelivery: EmailOtpDelivery?) {
    install(StatusPages) {
        // Keep Ktor's Bearer challenge and provide the same error envelope as other protected routes.
        status(HttpStatusCode.Unauthorized) { status ->
            if (content is UnauthorizedResponse) {
                content.headers[HttpHeaders.WWWAuthenticate]?.let { call.response.header(HttpHeaders.WWWAuthenticate, it) }
                call.respond(status, createBadRequestError("UNAUTHORIZED", "Для доступа войдите в приложение заново."))
            }
        }
        exception<ApiFailure> { call, error ->
            call.respond(HttpStatusCode.fromValue(error.status), createBadRequestError(error.code, error.message))
        }
        exception<RequestValidationException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                createBadRequestError("ValidationError", cause.reasons.joinToString()),
            )
        }
    }

    initConnectionPool()

    val historyWeightMapper = MappersModule.provideHistoryWeightMapper()

    val userService = UserService(BaseModule.dispatcherProvider) { getConnection(embedded = false) }
    getConnection(embedded = false).use {
        it.createReceipts()
        it.createEmailOtpTable()
    }
    val relationshipsService = RelationshipsService(BaseModule.dispatcherProvider) { getConnection(embedded = false) }
    val linkingService = LinkingService(BaseModule.dispatcherProvider) { getConnection(embedded = false) }
    val eventService = EventService(BaseModule.dispatcherProvider) { getConnection(embedded = false) }
    val sessionService = SessionService(BaseModule.dispatcherProvider) { getConnection(embedded = false) }
    val historyWeightService = HistoryWeightService(BaseModule.dispatcherProvider) { getConnection(embedded = false) }
    val profileService = ProfileService(BaseModule.dispatcherProvider) { getConnection(embedded = false) }
    val trainingPurchasesService = TrainingPurchasesService(BaseModule.dispatcherProvider) { getConnection(embedded = false) }
    configureSerialization()
    configureSecurity()
    configureMonitoring()
    setupValidators()
    configureLoginRouting(BaseModule.provideJwtGenerator(this), emailOtpDelivery, sessionService)
    configureEventRouting(MappersModule.provideSportActivityMapper(), eventService)
    configureCalendarRouting()
    configureInvitationsRouting()
    configureProgressRouting()
    configureRelationshipsRouting(relationshipsService, profileService, eventService)
    configureLinkingRouting(linkingService, relationshipsService, userService, BaseModule.dispatcherProvider)
    configureHistoryWeightRouting(historyWeightService, relationshipsService, historyWeightMapper)
    configureProfileRouting()
    configureTrainingPurchasesRouting(trainingPurchasesService, relationshipsService, profileService)
}
