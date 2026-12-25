# Отчёт: производительность, наблюдаемость и профилирование Job Parser

> Все замеры (JMeter, JMH, Grafana, VisualVM) нужно выполнить на вашей машине: в среде, где подготовлен проект,
> не было JDK-компилятора, Maven и сети, поэтому никаких «выдуманных» чисел в отчёте нет. Таблицы результатов
> в разделе 12 заполняются после прогона по инструкциям ниже. Код и конфигурация подготовлены так, чтобы
> каждый шаг воспроизводился командами из этого файла.

## 1. Что добавлено к исходному проекту

| Область | Реализация |
|---|---|
| Actuator | `health`, `info`, `metrics`, `prometheus`, `threaddump`, `heapdump` (`application.properties`) |
| Micrometer + Prometheus | `ParsingMetrics`, `StageRunner`, `ExecutorServiceMetrics`, `/actuator/prometheus` |
| Grafana | `monitoring/grafana/dashboards/vacancy-parser.json` (16 панелей), провижининг через `docker-compose.yml` |
| OpenTelemetry + Jaeger | `micrometer-tracing-bridge-otel`, `opentelemetry-exporter-otlp`, OTLP на `http://localhost:4318/v1/traces` |
| JMH | отдельный модуль `benchmarks/` (5 вариантов парсинга, 3 варианта очистки текста, карты, счётчики) |
| JMeter | `jmeter/vacancy-load.jmx`, скрипты `scripts/run-jmeter.*` |
| VisualVM / JVM | флаги в `scripts/run-app.*`: G1, GC-лог, JMX, heap dump при OOM |
| Транзакции | `VacancyWriter` (`@Transactional`), `VacancyReader` (`@Transactional(readOnly = true)`) |
| Индексы | `Vacancy`: `idx_vacancy_city`, `idx_vacancy_posted_date`, `idx_vacancy_company`, `idx_vacancy_updated_at`; уникальные `url` и `companies.name` |
| Оптимизации | N+1 (fetch join), индексы, проекция `findAllUrls`, предкомпилированный `Pattern`, полосатые блокировки |

Режим «до оптимизации» воспроизводится без правки кода:

```bash
scripts/run-app.sh naive
```

Это включает `app.perf.global-lock=true` (одна блокировка на все записи) и `app.perf.fetch-join=false`
(ленивая загрузка компании, то есть N+1).

## 2. Запуск окружения

```bash
mvn clean package
docker compose up -d
scripts/run-app.sh
```

| Сервис | Адрес |
|---|---|
| Приложение | http://localhost:8080 |
| Prometheus | http://localhost:9090 (Status → Targets: `vacancy-parser` должен быть UP) |
| Grafana | http://localhost:3000 (вход анонимный, дашборд «Vacancy Parser») |
| Jaeger UI | http://localhost:16686 |

Если Docker не нужен, приложение запускается и без него: трассировка просто пишет предупреждение о недоступном
OTLP-эндпоинте. Отключить: `--management.tracing.enabled=false`.

## 3. Spring Boot Actuator

| Endpoint | Назначение |
|---|---|
| `/actuator/health` | статус приложения, БД (H2), диск; `show-details=always` |
| `/actuator/info` | имя и версия приложения, Java, ОС |
| `/actuator/metrics` | список метрик; `/actuator/metrics/<имя>?tag=k:v` |
| `/actuator/prometheus` | формат Prometheus |
| `/actuator/threaddump` | дамп потоков в JSON |
| `/actuator/heapdump` | скачивание `.hprof` |

### Метрика `http.server.requests`

```
GET /actuator/metrics/http.server.requests?tag=uri:/post&tag=status:200
```

Поля ответа: `COUNT` (число запросов), `TOTAL_TIME` (суммарное время, с), `MAX` (максимум).
Средняя латентность = `TOTAL_TIME / COUNT`. Разрезы: `tag=uri:/answer`, `tag=outcome:SERVER_ERROR`,
`tag=method:POST`. Доступные теги видны в блоке `availableTags`.

### Дамп потоков `/actuator/threaddump`

Как читать:

