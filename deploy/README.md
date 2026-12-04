# Деплой без Docker

Целевая схема на сервере `mishapp.ru` (1 vCPU, 1 ГБ RAM):

```text
GitHub Actions (после зелёного CI на master) / локальная сборка
  └─ app.jar (~30 МБ)
       └─ scp → /tmp/family-budget-app-<run>.jar
            └─ sudo family-budget-deploy: релиз + симлинк + systemd + health-check
Nginx (443, TLS) → 127.0.0.1:8080 (Spring Boot: SPA + /api)
PostgreSQL 17 (127.0.0.1:5432)
```

Docker в проде больше не используется. `Dockerfile` остаётся в репозитории как
альтернативный способ локального запуска.

## 1. Первичная настройка сервера

```bash
scp -r deploy root@mishapp.ru:/root/family-budget-deploy
ssh root@mishapp.ru 'bash /root/family-budget-deploy/install-server.sh'
```

Скрипт ставит Java 25 (Temurin JRE), PostgreSQL 17 (PGDG), настраивает swap 2 ГБ,
systemd-юнит, Nginx, UFW и `/usr/local/bin/family-budget-deploy`.

Затем создайте пользователя и БД (пароль придумайте свой):

```bash
sudo -u postgres psql <<'SQL'
CREATE ROLE family_budget LOGIN PASSWORD 'ЗАМЕНИТЕ_ПАРОЛЬ';
CREATE DATABASE family_budget OWNER family_budget;
SQL
```

Заполните `/etc/family-budget/env` (шаблон — `deploy/env.example`):

```bash
install -m 600 /dev/null /etc/family-budget/env
nano /etc/family-budget/env
# DATASOURCE_PASSWORD=...
# JWT_SECRET=$(openssl rand -base64 48)
```

Проверьте, что секрет JWT не остался dev-значением из `application.yml`.

## 2. Перенос данных из Docker

Старый контейнер использует том `docker_db_data` (compose-проект называется
`docker`). **Не выполняйте `docker compose down -v`** — это удалит том.

```bash
# дамп
docker exec family_budget_db pg_dump -U budget_user -Fc family_budget \
  > /root/family_budget_$(date +%F).dump

# восстановление в нативный PostgreSQL
sudo -u postgres pg_restore -d family_budget --no-owner --no-acl --role=family_budget \
  /root/family_budget_2026-11-21.dump

# проверка
sudo -u postgres psql -d family_budget -c '\dt'
sudo -u postgres psql -d family_budget -c \
  'select version, success from flyway_schema_history order by installed_rank;'
```

Проверьте, что количество строк в ключевых таблицах совпадает. После проверки
остановите контейнеры, но **не удаляйте том** ещё 1–2 недели:

```bash
docker compose -f /root/family_budget/docker/docker-compose.yml down   # без -v
```

## 3. Первый деплой

### Вариант A. GitHub Actions (автодеплой)

Автодеплой устроен так:

```text
push в master
  └─ CI: Android (тесты + подписанный APK) → SPA (lint/typecheck/tests/build)
       → backend: тесты + bootJar → проверка содержимого jar
       └─ если CI зелёный ──> Deploy (workflow_run):
            скачивает ровно тот app.jar, что проверил CI
            └─ scp на сервер → family-budget-deploy → health-check → проверка
               домена и /download/family-budget.apk снаружи
```

- Деплой запускается **только после успешного CI на `master`**. Красный CI прод
  не трогает, деплоится тот же артефакт, который прошёл тесты (без пересборки).
- CI на `master` — не формальность, а часть цепочки деплоя: `workflow_run` ждёт
  именно прогон CI на `master`. Если убрать этот триггер, автодеплой перестанет
  запускаться вовсе.
- Пуш в `dev` CI **не** запускает — проверки идут в пул-реквесте. То есть код
  проверяется в PR, а на `master` повторно, уже как ворота перед выкатом.
- Ручной запуск (**Deploy → Run workflow**) остался как аварийная кнопка: можно
  указать любую ветку/тег/SHA, тогда jar собирается заново.
- `concurrency: production` не даёт двум деплоям идти одновременно; новый ждёт
  завершения текущего.

