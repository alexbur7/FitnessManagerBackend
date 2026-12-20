# Fitness Manager — бэкенд

Инструкции действуют для всего репозитория. Здесь один серверный модуль Kotlin/JVM с Ktor Netty, kotlinx.serialization и PostgreSQL через JDBC и HikariCP. Версии библиотек и плагинов смотри в `gradle/libs.versions.toml`, зависимости и точку входа Gradle — в `build.gradle.kts`.

## Запуск и проверка

Выполняй команды из корня через Gradle Wrapper. Версия Gradle закреплена в `gradle/wrapper/gradle-wrapper.properties`. В проекте не задан JVM toolchain. Для локальной работы начни с JDK 21.

| Команда | Что проверяет или запускает |
| --- | --- |
| `./gradlew compileKotlin compileTestKotlin` | Компиляция сервера и тестов без подключения к БД |
| `./gradlew test` | Тесты из `src/test/kotlin` |
| `./gradlew build` | Полная сборка, включая тесты |
| `./gradlew run` | Netty через `EngineMain`, по умолчанию порт 8080 |

При первом запуске Wrapper загружает Gradle и проверяет SHA-256 архива. Если зависимости уже в кэше, при сбоях сети можно выполнить `./gradlew build --offline`. Сам Wrapper должен быть установлен в кэше до запуска без сети.

Перед `run` проверь, куда указывает конфигурация. При запуске `Application.module()` сразу открывает пул и создаёт отсутствующие таблицы. HikariCP выбирает драйвер по JDBC URL. Сервер работает с PostgreSQL.

Конфигурация находится в отслеживаемом Git файле `src/main/resources/application.yaml`. Для запуска нужны `postgres.url`, `postgres.user`, `postgres.password` и `jwt.secret`, `jwt.issuer`, `jwt.audience`, `jwt.realm`. Сохраняй локальные правки пользователя. Не переноси секреты, OTP и токены в логи, примеры, ответы или коммиты.

`ApplicationTest` запускает модуль через `testApplication` с отдельной конфигурацией `MapApplicationConfig` и H2 в памяти. Тест проверяет валидацию запроса входа по e-mail и отказ в доступе без JWT. Для `test` и `build` внешняя БД не нужна. Интеграционные тесты PostgreSQL запускаются при заданном `FM_TEST_JDBC` без параметров в URL. Передай также `FM_TEST_USER` и `FM_TEST_PASSWORD` для отдельной тестовой БД. Каждый тест создаёт и удаляет собственную схему. Без переменных эти тесты пропускаются. Для изменяемых маршрутов проверяй статус, JSON, ошибочный ввод и доступ к чужим данным.

## Где менять код

Все пути ниже даны относительно `src/main/kotlin`. Начни с `Application.kt`. В `Application.module()` вручную создаются сервисы, подключаются плагины, валидаторы и функции `configure…Routing`. В `di/BaseModule.kt` находятся JSON, диспетчеры и фабрика JWT, в `di/MappersModule.kt` — фабрики мапперов.