1. Потоки приложения: `parser-worker-N` (пул разбора), `refresh-scheduler-N` (`@Scheduled`),
   `ForkJoinPool-N-worker-M` (пул запросов `queryPool`), `http-nio-8080-exec-N` (Tomcat).
2. `threadState`:
   - `RUNNABLE` в `org.jsoup...` или `reactor.netty...` — поток работает (парсинг или сеть);
   - `TIMED_WAITING` в `Thread.sleep`, `LockSupport.parkNanos` — ожидание (демо-страницы имеют задержку);
   - `WAITING`/`BLOCKED` на `ReentrantLock.lock` внутри `VacancyStore.upsert` — **конкуренция за блокировку**.
     В режиме `naive` (глобальная блокировка) большинство `parser-worker-*` будут именно здесь.
3. Снимать дамп 3 раза с интервалом 5-10 секунд во время нагрузки: если один и тот же стек повторяется,
   это узкое место.

Пример поиска: `curl -s localhost:8080/actuator/threaddump | python -m json.tool | grep -B2 -A12 VacancyStore`.

## 4. Micrometer: пользовательские метрики

| Метрика (Prometheus) | Тип | Смысл |
|---|---|---|
| `vacancy_parse_duration_seconds_*{result}` | Timer + гистограмма | время обработки одной страницы целиком |
| `vacancy_parse_result_total{result="success\|failure"}` | Counter | число успешных/неуспешных обработок |
| `vacancy_db_saved_total{operation="insert\|update"}` | Counter | записи, **зафиксированные** в БД (инкремент в `afterCommit`) |
| `vacancy_stage_fetch\|parse\|store_seconds_*` | Timer + гистограмма | время этапов (из `Observation`) |
| `vacancy_store_lock_wait_seconds_*` | Timer + гистограмма | ожидание блокировки записи |
| `vacancy_query_duration_seconds_*{endpoint}` | Timer + гистограмма | `/answer` и `/vacancies/search` |
| `executor_active_threads`, `executor_queued_tasks`, `executor_pool_size_threads{name}` | Gauge | пулы `parser` и `query` |
| `jvm_gc_pause_seconds_*`, `jvm_gc_memory_allocated_bytes_total`, `jvm_memory_used_bytes` | стандартные | GC и память |
| `hikaricp_connections_*` | стандартные | пул соединений БД |
| `hibernate_*` | стандартные | статистика Hibernate (включена `generate_statistics`) |

Почему счётчик сохранённых записей вызывается в `afterCommit`: при откате транзакции метрика не должна
расти, иначе она расходится с БД.

Полезные запросы PromQL:

```
sum by (result) (rate(vacancy_parse_result_total[1m]))
histogram_quantile(0.95, sum by (le) (rate(vacancy_parse_duration_seconds_bucket{result="success"}[1m])))
sum(rate(vacancy_db_saved_total[1m]))
rate(jvm_gc_pause_seconds_count[1m])
rate(jvm_gc_memory_allocated_bytes_total[1m])
```

## 5. Prometheus и Grafana

- `monitoring/prometheus.yml`: опрос `host.docker.internal:8080/actuator/prometheus` каждые 5 секунд.
  На Linux имя `host.docker.internal` обеспечивает `extra_hosts: host-gateway` в `docker-compose.yml`.
- Общий тег `application=vacancy-parser` (`management.metrics.tags.application`).
- Гистограммы включены для `http.server.requests`, `vacancy.stage.*`, `vacancy.store.*` и для собственных таймеров,
  поэтому `histogram_quantile` работает.
- Дашборд загружается автоматически. Панели: throughput и латентность разбора (p50/p95/p99), латентность этапов,
  записи в БД, HTTP RPS и p95 по URI, латентность запросов, ожидание блокировки, куча, скорость аллокаций,
  паузы GC, потоки, пул `parser`, HikariCP, CPU, статистика Hibernate.

## 6. Конфигурация JVM

```
-Xms512m -Xmx512m -XX:+UseG1GC
-Xlog:gc*:file=logs/gc.log:time,uptime,level,tags:filecount=5,filesize=20m
-XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=logs/
-XX:NativeMemoryTracking=summary
-Dcom.sun.management.jmxremote.port=9010 -Dcom.sun.management.jmxremote.authenticate=false
-Dcom.sun.management.jmxremote.ssl=false -Dcom.sun.management.jmxremote.local.only=true
```

