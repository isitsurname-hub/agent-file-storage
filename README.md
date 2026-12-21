# Личное файловое хранилище

Владелец управляет файлами в браузере и открывает агенту доступ по REST API к выбранной папке на ограниченное время. Доступ можно отозвать. Сервер работает локально по HTTPS.

## Установка

Используйте Linux x86-64 или Ubuntu в WSL 2 с Docker Engine и Docker Compose v2 либо новее. Работайте в файловой системе Linux. Нужны Bash, Git, OpenSSL, unzip, JDK 25, Node.js 24.24.0 и npm 12.2.3. Установите их, запустите Docker и убедитесь, что доступны команды docker compose version, docker info, javac -version, node -v и npm -v. Освободите порт 8443.

Выполните в Bash с доступом к приватному репозиторию. Maven загрузится автоматически. Сначала соберите интерфейс, чтобы он вошёл в серверный JAR.

~~~bash
git clone https://github.com/isitsurname-hub/agent-file-storage.git
cd agent-file-storage
(cd frontend && npm ci && npm run build) &&
(cd backend && ./mvnw clean package)
~~~

## Настройка при первой установке

Из корня проекта выполните блок один раз. Он создаст отдельный проект Compose, пароли и локальный самоподписанный сертификат на год. Сохраните .env и secrets в защищённом месте. Приложение читает сертификат от UID 10001.

~~~bash
(
  set -eu
  umask 077
  test ! -e .env && test ! -e secrets || exit 1
  mkdir -p secrets/tls
  echo "COMPOSE_PROJECT_NAME=storage$(openssl rand -hex 8)" >.env
  for k in POSTGRES_PASSWORD MIGRATOR_PASSWORD DB_PASSWORD TLS_PASSWORD; do
    echo "$k=$(openssl rand -hex 32)" >>.env
  done
  set -a
  source .env
  set +a
  openssl req -x509 -newkey rsa:2048 -nodes -days 365 -subj /CN=localhost \
    -addext subjectAltName=DNS:localhost -keyout secrets/server.key -out secrets/tls/local.cer
  openssl pkcs12 -export -in secrets/tls/local.cer -inkey secrets/server.key \
    -out secrets/tls/local.p12 -passout env:TLS_PASSWORD
  openssl x509 -in secrets/tls/local.cer -noout -fingerprint -sha256
  sudo chown -R 10001:10001 secrets/tls
)
~~~

## Запуск

~~~bash
docker compose up -d --build --wait
docker compose ps -a
~~~

Дождитесь состояния healthy у db и app. Сервис migrate применяет схему и штатно завершается с кодом 0. При ошибке проверьте `docker compose logs migrate app`.

Откройте [https://localhost:8443](https://localhost:8443). При предупреждении браузера сверьте отпечаток SHA-256 с выведенным при установке и разрешите этот сертификат только для localhost. Зарегистрируйтесь, войдите, создайте папку и загрузите файл.

В разделе «Доступ агентов» выберите папку, права и срок. Скопируйте токен до закрытия окна. Агенту нужны доверенный сертификат local.cer, [описание API](api/openapi.yaml) и заголовок `Authorization: Bearer <токен>`. Начальная операция — `GET /api/agent/root`. Отозвать токен можно в том же разделе.

Для остановки используйте `docker compose down`, для повторного запуска — `docker compose up -d --wait` из того же каталога. Сохраняйте .env, сертификат и оба тома pgdata и files вместе. Параметр down -v удаляет данные.