| Каталог | Действующие маршруты и особенности |
| --- | --- |
| `auth` | `POST /login/get-otp`, `/login/send-otp`, `/login/refresh`. Пользователи, запросы на одноразовые коды и сессии хранятся в `USERS`, `EMAIL_OTP` и `SESSIONS`. SMTP настраивается переменными окружения из [контракта входа](docs/api-requirements.md#login). |
| `profile` | `GET /me`, `PATCH /me`, прежний `PUT /profile/type` по `is_trainer`. Первая запись создаёт профиль. До заполнения роль и дата рождения могут быть null. |
| `linking` | `GET /relationships/invitations/current`, `POST /relationships/invitations`, `POST /relationships/invitations/preview`, `POST /relationships/trainers`. Код тренера действует семь календарных дней. В прежних `POST /linking/generate-code` и `POST /linking/bind` адресный код действует 24 часа. |
| `relationships` | Списки и карточки по `GET /relationships/clients` и `GET /relationships/trainers` с необязательным сегментом `/{relationships_id}`. Старый `GET /relationships/coaches` оставлен для совместимости. |
| `events` | `POST /calendar/appointments`, `POST /calendar/appointments/create` и `GET /relationships/{clients или trainers}/{relationships_id}/trainings?date=YYYY-MM-DD`. Прежние `POST /event/create`, `POST /event/get-by-time`, `GET`, `PUT` и `DELETE` по `/event/{id}` сохранены. |
| `training_purchases` | `POST /training-purchases/create` и `GET /training-purchases/{relationshipsId}`. Оба обработчика проверяют роль тренера. |
| `history_weight` | Клиент использует `GET /progress` и `PUT /progress/weight/{date}` в десятых долях килограмма. В БД и на тренерских `GET /history-weight/{clientId}`, `PUT` и `DELETE` по `/history-weight/{id}` вес в граммах. |

Мобильные контракты и порядок миграции описаны в `docs/api-requirements.md`. В защищённых мобильных маршрутах `call.mobile` проверяет роль, выполняет транзакцию и оборачивает результат в `data`. Используй `fail` для ошибок, `relationshipMissing` для недоступной связи (HTTP 400). При выпуске приглашения, подключении и создании тренировок обязателен `Idempotency-Key`.

Сверяй API с `*Routing.kt` и моделями. `README.md` создан генератором Ktor, а `docs/index.html` — статическая документация. Swagger и OpenAPI есть в зависимостях, но маршруты для них в модуле не подключены.

## Как изменить API

1. Найди обработчик в каталоге функции. Проверь объявление `package` перед импортом. Большинство классов используют `ru.alexbur.backend`, у части файлов пакеты начинаются с `relationships`, `training_purchases` или `base.serializers`.
2. Описывай запросы и ответы в `models/` через `@Serializable` и `@SerialName`. Сохраняй имена полей и типы клиентского контракта. `BaseModule.json` игнорирует неизвестные поля и опускает явные `null`. Для SQL Timestamp используется `TimestampSerializer` с форматом `yyyy-MM-dd HH:mm:ss` без смещения часового пояса.
3. Проверки формата тела добавляй в `base/validators/Validators.kt`. В `Application.kt` плагин `StatusPages` преобразует `RequestValidationException` в HTTP 400 с кодом `ValidationError`. Права и бизнес-условия проверяй до записи в БД.
4. Для защищённых маршрутов используй `authenticate("auth-jwt")` и `call.getUserId() ?: return@post` с меткой текущего обработчика. ID берётся из JWT `user_id`. При обновлении токена учитывай привязку сессии к паре `user_id` и `User-Agent`.
5. Возвращай данные через `dto.toSuccess(Dto.serializer())` в виде `{"data": ...}`. Некоторые операции возвращают только HTTP 200. Для ошибок используй `FitnessManagerErrors` и `createBadRequestError` из `base/errors/` с формой `{"error":{"code":"…","message":"…"}}`. HTTP-статус задаёт обработчик. После отправки ошибки заверши его.
6. SQL и модели хранения держи в `service/`. Многие сервисы объявлены в файлах `*Scheme.kt`. При добавлении новой функции подключи сервис и маршруты в `Application.module()`.

## Связи и учёт тренировок

- Различай ID пользователя и ID строки `RELATIONSHIPS`, связывающей `coach_id` и `client_id`. В SQL тренировки используют `relationship_id`, покупки — `relationships_id`. В мобильном API `relationships_id` имеет вид `rel-42`, ID аккаунта — `person-42`. История веса привязана к `client_id`.
- Роль профиля (`COACH = 1`, `CLIENT = 0`) и доступ к конкретной записи проверяются отдельно. В `RelationshipsService` есть `hasRelationship` для пары пользователей, `isCoachOfRelationship` для тренера и `isParticipantOfRelationship` для любого участника. Все три исключают связи с `is_deleted = TRUE`.
- В мобильном календаре время хранится как `TIMESTAMPTZ`. Проверки пересечений в `CalendarService.save` общие для календаря и старых POST/PUT. Блокируй обоих пользователей в порядке ID, проверяй занятость по всем активным связям. При переносе проверяй исходную и целевую связь и исключай саму запись из поиска пересечений.
- `RelationshipQuery.kt` и прежний `EventService.getRemainingCountsByRelationshipIds` вычитают из суммы `TRAINING_PURCHASES.event_counts` число всех неотменённых тренировок, включая будущие. При изменениях расчёта проверяй оба списка в `RelationshipsRouting.kt`. Загружай данные сразу для набора ID, чтобы избежать запроса на каждую строку.
- Списки клиентов, тренеров и история веса принимают `limit` и `offset`. Значения по умолчанию заданы в `base/utils/Constants.kt` (20 и 0).

## Работа с PostgreSQL

- Выполняй блокирующие запросы в `withContext(dispatcherProvider.io())`. Получай соединение через переданную сервису функцию, используй параметры `PreparedStatement` и закрывай ресурсы через `use`.
- Для атомарных изменений передавай один `Connection` всем операциям. Помощник `Application.transaction` в `base/sql/OneTransaction.kt` управляет commit и rollback. Вызов сервиса, который сам открывает соединение, выполняется вне этой транзакции.
- Сервисы создают таблицы через `CREATE TABLE IF NOT EXISTS` в блоках `init`. Существующие базы обновляются вручную через `db/migrations/` до запуска новой версии. При изменении схемы обнови DDL для новой установки и подготовь отдельный SQL для обновления существующей БД с сохранением данных.