| Флаг | Зачем |
|---|---|
| `-Xms = -Xmx` | фиксированная куча: график кучи не «плывёт» из-за изменения размера |
| `-XX:+UseG1GC` | явный сборщик, чтобы результаты были сопоставимы между машинами |
| `-Xlog:gc*` | журнал каждой сборки с временем и причиной |
| `HeapDumpOnOutOfMemoryError` | автоматический `.hprof` при OOM |
| `NativeMemoryTracking` | `jcmd <pid> VM.native_memory summary` |
| JMX | подключение VisualVM по сети/локально |

Небольшая куча (512 МБ) сделана специально: сборки происходят часто, и влияние кода на GC хорошо видно.

## 7. VisualVM

### Установка и подключение

1. Скачать VisualVM с https://visualvm.github.io, распаковать, запустить `bin/visualvm` (Windows: `bin\visualvm.exe`);
   если не найден JDK: `visualvm --jdkhome <путь к JDK 17+>`.
2. В Tools → Plugins установить **Visual GC**, **VisualVM-MBeans**, **Threads Inspector**.
3. Локальный процесс `vacancy-parser-1.0.0.jar` появится в списке слева; для удалённого — Add JMX Connection
   `localhost:9010`.

### Что смотреть

| Вкладка | Что искать |
|---|---|
| Monitor | CPU, куча, число потоков, классы. Пила на графике кучи — нормальная работа GC |
| Visual GC | заполнение Eden, частота переходов в Survivor/Old, время GC |
| Threads | потоки `parser-worker-*`: красные (Blocked) и жёлтые (Waiting) участки — ожидание |
| Sampler → CPU | топ методов по self time. Ожидаемые лидеры: `org.jsoup.*`, `java.util.regex.*`, Hibernate |
| Sampler → Memory | классы по числу/размеру экземпляров: `byte[]`, `String`, `org.jsoup.nodes.*`, `HashMap$Node` |
| Profiler | для точечного профилирования выбранных пакетов (`com.example.vacancyparser`) |

### Дамп потоков (Thread Dump)

VisualVM: вкладка Threads → кнопка **Thread Dump** (или правый клик на процессе → Thread Dump).
Командная строка: `jcmd <pid> Thread.print > logs/threads.txt`. Через Actuator: `/actuator/threaddump`.
Признак взаимной блокировки: блок `Found one Java-level deadlock` (в этом проекте не ожидается, блокировки
берутся только по одной).

### Дамп кучи (Heap Dump)

VisualVM: правый клик на процессе → **Heap Dump**. Командная строка:
`jcmd <pid> GC.heap_dump logs/heap.hprof`. Через Actuator: `curl -o logs/heap.hprof localhost:8080/actuator/heapdump`.

Анализ в VisualVM → вкладка Classes: сортировка по Size; правый клик по классу → Show in Instances View →
выбрать экземпляр → References (кто его удерживает). Retained size показывает, сколько памяти освободится
при удалении объекта. Для крупных дампов удобнее Eclipse MAT: отчёты Leak Suspects и Dominator Tree.

## 8. Нагрузочное тестирование (JMeter)

### Установка

Скачать Apache JMeter 5.6.x с https://jmeter.apache.org, распаковать, добавить `bin` в `PATH`. Нужна JDK 8+.

### План `jmeter/vacancy-load.jmx`

Каждый виртуальный пользователь в цикле выполняет 5 запросов:
`POST /post` (4 страницы с задержкой `delayMs`), `GET /answer?sortBy=postedDate`, `GET /answer?q=java`,
`GET /vacancies/search?city=Berlin`, `GET /actuator/health`. Проверка: код ответа 200.

Параметры: `-Jthreads` (пользователи), `-Jramp` (разгон, с), `-Jduration` (длительность, с), `-Jport`,
`-JdelayMs`.

### Запуск (без GUI)

```bash
scripts/run-jmeter.sh baseline 50 120
```

