# Family Budget

Приложение для управления семейным бюджетом: Spring Boot REST API + React SPA,
PostgreSQL, Flyway, JWT-аутентификация. Android-клиент использует тот же API.

## Стек

| Слой | Технологии |
|---|---|
| Backend | Java 25, Spring Boot 4.1.1, Spring Data JDBC, Spring Security, Flyway, springdoc |
| Web | React 19, TypeScript, Vite, Mantine, TanStack Query, React Hook Form + Zod |
| БД | PostgreSQL 17 |
| Деплой | systemd + Nginx + нативный PostgreSQL (без Docker) |

## Структура

```text
bot/       # backend: домен, REST API /api/v1, раздача SPA
web/       # React SPA (Vite)
android/   # Android-клиент (отдельный Gradle-проект)
docs/      # планы, решения, OpenAPI
deploy/    # systemd, Nginx, скрипты установки и деплоя
```

SPA собирается в `web/dist` и упаковывается в `bootJar` (`static/`), поэтому
отдельный фронтенд-сервер не нужен. Nginx терминирует TLS и проксирует запросы
на `127.0.0.1:8080`.

## Локальный запуск

Требования: JDK 25, Node 24+, PostgreSQL 17 (или Docker только для БД).
Для сборки APK дополнительно нужны Android SDK и JDK 21 (см. ниже).

```bash
# БД (если нет локального PostgreSQL)
docker run -d --name family_budget_db \
  -e POSTGRES_DB=family_budget \
  -e POSTGRES_USER=usr \
  -e POSTGRES_PASSWORD=usr \
  -p 5432:5432 postgres:17

# переменные окружения
export DATASOURCE_URL=jdbc:postgresql://localhost:5432/family_budget
export DATASOURCE_USERNAME=usr
export DATASOURCE_PASSWORD=usr

# backend + собранная SPA на http://localhost:8080/
./gradlew :bot:bootRun
```

`bootRun`/`bootJar` сами собирают SPA через `npm run build`, если npm найден в
`PATH`. Пропустить сборку SPA: `-PskipWebBuild` (используется готовый `web/dist`).

Разработка SPA с hot-reload:

```bash
cd web
npm ci
npm run dev        # http://localhost:5173, /api проксируется на :8080
```

Полезные команды:

```bash
./gradlew :bot:test                 # backend-тесты (нужен Docker для Testcontainers)
cd web && npm test                  # Vitest
cd web && npm run lint && npm run typecheck
cd web && npm run test:e2e          # Playwright (нужны E2E_LOGIN/E2E_PASSWORD)
```

Документация API: `http://localhost:8080/swagger-ui.html`, контракт —
[`docs/openapi.json`](docs/openapi.json).

## Сборка артефакта

```bash
cd web
npm ci
npm run build
cd ..
./gradlew :bot:bootJar -PskipWebBuild -x test
# результат: bot/build/libs/app.jar
```

CI (GitHub Actions) собирает SPA, запускает тесты и публикует `app.jar` как
artifact: [`.github/workflows/ci.yml`](.github/workflows/ci.yml). Deploy берёт
именно этот артефакт — что протестировано, то и выкатывается.

CI запускается на пул-реквестах и на push в `master`. Push в `dev` CI не
запускает: ветка рабочая, проверки идут в PR, а на `master` — повторно, уже как
обязательное условие деплоя.

### Зависимости и кеш

Maven Central ограничивает частоту запросов и отвечает `HTTP 429` на общие
egress-IP, с которых ходят GitHub-раннеры. Из-за этого сборка падала на
`Could not resolve org.springframework.boot:spring-boot-buildpack-platform`.
Поэтому в `settings.gradle` (и в `android/settings.gradle.kts`) первым
репозиторием указано зеркало:

```text
https://maven-central.storage-download.googleapis.com/maven2
```

Это официальное зеркало Maven Central с идентичными артефактами (совпадают
SHA-1); `mavenCentral()` оставлен запасным путём. Проверено на холодном кеше:
все backend-зависимости скачиваются только с зеркала.

Джобы `android` и `build` **не должны** делить один ключ кеша Gradle: `android`
сохранял его первым, без Spring-зависимостей, и backend получал урезанный кеш,
после чего докачивал Spring из сети. В `.github/workflows/ci.yml` у каждой
джобы теперь свой `cache-dependency-path`, то есть свой ключ.

Дополнительно в `gradle.properties` включены ретраи на случай разовых сбоев
сети (`org.gradle.internal.repository.max.tentatives`).