В настройках репозитория добавьте секреты:

| Секрет | Значение |
|---|---|
| `SSH_HOST` | `mishapp.ru` |
| `SSH_USER` | `deploy` — отдельный пользователь только для деплоя |
| `SSH_PORT` | `22` (можно не задавать) |
| `SSH_PRIVATE_KEY` | приватный ключ **без пароля**; публичная часть лежит в `/home/deploy/.ssh/authorized_keys` |
| `SSH_KNOWN_HOSTS` | необязательно: вывод `ssh-keyscan -p 22 mishapp.ru`; если не задан — ключ хоста снимается при деплое |
| `ANDROID_KEYSTORE_BASE64` | `base64 -w0 family-budget-release.jks` |
| `ANDROID_KEYSTORE_PASSWORD` | пароль хранилища |
| `ANDROID_KEY_ALIAS` | alias ключа |
| `ANDROID_KEY_PASSWORD` | пароль ключа |

Android-секреты обязательны: CI собирает подписанный release APK, а Deploy
отказывается выкатывать jar без `static/download/family-budget.apk` — чтобы на
сайте не оказалось битой ссылки.

Необязательная переменная репозитория `PUBLIC_URL` (Settings → Variables) —
адрес для проверки после деплоя, по умолчанию `https://mishapp.ru`.

#### Права на сервере: отдельный пользователь `deploy`

CI **не** использует личный ключ администратора. Деплой ходит по SSH
пользователем `deploy`, у которого нет ни оболочки для интерактивной работы с
правами root, ни широкого sudo — только одна команда:

```text
/etc/sudoers.d/family-budget-deploy
deploy ALL=(root) NOPASSWD: /usr/local/bin/family-budget-deploy
```

Ключ в `authorized_keys` записан с префиксом `restrict` (без PTY, агента и
port-forwarding) — для `scp` + одной команды этого достаточно.

Создать всё это на сервере:

```bash
# 1. сгенерировать ключ (один раз, локально, без пароля)
ssh-keygen -t ed25519 -f ~/.ssh/family-budget-deploy -N '' \
  -C 'github-actions-deploy@family_budget'

# 2. создать пользователя, положить ключ и sudoers-правило
scp ~/.ssh/family-budget-deploy.pub root@mishapp.ru:/root/deploy-key.pub
ssh root@mishapp.ru \
  'DEPLOY_PUBKEY_FILE=/root/deploy-key.pub bash /root/family_budget-deploy/install-server.sh'

# 3. проверить
ssh -i ~/.ssh/family-budget-deploy deploy@mishapp.ru 'id -un && sudo -n -l'
```

Приватный ключ (`~/.ssh/family-budget-deploy`) идёт в секрет
`SSH_PRIVATE_KEY`. Он не даёт доступа ни к чему, кроме деплоя: `sudo` ограничен
одним скриптом, `restrict` отключает PTY, агент и проброс портов. Вход по паролю
в системе включён глобально (`PasswordAuthentication yes`), но у `deploy` пароль
не задан, поэтому войти по нему нельзя; логин возможен только по этому ключу.

Ротация ключа: удалить старую строку из `/home/deploy/.ssh/authorized_keys`,
запустить `install-server.sh` с новым `DEPLOY_PUBKEY_FILE`, обновить секрет.
Личный ключ администратора при этом не меняется.

### Вариант B. Локально (Windows, с APK)

Проверено 2026-11-24. Нужны JDK 25 (`~/.jdks/axiomjdk-25*`), JDK 21
(`~/.jdks/openjdk-21*`) и Android SDK (`ANDROID_HOME`). Пути подставьте свои.

```powershell
# из корня проекта, Windows PowerShell
$env:JAVA_HOME='C:\Users\<user>\.jdks\axiomjdk-25.0.2'
$env:ANDROID_JAVA_HOME='C:\Users\<user>\.jdks\openjdk-21.0.2'
$env:ANDROID_KEYSTORE_PATH='C:\Users\<user>\keys\family-budget-release.jks'
$env:ANDROID_KEYSTORE_PASSWORD='<пароль>'
$env:ANDROID_KEY_ALIAS='family-budget'
$env:ANDROID_KEY_PASSWORD='<пароль>'

cd web; npm ci; npm run build; cd ..
.\gradlew.bat :bot:bootJar -PskipWebBuild -x test --console=plain

scp -C bot\build\libs\app.jar root@mishapp.ru:/tmp/family-budget-app.jar
ssh root@mishapp.ru "family-budget-deploy /tmp/family-budget-app.jar"
```