Результат: `jmeter/results/baseline/results.jtl` и HTML-отчёт `jmeter/results/baseline/report/index.html`.
Таблица Statistics в отчёте — это «JMeter report table» для сдачи. Для GUI-режима: открыть `.jmx` в JMeter,
добавить Summary Report и Aggregate Report.

### Методика сравнения

1. `scripts/run-app.sh naive` → прогрев (1 минута нагрузки) → перезапуск → `scripts/run-jmeter.sh naive 50 120`.
2. `scripts/run-app.sh` → то же → `scripts/run-jmeter.sh optimized 50 120`.
3. Прогон 3 раза, брать медиану. В Grafana на время прогона фиксировать скриншоты тех же панелей.
4. Нагрузку на `/answer` и `/vacancies/search` осмысленно увеличить, добавив строки из `docs/sql/index-demo.sql`
   (200 000 записей) через консоль H2 `http://localhost:8080/h2-console`
   (`jdbc:h2:mem:vacancies`, `sa`, пустой пароль).

## 9. JMH

```bash
scripts/run-jmh.sh              
scripts/run-jmh.sh ParsingBenchmark
```

Результаты: `benchmarks/results/jmh.json` (можно открыть на https://jmh.morethan.io).
`-prof gc` добавляет `gc.alloc.rate.norm` (байт на операцию) и число сборок.

| Класс | Сравнивается | Вывод, который нужно сделать по числам |
|---|---|---|
| `ParsingBenchmark` | `for`, `stream`, `parallelStream` (common pool), `parallelStream` (свой `ForkJoinPool`), `ExecutorService` + `Future` на 200 и 1000 страниц | порог, при котором параллелизм окупается; влияние размера пула |
| `TextCleanBenchmark` | `replaceAll` / предкомпилированный `Pattern` / ручной цикл | цена компиляции regex и аллокаций (`gc.alloc.rate.norm`) |
| `MapBenchmark` (8 потоков) | `synchronizedMap` / `ConcurrentHashMap.merge` / `ConcurrentHashMap` + `LongAdder` | масштабирование на конкурентных обновлениях |
| `CounterBenchmark` (8 потоков) | `synchronized` / `ReentrantLock` / `AtomicLong` / `LongAdder` | цена конкуренции |

Ожидаемая качественная картина (подтвердить измерениями): последовательные `for` и `stream` близки;
параллельные варианты выигрывают на CPU-bound разборе при достаточном числе страниц; `LongAdder`
и `ConcurrentHashMap` лучше масштабируются, чем `synchronized`. Конкретные числа зависят от машины.

## 10. Анализ GC и памяти

1. Нагрузить приложение (`run-jmeter.sh`).
2. Частота сборок: Grafana, панель «GC pauses per second», либо `grep Pause logs/gc.log | wc -l` и
   делить на время прогона. Журнал содержит `Pause Young (Normal) (G1 Evacuation Pause)`,
   длительность в миллисекундах и состояние кучи до/после.
3. Скорость аллокаций: `rate(jvm_gc_memory_allocated_bytes_total[1m])`. Рост аллокаций пропорционален
   числу обработанных страниц: каждая страница — это строка HTML, дерево `Document`, DTO, сущность.
4. Что занимает память: heap dump во время нагрузки → Classes by size. Кандидаты: `byte[]`/`String`
   (HTML и `requirements` до 4000 символов), `org.jsoup.nodes.Element`/`TextNode`, `VacancyDto`,
   `Vacancy` (в `/answer` загружаются все записи).
5. Связь с кодом: `/answer` загружает все строки в память (`loadAll`) — при 200 000 записей это главный
   источник крупных аллокаций и пауз GC; `/vacancies/search` загружает только страницу.
   Для масштабирования `/answer` нужно перенести фильтрацию и сортировку в SQL (см. раздел 13).

## 11. Найденные проблемы и исправления

### 11.1 N+1 запросов

**Симптом:** `/answer` при `app.perf.fetch-join=false`. `Vacancy.company` — `LAZY`, при преобразовании в DTO
на каждую вакансию (с новой компанией) выполняется отдельный `select ... from companies where id=?`.

**Как увидеть:** `logging.level.org.hibernate.SQL=debug` и подсчёт `select` на один запрос;
метрики Hibernate с префиксом `hibernate_` (точные имена видны в `/actuator/prometheus`; панель Grafana использует `hibernate_statements_total` и `hibernate_entities_loads_total`, при другом имени поправьте выражение).

**Было:**

```java
List<Vacancy> vacancies = repository.findAll();
vacancies.stream().map(v -> VacancyDto.from(v, v.getCompany().getName()));
```

**Стало:**

```java
@Query("select v from Vacancy v left join fetch v.company")
List<Vacancy> findAllWithCompany();

@EntityGraph(attributePaths = "company")
Page<Vacancy> findByCity(String city, Pageable pageable);
```

Один запрос вместо `1 + N`.

### 11.2 Отсутствие индексов

Без индекса `WHERE city = ?` — полный просмотр таблицы O(n); с B-tree индексом O(log n + k).
Проверка: `docs/sql/index-demo.sql` (200 000 строк): сравнить `EXPLAIN ANALYZE` до `DROP INDEX` и после
`CREATE INDEX`. В плане с индексом виден `IDX_VACANCY_CITY`, без него — `tableScan`.
Индексы описаны в `Vacancy` (`@Table(indexes = ...)`). Фильтр `findByCity` — точное сравнение: поиск без
учёта регистра (`upper(city)`) индекс бы не использовал.

### 11.3 Частые аллокации

| Место | Было | Стало |
|---|---|---|
| `Texts.clean` | `String.replaceAll("\\s+", " ")` компилирует regex при каждом вызове | статический `Pattern WHITESPACE` |
| Планировщик обновления | `findAll()` загружал сущности целиком (включая `requirements` до 4000 символов) только ради URL | проекция `@Query("select v.url from Vacancy v")` |
| Метрики | `Counter.builder(...).register()` на каждый вызов | счётчики и таймеры создаются один раз в конструкторе `ParsingMetrics` |
| `/answer` | работа с управляемыми сущностями | иммутабельные `VacancyDto`: безопасны для `parallelStream`, не держат сессию |

Подтверждение: `TextCleanBenchmark` с `-prof gc` (`gc.alloc.rate.norm`), панель аллокаций в Grafana.

### 11.4 Синхронизация потоков

Запись вакансии защищена блокировкой по хэшу URL: два потока не вставят одну и ту же строку (уникальный
индекс `url`). Было: одна глобальная блокировка (`app.perf.global-lock=true`) — все записи выстраиваются
в очередь, включая время транзакции. Стало: 64 `ReentrantLock` (полосатые блокировки): разные URL пишутся
параллельно, один и тот же — последовательно.

Подтверждение: метрика `vacancy_store_lock_wait_seconds`, дамп потоков (`WAITING` на `ReentrantLock`),
пропускная способность `POST /post` в JMeter.

Блокировка охватывает **всю** транзакцию (`VacancyWriter.write` внутри блока `lock/unlock`), поэтому другой
поток после захвата блокировки видит уже зафиксированные данные. Транзакция вынесена в отдельный бин
(`VacancyWriter`), иначе вызов `@Transactional`-метода из того же класса обходит прокси и транзакции нет.

`CompanyRegistry` использует `ConcurrentHashMap.computeIfAbsent`: для одного имени компании запись в БД
выполняется один раз, остальные потоки ждут только по этому ключу.

## 12. Результаты (заполнить после прогонов)

### JMeter, 50 пользователей, 120 с

| Вариант | Samples | Avg, мс | p90, мс | p95, мс | p99, мс | Error % | Throughput, req/s |
|---|---|---|---|---|---|---|---|
| naive | | | | | | | |
| optimized | | | | | | | |

### По запросам (из HTML-отчёта JMeter)

| Запрос | naive p95, мс | optimized p95, мс |
|---|---|---|
| POST /post | | |
| GET /answer?sortBy=postedDate | | |
| GET /answer?q=java | | |
| GET /vacancies/search?city=Berlin | | |

### GC (одинаковая нагрузка)

| Вариант | Сборок в минуту | Суммарная пауза, мс | Аллокации, МБ/с |
|---|---|---|---|
| naive | | | |
| optimized | | | |

### Скриншоты Grafana (вставить)

1. Throughput и латентность разбора, naive и optimized.
2. Ожидание блокировки и пул `parser`.
3. Куча, аллокации, паузы GC.
4. HTTP p95 по URI.

## 13. Анализ сложности и выбор структур данных

| Участок | Решение | Сложность и обоснование |
|---|---|---|
| Кэш `company → id` | `ConcurrentHashMap` вместо `Collections.synchronizedMap(HashMap)` | обе структуры O(1) в среднем, но `synchronizedMap` берёт одну блокировку на все операции, у `ConcurrentHashMap` блокировка на уровне корзины, чтение без блокировки; `computeIfAbsent` атомарен |
| Блокировка записи | 64 полосы `ReentrantLock` | вероятность конфликта двух разных URL ≈ 1/64; пропускная способность растёт примерно пропорционально числу полос, пока не упрёмся в БД |
| Счётчики | `LongAdder` вместо `AtomicLong`/`synchronized` | инкремент без CAS-повторов под конкуренцией (ячейки по потокам); чтение `sum()` — O(числа ячеек) |
| Поиск по городу | B-tree индекс | O(log n + k) против O(n) полного просмотра |
| Сортировка `/answer` | `parallelStream().sorted()` | O(n log n) работы, ~O(n log n / p) времени на p ядрах; для больших n и частых запросов правильнее сортировать в БД по индексу (O(log n + k) на страницу) |
| Подсчёт по городам | `groupingByConcurrent` | один проход O(n), общий `ConcurrentMap`, без слияния частичных карт |
| Дедупликация URL в запросе | `LinkedHashSet` | O(1) на проверку, порядок результатов сохраняется |
| Очистка текста | один проход, предкомпилированный regex | O(L) на строку без повторной компиляции O(|pattern|) |

Пример: при 200 000 записей `GET /vacancies/search?city=City42` читает порядка 200 строк через индекс, а полный
просмотр читает все 200 000; `GET /answer` загружает все 200 000 DTO и сортирует их в памяти. Разница — главный
аргумент для переноса фильтрации в SQL.

## 14. OpenTelemetry и Jaeger

### Конфигурация

`application.properties`:

```
management.tracing.enabled=true
management.tracing.sampling.probability=1.0
management.otlp.tracing.endpoint=http://localhost:4318/v1/traces
logging.pattern.level=%5p [${spring.application.name},%X{traceId:-},%X{spanId:-}]
```

Мост `micrometer-tracing-bridge-otel` превращает каждый `Observation` в span OpenTelemetry, а экспортёр
`opentelemetry-exporter-otlp` отправляет их в Jaeger (`docker compose up -d jaeger`).
`traceId` и `spanId` попадают в каждую строку лога.

### Этапы и логи

`StageRunner` оборачивает этапы `fetch`, `parse`, `store` в `Observation`: каждый этап даёт span, таймер
в Prometheus и строку лога:

```
INFO [vacancy-parser,4f3c...,a91b...] stage=fetch durationMs=412.87
INFO [vacancy-parser,4f3c...,7d02...] stage=parse durationMs=3.41
INFO [vacancy-parser,4f3c...,c55e...] stage=store durationMs=6.02
```

При высокой нагрузке логи этапов лучше переключить на WARN:
`--logging.level.com.example.vacancyparser.service.StageRunner=WARN`, чтобы не искажать замеры.

### Дерево span для `POST /post`

```mermaid
flowchart TD
    A["http post /post (Tomcat)"] --> B1["vacancy.process url=.../1 (parser-worker-1)"]
    A --> B2["vacancy.process url=.../2 (parser-worker-2)"]
    B1 --> C1["vacancy fetch"]
    B1 --> C2["vacancy parse"]
    B1 --> C3["vacancy store"]
    B2 --> D1["vacancy fetch"]
    B2 --> D2["vacancy parse"]
    B2 --> D3["vacancy store"]
```

Для планировщика: `vacancy.refresh` → набор `vacancy.process` → этапы.

Родитель передаётся явно (`parentObservation`), поскольку обработка идёт в пуле `parser`, а контекст трассировки
хранится в `ThreadLocal` запросного потока.

### Как получить диаграммы

1. Отправить `POST /post` (README).
2. Jaeger UI → Service `vacancy-parser` → Find Traces → выбрать трассу → вкладка Timeline (диаграмма
   выполнения) и Trace Graph (граф). Сохранить скриншоты.
3. Видно: этапы `fetch` идут параллельно у разных URL, `store` — короткий; при `naive` растут паузы
   перед `store` (ожидание блокировки).

### Логи

Корреляция логов и трасс обеспечивается `traceId` в MDC. Экспорт самих логов по OTLP не включён:
для него нужен Java-агент OpenTelemetry (`-javaagent:opentelemetry-javaagent.jar` с
`OTEL_LOGS_EXPORTER=otlp`) — это можно добавить без изменения кода.

## 15. Микросервисная архитектура и Bounded Context

Приложение — модульный монолит; границы контекстов обозначены пакетами.

| Контекст | Ответственность | Классы | Владеет данными |
|---|---|---|---|
| **Collection** (сбор) | скачивание, разбор, расписание повторной проверки | `PageFetcher`, `parser.*`, `VacancyService`, `VacancyRefreshJob` | нет (только `ParsedVacancy`) |
| **Catalog** (каталог) | хранение и выдача вакансий, компании | `Vacancy`, `Company`, репозитории, `VacancyStore`, `VacancyWriter`, `VacancyReader`, `VacancyQueryService` | таблицы `vacancies`, `companies` |
| **Observability** (сквозной) | метрики, трассировка, статистика | `ParsingMetrics`, `StageRunner`, `StatsRegistry` | нет |

Принципы:

- Контекст Collection не знает о JPA: результат его работы — неизменяемая `ParsedVacancy` («опубликованный язык»).
- Контекст Catalog не знает, как получены данные; `Company` существует только внутри него (в Collection компания —
  просто строка).
- В каждом контексте своя модель: `ParsedVacancy` (Collection), `Vacancy`/`Company` (Catalog), `VacancyDto`
  (API).
- Точка соединения в коде — `VacancyStore.upsert(url, ParsedVacancy)`.

Разделение на микросервисы:

```mermaid
flowchart LR
    U["Клиент"] --> G["collector-service: POST /post, расписание"]
    G -- "WebClient: POST /internal/vacancies (ParsedVacancy)" --> C["catalog-service: H2/PostgreSQL, GET /answer"]
    U --> C
    G --> O["Prometheus / Jaeger"]
    C --> O
```

- `collector-service` содержит пакеты `parser`, `PageFetcher`, `VacancyService`, `VacancyRefreshJob`;
  вместо `VacancyStore` вызывает `WebClient` каталога.
- `catalog-service` содержит `Vacancy`, `Company`, репозитории, `VacancyWriter`/`VacancyReader`,
  `VacancyQueryService`; свою БД не делит ни с кем.
- Трассировка пересекает границу сервисов автоматически: инструментированный `WebClient` передаёт заголовок
  `traceparent` (W3C), и в Jaeger видна единая трасса.
- Данные ссылаются между контекстами только по URL (естественный идентификатор вакансии), а не по
  внешним ключам.

## 16. Соответствие критериям

| Критерий | Где |
|---|---|
| Actuator: health, info, metrics | раздел 3 |
| Thread dump, `http.server.requests` | раздел 3 |
| `micrometer-registry-prometheus`, дашборд Grafana | разделы 4, 5; `monitoring/` |
| Throughput и latency через JMeter | раздел 8; `jmeter/` |
| Декларативные транзакции | `VacancyWriter`, `VacancyReader` |
| Индексы | `Vacancy`, раздел 11.2 |
| Пользовательские метрики (счётчик, гистограмма) | `ParsingMetrics`, раздел 4 |
| JMH | `benchmarks/`, раздел 9 |
| Анализ GC | раздел 10 |
| OpenTelemetry, логи этапов, Jaeger | раздел 14 |
| Анализ сложности, `ConcurrentHashMap` vs `synchronized` | раздел 13 |
| Bounded Context | раздел 15 |