## Android APK на сайте

`bootRun`/`bootJar` также собирают APK и кладут его в `app.jar` — он раздаётся
по адресу `/download/family-budget.apk`, а ссылка на скачивание находится в
шапке web-приложения. Подробные инструкции (требования, команды, подпись,
проверка, CI-секреты, частые проблемы): [docs/ANDROID_APK.md](docs/ANDROID_APK.md).

Для сборки APK нужны Android SDK и JDK 21 (AGP не поддерживает JDK 25):
`ANDROID_JAVA_HOME` или каталог `~/.jdks/*21*`. Если их нет или задан
`-PskipApkBuild`, шаг пропускается с предупреждением, а в jar попадает ранее
собранный APK (если он есть). Локальная проверка без keystore:
`-PapkBuildType=debug`.

Release по умолчанию использует `https://mishapp.ru/`; адрес можно
переопределить: `-PapiBaseUrl=https://host/` (обязателен завершающий слэш).

Подпись release задаётся переменными окружения (keystore в git не хранится):

| Переменная | Значение |
|---|---|
| `ANDROID_KEYSTORE_PATH` | путь к `.jks` |
| `ANDROID_KEYSTORE_PASSWORD` | пароль хранилища |
| `ANDROID_KEY_ALIAS` | alias ключа |
| `ANDROID_KEY_PASSWORD` | пароль ключа |

Без этих переменных `assembleRelease` создаёт неподписанный APK, и он **не**
попадает на сайт. Сгенерировать keystore один раз:

```bash
keytool -genkeypair -v -keystore family-budget-release.jks -alias family-budget \
  -keyalg RSA -keysize 2048 -validity 10000
```

В GitHub Actions те же значения хранятся в секретах: `ANDROID_KEYSTORE_BASE64`
(base64 от файла `.jks`), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`,
`ANDROID_KEY_PASSWORD`. Получить base64 в Windows PowerShell:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes('family-budget-release.jks')) | Set-Clipboard
```

## Деплой

Прод — `mishapp.ru`: Nginx (TLS) → Spring Boot под systemd → нативный
PostgreSQL. Docker на сервере не используется.

Полный runbook: [`deploy/README.md`](deploy/README.md). Кратко: локально

```bash
scp -C bot/build/libs/app.jar root@mishapp.ru:/tmp/family-budget-app.jar
ssh root@mishapp.ru "family-budget-deploy /tmp/family-budget-app.jar"
```

Скрипт деплоя хранит релизы, переключает симлинк, проверяет
`/actuator/health` и откатывается при ошибке.

Автодеплой — [`deploy.yml`](.github/workflows/deploy.yml): каждый зелёный прогон
CI на `master` выкатывает **тот же** собранный и проверенный `app.jar`
(артефакт CI), без пересборки. Ручной запуск workflow **Deploy** — запасной путь
для произвольной ветки/тега. Деплой идёт по SSH отдельным пользователем
`deploy` с правом `sudo` ровно на `family-budget-deploy` (настраивается
`deploy/install-server.sh`), секреты — `SSH_*` и `ANDROID_KEYSTORE_*`.

Если настраиваете деплой в другом проекте — накопленный опыт с граблями
(неявный `success()`, общий ключ кеша, 429, мусор в секретах) собран в
[`docs/DEPLOY_PLAYBOOK.md`](docs/DEPLOY_PLAYBOOK.md).

### Конфигурация

| Переменная | Описание | По умолчанию |
|---|---|---|
| `DATASOURCE_URL` | JDBC URL | `jdbc:postgresql://localhost:5432/family_budget_v3` |
| `DATASOURCE_USERNAME` | Пользователь БД | — |
| `DATASOURCE_PASSWORD` | Пароль БД | — |
| `JWT_SECRET` | Секрет подписи JWT, **обязателен в проде** | dev-значение |
| `CORS_ALLOWED_ORIGINS` | Разрешённые origin для `/api/**` | `http://localhost:5173` |

`server.forward-headers-strategy=framework` включён, чтобы за Nginx корректно
работали `X-Forwarded-Proto` и флаг `Secure` у refresh-cookie.

## Docker (опционально)

`Dockerfile` и `docker/docker-compose.yml` оставлены для локального запуска или
альтернативного хостинга:

```bash
docker compose -f docker/docker-compose.yml up -d --build
```

Для прода этот путь больше не используется — сборка на слабом сервере не
запускается, а нативный запуск экономит ~135 МБ RAM.