Обязательно проверьте, что APK попал в jar: если при сборке не нашёлся
keystore, задача не падает, а оставляет jar без подписанного APK — тогда
`/download/family-budget.apk` отдаёт 404. (CI и Deploy такой jar не пропустят:
у них есть проверка содержимого.)

```powershell
& "$env:JAVA_HOME\bin\jar.exe" tf bot\build\libs\app.jar | Select-String 'download/'
# ожидаемо: BOOT-INF/classes/static/download/family-budget.apk
```

Первая сборка Android-модуля на чистой машине занимает ~9 минут (Gradle 9.6
для `android/`, скачивание зависимостей); последующие — секунды.

Скрипт `family-budget-deploy`:
1. кладёт jar в `/opt/family-budget/releases/<дата>/`;
2. переключает симлинк `current`;
3. перезапускает `family-budget.service`;
4. ждёт `http://127.0.0.1:8080/actuator/health` = `UP`;
5. при неудаче возвращает предыдущий релиз и перезапускает его;
6. удаляет старые релизы, оставляя 5.

Локальная сборка jar по умолчанию тоже собирает APK: нужны Android SDK и
JDK 21, а для подписи — переменные `ANDROID_KEYSTORE_PATH`,
`ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`.
Если APK не нужен, добавьте `-PskipApkBuild`. На сервере Android SDK не
требуется: APK уже лежит внутри `app.jar` и раздаётся по
`/download/family-budget.apk`.

## 4. Проверка и откат

```bash
systemctl status family-budget
journalctl -u family-budget -f
curl -s http://127.0.0.1:8080/actuator/health
curl -sI https://mishapp.ru/download/family-budget.apk | head -1
ls -1dt /opt/family-budget/releases/*
readlink -f /opt/family-budget/current
```

Прогоны деплоя — в GitHub: **Actions → Deploy**. Каждый запуск проверяет
снаружи, что `https://mishapp.ru/` и `/download/family-budget.apk` отвечают 200;
если домен не поднялся, job падает (на сервере при этом сработал откат).

Ручной откат:

```bash
ln -sfn /opt/family-budget/releases/<предыдущий> /opt/family-budget/current
systemctl restart family-budget
```

## 5. Бэкапы БД

Ежедневный дамп в `/var/backups/family_budget` с ротацией 14 дней:

```bash
install -d -m 700 /var/backups/family_budget
cat >/etc/cron.daily/family-budget-backup <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
dir=/var/backups/family_budget
sudo -u postgres pg_dump -Fc family_budget > "$dir/family_budget_$(date +%F).dump"
find "$dir" -type f -name '*.dump' -mtime +14 -delete
EOF
chmod 755 /etc/cron.daily/family-budget-backup
```

Docker volume — не бэкап. Раз в неделю копируйте дамп с сервера:

```bash
scp root@mishapp.ru:/var/backups/family_budget/family_budget_$(date +%F).dump .
```

## 6. Уборка Docker

После 1–2 недель стабильной работы:

```bash
docker system df
docker system prune -a        # образы и build cache
rm -f /root/family_budget.tar
```

Том `docker_db_data` удаляйте только после того, как убедитесь в бэкапе:

```bash
docker volume rm docker_db_data
```

## 7. Полезное

- Логи приложения — только в `journalctl` (stdout). Ограничение journald:
  `/etc/systemd/journald.conf` → `SystemMaxUse=200M`.
- Nginx: `nginx -t && systemctl reload nginx`.
- Конфиг Nginx лежит в `deploy/nginx-family_budget.conf`, при изменении скопируйте
  его в `/etc/nginx/sites-available/family_budget`.
- Java обновляется через `apt` (репозиторий Adoptium), PostgreSQL — через PGDG.
- `unattended-upgrades` на сервере уже включён.
