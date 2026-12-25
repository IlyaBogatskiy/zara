# 👗 Zara Size Tracker Bot

**[🇷🇺 Русский](#-русский) · [🇬🇧 English](#-english) · [🇲🇪 Crnogorski](#-crnogorski) · [🇷🇸 Srpski](#-srpski)**

Telegram-бот, который следит за наличием размеров на сайте Zara и присылает уведомление, как только нужный размер появляется в продаже.

---

## 🇷🇺 Русский

### Что умеет бот

- 📦 **Карточка товара по ссылке** — пришлите ссылку на товар Zara и получите его название, цену и все размеры: 🟢 в наличии, 🔴 нет в наличии, 🟡 скоро в продаже (Zara пометила размер как `back_soon`/`coming_soon`).
- 📌 **Подписка на любые размеры** — выберите кнопками один или несколько размеров: отсутствующие (🔴/🟡) бот ждёт, у имеющихся (🟢) следит за ценой и за тем, не закончились ли они.
- 🛍 **Отслеживание товара целиком** — если Zara вообще не показывает размеры (страница «VIEW SIMILAR»), бот следит за появлением товара в принципе. Когда товар вернётся, а часть размеров всё ещё будет отсутствовать — предложит кнопкой продолжить следить именно за ними.
- 🔔 **Уведомления в обе стороны** — бот пишет, когда размер появился и когда снова закончился (а у отслеживаемых в наличии — и когда изменилась цена). Под каждым уведомлением кнопки: продолжать следить или нет; сам бот подписку не снимает.
- 🗂 **Меню подписок** — список всех отслеживаемых товаров, отписка от отдельного размера или от товара целиком.
- 💾 **Переживает рестарты** — подписки и последнее известное состояние размеров хранятся в PostgreSQL: после падения или перезапуска мониторинг продолжается ровно с того же места, без потерь и дублей уведомлений.

### Как это работает внутри

Проверка наличия идёт через **быстрый JSON-эндпоинт самой Zara** (~0.5 с на товар); при любой проблеме бот автоматически откатывается на **Selenium + Chrome** — медленнее, но максимально похоже на живого пользователя. Если Akamai блокирует API (403 или страница-проверка), бот сразу уходит в Selenium без повторного запроса, а после двух блоков подряд на две минуты перестаёт обращаться к API. Selenium сначала берёт данные о товаре, встроенные в страницу (тот же формат, что у API), а CSS-селекторы использует только как запасной вариант. Раз в 6 часов «канарейка» сверяет CSS-селекторы с API, а когда API заблокирован — с данными, встроенными в ту же страницу, и шлёт алерт оператору, если селекторы сломались. ℹ️ С декабря 2026 Akamai пускает к старому эндпоинту `products-details` только браузер со своими cookies, поэтому быстрый путь читает JSON самой страницы товара (`<страница>?v1=<цвет>&ajax=true`, ~0,3–0,5 с) для цвета из ссылки. Если закроют и его, проверки продолжатся через Selenium (~2–3 с на товар). Технические алерты различают причину сбоя: нет связи с Zara (сеть, VPN/прокси), отказ Akamai, закрытый перед распродажей магазин Zara или сломанные селекторы. Один товар проверяется один раз за цикл, сколько бы чатов на него ни подписалось.

### Быстрый старт

**Вариант 1 — Docker (всё включено, ничего ставить не нужно):**

```bash
cp .env.example .env        # вписать ZARA_REGULAR_BOT_TOKEN
docker compose up -d --build
```

Поднимутся PostgreSQL, Chrome (контейнер `selenium/standalone-chrome`) и бот. Swagger — `http://localhost:8100/swagger-ui.html`, живой браузер при отладке — `http://localhost:7900` (noVNC).

**Вариант 2 — локально.** Требования: **JDK 25**, **PostgreSQL**, **Google Chrome** (для Selenium-фоллбека).

```bash
# 1. База данных
createdb zara_bot

# 2. Переменные окружения (значения по умолчанию — в application.yaml)
export ZARA_REGULAR_BOT_TOKEN=<токен от @BotFather>
export DB_URL=jdbc:postgresql://localhost:5432/zara_bot
export DB_USERNAME=zara
export DB_PASSWORD=zara_pass
export ZARA_ADMIN_BOT_TOKEN=<токен отдельного админского бота>   # опционально
export ZARA_ADMIN_CHAT_ID=<ваш chatId: админский бот отвечает только ему>   # опционально; один раз нажмите /start в админском боте

# 3. Запуск
./mvnw spring-boot:run
```

Схема БД создаётся автоматически (`ddl-auto: update`); при первом старте на новой схеме данные из легаси-таблиц мигрируются сами.

### Состав compose-стека

`docker-compose.yaml` поднимает три сервиса (`docker compose up -d --build`):

| Сервис | Образ | Назначение | Порты (только `127.0.0.1`) |
|---|---|---|---|
| `postgres` | `postgres:17-alpine` | подписки и факты о товарах — источник истины | `5433` → 5432 (для psql/IDE) |
| `selenium` | `selenium/standalone-chrome:4.55.0` | Chrome (по умолчанию headless) для Selenium-фоллбека; сам образ бота браузера не содержит и ходит сюда через `RemoteWebDriver` | `4444` (Grid-консоль), `7900` (noVNC — смотреть живой браузер) |
| `bot` | сборка из `Dockerfile` | Spring Boot приложение | `8100` (операторский API + Swagger) |

Детали:

- **Все порты привязаны к `127.0.0.1`** — наружу ничего не торчит (операторский API без аутентификации, noVNC без пароля). Postgres проброшен на host-порт **5433**, потому что 5432 часто занят локальной базой.
- **Зависимости по health-check**: `bot` стартует только после того, как `postgres` и `selenium` стали `healthy` (`depends_on … condition: service_healthy`).
- **Связь внутри сети**: бот ходит в БД по `jdbc:postgresql://postgres:5432/zara_bot`, а в Selenium — по `ZARA_DRIVER_REMOTE_URL=http://selenium:4444` (имена сервисов как хосты).
- **Тома (named volumes)**: `pgdata` — данные Postgres (переживают `docker compose down`, теряются только с `-v`); `dumps` — HTML+скриншоты при ошибках парсинга. Чтобы вытащить дампы на хост: `docker compose cp bot:/app/dumps ./dumps` (или заменить том на bind-mount `./dumps:/app/dumps`).
- **Лимиты памяти**: postgres 512m, selenium 2g (+ `shm_size: 2g`, иначе Chrome падает на дефолтных 64 МБ `/dev/shm`), bot 768m.
- **Переменные из `.env`**: обязательная `ZARA_REGULAR_BOT_TOKEN` (пользовательский бот); опциональные `POSTGRES_USER`/`POSTGRES_PASSWORD` (по умолчанию `zara`/`zara_pass`), `ZARA_ADMIN_BOT_TOKEN` и `ZARA_ADMIN_CHAT_ID` — отдельный админский бот с консолью и техническими алертами (без них алерты только в логе), `ZARA_DRIVER_HEADLESS=false` — видимый Chrome на Xvfb контейнера `selenium` (смотреть через noVNC :7900), если headless получает 403.

### Конфигурация (`zara.*` в application.yaml)

| Свойство | По умолчанию | Описание |
|---|---|---|
| `zara.monitor.period-ms` | `30000` | период цикла мониторинга |
| `zara.api.enabled` | `true` | быстрый JSON-путь; `false` — всё через Selenium |
| `zara.driver.wait-seconds` | `15` | таймаут ожиданий Selenium |
| `zara.driver.headless` | `true` | `false` — Chrome с окном (нужен дисплей, в Docker есть Xvfb); `ZARA_DRIVER_HEADLESS` |
| `zara.canary.enabled` | `true` | периодическая сверка CSS-селекторов Selenium с JSON API (если API заблокирован — со встроенными данными страницы) |
| `zara.admin-chat-id` | `0` | chatId оператора — единственный чат, который обслуживает админский бот (0 — админ-бот выключен, алерты только в логе) |
| `zara.user-agent` | Chrome 124 | общий User-Agent для обоих путей |

### Операторский API

Swagger UI: `http://localhost:8100/swagger-ui.html` — живая проверка наличия, подписки, **ручной запуск цикла мониторинга и канарейки**, метрики кэша. ⚠️ Без аутентификации — только для localhost.

### Тесты

```bash
# без внешних зависимостей (H2 + моки) + живой Zara API (нужна сеть)
./mvnw test -Dtest=SubscriptionServiceIntegrationTest,MonitoringSchedulerTest,ZaraTelegramListenerTest,ZaraApiClientTest
```

Подробности архитектуры: [`docs/CACHE_REDESIGN.md`](docs/CACHE_REDESIGN.md), бэклог: [`docs/IMPROVEMENTS.md`](docs/IMPROVEMENTS.md).

---

## 🇬🇧 English

### What the bot does

- 📦 **Product card by link** — send a Zara product link and get its name, price and every size: 🟢 in stock, 🔴 out of stock, 🟡 coming soon (Zara marks the size `back_soon`/`coming_soon`).
- 📌 **Subscribe to any size** — pick one or more sizes with inline buttons: missing ones (🔴/🟡) the bot waits for, available ones (🟢) it watches for price changes and sell-outs.
- 🛍 **Whole-product tracking** — when Zara hides the size list entirely (the "VIEW SIMILAR" page), the bot watches for the product to come back at all. Once it returns with some sizes still missing, a button offers to keep watching exactly those.
- 🔔 **Notifications both ways** — the bot tells you when a size appears and when it sells out again (and, for sizes you watch in stock, when the price moves). Each alert has buttons to keep watching or stop; the bot never unsubscribes on its own.
- 🗂 **Subscriptions menu** — list every tracked product, unsubscribe from a single size or the whole product.
- 💾 **Survives restarts** — subscriptions and the last known size availability live in PostgreSQL: after a crash or redeploy, monitoring resumes exactly where it left off, with no lost or duplicate notifications.

### How it works inside

Availability checks go through **Zara's own JSON endpoint** (~0.5 s per product); on any failure the bot silently falls back to **Selenium + Chrome** — slower, but as close to a real user as it gets. When Akamai blocks the API (403 or a challenge page) the bot goes straight to Selenium without a retry, and after two blocks in a row it stops calling the API for two minutes. Selenium first reads the product data embedded in the page (the same format as the API) and uses the CSS selectors only as a fallback. Every 6 hours a "canary" cross-checks the CSS selectors against the API — or, while the API is blocked, against the data embedded in the same page — and alerts the operator if they broke. ℹ️ Since December 2026 Akamai lets only a browser holding its cookies reach the old `products-details` endpoint, so the fast path reads the product page's own JSON (`<page>?v1=<color>&ajax=true`, ~0.3–0.5 s) for the color in the link. Should that close too, checks carry on through Selenium (~2–3 s per product). Technical alerts name the cause of a failure: no connection to Zara (network, VPN/proxy), a refusal by Akamai, a Zara store closed before a sale, or broken selectors. Each product is scraped once per cycle no matter how many chats subscribed to it.

### Quick start

**Option 1 — Docker (batteries included):**

```bash
cp .env.example .env        # fill in ZARA_REGULAR_BOT_TOKEN
docker compose up -d --build
```

This starts PostgreSQL, Chrome (the `selenium/standalone-chrome` container) and the bot. Swagger — `http://localhost:8100/swagger-ui.html`, live browser for debugging — `http://localhost:7900` (noVNC).

**Option 2 — bare metal.** Requirements: **JDK 25**, **PostgreSQL**, **Google Chrome** (for the Selenium fallback).

```bash
createdb zara_bot

export ZARA_REGULAR_BOT_TOKEN=<token from @BotFather>
export DB_URL=jdbc:postgresql://localhost:5432/zara_bot
export DB_USERNAME=zara
export DB_PASSWORD=zara_pass
export ZARA_ADMIN_BOT_TOKEN=<token of the separate admin bot>   # optional
export ZARA_ADMIN_CHAT_ID=<your chatId: the only chat the admin bot serves>   # optional; press /start in the admin bot once

./mvnw spring-boot:run
```

The DB schema is created automatically (`ddl-auto: update`); on the first start with the new schema, legacy data migrates itself.

### Compose stack layout

`docker-compose.yaml` brings up three services (`docker compose up -d --build`):

| Service | Image | Purpose | Ports (`127.0.0.1` only) |
|---|---|---|---|
| `postgres` | `postgres:17-alpine` | subscriptions and product facts — the source of truth | `5433` → 5432 (for psql/IDE) |
| `selenium` | `selenium/standalone-chrome:4.55.0` | Chrome (headless by default) for the Selenium fallback; the bot image has no browser and talks to it via `RemoteWebDriver` | `4444` (Grid console), `7900` (noVNC — watch the live browser) |
| `bot` | built from `Dockerfile` | the Spring Boot application | `8100` (operator API + Swagger) |

Details:

- **All ports are bound to `127.0.0.1`** — nothing is exposed to the outside (the operator API has no auth, noVNC has no password). Postgres is published on host port **5433** because 5432 is often taken by a local database.
- **Health-check dependencies**: `bot` starts only after `postgres` and `selenium` are `healthy` (`depends_on … condition: service_healthy`).
- **In-network wiring**: the bot reaches the DB at `jdbc:postgresql://postgres:5432/zara_bot` and Selenium at `ZARA_DRIVER_REMOTE_URL=http://selenium:4444` (service names as hostnames).
- **Named volumes**: `pgdata` — Postgres data (survives `docker compose down`, lost only with `-v`); `dumps` — HTML + screenshots on parsing failures. To pull dumps onto the host: `docker compose cp bot:/app/dumps ./dumps` (or swap the volume for a bind mount `./dumps:/app/dumps`).
- **Memory limits**: postgres 512m, selenium 2g (plus `shm_size: 2g`, otherwise Chrome crashes on the default 64 MB `/dev/shm`), bot 768m.
- **Variables from `.env`**: the required `ZARA_REGULAR_BOT_TOKEN` (the user bot); optional `POSTGRES_USER`/`POSTGRES_PASSWORD` (default `zara`/`zara_pass`), and `ZARA_ADMIN_BOT_TOKEN` + `ZARA_ADMIN_CHAT_ID` — a separate admin bot with the console and technical alerts (without them alerts go to the log only), and `ZARA_DRIVER_HEADLESS=false` — a visible Chrome on the `selenium` container's Xvfb (watch it on noVNC :7900) if headless gets 403.

### Configuration (`zara.*` in application.yaml)

| Property | Default | Description |
|---|---|---|
| `zara.monitor.period-ms` | `30000` | monitoring cycle period |
| `zara.api.enabled` | `true` | fast JSON path; `false` — Selenium only |
| `zara.driver.wait-seconds` | `15` | Selenium wait timeout |
| `zara.driver.headless` | `true` | `false` — headful Chrome (needs a display; Docker has Xvfb); `ZARA_DRIVER_HEADLESS` |
| `zara.canary.enabled` | `true` | periodic cross-check of the Selenium CSS selectors against the JSON API (the page's embedded data while the API is blocked) |
| `zara.admin-chat-id` | `0` | operator chatId — the only chat the admin bot serves (0 — admin bot off, alerts in the log only) |
| `zara.user-agent` | Chrome 124 | shared User-Agent for both paths |

### Operator API

Swagger UI: `http://localhost:8100/swagger-ui.html` — live availability checks, subscriptions, **manual triggers for the monitoring cycle and the canary**, cache metrics. ⚠️ No authentication — localhost only.

### Tests

```bash
# no external dependencies (H2 + mocks) + live Zara API (network required)
./mvnw test -Dtest=SubscriptionServiceIntegrationTest,MonitoringSchedulerTest,ZaraTelegramListenerTest,ZaraApiClientTest
```

Architecture details: [`docs/CACHE_REDESIGN.md`](docs/CACHE_REDESIGN.md), backlog: [`docs/IMPROVEMENTS.md`](docs/IMPROVEMENTS.md).

---

## 🇲🇪 Crnogorski

### Šta bot umije

- 📦 **Kartica proizvoda preko linka** — pošaljite link Zara proizvoda i dobićete njegov naziv, cijenu i sve veličine: 🟢 na stanju, 🔴 nema na stanju, 🟡 uskoro u prodaji (Zara je označila veličinu kao `back_soon`/`coming_soon`).
- 📌 **Praćenje bilo koje veličine** — izaberite dugmadima jednu ili više veličina: one kojih nema (🔴/🟡) bot čeka, a kod onih na stanju (🟢) prati cijenu i da li su rasprodate.
- 🛍 **Praćenje cijelog proizvoda** — kad Zara uopšte ne prikazuje veličine (stranica „VIEW SIMILAR"), bot prati da li se proizvod uopšte vratio. Kad se vrati, a dio veličina i dalje nedostaje — dugme nudi da nastavi pratiti baš njih.
- 🔔 **Obavještenja u oba smjera** — bot javlja kad se veličina pojavi i kad ponovo nestane (a za veličine koje pratite na stanju i kad se promijeni cijena). Uz svako obavještenje su dugmad da nastavite ili prekinete praćenje; bot sam ne otkazuje pretplatu.
- 🗂 **Meni pretplata** — spisak svih praćenih proizvoda, odjava sa pojedine veličine ili cijelog proizvoda.
- 💾 **Preživljava restartovanja** — pretplate i posljednje poznato stanje veličina čuvaju se u PostgreSQL-u: poslije pada ili restarta praćenje se nastavlja tačno odakle je stalo, bez izgubljenih ili dupliranih obavještenja.

### Brzi početak

**Docker (sve uključeno):** `cp .env.example .env` (upišite `ZARA_REGULAR_BOT_TOKEN`), zatim `docker compose up -d --build` — podižu se PostgreSQL, Chrome i bot.

#### Sastav compose stack-a

`docker-compose.yaml` podiže tri servisa:

| Servis | Image | Namjena | Portovi (samo `127.0.0.1`) |
|---|---|---|---|
| `postgres` | `postgres:17-alpine` | pretplate i podaci o proizvodima — izvor istine | `5433` → 5432 (za psql/IDE) |
| `selenium` | `selenium/standalone-chrome:4.55.0` | Chrome (podrazumijevano headless) za Selenium rezervni put; image bota nema browser i komunicira preko `RemoteWebDriver` | `4444` (Grid konzola), `7900` (noVNC — gledanje živog browsera) |
| `bot` | build iz `Dockerfile` | Spring Boot aplikacija | `8100` (operatorski API + Swagger) |

- **Svi portovi su vezani za `127.0.0.1`** — ništa nije izloženo spolja (operatorski API bez autentifikacije, noVNC bez lozinke). Postgres je na host-portu **5433** jer je 5432 često zauzet lokalnom bazom.
- **Zavisnosti po health-check-u**: `bot` startuje tek kad su `postgres` i `selenium` `healthy`.
- **Veza unutar mreže**: bot ide na bazu preko `jdbc:postgresql://postgres:5432/zara_bot`, a na Selenium preko `ZARA_DRIVER_REMOTE_URL=http://selenium:4444` (imena servisa kao hostovi).
- **Named volume-ovi**: `pgdata` — podaci Postgresa (preživljavaju `docker compose down`, gube se samo uz `-v`); `dumps` — HTML + screenshot-ovi pri greškama parsiranja (`docker compose cp bot:/app/dumps ./dumps`).
- **Limiti memorije**: postgres 512m, selenium 2g (uz `shm_size: 2g`), bot 768m.

**Ili lokalno** — potrebno: **JDK 25**, **PostgreSQL**, **Google Chrome** (za Selenium rezervni put).

```bash
createdb zara_bot

export ZARA_REGULAR_BOT_TOKEN=<token od @BotFather>
export DB_URL=jdbc:postgresql://localhost:5432/zara_bot
export DB_USERNAME=zara
export DB_PASSWORD=zara_pass

./mvnw spring-boot:run
```

Provjera dostupnosti ide preko **brzog JSON endpointa same Zare** (~0.5 s po proizvodu), a u slučaju problema bot se automatski prebacuje na **Selenium + Chrome** (podrazumijevano headless; `ZARA_DRIVER_HEADLESS=false` pokreće vidljivi Chrome na Xvfb-u kontejnera `selenium`). Kad Akamai blokira API (403 ili stranica-provjera), bot odmah ide na Selenium. Selenium prvo čita podatke o proizvodu ugrađene u stranicu (isti format kao API), a CSS selektore koristi samo kao rezervu. Svakih 6 sati „kanarinac" upoređuje CSS selektore sa API-jem — ili, dok je API blokiran, sa podacima ugrađenim u istu stranicu — i šalje upozorenje operatoru ako su se pokvarili. ℹ️ Od decembra 2026 Akamai pušta do starog endpointa `products-details` samo browser sa svojim kolačićima, pa brzi put čita JSON same stranice proizvoda (`<stranica>?v1=<boja>&ajax=true`, ~0,3–0,5 s) za boju iz linka. Ako zatvore i njega, provjere se nastavljaju preko Seleniuma (~2–3 s po proizvodu). Tehnička upozorenja navode uzrok greške: nema veze sa Zarom (mreža, VPN/proxy), odbijanje od strane Akamaija, Zarina prodavnica zatvorena pred sniženje ili pokvareni selektori. Swagger UI za testiranje: `http://localhost:8100/swagger-ui.html` (⚠️ bez autentifikacije — samo lokalno).

Testovi bez spoljnih zavisnosti: `./mvnw test -Dtest=SubscriptionServiceIntegrationTest,MonitoringSchedulerTest,ZaraTelegramListenerTest`.

---

## 🇷🇸 Srpski

### Šta bot ume

- 📦 **Kartica proizvoda preko linka** — pošaljite link Zara proizvoda i dobićete njegov naziv, cijenu i sve veličine: 🟢 na stanju, 🔴 nema na stanju, 🟡 uskoro u prodaji (Zara je označila veličinu kao `back_soon`/`coming_soon`).
- 📌 **Praćenje bilo koje veličine** — izaberite dugmićima jednu ili više veličina: one kojih nema (🔴/🟡) bot čeka, a kod onih na stanju (🟢) prati cenu i da li su rasprodate.
- 🛍 **Praćenje celog proizvoda** — kad Zara uopšte ne prikazuje veličine (stranica „VIEW SIMILAR"), bot prati da li se proizvod uopšte vratio. Kad se vrati, a deo veličina i dalje nedostaje — dugme nudi da nastavi da prati baš njih.
- 🔔 **Obaveštenja u oba smera** — bot javlja kad se veličina pojavi i kad ponovo nestane (a za veličine koje pratite na stanju i kad se promeni cena). Uz svako obaveštenje su dugmići da nastavite ili prekinete praćenje; bot sam ne otkazuje pretplatu.
- 🗂 **Meni pretplata** — spisak svih praćenih proizvoda, odjava sa pojedine veličine ili celog proizvoda.
- 💾 **Preživljava restartovanja** — pretplate i poslednje poznato stanje veličina čuvaju se u PostgreSQL-u: posle pada ili restarta praćenje se nastavlja tačno odakle je stalo, bez izgubljenih ili dupliranih obaveštenja.

### Brzi početak

**Docker (sve uključeno):** `cp .env.example .env` (upišite `ZARA_REGULAR_BOT_TOKEN`), zatim `docker compose up -d --build` — podižu se PostgreSQL, Chrome i bot.

#### Sastav compose stack-a

`docker-compose.yaml` podiže tri servisa:

| Servis | Image | Namena | Portovi (samo `127.0.0.1`) |
|---|---|---|---|
| `postgres` | `postgres:17-alpine` | pretplate i podaci o proizvodima — izvor istine | `5433` → 5432 (za psql/IDE) |
| `selenium` | `selenium/standalone-chrome:4.55.0` | Chrome (podrazumijevano headless) za Selenium rezervni put; image bota nema browser i komunicira preko `RemoteWebDriver` | `4444` (Grid konzola), `7900` (noVNC — gledanje živog browsera) |
| `bot` | build iz `Dockerfile` | Spring Boot aplikacija | `8100` (operatorski API + Swagger) |

- **Svi portovi su vezani za `127.0.0.1`** — ništa nije izloženo spolja (operatorski API bez autentifikacije, noVNC bez lozinke). Postgres je na host-portu **5433** jer je 5432 često zauzet lokalnom bazom.
- **Zavisnosti po health-check-u**: `bot` startuje tek kad su `postgres` i `selenium` `healthy`.
- **Veza unutar mreže**: bot ide na bazu preko `jdbc:postgresql://postgres:5432/zara_bot`, a na Selenium preko `ZARA_DRIVER_REMOTE_URL=http://selenium:4444` (imena servisa kao hostovi).
- **Named volume-ovi**: `pgdata` — podaci Postgresa (preživljavaju `docker compose down`, gube se samo uz `-v`); `dumps` — HTML + screenshot-ovi pri greškama parsiranja (`docker compose cp bot:/app/dumps ./dumps`).
- **Limiti memorije**: postgres 512m, selenium 2g (uz `shm_size: 2g`), bot 768m.

**Ili lokalno** — potrebno: **JDK 25**, **PostgreSQL**, **Google Chrome** (za Selenium rezervni put).

```bash
createdb zara_bot

export ZARA_REGULAR_BOT_TOKEN=<token od @BotFather>
export DB_URL=jdbc:postgresql://localhost:5432/zara_bot
export DB_USERNAME=zara
export DB_PASSWORD=zara_pass

./mvnw spring-boot:run
```

Provera dostupnosti ide preko **brzog JSON endpointa same Zare** (~0.5 s po proizvodu), a u slučaju problema bot se automatski prebacuje na **Selenium + Chrome** (podrazumevano headless; `ZARA_DRIVER_HEADLESS=false` pokreće vidljivi Chrome na Xvfb-u kontejnera `selenium`). Kad Akamai blokira API (403 ili stranica-provera), bot odmah ide na Selenium. Selenium prvo čita podatke o proizvodu ugrađene u stranicu (isti format kao API), a CSS selektore koristi samo kao rezervu. Na svakih 6 sati „kanarinac" upoređuje CSS selektore sa API-jem — ili, dok je API blokiran, sa podacima ugrađenim u istu stranicu — i šalje upozorenje operatoru ako su se pokvarili. ℹ️ Od decembra 2026 Akamai pušta do starog endpointa `products-details` samo browser sa svojim kolačićima, pa brzi put čita JSON same stranice proizvoda (`<stranica>?v1=<boja>&ajax=true`, ~0,3–0,5 s) za boju iz linka. Ako zatvore i njega, provere se nastavljaju preko Seleniuma (~2–3 s po proizvodu). Tehnička upozorenja navode uzrok greške: nema veze sa Zarom (mreža, VPN/proxy), odbijanje od strane Akamaija, Zarina prodavnica zatvorena pred sniženje ili pokvareni selektori. Swagger UI za testiranje: `http://localhost:8100/swagger-ui.html` (⚠️ bez autentifikacije — samo lokalno).

Testovi bez spoljnih zavisnosti: `./mvnw test -Dtest=SubscriptionServiceIntegrationTest,MonitoringSchedulerTest,ZaraTelegramListenerTest`.

---

*Лицензия / License: private project.*
