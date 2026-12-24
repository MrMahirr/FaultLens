# FaultLens Backend

FaultLens Backend, Java 25 ve Spring Boot 4.1 tabanlı çok modüllü log toplama, işleme, gruplama, anomali analizi, alarm yönetimi ve gerçek zamanlı yayın servisidir. Apache Kafka üzerinden yüksek hacimli log akışlarını işler, PostgreSQL 18 üzerinde satır düzeyinde kiracı ayrımı (Row Level Security) ile saklar, Redis üzerinden canlı akış, kota, hız sınırlama ve oturum yönetimini yürütür ve REST API ile WebSocket üzerinden arayüze sunar. Ürün genel bakışı, hızlı başlangıç, üretim kurulumu, portlar ve güvenlik özeti için [kök README](../README.md), arayüz geliştirmesi için [Frontend README](../faultlens-frontend/README.md), tam uç nokta ve hata kodları referansı için [docs/API.md](docs/API.md) belgelerine bakın.

## İçindekiler

- [Servisin Rolü](#servisin-rolü)
- [Teknolojiler ve Sürümler](#teknolojiler-ve-sürümler)
- [Modüller ve Bağımlılıklar](#modüller-ve-bağımlılıklar)
- [`api` Modülü Paket Haritası](#api-modülü-paket-haritası)
- [Veri Akış Hattı (Pipeline)](#veri-akış-hattı-pipeline)
- [Log Alımı (HTTP ve OTLP Ingest)](#log-alımı-http-ve-otlp-ingest)
- [Toplayıcılar (Collectors)](#toplayıcılar-collectors)
- [Ayrıştırma, Gruplama ve Sınıflandırma](#ayrıştırma-gruplama-ve-sınıflandırma)
- [Analiz ve Alarm Motorları](#analiz-ve-alarm-motorları)
- [Gerçek Zamanlı Akış (Redis ve WebSocket)](#gerçek-zamanlı-akış-redis-ve-websocket)
- [Veri Modeli ve Bakım Görevleri](#veri-modeli-ve-bakım-görevleri)
- [Kiracı Ayrımı (Tenant Isolation)](#kiracı-ayrımı-tenant-isolation)
- [Kimlik Doğrulama ve Yetkilendirme](#kimlik-doğrulama-ve-yetkilendirme)
- [Gizli Verilerin Şifrelenmesi](#gizli-verilerin-şifrelenmesi)
- [Kotalar ve Süper Sahipler](#kotalar-ve-süper-sahipler)
- [Yapılandırma Referansı](#yapılandırma-referansı)
- [Yerel Ortamda Çalıştırma](#yerel-ortamda-çalıştırma)
- [Testler](#testler)
- [Yeni Bileşen Ekleme](#yeni-bileşen-ekleme)
- [Sağlık Kontrolleri ve Metrikler](#sağlık-kontrolleri-ve-metrikler)
- [Kod Kuralları](#kod-kuralları)
- [Sorun Giderme](#sorun-giderme)

---

## Servisin Rolü

Backend, tek bir Spring Boot çalıştırılabilir JAR (`api` modülü) içinde beş Maven modülünü bir araya getirir ve şu sorumlulukları üstlenir:

- **Toplama ve alım:** Docker, Kubernetes, SSH ve yerel dosyalardan sürekli log toplar; ayrıca HTTP JSON ve OTLP/HTTP (Protobuf/JSON) itme uçlarından log kabul eder.
- **Ayrıştırma, normalizasyon ve gruplama:** Ham satırları yapılandırır, önem derecesini belirler, değişken parçaları normalleştirip SHA-256 parmak iziyle gruplar ve günlük bölümlenmiş `log_entries` tablosuna yazar.
- **Analiz ve korelasyon:** `ERROR` ve `CRITICAL` kayıtlarını kural tabanlı motor ve isteğe bağlı OpenAI entegrasyonu ile değerlendirir, yakın tarihli dağıtımlarla (`deployments`) ilişkilendirir.
- **Alarm ve bildirim:** Hem analiz sonuçlarından hem kullanıcı tanımlı kurallardan (`THRESHOLD`, `PATTERN`, `NEW_GROUP`, `REGRESSION`) alarm üretir; uygulama içi (WebSocket), Slack, SMTP e-posta ve genel webhook kanallarına teslim eder.
- **Çok kiracılı yönetim ve güvenlik:** Çalışma alanları (`PERSONAL` / `COMPANY`), projeler, davetler, personel hesapları, kotalar, JWT + yenileme çerezi, Google OIDC, kapsamlı API anahtarları ve AES-256-GCM gizli veri şifrelemesi sağlar.

---

## Teknolojiler ve Sürümler

Aşağıdaki sürümler kök ve modül `pom.xml` dosyalarından, `Dockerfile`'dan ve Compose / Testcontainers yapılandırmalarından alınmıştır.

| Bileşen | Teknoloji / Bağımlılık | Sürüm | Kullanım |
| --- | --- | --- | --- |
| Dil ve çalışma zamanı | Java (`maven.compiler.release`) / `eclipse-temurin` JRE | 25 | Sanal iş parçacıkları (`spring.threads.virtual.enabled=true`) |
| Uygulama çatısı | `spring-boot-starter-parent` | 4.1.2 | Web MVC, WebSocket, Data JPA, Security, OAuth2 Client, Mail, Actuator |
| Derleme aracı | Maven Wrapper (`./mvnw`) / `Dockerfile` builder | Maven 3.9 | Çok modüllü derleme |
| Veritabanı ve göçler | PostgreSQL / Flyway (`flyway-database-postgresql`) | PostgreSQL 18 | Günlük bölümlü `log_entries`, RLS, SQL ve Java göçleri |
| Mesaj kuyruğu | Apache Kafka (KRaft) / `spring-kafka` | Kafka 4.4.0 | Ham log, hata, analiz ve DLQ akışı |
| Önbellek ve Pub/Sub | Redis / `spring-boot-starter-data-redis` | Redis 8.10 | Canlı log Pub/Sub, lease, kota, hız sınırı, yenileme token'ı |
| JWT | `io.jsonwebtoken:jjwt-{api,impl,gson}` | 0.13.0 | HS256 erişim token'ları (Jackson 3 çakışmasını önlemek için `jjwt-gson`) |
| OpenAPI | `springdoc-openapi-starter-webmvc-ui` | 3.2.0 | OpenAPI 3.1 dokümanı (`/v3/api-docs`), Swagger UI |
| OTLP protokolü | `io.opentelemetry.proto:opentelemetry-proto` | 1.10.0-alpha | `POST /v1/logs` Protobuf/JSON çözümleme |
| Toplayıcı istemcileri | `fabric8 kubernetes-client`, `mwiede/jsch`, `docker-java` | 8.0.0 / 2.28.8 / 3.7.1 | K8s, SSH, Docker (`docker-java-transport-zerodep`) |
| Regex ve Webhook HTTP | `com.google.re2j:re2j`, Apache `httpclient5` | RE2/J 1.9 / Boot yönetimli | Doğrusal zamanlı `PATTERN` kuralları; sertleştirilmiş webhook istemcisi |
| Eşleme ve şablon | `MapStruct`, `Lombok`, `Thymeleaf` | MapStruct 1.6.3 | DTO eşleme; Thymeleaf yalnızca e-posta şablonları için (`spring.thymeleaf.enabled=false`) |
| Gözlemlenebilirlik | `micrometer-registry-prometheus`, `spring-boot-starter-opentelemetry` | Boot yönetimli | `/actuator/prometheus` metrikleri ve OTLP dağıtık izleme |
| Test ve kalite | `Testcontainers`, `ArchUnit`, `JaCoCo`, `Awaitility` | ArchUnit 1.5.1 / JaCoCo 0.8.16 | Gerçek Postgres/Kafka/Redis IT'leri, mimari kurallar, kapsam raporu |

---

## Modüller ve Bağımlılıklar

Backend, sorumluluk ayrımını koruyan beş Maven modülünden oluşur. Çalıştırılabilir Spring Boot uygulaması `api` modülüdür ve diğer dört modülü kütüphane olarak bağlar.

Aşağıdaki diyagram, modül `pom.xml` dosyalarındaki doğrudan derleme bağımlılıklarını gösterir.

```mermaid
flowchart TB
    api["api"] --> common["common"]
    api --> collector["collector"]
    api --> processor["processor"]
    api --> analyzer["analyzer"]
    collector --> common
    processor --> common
    analyzer --> processor
    analyzer --> common
```

| Modül | Doğrudan modül bağımlılıkları | Temel sorumluluklar |
| --- | --- | --- |
| `common` | Yok | Ortak DTO'lar (`LogEventDto`, `LogEntryDto`, `LogGroupDto`, `AnalysisResultDto`, `ApiResponse`), enum'lar (`Severity`, `LogSourceType`, `GroupStatus`), alan istisnaları, `TenantContext` / `TenantScope` / `TenantKafkaHeaders`, `SecretCipher` (AES-256-GCM), `QuotaLines` / `DailyLineQuota`, `PublicAddressGuard`, `LogTextSanitizer`, `LogTimestamps` |
| `collector` | `common` | `LogSource` modeli, `LogSourceService`, `CollectorOrchestrator`, adaptörler (`DockerAdapter`, `KubernetesAdapter`, `SshAdapter`, `LocalFileAdapter`), `MultilineAggregator`, `BoundedLineReader`, `SourceLeaseManager` (Redis), `LogEventProducer` (`log-raw`) |
| `processor` | `common` | `LogEventConsumer` (`log-raw`), `LogEventBatchProcessor` (yeniden deneme ve `log-raw-dlq`), `PatternRegistry` ve `LogParser` zinciri, `SeverityClassifier`, `MessageNormalizer`, `LogGroupingService`, `LogEntry` (`log_entries_scoped`), `LogErrorProducer` (`log-errors`), `RealtimeLogPublisher` (Redis) |
| `analyzer` | `common`, `processor` | `LogErrorConsumer` (`log-errors`), `AnalysisThrottle`, `AnalyzerService`, `RuleBasedEngine` ve 6 yerleşik `AnalysisRule`, `AiAnalysisEngine` (OpenAI), `DeploymentCorrelator`, `Analysis` / `Deployment` modelleri, `log-analysis` üretimi |
| `api` | `common`, `collector`, `processor`, `analyzer` | `FaultLensApiApplication`, REST denetleyicileri, güvenlik filtre zinciri, OAuth2 (Google), hesap/davet/çalışma alanı yönetimi, HTTP/OTLP ingest, alarm kural motoru ve teslimatı, WebSocket sunucusu, Redis aboneleri, kota ve bakım işleri, Flyway göçleri |

---

## `api` Modülü Paket Haritası

`api` modülü `com.faultlens.api` kök paketi altında alan bazlı paketlere ayrılır.

<details>
<summary><code>com.faultlens.api</code> paket listesini genişlet (21 paket)</summary>

| Paket | İçerik ve sorumluluk |
| --- | --- |
| `com.faultlens.api` | `FaultLensApiApplication` (`@EnableAsync`, `@EnableKafka`, `@EnableScheduling`, `@EnableResilientMethods`, `@EntityScan`, `@EnableJpaRepositories`) |
| `com.faultlens.api.account` | Hesap kayıt, e-posta doğrulama/değiştirme (`EmailChangeService`, `EmailPolicy`), şifre/kullanıcı adı politikaları, `AuthTokenService`, `AccountDeletionService`, `AccountRecovery`, `AccountPasswordLock`, `AuthRateLimiter`, `IdentityHasher`, `ClientIpResolver`, `AuthProperties` |
| `com.faultlens.api.alarm` | `AlarmRuleEvaluator`, `AlarmRuleCache`, `AlarmPatterns` (RE2/J doğrulama/derleme), `RuleWindowCounter`, `AlarmDeduplicator`, `AlarmRulesChangedEvent` |
| `com.faultlens.api.config` | `DataSourceConfig`, `TenantAwareDataSource`, `MaintenanceDataSourceProperties`, `SecretCipherConfig`, `OpenApiConfig`, `JacksonNamingIntrospector`, `RedisConfig`, `CorsConfig`, `DatabaseInitializer`, `DatabaseLockCheck`, `DatabaseLockConfig`, `ProjectMoveGuard`, `TenantTaskDecorator`, `KafkaTopicConfig`, `KafkaLagMonitor`, `KafkaObservabilityConfig`, `ObservationFilterConfig` |
| `com.faultlens.api.controller` | REST denetleyicileri (`AuthController` ve log, kaynak, analiz, alarm, dağıtım, API anahtarı, çalışma alanı, platform, hesap uçları) |
| `com.faultlens.api.dto` | İstek/yanıt DTO'ları ve standart `ErrorEnvelope` |
| `com.faultlens.api.exception` | `GlobalExceptionHandler`, `ServiceUnavailableException`, `UnauthorizedException` |
| `com.faultlens.api.ingest` | `IngestController` (`/api/v1/ingest/logs`, `/v1/logs`), `IngestService`, `JsonLogDecoder`, `OtlpLogDecoder`, `IngestSlots`, `ExpansionBudget`, `EventSizeLimit` |
| `com.faultlens.api.kafka` | `AnalysisEventListener` (`log-analysis` tüketicisi), `AlarmCooldown` |
| `com.faultlens.api.mail` | `SmtpAccountMailer`, `AccountMailDispatcher` (commit sonrası asenkron gönderim), `AccountMailExecutor`, `MailTemplates` (Thymeleaf) |
| `com.faultlens.api.mapper` | `ApiDtoMapper` (varlık → DTO eşlemesi) |
| `com.faultlens.api.model` | `UserAccount`, `Alarm`, `AlarmRule`, `AlarmChannel`, `AlarmRuleType`, `ApiKey`, `NotificationSettings`, `SystemSettings`, `LogGroupEventType` |
| `com.faultlens.api.notification` | `InAppChannel`, `SlackChannel`, `EmailChannel`, `WebhookChannel`, `WebhookHttpClient` (Apache HttpClient 5), `ProjectAudienceLoader`, `ProjectWarningThrottle` |
| `com.faultlens.api.oauth` | Google OIDC + PKCE akışı: `UserIdentity`, `GoogleAccountLinker`, `OAuthSuccessHandler`, `OAuthCookieFactory`, `RedisAuthorizationRequestRepository`, `OAuthLinkIntentStore` |
| `com.faultlens.api.quota` | `QuotaService`, `RedisDailyLineQuota`, `WorkspaceQuotaNoticeJob`, `QuotaNoticeStore`, `JdbcSourceQuota` |
| `com.faultlens.api.redis` | `RealtimeLogListener` (`log-realtime:*`), `MembershipChangeListener` (`membership-changed`) |
| `com.faultlens.api.repository` | `UserAccountRepository`, `AlarmRepository`, `AlarmRuleRepository`, `ApiKeyRepository`, şifreli repo parçaları |
| `com.faultlens.api.security` | `SecurityConfig`, `ApiKeyAuthFilter`, `JwtAuthFilter`, `TenantFilter`, `ProjectScopedChain`, `ProjectPaths`, `JwtService`, `RefreshTokenStore`, `RefreshCookieFactory`, `LoginAttemptLimiter`, `ApiKeyRateLimiter`, `ApiKeyScope` |
| `com.faultlens.api.service` | `AuthService`, `ApiKeyService`, `AlarmDispatcherService`, `AlarmNotifier`, `GroupStateMachine`, `LogGroupLifecycleService`, `InAppNotificationService`, `SlackNotificationService`, `LogPartitionMaintenance`, `LogRetentionJob`, `SystemSettingsService` |
| `com.faultlens.api.workspace` | `Workspace`, `Project`, `WorkspaceCatalog`, `MembershipService`, `ProjectAccessSql`, `WorkspaceInvitations`, `WorkspacePurgeJob`, `DefaultWorkspaceMembership`, `MembershipChangePublisher`, `SuperOwners` |
| `com.faultlens.api.ws` | `WebSocketConfig`, `LogWebSocketHandler`, `JwtHandshakeInterceptor`, `ProjectSessions`, `SessionAccessGuard` |

</details>

---

## Veri Akış Hattı (Pipeline)

Toplayıcılardan ve HTTP/OTLP ingest uçlarından gelen tüm olaylar aynı `log-raw` Kafka topiğinde birleşir. Böylece ayrıştırma, gruplama, canlı yayın, kural alarmları ve kök neden analizi kaynağın türünden bağımsız biçimde tek hattan ilerler.

Aşağıdaki iki diyagram, gerçek Kafka topic adları, tüketici grupları, Redis Pub/Sub kanalı ve PostgreSQL yazma noktalarıyla uçtan uca veri akışını iki aşamada gösterir:

**1. Toplama, işleme, canlı yayın ve kural alarmları (`log-raw`):**

```mermaid
flowchart TB
    Sources["Toplayıcılar<br/>Docker / K8s / SSH / File"] --> Prod["LogEventProducer"]
    Ingest["HTTP JSON ve OTLP<br/>/api/v1/ingest/logs, /v1/logs"] --> Prod
    Prod --> Raw["Kafka: log-raw"]

    Raw -->|"grup: faultlens-processor<br/>batch=100, concurrency=3"| Batch["LogEventBatchProcessor"]
    Batch -->|"parse hatası / 3 deneme"| DLQ["Kafka: log-raw-dlq"]
    Batch --> Proc["LogProcessorService<br/>Ayrıştır, Grupla, Kaydet"]

    Proc --> PG[("PostgreSQL 18<br/>log_entries_scoped, log_groups")]
    Proc -->|"AFTER_COMMIT"| AfterCommit["LogProcessedEventListener<br/>ve AlarmRuleEvaluator"]

    AfterCommit -->|"log-realtime:{projectId}"| Redis[("Redis Pub/Sub")]
    Redis --> WS["WebSocket /ws/logs"]
    AfterCommit -->|"THRESHOLD / PATTERN<br/>NEW_GROUP / REGRESSION"| Disp["AlarmDispatcherService"]
    AfterCommit -->|"ERROR/CRITICAL<br/>IGNORED değilse"| ErrTopic["Kafka: log-errors"]
```

**2. Hata analizi ve analiz tabanlı alarmlar (`log-errors` → `log-analysis`):**

```mermaid
flowchart TB
    ErrTopic["Kafka: log-errors"] -->|"grup: faultlens-analyzer"| AnCons["LogErrorConsumer<br/>+ AnalysisThrottle"]
    AnCons --> AnSvc["AnalyzerService"]
    AnSvc --> PG[("PostgreSQL 18<br/>analyses")]
    AnSvc -->|"AFTER_COMMIT"| AnTopic["Kafka: log-analysis"]
    AnTopic -->|"grup: faultlens-api-alarms"| AlCons["AnalysisEventListener<br/>+ AlarmCooldown"]
    AlCons --> Disp["AlarmDispatcherService"]
    Disp --> PGAl[("PostgreSQL 18<br/>alarms")]
```

### Kafka Topikleri, Tüketici Grupları ve Yeniden Deneme Politikası

| Topic | Üretici | Tüketici / Grup | Yapılandırma ve Hata Yönetimi |
| --- | --- | --- | --- |
| `log-raw` | `LogEventProducer` (`acks=all`, `retries=3`, `enable.idempotence=true`, anahtar: `podName` → `sourceId` → `event.id`) | `LogEventConsumer` (`faultlens-processor`) | Toplu tüketim (`max.poll.records=100`, `fetch.max.wait.ms=500`, `concurrency=3`). `LogEventBatchProcessor` partiyi proje bazında böler; her proje için ayrı işlemde en fazla 3 deneme (1 s aralıklı, toplam 120 s bütçe) yapar. DLQ gönderimi veya kesinti başarısız olursa `DefaultErrorHandler` (`FixedBackOff(1000ms, UNLIMITED)`) yeniden dener. |
| `log-raw-dlq` | `LogEventBatchProcessor` (`processorLogEventKafkaTemplate`, `max.block.ms=5000`) | Operatör incelemesi / yeniden işleme | Ayrıştırma hatası (`Exception \| StackOverflowError`), çözümlenemeyen tenant kapsamı veya 3 denemede başarısız proje parçaları commit sonrası 10 s teslim süresiyle buraya yazılır (`faultlens_logs_dlq_total`). |
| `log-errors` | `LogErrorProducer` (`logEntryKafkaTemplate`, `max.block.ms=5000`, `TenantKafkaHeaders` taşır) | `LogErrorConsumer` (`faultlens-analyzer`) | Yalnızca `ERROR`/`CRITICAL` ve `IGNORED` olmayan grupların kayıtları commit sonrası (10 s bütçe ile) gönderilir. Proje+grup başına saatte en fazla 1 otomatik analiz çalışır (`AnalysisThrottle`). |
| `log-analysis` | `AnalyzerService` (`TenantKafkaHeaders` taşır, analiz commit'i sonrası) | `AnalysisEventListener` (`faultlens-api-alarms`) | `AlarmCooldown` (varsayılan 15 dk, proje+grup başına) geçilirse `AlarmDispatcherService.dispatchAlarm` çağrılır. |

`log-errors` (`concurrency=3`) ve `log-analysis` (`concurrency=1`) tüketicileri hata durumunda 1 s aralıkla toplam 3 kez dener, ardından kaydı loglayıp atlar (DLQ yoktur). `log-raw` ve `log-errors` 3, `log-raw-dlq` ve `log-analysis` 1 bölümle oluşturulur (`KafkaTopicConfig`; aynı sınıf henüz kullanılmayan `deployment-events` topiğini de açar).

---

## Log Alımı (HTTP ve OTLP Ingest)

Uygulamalar veya OpenTelemetry Collector, logları doğrudan iki uç noktadan gönderebilir. Her iki uç nokta **yalnızca** `logs:ingest` kapsamına sahip ve bir `HTTP` kaynağına bağlı API anahtarıyla çağrılabilir; kullanıcı JWT'si `403 ACCESS_DENIED` alır.

| Uç nokta | İçerik türleri | Başarı yanıtı |
| --- | --- | --- |
| `POST /api/v1/ingest/logs` | `application/json` (tek kayıt, dizi veya `{"logs": [...]}`) | `202 Accepted` — `{"data": {"accepted": n}}` |
| `POST /v1/logs` | `application/x-protobuf` veya `application/json` (OTLP `ExportLogsServiceRequest`) | `200 OK` — boş `ExportLogsServiceResponse` |

### Sıkıştırma, Sınırlar ve Koruma Katmanları

- **Gzip desteği:** Hem `POST /v1/logs` hem `POST /api/v1/ingest/logs` `Content-Encoding: gzip` başlığını kabul eder. 5 MB gövde sınırı hem iletilen sıkıştırılmış gövde hem de açılmış gövde için ayrı ayrı uygulanır; `gzip` dışındaki kodlamalar `415 UNSUPPORTED_ENCODING` ile reddedilir.
- **Nginx ve bellek koruması:** `deploy/nginx.conf`, `/v1/logs` ve `/api/v1/ingest/logs` yollarında 5 MB gövdeye izin verir, `/v1/logs` yolunu backend'e yönlendirir ve adres başına eşzamanlı bağlantıları sınırlar (genel `300`, `/ws` için ayrı `300`, ingest yolları için ayrı `20`). `docker-compose.prod.yml`, backend konteyner belleğini `BACKEND_MEMORY` değişkeniyle (varsayılan `3g`) sınırlar.
- **Hep ya da hiç doğrulama:** İstek bir bütün olarak doğrulanır, tüm kayıtlar için günlük satır kotası ayrılır ve Kafka tüm kayıtları onayladıktan sonra yanıt dönülür. Kafka zaman aşımında gönderilemeyen/hata alan kayıtların kota satırları iade edilir.
- **Metin ve zaman damgası temizliği:** `LogTextSanitizer` tüm metin ve özniteliklerden `\u0000` (NUL) baytlarını temizler ve `VARCHAR(255)` metadata alanlarını (`service_name`, `namespace`, `pod_name`, `container_name`, `cluster`) surrogate çiftlerini bölmeden 255 karakterle sınırlar. `LogTimestamps.normalize`, eksik, 1970 öncesi veya sunucu saatinden 1 günden ileri zaman damgalarını şimdiki zamanla değiştirir.

| Sınır / Mekanizma | Varsayılan | Özellik | Aşıldığında yanıt |
| --- | --- | --- | --- |
| Gövde boyutu (ham ve açılmış) | 5 MB (5.242.880 bayt) | `faultlens.ingest.max-body-bytes` | `413 PAYLOAD_TOO_LARGE` |
| İstek başına kayıt sayısı | 5.000 | `faultlens.ingest.max-records` | `413 TOO_MANY_RECORDS` |
| Genişletilmiş bellek bütçesi | 32 MiB (`ExpansionBudget`) | `faultlens.ingest.max-expanded-bytes` | `413 PAYLOAD_TOO_LARGE` |
| Tekil Kafka olayı JSON boyutu | 1.000.000 bayt (`EventSizeLimit`) | Sabit | `413 RECORD_TOO_LARGE` |
| Mesaj / stack trace kırpma | 65.536 karakter | `faultlens.ingest.max-message-chars` | Kırpılır (`…`) |
| Eşzamanlı istek (örnek / çalışma alanı) | 4 / 2 (bekleme 2 s; kuyruk 16 / 4) | `faultlens.ingest.max-concurrent-requests`, `...-per-workspace` | `429 INGEST_BUSY` + `Retry-After: 1` |
| Kafka onay zaman aşımı | 5.000 ms | `faultlens.ingest.kafka-timeout-ms` | `503 INGEST_UNAVAILABLE` + `Retry-After` |
| API anahtarı hız sınırı | 600 istek / dk | `faultlens.api-keys.rate-limit-per-minute` | `429 RATE_LIMITED` + `Retry-After` |
| Çalışma alanı günlük satır kotası | Tür bazlı (`system_settings`) | Dinamik (DB + Redis) | `429 QUOTA_EXCEEDED` + `Retry-After` |

Hata kodları ve OTLP alan eşlemesinin tam listesi için [docs/API.md](docs/API.md) ve [INTEGRATION_GUIDE.md](../INTEGRATION_GUIDE.md) belgelerine bakın.

---

## Toplayıcılar (Collectors)

`CollectorOrchestrator`, etkin log kaynaklarının yaşam döngüsünü ayrı daemon iş parçacıklarında (`faultlens-collector-*`) yönetir.

| `LogSourceType` | Adaptör | Host kaynağı mı? | Çalışma biçimi ve devam (resume) davranışı |
| --- | --- | --- | --- |
| `DOCKER` | `DockerAdapter` | Evet | `docker-java` + `zerodep` transport ile container stdout/stderr akışını izler. `lastSeenAt` değerini Docker `since` parametresi (saniye hassasiyetinde) olarak kullanır. Compose dosyalarında salt okunur `docker-socket-proxy` üzerinden bağlanır. |
| `KUBERNETES` | `KubernetesAdapter` | Evet | `fabric8` istemcisiyle namespace içindeki pod'ları 30 saniyede bir (`faultlens.collector.k8s.reconnect-interval-seconds`) yoklar; her pod için son zaman damgasından (`sinceTime`) sonraki satırları `getLogReader()` ile satır satır okur. `@Retryable` (`maxRetries=2`, `delay=5000ms`, `multiplier=2.0`) kullanır. |
| `SSH` | `SshAdapter` | Hayır* | `mwiede/jsch` ile uzak sunucuda `mode=file` veya `mode=docker` çalıştırır. Zorunlu TOFU host key parmak izi (`SHA256:...`), `privateKeyPath` reddi ve `SshTargetPolicy` SSRF koruması uygular. *Özel/dahili adreslere yalnızca `SSH_ALLOW_PRIVATE_TARGETS=true` **ve** çalışma alanında `allow_host_sources=true` olduğunda izin verir. |
| `LOCAL_FILE` | `LocalFileAdapter` | Evet | `ResumableLogSourceAdapter` uygular; `RandomAccessFile` ile satır sonunu takip eder, dosya rotasyonu/küçülmesinde başa döner. Yalnızca `COLLECTOR_FILE_ALLOWED_DIRS` altındaki yolları kabul eder. |
| `HTTP` | Yok (itme tabanlı) | Hayır | Adaptör veya Redis lease kullanmaz; `IngestService` üzerinden `recordPushed` ile sağlık ve `lastSeenAt` güncellenir. |
| `CICD` | Yok | Hayır | Enum'da tanımlıdır; CI/CD dağıtım olayları `POST /api/v1/deployments` üzerinden kaydedilir. |

### Çoklu Örnek Koordinasyonu ve Güvenlik Sınırları

- **Redis Lease (`SourceLeaseManager`):** `faultlens:collector:lease:{sourceId}` anahtarıyla (TTL `30s`, yenileme `heartbeat=10s`, uzlaştırma `reconcile=15s`) her kaynağı aynı anda tek bir backend örneği toplar. Yenileme ve bırakma Lua betikleriyle atomik olarak yalnızca sahip örnek tarafından yapılır; Redis erişilemezse tek örnekli kurulumların durmaması için fail-open çalışır.
- **Çok satırlı birleştirme (`MultilineAggregator`):** Adaptörlerden satır satır gelen stack trace ve devam satırlarını (`\t`, `Caused by:`, `Suppressed:`, `... N more` veya zaman damgasız devam satırları) tek olayda toplar; 500 ms boşta kalma (her 250 ms'de kontrol), 500 satır veya 64 KB sınırında gönderir.
- **Satır uzunluğu sınırı (`BoundedLineReader`):** Tüm adaptörlerde satır başına üst sınır 65.536 karakter (veya `LocalFileAdapter` için bayt) olarak uygulanır; kalan kuyruk tamponlanmadan atlanır.
- **Host kaynak izni:** `DOCKER`, `LOCAL_FILE` ve `KUBERNETES` yalnızca `workspaces.allow_host_sources=true` olan çalışma alanlarında (varsayılan çalışma alanı dışında yalnızca operatörün DB'de açtıkları) çalışır; aksi hâlde API `403 SOURCE_TYPE_NOT_ALLOWED` döner, çalışan kaynaklar en geç 15 s içinde durdurulur.
- **Ölümcül SSH hataları:** `HOST_KEY_MISMATCH`, `SSH_AUTH_FAILED`, `SSH_INVALID_KEY` ve `SSH_TARGET_NOT_ALLOWED` hatalarında kaynak durdurulur (halted) ve düzenleme ya da başarılı bağlantı testine kadar yeniden denenmez; geçici ağ hataları `10s` → `300s` üstel geri çekilmeyle yeniden denenir.

---

## Ayrıştırma, Gruplama ve Sınıflandırma

`LogProcessorService`, her proje partisi içinde önce ayrıştırma ve sınıflandırma yapar, ardından gruplama ve toplu kayıt uygular. Tek bir olayda oluşan `Exception` veya `StackOverflowError` yalnızca o olayı commit sonrası `log-raw-dlq`'ya yönlendirir; partideki diğer olaylar ve kiracılar etkilenmez.

### Ayrıştırıcı Öncelik Zinciri (`PatternRegistry`)

| Öncelik | Ayrıştırıcı | Ne tanır |
| --- | --- | --- |
| `5` | `SpringBootLogParser` | Spring Boot / Logback satırları (Boot 2/3 ve ISO zaman damgalı Boot 3.2+ biçimleri); seviye, uygulama, iş parçacığı, logger, mesaj ve ekli stack trace'i ayırır. `JavaStackTraceParser`'dan önce çalışarak istisna taşıyan `WARN` satırlarının seviyesini korur. |
| `10` | `JavaStackTraceParser` | Tam nitelikli istisna başlıkları (`...Exception/Error/Throwable`), `at ...(...)` yığın çerçeveleri veya `Caused by:` blokları (`ERROR`). |
| `20` | `NginxLogParser` | Nginx combined erişim logları (`5xx` → `ERROR`, `4xx` → `WARN`, diğerleri → `INFO`). |
| `999` | `GenericLogParser` | Her olayı kabul eden yedek ayrıştırıcı; tam sözcük eşleşmesiyle (`CRITICAL\|FATAL`, `ERROR`, `WARN\|WARNING`, `DEBUG`) seviye belirler. |

Tüm yerleşik regex'ler doğrusal zamanlı (possessive quantifier ve sınırlı tekrar) yazılmıştır. `SpringBootLogParser`, `NginxLogParser` ve `GenericLogParser` taraması 8.192 karakter (`JavaStackTraceParser` doğrusal regex'lerle tüm metni tarar), normalizasyon ise 65.536 karakterle sınırlandırılır (`LogTextLimit`), ancak saklanan `message`, `raw_line` ve `stack_trace` değerleri tam tutulur.

### Sınıflandırma ve Parmak İzi Gruplama

- **`SeverityClassifier`:** Kaynak seviyesini ve ayrıştırıcı seviyesini karşılaştırır, yüksek olanı seçer (`Severity.max`). Etiketlerde veya ayrıştırıcı metaverisinde `stream=STDERR` varsa seviye en az `WARN` yapılır.
- **`MessageNormalizer`:** Zaman damgalarını (`<ts>`), UUID'leri (`<uuid>`), e-postaları (`<email>`), IPv4/port'ları (`<ip>`), hex değerleri (`<hex>`), sayıları (`<n>`) ve çoklu boşlukları normalleştirir.
- **`LogGroupingService`:** SHA-256 parmak izi, stack trace varsa normalize edilmiş `stackTrace` üzerinden, yoksa `severity + ":" + normalize edilmiş mesajın ilk 200 karakteri` üzerinden hesaplanır. Birleştirilmiş (`merged_into_id`) gruplar kilit alınmadan önce tek bir indeksli sorguyla hedef parmak izine yönlendirilir. Tüm parmak izleri `TreeMap` ile deterministik sırada işlenerek PostgreSQL 18 `INSERT ... ON CONFLICT (project_id, fingerprint) DO UPDATE ... RETURNING old.status, new.status` ile deadlock'suz güncellenir.

### Log Grubu Durum Makinesi

Manuel geçişler `PATCH /api/v1/logs/groups/{id}` (EDITOR/ADMIN) üzerinden `GroupStateMachine` ile doğrulanır ve `WHERE status = ?` optimistik kilidiyle (`409 GROUP_STATUS_CONFLICT`) güncellenir. Sistem geçişleri (`REGRESSED`, `UNIGNORED`) doğrudan `LogGroupingService` upsert SQL deyiminin içinde gerçekleşir; ayrıntılar için [ADR 0004](docs/adr/0004-log-group-lifecycle.md).

Aşağıdaki durum diyagramı `GroupStateMachine` ve `LogGroupingService` içindeki tüm geçerli durum geçişlerini gösterir.

```mermaid
stateDiagram-v2
    [*] --> UNRESOLVED : Yeni parmak izi (CREATED)
    UNRESOLVED --> RESOLVED : Manuel (RESOLVED)
    UNRESOLVED --> IGNORED : Manuel, opsiyonel ignore_until (IGNORED)
    RESOLVED --> UNRESOLVED : Manuel (REOPENED)
    RESOLVED --> UNRESOLVED : resolved_at sonrası yeni kayıt (REGRESSED)
    RESOLVED --> IGNORED : Manuel (IGNORED)
    IGNORED --> UNRESOLVED : Manuel (REOPENED)
    IGNORED --> UNRESOLVED : ignore_until süresi dolunca yeni kayıt (UNIGNORED)
    IGNORED --> RESOLVED : Manuel (RESOLVED)
    IGNORED --> IGNORED : Farklı ignore_until ile manuel (IGNORED)
```

`IGNORED` durumundaki grupların kayıtları saklanır ve canlı akışa gönderilir ancak alarm ve analiz üretmez. `RESOLVED` bir grup yeni bir kayıtla açıldığında `regression_count` artırılır, `log_group_events` zaman çizelgesine `REGRESSED` yazılır ve `LogGroupRegressedEvent` yayımlanır.

---

## Analiz ve Alarm Motorları

### Analiz Motoru

Otomatik analiz `log-errors` topiğinden beslenir; proje başına saatte 30 istekle sınırlandırılmış manuel tetikleme `POST /api/v1/analyses/trigger/{groupId}` (EDITOR/ADMIN) ile yapılır. `AnalyzerService.analyze` ve `analyzeGroup`, uzun sürebilen dış AI çağrısı sırasında veritabanı bağlantısı veya işlem tutmamak için `Propagation.NOT_SUPPORTED` kullanır: veriyi kısa salt okunur işlemde yükler, motorları bağlantısız çalıştırır, sonucu ikinci kısa işlemde grubun hâlâ var olduğunu doğrulayıp dağıtım korelasyonuyla birlikte kaydeder ve commit sonrası `log-analysis` topiğine yazar.

Aşağıdaki akış diyagramı, hata kaydının analizden geçip sonuç üretme ve dağıtımla ilişkilendirilme kararlarını gösterir.

```mermaid
flowchart TD
    In["log-errors kaydı<br/>LogErrorConsumer"] --> Scope{"Proje kapsamı<br/>çözümlendi mi?"}
    Scope -->|Hayır| Drop["Atla ve metrik artır"]
    Scope -->|Evet| Win{"Son 1 saatte analiz<br/>veya Redis throttle?"}
    Win -->|Evet| Skip["Tekrarı atla"]
    Win -->|Hayır| Load["Kısa RO TX: grup ve<br/>AI tercihini yükle"]
    Load --> Rule["RuleBasedEngine<br/>6 kural, öncelik sırası"]
    Load --> AiCheck{"AI_ENABLED + key<br/>ve preferAi?"}
    AiCheck -->|Evet| Ai["AiAnalysisEngine<br/>OpenAI gpt-4o-mini, 10s"]
    AiCheck -->|Hayır| Pick["En yüksek güven skorlu<br/>sonucu seç"]
    Rule --> Pick
    Ai --> Pick
    Pick --> Corr["DeploymentCorrelator<br/>0-30dk: 0, 31-120dk: -0.3"]
    Corr --> Save["Kısa RW TX:<br/>analyses tablosuna kaydet"]
    Save --> Pub["Kafka: log-analysis<br/>TenantKafkaHeaders ile"]
```

**Yerleşik kurallar (`RuleBasedEngine`, düşük öncelik ilk çalışır):**

| Öncelik | Kural sınıfı | Eşleştiği kalıplar | Güven skoru |
| --- | --- | --- | --- |
| `10` | `NullPointerRule` | `NullPointerException` | `0.90` |
| `15` | `StackOverflowRule` | `StackOverflowError` | `0.95` |
| `20` | `OutOfMemoryRule` | `OutOfMemoryError`, `OutOfMemory` | `0.95` |
| `25` | `DatabaseConnectionRule` | `SQLException`, `could not acquire connection`, `too many connections`, `Connection pool exhausted` | `0.88` |
| `30` | `ConnectionTimeoutRule` | `Connection refused`, `Connection timed out`, `SocketTimeoutException`, `ConnectException` | `0.85` |
| `35` | `ClassNotFoundRule` | `ClassNotFoundException`, `NoClassDefFoundError` | `0.90` |

Hiçbir kural eşleşmezse `AnalysisResult.unknown()` (`confidenceScore = 0.1`) döner. AI motoru etkinse yalnızca `ai.confidenceScore > ruleConfidence` olduğunda AI sonucu seçilir; OpenAI hata verirse veya zaman aşımına uğrarsa kural sonucu kullanılır. `DeploymentCorrelator`, olay zamanından önceki son proje dağıtımına bakar: `<= 30 dk` ise ceza uygulanmaz (`0.0`), `31–120 dk` ise güven skorundan `0.3` düşülür, `> 120 dk` ise korelasyon kurulmaz.

### Alarm Motoru ve Teslim Akışı

Alarmlar iki yoldan üretilir:

1. **Analiz tabanlı alarmlar (`AnalysisEventListener`):** `log-analysis` topiğindeki sonuçlar proje+grup başına `AlarmCooldown` (varsayılan 15 dk, Redis `SET NX EX`) kontrolünden geçer; güven skoru `> 0.8` ise `CRITICAL`, aksi hâlde `ERROR` olarak kaydedilir ve tüm kanallara (`IN_APP`, `SLACK`, `EMAIL`, `WEBHOOK`) iletilir.
2. **Operatör tanımlı kurallar (`AlarmRuleEvaluator`):** `LogProcessedEvent`, `LogGroupCreatedEvent` ve `LogGroupRegressedEvent` (`AFTER_COMMIT`) olayları üzerinde proje bazlı önbellekten (`AlarmRuleCache`, 30 s TTL, en fazla 1.000 proje) değerlendirilir:
   - `THRESHOLD`: `RuleWindowCounter` ile `windowSec` içinde en az `threshold` eşleşme.
   - `PATTERN`: RE2/J (`AlarmPatterns`) ile doğrusal zamanlı eşleşme (kayıt başına ilk 65.536 karakter, derlenmiş program üst sınırı 1.000 komut, parti başına toplam 2 s değerlendirme bütçesi; lookaround, backreference, possessive quantifier ve `[...&&...]` kayıt anında `400 INVALID_ALARM_RULE` ile reddedilir).
   - `NEW_GROUP`: kuralın kaynak ve minimum seviye koşulunu sağlayan yeni log grubu.
   - `REGRESSION`: `RESOLVED` durumundaki grubun yeniden açılması (her regresyon sayısı için ayrı tekilleştirme anahtarı).

Aşağıdaki diyagram, alarm üretiminden eşzamansız kanal teslimine kadar olan akışı ve proje bazlı koruma sınırlarını gösterir.

```mermaid
flowchart TD
    AnEv["Kafka: log-analysis<br/>AnalysisEventListener"] --> Cool["AlarmCooldown<br/>15 dk, proje+grup"]
    ProcEv["AFTER_COMMIT olayları<br/>LogProcessed / Created / Regressed"] --> Eval["AlarmRuleEvaluator<br/>+ AlarmRuleCache 30s"]
    Eval --> Dedup["AlarmDeduplicator<br/>kural cooldown"]

    Cool --> Disp["AlarmDispatcherService<br/>alarms tablosuna kaydet"]
    Dedup -->|"REQUIRES_NEW"| Disp

    Disp --> Notif["AlarmNotifier @Async"]
    Notif --> InApp["Proje kanalı: IN_APP<br/>WebSocket sendToProject"]
    Notif --> InFlight{"Proje uçuş sınırı<br/>max 500 alarm?"}
    InFlight -->|Dolu| Drop["Kişisel bildirimi düşür<br/>notifications.dropped"]
    InFlight -->|Uygun| Aud["ProjectAudienceLoader<br/>erişimli kullanıcılar"]
    Aud --> Lim{"Proje Semaphore<br/>max 20 eşzamanlı, 30s"}
    Lim -->|Zaman aşımı| Drop
    Lim -->|Alındı| Retry["En fazla 3 deneme<br/>2s * deneme geri çekilme"]
    Retry --> Slack["SLACK: WebhookHttpClient"]
    Retry --> Webhook["WEBHOOK: WebhookHttpClient"]
    Retry --> Mail["EMAIL: SMTP<br/>yalnızca doğrulanmış adres"]
```

- **Doğrulanmış e-posta kuralı:** `ProjectAudienceLoader`, yalnızca `users.email_verified_at IS NOT NULL` olan alıcıların e-posta adresini doldurur; doğrulanmamış hesapların diğer kanalları (Slack, webhook, uygulama içi) çalışmaya devam eder.
- **Sertleştirilmiş dış HTTP istemcisi (`WebhookHttpClient`):** Apache HttpClient 5 kullanır; bağlantı başına tek DNS çözümlemesi yapar ve `WEBHOOK_ALLOW_PRIVATE_HOSTS=false` iken herhangi bir özel/dahili IP dönerse bağlantıyı reddeder (`PublicAddressGuard`). Yönlendirme, otomatik tekrar, HTTP proxy, çerez ve bağlantı yeniden kullanımı kapalıdır; 5 s bağlantı zaman aşımı ve 10 s toplam süre sınırı içinde yalnızca HTTP durum satırını okuyup gövdeyi tüketmeden bağlantıyı kapatır.

Tasarım kararları: [ADR 0001 — alarm kural motoru](docs/adr/0001-alarm-rule-engine.md), [ADR 0002 — bildirim kanalları ve oturumlar](docs/adr/0002-notification-channels-and-sessions.md), [ADR 0003 — ölçekleme ve gözlemlenebilirlik](docs/adr/0003-scaling-and-observability.md).

---

## Gerçek Zamanlı Akış (Redis ve WebSocket)

Canlı loglar, uygulama içi alarmlar, kota bildirimleri ve grup atama bildirimleri WebSocket üzerinden (`/ws/logs`) iletilir. Çoklu backend örneklerinde yalnızca **canlı loglar** ve **üyelik değişiklikleri** Redis Pub/Sub ile tüm örneklere dağıtılır. Uygulama içi alarm, kota ve atama bildirimleri `InAppNotificationService` tarafından yalnızca bildirimi üreten örneğe bağlı soketlere gönderilir:

- **Canlı log yayını:** `LogProcessedEventListener` commit sonrası `RealtimeLogPublisher` ile Redis `log-realtime:{projectId}` kanalına JSON yayınlar. Her API örneğindeki `RedisConfig` (`PatternTopic("log-realtime:*")`) bunu `RealtimeLogListener` üzerinden `LogWebSocketHandler.sendToProject(projectId, payload)` ile yalnızca o projenin oturumlarına gönderir.
- **Yayın havuzu ve yavaş istemci koruması:** Her oturum `ConcurrentWebSocketSessionDecorator` (5 s gönderim zaman aşımı, 1 MB tampon) ile sarmalanır; yayın `ThreadPoolExecutor` (4–16 iş parçacığı, 5.000 kuyruk, `DiscardOldestPolicy`) üzerinde çalışır.
- **Kimlik doğrulama ve sınırlar:** Tarayıcılar WebSocket isteğine `Authorization` başlığı ekleyemediği ve query parametresi erişim loglarına sızacağı için JWT, `Sec-WebSocket-Protocol: bearer, <token>` alt protokolüyle gönderilir (`JwtHandshakeInterceptor`). `Origin` listesi `CORS_ORIGINS` ile aynıdır. `HandshakeLimitInterceptor` ve `ProjectSessions.tryRegister` küresel (`faultlens.ws.max-connections`, varsayılan `1000` → `503`) ve kullanıcı başına (`faultlens.ws.max-connections-per-user`, varsayılan `20` → `429`) oturum sınırlarını uygular. `?project={id}` olmadan açılan oturumlar yalnızca kullanıcıya özel bildirimleri (ör. kota bildirimi) alır.
- **Erişim kaybı ve token süresi:** Her 10 saniyede bir ping gönderilir ve süresi dolmuş token'a sahip oturumlar **`4401`** (`Token expired`) koduyla kapatılır. Üyelik değiştiğinde `MembershipChangePublisher` commit sonrası Redis `membership-changed` kanalına kullanıcı ID'sini yayınlar; `MembershipChangeListener` → `SessionAccessGuard` yetkisi kalkan oturumları hemen **`4403`** (`Project access lost`) ile kapatır. Pub/Sub mesajının kaybolma olasılığına karşı `SessionAccessGuard.recheckAll` her 5 saniyede bir (`faultlens.ws.access-recheck-ms`) tüm açık oturumları tek sorguda doğrular.

---

## Veri Modeli ve Bakım Görevleri

Şema Flyway ile (`api/src/main/resources/db/migration` ve eşzamanlı indeks oluşturan Java göçleri) yönetilir ve `spring.jpa.hibernate.ddl-auto=validate` ile başlangıçta doğrulanır.

Aşağıdaki iki varlık-ilişki diyagramı, göçlerde ve JPA varlıklarında doğrulanan ana tabloları ve temel sütunlarını iki alan hâlinde gösterir.

**1. Kimlik ve kiracı yönetimi:**

```mermaid
erDiagram
    workspaces ||--o{ projects : "has"
    workspaces ||--o{ workspace_members : "has"
    workspaces ||--o{ workspace_invitations : "has"
    users ||--o{ workspace_members : "joins"
    users ||--o{ project_members : "assigned"
    projects ||--o{ project_members : "grants"
    projects ||--o{ api_keys : "issues"

    workspaces {
        bigint id PK
        varchar slug UK
        varchar name
        varchar type
        boolean allow_host_sources
    }
    users {
        bigint id PK
        varchar username UK
        varchar email UK
        varchar role
        boolean platform_admin
    }
    workspace_members {
        bigint workspace_id PK
        bigint user_id PK
        varchar role
    }
    workspace_invitations {
        bigint id PK
        bigint workspace_id FK
        varchar email
        varchar role
        timestamptz expires_at
    }
    projects {
        bigint id PK
        bigint workspace_id FK
        varchar slug
        varchar name
        timestamptz deleted_at
    }
    project_members {
        bigint project_id PK
        bigint user_id PK
        varchar role
    }
    api_keys {
        bigint id PK
        bigint project_id FK
        varchar prefix UK
        varchar scopes
        bigint source_id
    }
```

**2. Loglar, analizler, dağıtımlar ve alarmlar:**

```mermaid
erDiagram
    log_sources ||--o{ log_groups : "produces"
    log_sources ||..o{ log_entries : "emits"
    log_groups ||..o{ log_entries : "groups"
    log_groups ||--o{ log_group_events : "records"
    log_groups ||--o{ log_group_comments : "has"
    log_groups ||--o{ analyses : "analyzed_by"
    deployments |o..o{ analyses : "correlates"
    alarm_rules ||--o{ alarms : "triggers"

    log_sources {
        bigint id PK
        bigint project_id FK
        varchar name
        varchar type
        boolean enabled
    }
    log_groups {
        bigint id PK
        bigint project_id FK
        varchar fingerprint
        varchar status
        bigint merged_into_id
    }
    log_entries {
        bigint id PK
        bigint project_id
        bigint source_id
        bigint group_id
        timestamptz timestamp
    }
    log_group_events {
        bigint id PK
        bigint project_id FK
        bigint group_id FK
        varchar type
        varchar actor
    }
    log_group_comments {
        bigint id PK
        bigint project_id FK
        bigint group_id FK
        varchar author
        text body
    }
    analyses {
        bigint id PK
        bigint project_id FK
        bigint log_group_id FK
        double confidence_score
        varchar engine_type
    }
    deployments {
        bigint id PK
        bigint project_id FK
        varchar service_name
        varchar version
        timestamptz deployed_at
    }
    alarm_rules {
        bigint id PK
        bigint project_id FK
        varchar name
        varchar type
        boolean enabled
    }
    alarms {
        bigint id PK
        bigint project_id FK
        bigint alarm_rule_id FK
        varchar severity
        varchar status
    }
```

**Bölümlü tablo notu ve diyagramlarda yer almayan yardımcı tablolar:**

- **`log_entries` (ve `log_entries_scoped` görünümü):** `timestamp` sütununa göre günlük aralıklı bölümlenmiş (`log_entries_YYYYMMDD` + `log_entries_default`) ana log tablosudur. Bölümlü üst tabloda yabancı anahtar taramasını önlemek için `projects`'e doğrudan FK yerine `workspace_id`, `project_id`, `source_id`, `group_id` sütunları ve `log_entries_scoped` görünümü + `workspace_scope` tetikleyicisi kullanılır. Proje kapsamlı arama için `btree_gin` + `pg_trgm` indeksleri (`V33`) ve bağlam sorgusu için `(source_id, pod_name, timestamp, id)` indeksi (`V26`) bölümlerde eşzamanlı oluşturulur.
- **Platform ve hesap tabloları:** `system_settings` (tekil kurulum ayarları ve kota sınırları), `platform_owners` (süper sahipler), `workspace_quota_notices` (günlük %80/%100 kota bildirimi tekilleştirme), `pending_registrations`, `notification_settings`, `user_identities`, `auth_tokens`.

### Otomatik Veritabanı Bakım Görevleri

Bu işler, şema sahibi bakım havuzu (`@Qualifier("maintenance")`) üzerinde çalışır; böylece uygulama rolü (`faultlens_app`) hiçbir zaman `log_entries` tablosuna veya `workspaces`/`projects` üzerinde `DELETE` yetkisine sahip olmaz:

- **`LogPartitionMaintenance`:** Uygulama başlangıcında (`ApplicationReadyEvent`) ve her gece `00:30 UTC`'de `faultlens_ensure_log_partitions` fonksiyonuyla bugün + 7 gün ileri günlük bölümleri oluşturur.
- **`LogRetentionJob`:** Her gece `03:00`'te `system_settings.log_retention_days` (varsayılan `30`, `0` = kapalı) süresini aşan günlük `log_entries` bölümlerini `DROP TABLE` (`lock_timeout=5s`) ile düşürür; kalan eski kayıtları, eski analizleri, çözülmüş eski alarmları ve kaydı kalmamış eski log gruplarını 5.000'lik parçalarla temizler.
- **`WorkspacePurgeJob`:** Her `faultlens.purge.interval` (varsayılan `PT1H`) periyodunda geri yükleme süresi (`faultlens.workspaces.purge-after-days`, varsayılan 30 gün) dolmuş geçici silinmiş çalışma alanlarını ve canlı çalışma alanlarındaki silinmiş projeleri (varsayılan çalışma alanı/proje ID `1` hariç) `ctid` ve bölüm bazında `10.000`'lik parçalarla kalıcı olarak siler; yalnızca silinen şirkete ait personel hesaplarını `AccountDeletionService` üzerinden kapatır ve `faultlens.purge.invitation-retention-days` (varsayılan 30 gün) geçmiş kabul edilmemiş davetleri temizler.

---

## Kiracı Ayrımı (Tenant Isolation)

Kiracı ayrımı **iki bağımsız kilit** üzerine kuruludur (ayrıntılar için [ADR 0005](docs/adr/0005-workspaces-and-tenancy.md) ve [deploy/APP_ROLE.md](../deploy/APP_ROLE.md)):

1. **Uygulama katmanı:**
   - Kullanıcı istekleri çalışacağı projeyi `X-FaultLens-Project` başlığında belirtir (`ProjectPaths` kapsamındaki proje bağımsız yollar hariç; eksikse `400 PROJECT_REQUIRED`, yetkisiz veya yoksa aynı yanıt `404 PROJECT_NOT_FOUND`). `TenantFilter`, `MembershipService` üzerinden üyeliği her istekte veritabanından okur ve kullanıcının global yetkilerini o projedeki etkin rolüyle değiştirir (çalışma alanı `OWNER`/`ADMIN` tüm projelerde `ADMIN`, `MEMBER` ise `project_members` rolünü alır).
   - API anahtarları (`ApiKeyAuthFilter`) kendi oluşturuldukları projenin kapsamına otomatik bağlanır ve `X-FaultLens-Project` başlığını yok sayar.
   - `ProjectScopedChain`, `TenantContext.runAs(workspaceId, projectId, ...)` ile `ThreadLocal<TenantScope>` kapsamını yalnızca istek zinciri boyunca bağlar (ASYNC dispatch'te devam ettirir); `@Async` işlerde `TenantTaskDecorator` kapsamı taşır.
   - Proje verisi repository'leri `JpaRepository` yerine daraltılmış arayüzler kullanır ve her sorguda `projectId` zorunludur (`ProjectRepositoryArchitectureTest`). Varlık güncellemeleri `@PartitionKey` (`project_id`) ve `ProjectMoveGuard` ile proje değiştirmeyi engeller.

2. **Veritabanı katmanı (PostgreSQL RLS + Kısıtlı Rol, V32):**
   - Uygulama, hiçbir tablonun sahibi olmayan ve `NOSUPERUSER NOBYPASSRLS` öznitelikli **`faultlens_app`** rolüyle (`DB_USER`/`DB_PASS`) bağlanır. Şema sahibi (`DB_OWNER_USER`/`DB_OWNER_PASS`) yalnızca Flyway, bölümleme, saklama ve kalıcı silme işlerinde (`faultlens.datasource.maintenance.*`, maksimum 2 bağlantılı ayrı Hikari havuzu) kullanılır.
   - `TenantAwareDataSource`, havuzdan alınan her bağlantıda `set_config('app.workspace_id', ..., false)`, `set_config('app.project_id', ..., false)` ve `set_config('app.system', ..., false)` çağrısını yapar (`spring.jpa.open-in-view=false` olduğundan bağlantı her zaman kapsam kurulduktan sonra alınır).
   - Dokuz proje tablosunda (`log_sources`, `log_groups`, `log_group_comments`, `log_group_events`, `analyses`, `alarms`, `alarm_rules`, `api_keys`, `deployments`) `project_scope` RLS politikası etkindir. `log_group_events` üzerinde ayrıca `events_update_system_only` kısıtlayıcı politikası bulunur (yalnızca hesap silme sırasında isim temizliği için sistem kapsamında `actor`/`payload` güncellenebilir).
   - `log_entries` üzerinde RLS trigram indeks kullanımını bozduğu için `faultlens_app`'in `log_entries` ve günlük bölümleri üzerinde **hiçbir doğrudan yetkisi yoktur**; tüm okuma/ekleme/silme işlemleri `WITH LOCAL CHECK OPTION` tanımlı `log_entries_scoped` görünümü ve `BEFORE INSERT` `workspace_scope` tetikleyicisi üzerinden yapılır.
   - `app.system = 'on'` sistem kapsamı yalnızca `SystemScopeTest` (ArchUnit) listesinde açıkça izin verilen 8 metot tarafından kullanılabilir (`CollectorOrchestrator.reconcile`, `ApiKeyService.verify`, `SourceProjectResolver.resolve`, `AccountGroupLocks.lockGroupsOf`, `AccountNameScrubber.replaceStoredNames`, `QuotaService.sourcesOf`, `SecretReencryptionJob.reencryptLogSourcesBatch`, `WorkspaceCatalog.disableWorkspaceSources`).

Aşağıdaki diyagram, bir HTTP isteğinin güvenlik filtrelerinden geçip PostgreSQL RLS ve görünüm kilidine ulaşana kadar izlediği yolu gösterir.

```mermaid
flowchart TD
    Req["HTTP İsteği"] --> KeyF["ApiKeyAuthFilter<br/>X-FaultLens-Key veya Bearer flk_..."]
    KeyF -->|"API anahtarı var"| KeyCheck["ApiKeyService.verify + kapsam<br/>+ ApiKeyRateLimiter"]
    KeyCheck -->|"Geçerli"| Scope["ProjectScopedChain<br/>TenantContext.runAs(ws, proj)"]
    KeyF -->|"API anahtarı yok"| JwtF["JwtAuthFilter<br/>Bearer JWT, pwd_change kontrolü"]
    JwtF --> TenF["TenantFilter<br/>ProjectPaths.requiresProject?"]
    TenF -->|"Proje gerekmez"| Ctrl["Controller / Service"]
    TenF -->|"Proje gerekir"| Mem["MembershipService.access<br/>X-FaultLens-Project"]
    Mem -->|"Yetkili"| Scope
    Scope --> Ctrl
    Ctrl --> DS["TenantAwareDataSource<br/>set_config app.workspace_id / project_id"]
    DS --> PG[("PostgreSQL: faultlens_app<br/>9 tablo RLS + log_entries_scoped")]
```

> **Not (Bağlantı havuzlayıcıları):** Kiracı bağlamı oturum ayarı olarak tutulduğu için PgBouncer veya benzeri bir proxy kullanılacaksa `faultlens_app` için **session mode** seçilmelidir (transaction mode kullanılamaz).

---

## Kimlik Doğrulama ve Yetkilendirme

### Erişim JWT'si ve Yenileme Çerezi

- **Erişim token'ı (`JwtService`):** HS256 imzalı, varsayılan **15 dakika** (`faultlens.jwt.expiration-ms=900000`) ömürlüdür. `sub` alanı değişmeyen sayısal kullanıcı ID'sidir; `username` ve `roles` ayrı claim olarak taşınır. Global `ADMIN` rolüne `ROLE_PLATFORM_ADMIN` eklenir, ancak proje yollarında `TenantFilter` bunu proje rolüyle değiştirir. `pwd_change=true` taşıyan token yalnızca `PUT /api/v1/auth/password`, `GET /api/v1/auth/profile`, `POST /api/v1/auth/refresh` ve `POST /api/v1/auth/logout` uçlarına erişebilir (diğer uçlar `403 PASSWORD_CHANGE_REQUIRED`, WebSocket `403`).
- **Yenileme çerezi (`RefreshCookieFactory`, `RefreshTokenStore`):** 32 baytlık opak token `faultlens_refresh` adlı `HttpOnly; SameSite=Strict; Path=/api/v1/auth` çerezinde taşınır (varsayılan `Secure=true`, TTL `P7D`). Redis'te yalnızca SHA-256 özeti `userId:epoch` olarak saklanır; her `/api/v1/auth/refresh` çağrısı token'ı atomik `GETDEL` ile tüketip aynı dönemle (`epoch`) yeni token üretir.
- **Fail-closed toplu iptal:** Şifre değişikliği, şifre sıfırlama, hesap silme ve `POST /api/v1/auth/sessions/revoke-all` işlemleri `faultlens:refresh-epoch:{userId}` sayacını atomik `INCR` ile artırır (`revokeAllStrict`); Redis erişilemezse işlem geri alınır ve `503 SERVICE_UNAVAILABLE` döner.
- **Giriş koruması:** `LoginAttemptLimiter`, aynı hesap (kullanıcı adı veya e-posta fark etmeksizin) veya bilinmeyen tanımlayıcı için 5 başarısız denemede 15 dakika kilitler (`429 LOGIN_LOCKED` + `Retry-After`). BCrypt doğrulaması transaction dışında yapılır (`Propagation.NOT_SUPPORTED`); ardından `AccountPasswordLock` ile satır kilidi altında hash tekrar doğrulanarak eşzamanlı şifre değişikliği yarışları önlenir. Bilinmeyen, şifresiz ve doğrulanmamış hesapların tümü aynı `401 AUTH_FAILED` yanıtını ve BCrypt işini üretir.
- **İlk `admin` hesabı (`DatabaseInitializer`):** Canlı platform yöneticisi yoksa `admin` oluşturulur; bilinen varsayılan parolalardan (`admin123`, `admin`, `password` veya V6 örnek hash) biri duruyorsa sıfırlanır. Parola `ADMIN_INITIAL_PASSWORD` değişkeninden alınır veya 20 karakterlik tek seferlik parola üretilip başlangıç loguna bir kez yazılır; ilk girişte değiştirilmesi zorunludur.

Aşağıdaki sıra diyagramı, oturum açma, yenileme rotasyonu ve dönem (epoch) tabanlı toplu iptal akışını gösterir.

```mermaid
sequenceDiagram
    participant Client as İstemci (Tarayıcı)
    participant API as AuthController / AuthService
    participant DB as PostgreSQL
    participant Redis as Redis

    Client->>API: POST /api/v1/auth/login (username, password)
    API->>DB: Hesabı oku (TX dışında)
    API->>Redis: Kilit kontrolü (faultlens:login-failures)
    API->>API: BCrypt doğrula
    API->>DB: FOR NO KEY UPDATE ile hash ve aktivasyon doğrula
    API->>Redis: SHA-256(refresh) -> userId:epoch kaydet (TTL P7D)
    API-->>Client: 200 OK (JWT 15dk) + Set-Cookie faultlens_refresh

    Client->>API: POST /api/v1/auth/refresh (Cookie: faultlens_refresh)
    API->>Redis: GETDEL faultlens:refresh:sha256 ve epoch kontrolü
    API->>DB: Güncel kullanıcı ve rolü oku
    API->>Redis: Yeni tek kullanımlık refresh token yaz (aynı epoch)
    API-->>Client: 200 OK (yeni JWT) + Set-Cookie yeni faultlens_refresh

    Client->>API: PUT /api/v1/auth/password veya POST /sessions/revoke-all
    API->>DB: Kullanıcı satırını kilitle ve güncelle
    API->>Redis: INCR faultlens:refresh-epoch:userId (fail-closed 503)
    API-->>Client: 200 / 204 (eski tüm yenileme token'ları geçersiz)
```

### Google OIDC + PKCE

`GOOGLE_CLIENT_ID` ve `GOOGLE_CLIENT_SECRET` birlikte tanımlandığında `@Order(1)` öncelikli durumsuz bir `SecurityFilterChain` (`/api/v1/auth/oauth2/**`) etkinleşir; boşsa bu uçlar `404` döner. Yetkilendirme isteği (PKCE `S256` `code_verifier` ve OIDC `nonce`) Redis'te 5 dakika tutulur ve `fl_oauth_state` (`HttpOnly; SameSite=Lax; Path=/api/v1/auth/oauth2`) çereziyle bağlanır. Redirect URI hiçbir zaman gelen istek başlıklarından türetilmez, yalnızca `API_PUBLIC_URL` üzerinden oluşturulur. Hesap eşleştirme ve bağlama kurallarının tamamı için [docs/GOOGLE_LOGIN.md](docs/GOOGLE_LOGIN.md) belgesine bakın.

### API Anahtarları (`/api/v1/api-keys`)

Yalnızca proje `ADMIN` kullanıcıları tarafından oluşturulabilir. Token biçimi `flk_<8-karakter-önek>_<32-karakter-gizli>` şeklindedir; veritabanında yalnızca önek ve SHA-256 özeti saklanır, tam token yalnızca oluşturma yanıtında bir kez gösterilir. İsteklerde `X-FaultLens-Key: flk_…` veya `Authorization: Bearer flk_…` başlığıyla gönderilir.

| Kapsam (`ApiKeyScope`) | İzin verilen uç noktalar | Not |
| --- | --- | --- |
| `deployments:write` | `POST /api/v1/deployments` | CI/CD dağıtım kaydı |
| `logs:ingest` | `POST /api/v1/ingest/**`, `POST /v1/logs` | Oluşturulurken bir `HTTP` kaynağına (`source_id`) bağlanması zorunludur |
| `logs:read` | `GET /api/v1/logs`, `GET /api/v1/logs/**` | Salt okunur log ve grup sorguları |
| `alarms:read` | `GET /api/v1/alarms`, `GET /api/v1/alarms/**` | Salt okunur alarm ve kural sorguları |

Kapsam dışı istekler `403 API_KEY_SCOPE`, geçersiz/iptal edilmiş/süresi dolmuş anahtarlar `401 INVALID_API_KEY`, anahtar başına dakikada 600 istek aşımı `429 RATE_LIMITED` alır.

---

## Gizli Verilerin Şifrelenmesi

`log_sources.config` içindeki gizli alanlar (`password`, `privateKey`, `passphrase` ve `SourceConfigSecrets.isSecretKey` ile eşleşen anahtarlar) ile `notification_settings` tablosundaki `slack_webhook` ve `webhook_url` sütunları veritabanına yazılmadan önce **AES-256-GCM** (`SecretCipher`) ile şifrelenir:

- **Biçim ve AAD:** Her yazmada 12 baytlık `SecureRandom` nonce ve 128-bit kimlik doğrulama etiketi üretilir (`enc:v1:<keyId>:<base64url>`). Şifreli metin, proje/kullanıcı ve JSON yolu AAD değerine (`log_source:<projectId>:<fieldPath>`, `notification_settings:<userId>:<column>`) bağlanır.
- **Başlangıç kuralı:** `dev`, `local` ve `test` Spring profilleri dışında geçerli 32 baytlık (Base64) `SECRETS_ENCRYPTION_KEY` olmadan backend **başlamaz** (asla `JWT_SECRET`'tan türetilmez). Anahtarı veritabanı yedeklerinden ayrı saklayın; kaybolursa kayıtlı gizli alanlar geri çözülemez.
- **Anahtar döndürme (`SecretReencryptionJob`):** Yeni anahtarı önce tüm örneklerde `SECRETS_ENCRYPTION_OLD_KEYS` (`id:base64key` listesi) içine koyun, ardından `SECRETS_ENCRYPTION_KEY` / `SECRETS_ENCRYPTION_KEY_ID` değerlerini yeni anahtara geçirin ve eski anahtarı `SECRETS_ENCRYPTION_OLD_KEYS` içine taşıyın. `SecretReencryptionJob` başlangıçta 100'lük gruplarla (`faultlens.secrets.reencryption-batch-size`) eski anahtarla şifrelenmiş satırları yeniden şifreler; tüm örnekler `updated=0 skipped=0` loglayana kadar eski anahtarı listede tutun. Geliştirme anahtarı (`dev`) ile yazılmış satırların kurtarma adımları için [ADR 0005](docs/adr/0005-workspaces-and-tenancy.md) belgesine bakın.

---

## Kotalar ve Süper Sahipler

Çalışma alanı türüne göre sınırlar `system_settings` tablosunda tutulur, `QuotaService` tarafından her çağrıda veritabanından okunur (değişiklikler tüm örneklerde anında geçerlidir) ve `PUT /api/v1/platform/settings` ile platform yöneticileri tarafından değiştirilebilir:

| Kaynak | `PERSONAL` varsayılanı | `COMPANY` varsayılanı | Nasıl sayılır / Aşım yanıtı |
| --- | --- | --- | --- |
| Günlük log satırı | `100.000` | `1.000.000` | `QuotaLines`: her olayın her başlanan 4 KB'ı (4.096 UTF-8 bayt; `max(rawLine, message)` + etiketler, en az 1) = 1 satır. Redis Lua betiğiyle atomik sayılır (3 gün TTL, 00:00 UTC'de sıfırlanır). HTTP ingest `429 QUOTA_EXCEEDED`, collector kaynakları duraklatır. |
| Proje sayısı | `3` | `20` | Canlı (`deleted_at IS NULL`) projeler (`409 QUOTA_EXCEEDED`). |
| Üye sayısı | `5` | `50` | Davet ve personel oluşturmada: mevcut üyeler + açık, süresi dolmamış davetler (`409 QUOTA_EXCEEDED`). |
| Kaynak sayısı | `5` | `50` | Canlı projelerdeki tüm kaynaklar, etkin olsun ya da olmasın (`409 QUOTA_EXCEEDED`). |

- **Kota bildirimleri (`WorkspaceQuotaNoticeJob`):** Her `faultlens.quota.notice-interval` (varsayılan `PT1M`) periyodunda günlük satır kullanımının %80 ve %100 eşiklerini kontrol eder; çalışma alanı sahip ve yöneticilerine UTC günü ve eşik başına bir kez (doğrulanmış e-posta + uygulama içi) bildirim gönderir.
- **Süper sahipler (`platform_owners`):** `deploy/super-owner.sh` ile şema sahibi tarafından eklenen süper sahiplerin sahip olduğu çalışma alanlarında hiçbir kota uygulanmaz (`GET /api/v1/workspaces/{id}/usage` yanıtında `unlimited: true`). Süper sahip hesapları diğer yöneticiler tarafından değiştirilemez veya silinemez (`403 SUPER_OWNER_PROTECTED`). Kullanım komutları için [deploy/APP_ROLE.md](../deploy/APP_ROLE.md) belgesine bakın.

---

## Yapılandırma Referansı

Ayarların çoğu `api/src/main/resources/application.yml` dosyasında tanımlıdır; bazıları (`faultlens.ingest.*`, `faultlens.api-keys.*`, `faultlens.ws.max-connections`, `faultlens.alarms.cooldown-minutes`, `faultlens.alarms.notify-attempts`, `faultlens.alarms.notify-backoff-ms`) yalnızca koddaki `@Value` varsayılanlarıyla gelir. Aşağıdaki tablo temel ortam değişkenlerini, varsayılanlarını ve üretim gereksinimlerini özetler (örnek dosya: [faultlens-backend/.env.example](.env.example)).

| Ortam değişkeni | Spring özelliği | Varsayılan (`application.yml`) | Üretimde zorunlu / Not |
| --- | --- | --- | --- |
| `PORT` | `server.port` | `3500` | İsteğe bağlı |
| `SPRING_PROFILES_ACTIVE` | `spring.profiles.active` | *(boş)* | Yerelde `dev` (dev şifreleme anahtarına izin verir); üretimde boş bırakın |
| `DB_HOST`, `DB_PORT`, `DB_NAME` | `spring.datasource.url` | `localhost`, `5433`, `faultlens` | Üretimde zorunlu |
| `DB_USER`, `DB_PASS` | `spring.datasource.username/password` | `faultlens_app`, `faultlens` | Zorunlu; kısıtlı `faultlens_app` rolü olmalı |
| `DB_OWNER_USER`, `DB_OWNER_PASS` | `faultlens.datasource.maintenance.*` | *(boş)* | İkisi birlikte verilmeli; Flyway, bölümleme ve saklama için şema sahibi |
| `DB_ALLOW_LOCK_BYPASS` | `faultlens.datasource.allow-lock-bypass` | `false` | `false` tutun; yalnızca geçici geçişlerde `true` |
| `KAFKA_SERVERS` | `spring.kafka.bootstrap-servers` | `localhost:9092` | Üretimde zorunlu |
| `REDIS_HOST`, `REDIS_PORT` | `spring.data.redis.host/port` | `localhost`, `6379` | Üretimde zorunlu (`REDIS_TIMEOUT=2s`) |
| `JWT_SECRET` | `faultlens.jwt.secret` | *(boş → rastgele)* | Üretimde verin (`openssl rand -base64 48`, >= 32 bayt); boşsa backend yine başlar, rastgele anahtar kullanır |
| `JWT_EXPIRATION_MS` | `faultlens.jwt.expiration-ms` | `900000` (15 dk) | İsteğe bağlı |
| `SECRETS_ENCRYPTION_KEY` | `faultlens.secrets.encryption-key` | *(boş)* | **Üretimde zorunlu** (`openssl rand -base64 32`, tam 32 bayt Base64) |
| `SECRETS_ENCRYPTION_KEY_ID` | `faultlens.secrets.encryption-key-id` | `k1` | Anahtar döndürmede yeni kimlik verin |
| `SECRETS_ENCRYPTION_OLD_KEYS` | `faultlens.secrets.encryption-old-keys` | *(boş)* | Döndürme sırasında `id:base64key` virgüllü liste |
| `FAULTLENS_IDENTITY_PEPPER` | `faultlens.auth.identity-pepper` | *(boş → `JWT_SECRET`'tan türetilir)* | Üretimde ayrı değer önerilir (`openssl rand -base64 32`) |
| `ADMIN_INITIAL_PASSWORD` | `faultlens.security.admin-initial-password` | *(boş → üretilip loglanır)* | >= 8 karakter, bilinen varsayılanlar reddedilir |
| `CORS_ORIGINS` | `faultlens.cors.allowed-origins` | `http://localhost:3000` | Üretimde ör. `https://app.example.com` |
| `APP_URL` | `faultlens.notifications.app-url` | `http://localhost:3000` | E-posta ve webhook bağlantıları; üretimde ör. `https://app.example.com` |
| `REFRESH_COOKIE_SECURE` | `faultlens.auth.refresh-cookie-secure` | `true` | HTTPS arkasında `true` tutun |
| `TRUSTED_PROXIES` | `faultlens.auth.trusted-proxies` | *(boş)* | `docker-compose.prod.yml`'de varsayılan `172.30.0.1/32` (`none` = hiçbiri); host üzerinde doğrudan çalışıyorsa `127.0.0.1/32,::1/128` |
| `REGISTRATION_ENABLED` | `faultlens.auth.registration-enabled` | `false` | Açmak için `SMTP_HOST` da gerekir |
| `PASSWORD_RESET_ENABLED` | `faultlens.auth.password-reset-enabled` | `false` | Açmak için `SMTP_HOST` da gerekir |
| `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` | `faultlens.auth.google-client-*` | *(boş)* | İkisi doluysa Google OIDC açılır |
| `API_PUBLIC_URL` | `faultlens.auth.api-public-url` | `http://localhost:3500` | Google OIDC açıkken zorunlu (`localhost` dışında `https://`, ör. `https://app.example.com`) |
| `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD`, `SMTP_AUTH`, `SMTP_STARTTLS`, `SMTP_FROM` | `spring.mail.*`, `faultlens.notifications.mail-from` | *(host boş)*, `587`, `true`, `true` | `SMTP_HOST` boşsa e-posta alarmları, kayıt ve şifre sıfırlama kapalıdır |
| `COLLECTOR_FILE_ALLOWED_DIRS` | `faultlens.collector.file.allowed-dirs` | `/var/log` | `LOCAL_FILE` kaynaklarının okuyabileceği dizinler |
| `SSH_ALLOW_PRIVATE_TARGETS` | `faultlens.collector.ssh.allow-private-targets` | `false` | Yalnızca `allow_host_sources=true` çalışma alanlarını etkiler |
| `WEBHOOK_ALLOW_PRIVATE_HOSTS` | `faultlens.notifications.webhook.allow-private-hosts` | `false` | Varsayılan: yalnızca herkese açık `https://` |
| `AI_ENABLED`, `OPENAI_API_KEY` | `faultlens.analyzer.ai.*` | `false`, *(boş)* | Model varsayılanı `gpt-4o-mini` |
| `MANAGEMENT_PORT` | `management.server.port` | *(boş → ana port)* | Ayrı portta `/actuator/prometheus` kimliksiz açılır; yalnızca izleme ağına verin |
| `TRACING_EXPORT_ENABLED`, `TRACING_SAMPLING_PROBABILITY`, `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT` | `management.tracing.*`, `management.opentelemetry.*` | `false`, `0.1`, `http://localhost:4318/v1/traces` | OTLP izleme ihracı |
| `BACKEND_MEMORY` | *(Docker Compose)* | `3g` (`docker-compose.prod.yml`) | Üretim konteyner bellek sınırı (`Dockerfile`: `-XX:MaxRAMPercentage=75`) |

<details>
<summary>Diğer ayarlanabilir hız sınırı, WebSocket ve bakım değişkenleri</summary>

| Ortam değişkeni | Varsayılan | Açıklama |
| --- | --- | --- |
| `REFRESH_TOKEN_TTL` | `P7D` | Yenileme çerezi geçerlilik süresi |
| `WS_MAX_CONNECTIONS_PER_USER` | `20` | Örnek başına kullanıcı WebSocket sınırı |
| `QUOTA_NOTICE_INTERVAL` | `PT1M` | Kota uyarı kontrol aralığı |
| `WORKSPACE_PURGE_AFTER_DAYS` | `30` | Geçici silinen çalışma alanı/proje geri yükleme süresi (gün) |
| `PURGE_INTERVAL`, `PURGE_BATCH_SIZE`, `PURGE_INVITATION_RETENTION_DAYS` | `PT1H`, `10000`, `30` | `WorkspacePurgeJob` aralığı, parça boyutu ve davet saklama günü |
| `ALARM_MAX_CONCURRENT_SENDS_PER_PROJECT` | `20` | Proje başına eşzamanlı dış alarm gönderim sınırı |
| `SOURCE_TEST_RATE_LIMIT_PER_MINUTE` | `20` | Kaynak bağlantı testi sınırı |
| `ANALYSIS_TRIGGER_RATE_LIMIT_PER_HOUR` | `30` | Proje başına saatlik manuel analiz tetikleme sınırı |
| `NOTIFICATION_TEST_RATE_LIMIT_PER_HOUR` | `10` | Kullanıcı başına saatlik bildirim testi sınırı |
| `SECRETS_REENCRYPTION_BATCH_SIZE` | `100` | Başlangıç yeniden şifreleme parça boyutu |
| `AUTH_*_RATE_LIMIT_*` | `application.yml` | Kayıt (10/saat/IP), doğrulama (30/saat/IP, 5 deneme/token), şifre sıfırlama (10/30/saat/IP, 5 deneme/token), e-posta (3/saat, 10/gün), davet (50/gün/çalışma alanı, 5/gün/adres, 60/saat/IP), OAuth (30/saat/IP) |

</details>

---

## Yerel Ortamda Çalıştırma

### 1. Altyapı bağımlılıklarını başlatma

Kök dizindeki `docker-compose.yml` ile PostgreSQL 18 (`5433`), Redis 8 (`6379`), Kafka 4 (`9092`) ve yerel e-posta yakalayıcı Mailpit'i (`127.0.0.1:8025` / `1025`) başlatın:

```bash
docker compose up -d postgres redis kafka mailpit
```

> Eski bir yerel PostgreSQL volume'ü `faultlens_app` rolünden önce oluşturulduysa backend başlamaz; rolü bir kez oluşturmak için [deploy/APP_ROLE.md](../deploy/APP_ROLE.md) adımlarını izleyin.

### 2. Derleme ve çalıştırma

`application.yml` varsayılan olarak geliştirme compose dosyasındaki `faultlens_app` (`DB_USER`/`DB_PASS`) ve `localhost:5433` değerlerine bağlanır. `faultlens-backend/` dizininden tüm modülleri paketleyip çalıştırılabilir JAR ile başlatın (`install` yerel `~/.m2` deposunda bayat modül JAR'ı bırakabileceğinden `package` kullanılır; `SPRING_PROFILES_ACTIVE=dev` yerine 32 baytlık `SECRETS_ENCRYPTION_KEY` de verilebilir):

```bash
cd faultlens-backend
./mvnw package -DskipUTs -DskipITs
DB_OWNER_USER=faultlens DB_OWNER_PASS=faultlens SPRING_PROFILES_ACTIVE=dev java -jar api/target/api-1.0.0-SNAPSHOT.jar
```

Backend varsayılan olarak `http://localhost:3500` üzerinde, Swagger UI `http://localhost:3500/swagger-ui/index.html` adresinde açılır. Tüm servis portları için [kök README](../README.md) port tablosuna bakın.

---

## Testler

Maven yapılandırması birim testlerini (`maven-surefire-plugin`, `*Test`) ve entegrasyon testlerini (`maven-failsafe-plugin`, `*IT`) ayırır. `pom.xml`, Surefire için `<skipTests>${skipUTs}</skipTests>` tanımladığından düz `-DskipTests` yerine **`-DskipUTs`** ve **`-DskipITs`** özelliklerini kullanın.

| Amaç | Komut (`faultlens-backend/` içinden) | Not |
| --- | --- | --- |
| Yalnızca birim testleri (CI `backend` işi) | `./mvnw -B -ntp verify -DskipITs` | Docker gerektirmez |
| Yalnızca entegrasyon testleri (CI `backend-it` işi) | `./mvnw -B -ntp verify -DskipUTs -pl api -am` | Docker gerektirir (Testcontainers: `postgres:18-alpine`, `apache/kafka:4.4.0`, `redis:8.10-alpine`) |
| Tek bir birim test sınıfı | `./mvnw test -pl api -am -Dtest=IngestSlotsTest -Dsurefire.failIfNoSpecifiedTests=false` | `-pl api` her zaman `-am` ile birlikte kullanılır; diğer modüller için de `-pl <modül> -am` seçin (`common`, `collector`, `processor`, `analyzer`, `api`) |
| Tek bir entegrasyon test sınıfı | `./mvnw verify -DskipUTs -pl api -am -Dit.test=RowLevelSecurityIT -Dfailsafe.failIfNoSpecifiedTests=false` | `AbstractIntegrationTest` konteynerleri JVM başına bir kez başlatır |

- **İsteğe bağlı Ryuk ayarı:** Yalnızca Testcontainers Ryuk konteynerinin sorun çıkardığı ortamlarda komutun başına `TESTCONTAINERS_RYUK_DISABLED=true` ekleyebilirsiniz (standart Docker kurulumunda gerekmez).
- **Kapsam raporları (JaCoCo):** `verify` aşaması her modülde `target/site/jacoco/index.html` ve tüm backend için birleştirilmiş `api/target/site/jacoco-aggregate/index.html` raporunu üretir.

### Kiracı İzolasyonu ve Sözleşme Testleri

| Test sınıfı | Tür | Neyi doğrular |
| --- | --- | --- |
| `TenantIsolationIT` | IT | `RequestMappingHandlerMapping` üzerinden tüm HTTP uçlarını çalışma zamanında keşfeder; sınıflandırılmamış yeni uç derlemeyi kırar. İki ayrı çalışma alanı (A ve B) arasında HTTP, API anahtarı, WebSocket ve Redis istatistik önbelleği sızıntısı olmadığını kanıtlar. |
| `ProjectQueryIsolationIT` | IT | Tüm proje uçları, toplu silmeler ve JPA entity güncellemelerinin (`@PartitionKey`, `ProjectMoveGuard`) yabancı proje satırlarına dokunmadığını doğrular. |
| `RowLevelSecurityIT` | IT | Doğrudan `faultlens_app` bağlantısıyla 9 tablodaki RLS politikalarını, `log_entries_scoped` görünümünü, `log_entries` erişim reddini, `events_update_system_only` kısıtını ve `faultlens_app` tablo/sütun yetki matrisini doğrular. |
| `SystemScopeTest` | ArchUnit | `TenantContext.runAsSystem` ve `TenantAwareDataSource.queryAsSystemInTransaction` çağrılarının yalnızca izinli 8 metotla sınırlı olduğunu denetler. |
| `ProjectRepositoryArchitectureTest` | Birim | Proje verisi taşıyan tüm Spring Data repository metotlarının `projectId` filtresi içerdiğini doğrular. |
| `OpenApiContractIT` | IT | `/v3/api-docs` çıktısının repodaki `contracts/openapi.json` ile birebir eşleştiğini, yanıtların tipli olduğunu, başarı durum kodlarının ve `X-FaultLens-Project` başlığının doğru belgelendiğini doğrular. |
| `GoogleLoginIT` | IT | Süreç içi sahte OIDC sağlayıcıyla PKCE, state tekrar koruması, hesap bağlama/kaldırma ve kapalı modu test eder. |

---

## Yeni Bileşen Ekleme

### Yeni Flyway Göçü (Migration)

1. SQL göçlerini `api/src/main/resources/db/migration/V<sonraki_no>__<kisa_aciklama>.sql` biçiminde ekleyin. Bölümlü `log_entries` tablosunda `CREATE INDEX CONCURRENTLY` gerekiyorsa `api/src/main/java/db/migration/` altında Java göçü yazın (`V26`, `V29`, `V33`; `LogEntriesPartitionIndex`). Bölümsüz tablolarda SQL göçü yeterlidir, ancak yanına `executeInTransaction=false` içeren aynı adlı bir `.sql.conf` dosyası ekleyin (ör. `V18`, `V41`, `V51`). `spring.flyway.postgresql.transactional-lock=false` ayarı eşzamanlı indekslerin kilitlenmemesini sağlar.
2. `V32` varsayılan ayrıcalık (`ALTER DEFAULT PRIVILEGES`) tanımlamaz; yeni bir tablo ekliyorsanız `${app_role}` (`faultlens_app`) için gereken en dar yetkileri (ve varsa sekans `USAGE` yetkisini) aynı göçte açıkça verin.
3. Tablo proje verisi (`project_id`) tutuyorsa `ENABLE ROW LEVEL SECURITY` ve `project_scope` politikasını ekleyin; `log_entries` tablosuna sütun ekleniyorsa `log_entries_scoped` görünümünü güncelleyin.
4. `RowLevelSecurityIT` içindeki `RIGHTS` haritasını güncelleyin (güncellenmezse IT kırılır).

### Yeni Log Ayrıştırıcı (`LogParser`)

1. `processor` modülünde `com.faultlens.processor.parser.LogParser` arayüzünü uygulayan `@Component` sınıfı ekleyin.
2. `getPriority()` için mevcut önceliklere (`SpringBootLogParser=5`, `JavaStackTraceParser=10`, `NginxLogParser=20`, `GenericLogParser=999`) uygun bir değer seçin; `PatternRegistry` tüm bean'leri başlangıçta otomatik sıralar.
3. Hostile girdilerde geri izlemeyi (ReDoS) önlemek için doğrusal zamanlı regex ve `LogTextLimit.prefixForParse(...)` kullanın.

### Yeni Analiz Kuralı (`AnalysisRule`)

1. `analyzer` modülünde `com.faultlens.analyzer.rule.AnalysisRule` arayüzünü uygulayan `@Component` sınıfı ekleyin.
2. `matches`, `analyze`, `getPriority` (mevcut aralık `10`–`35`) ve kararlı bir `getRuleName` sağlayın; `RuleBasedEngine` bean'i otomatik yükler.

### Yeni API Uç Noktası ve `contracts/openapi.json` Güncellemesi

1. Denetleyicide somut dönüş tipi kullanın (`ApiResponse<MyDto>`, asla `ApiResponse<?>` veya çıplak `Map<String, Object>`).
2. Tüm istek/yanıt DTO'larına Jackson 3 `@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)` (veya `@JsonProperty`) ekleyin (`DtoNamingTest` çok sözcüklü alanlarda bunu zorunlu kılar).
3. `201`, `202` veya `204` dönen metotlara `@ResponseStatus(...)` ekleyin (`ResponseStatusTest` bunu denetler); işlem kimlikleri `OpenApiConfig` tarafından otomatik `<controller><Method>` biçiminde üretilir.
4. Her yeni uç noktayı `TenantIsolationIT` içindeki `ENDPOINTS` tablosunda sınıflandırın (sınıflandırılmamış uç testi kırar). Uç nokta proje bağımsızsa ayrıca `ProjectPaths.WITHOUT_PROJECT` listesine ekleyin.
5. OpenAPI sözleşmesini ve frontend TypeScript tiplerini yeniden üretip birlikte commit edin:

```bash
cd faultlens-backend
./mvnw verify -DskipUTs -pl api -am -Dit.test=OpenApiContractIT -Dcontracts.update=true
cd ../faultlens-frontend && pnpm gen:api && pnpm typecheck
```

`OpenApiContractIT`, `/v3/api-docs` çıktısını [contracts/openapi.json](../contracts/openapi.json) dosyasına LF satır sonlarıyla yazar; CI hem backend sözleşme eşleşmesini hem frontend `pnpm gen:api` farkını denetler.

---

## Sağlık Kontrolleri ve Metrikler

| Uç nokta | Erişim | Açıklama |
| --- | --- | --- |
| `GET /livez` | Herkese açık (ana port) | Kubernetes / Docker liveness probe (`MANAGEMENT_PORT` ayrılsa bile ana portta kalır) |
| `GET /readyz` | Herkese açık (ana port) | Readiness probe (`Dockerfile` ve `docker-compose.prod.yml` sağlık kontrolü bunu kullanır) |
| `GET /actuator/health` | Herkese açık | Genel sağlık durumu (`management.health.mail.enabled=false` olduğundan SMTP yokluğu `DOWN` yapmaz) |
| `GET /actuator/info`, `/actuator/metrics` | `ROLE_ADMIN` | Uygulama ve JVM metrikleri |
| `GET /actuator/prometheus` | Ana portta `ROLE_ADMIN`; `MANAGEMENT_PORT` üzerinde kimliksiz | Prometheus tarama ucu (`deploy/nginx.conf` `/actuator` için `404` döner) |

`docker-compose.observability.yml` ile `MANAGEMENT_PORT=9464` ve `TRACING_EXPORT_ENABLED=true` açıldığında Prometheus, Grafana ve Jaeger (OTLP `4318`) otomatik bağlanır.

<details>
<summary>Özel uygulama metriklerini genişlet (Micrometer / Prometheus)</summary>

| Metrik adı | Etiketler | Kaynak |
| --- | --- | --- |
| `faultlens.logs.ingested` | `source`, `severity` | `LogProcessorService` (işlenen log sayacı) |
| `faultlens.logs.dlq` | — | `LogEventBatchProcessor` (`log-raw-dlq`'ya giden olaylar) |
| `faultlens.ingest.records` | `source`, `format` (`json`\|`otlp`), `result` (`accepted`\|`rejected`) | `IngestService` |
| `faultlens.analysis.duration` | `engine` (histogram etkin) | `AnalyzerService` |
| `faultlens.ai.tokens` | `type` (`prompt`\|`completion`), `model` | `AiAnalysisEngine` |
| `faultlens.alarms.fired` | `kind` (`analysis`\|`rule`), `severity` | `AlarmDispatcherService` |
| `faultlens.alarms.notifications.dropped` | — | `AlarmNotifier` (proje başına sınır aşımı) |
| `faultlens.alarms.audience.failures` | — | `AlarmNotifier` (alıcı listesi yükleme hatası) |
| `faultlens.log_groups.status_changes` | `to` | `LogGroupLifecycleService` |
| `faultlens.log_groups.assignments` | `assigned` (`true`\|`false`) | `LogGroupCollaborationService` |
| `faultlens.log_groups.merges` | `action` (`merge`\|`unmerge`) | `LogGroupCollaborationService` |
| `faultlens.mail.sent` / `failed` / `dropped` | `kind` | `AccountMailDispatcher` |
| `faultlens.processor.after_commit_failures` | `stage` (`error-queue`\|`realtime`\|`synchronization`) | `LogProcessedEventListener`, `LogEventBatchProcessor` |
| `faultlens.kafka.unresolvable_tenant` | `topic` (`log-errors`\|`log-analysis`) | `LogErrorConsumer`, `AnalysisEventListener` |
| `faultlens.kafka.consumer.lag` | `group`, `topic` | `KafkaLagMonitor` (15 s'de bir tüketici gecikmesi) |

</details>

---

## Kod Kuralları

- **SOLID ve IoC:** Genişleme noktaları (`LogParser`, `AnalysisRule`, `LogSourceAdapter`, bildirim kanalları) arayüzler üzerinden tasarlanır, bağımlılıklar constructor injection (`@RequiredArgsConstructor`) ile enjekte edilir.
- **Repository ve JPA disiplini:** `spring.jpa.open-in-view=false` ve `ddl-auto=validate` korunur. Proje verisi taşıyan repository'ler `JpaRepository` genişletmez, her sorgu `projectId` alır (`ProjectRepositoryArchitectureTest`).
- **Bağlantı havuzunu kilitlememek:** BCrypt doğrulaması, DNS çözümlemesi (`LogSourceService`), harici AI istekleri (`AnalyzerService`) ve SMTP/webhook gönderimleri asla açık veritabanı işlemi içinde yapılmaz (`Propagation.NOT_SUPPORTED` veya `AFTER_COMMIT` + `@Async`).
- **Sistem kapsamı kısıtı:** `TenantContext.runAsSystem` yalnızca gerçekten proje bilinmeden çalışması gereken ve `SystemScopeTest` listesine eklenen noktalarda kullanılır.
- **Güvenli loglama:** Loglara ham şifre, token, e-posta adresi, gizli webhook URL'si veya sınırsız ham log metni yazılmamalıdır (bilinen istisna: ilk `admin` parolasının bir kez loglanması).

---

## Sorun Giderme

Backend, üretimde sessiz güvenlik zaafına yol açabilecek hatalı yapılandırmalarda başlangıçta bilerek durur (fail-fast):

| Başlangıç hatası / belirtisi | Neden | Çözüm |
| --- | --- | --- |
| `SECRETS_ENCRYPTION_KEY is required outside dev/local/test profiles` veya `must decode to exactly 32 bytes` | `dev`/`local`/`test` profili dışında `SECRETS_ENCRYPTION_KEY` boş, 32 bayt değil veya geliştirme anahtarı verilmiş (`SecretCipher.fromConfig`). | `openssl rand -base64 32` ile anahtar üretip `SECRETS_ENCRYPTION_KEY` olarak verin. Yerelde `SPRING_PROFILES_ACTIVE=dev` kullanın. |
| `The database user '...' of the application is a superuser` / `has BYPASSRLS` / `owns tables` / `has rights on log_entries` | `DB_USER` kısıtlı `faultlens_app` yerine şema sahibi veya aşırı yetkili bir rol olarak ayarlanmış. Hiçbir göç çalıştırılmaz. | `deploy/postgres/01-app-role.sh` ile `faultlens_app` rolünü oluşturun; `DB_USER=faultlens_app`, şema sahibini `DB_OWNER_USER`/`DB_OWNER_PASS` yapın ([deploy/APP_ROLE.md](../deploy/APP_ROLE.md)). Yalnızca geçici geçişte `DB_ALLOW_LOCK_BYPASS=true` kullanılabilir. |
| `DB_OWNER_USER and DB_OWNER_PASS must both be set or both be empty` | Bakım havuzu değişkenlerinden yalnızca biri tanımlanmış (`MaintenanceDataSourceProperties`). | Her ikisini birden verin veya yerel/test dışındaki ortamda şema sahibini eksiksiz tanımlayın. |
| `JWT_SECRET is the example value from this repository` veya `JWT_SECRET must be at least 32 bytes` | Depoda yayınlanmış eski örnek değer kullanılmış veya anahtar 32 bayttan kısa (`JwtService.resolveSecret`). | `openssl rand -base64 48` ile yeni bir `JWT_SECRET` oluşturun. Boş bırakılırsa süreç başına rastgele anahtar üretilir ve her yeniden başlatmada tüm oturumlar düşer. |
| `ADMIN_INITIAL_PASSWORD must be at least 8 characters and not a well-known default` | `ADMIN_INITIAL_PASSWORD` 8 karakterden kısa veya `admin123` / `admin` / `password` verilmiş (`DatabaseInitializer`). | En az 8 karakterli benzersiz bir parola verin veya rastgele üretim için boş bırakın. |
| Google OAuth açıkken başlangıç hatası (`API_PUBLIC_URL`) | `GOOGLE_CLIENT_ID` ve `GOOGLE_CLIENT_SECRET` dolu ancak `API_PUBLIC_URL` boş veya `localhost`/`127.0.0.1` dışında `https://` değil. | `API_PUBLIC_URL=https://app.example.com` gibi geçerli HTTPS adresini ayarlayın ([docs/GOOGLE_LOGIN.md](docs/GOOGLE_LOGIN.md)). |
| Kayıt / şifre sıfırlama `403` veya alarm e-postası gitmiyor | `REGISTRATION_ENABLED` / `PASSWORD_RESET_ENABLED` kapalı (varsayılan `false`), `SMTP_HOST` boş (`SmtpAccountMailer` başlangıçta `WARN` basar) veya alarm e-postası için alıcının adresi doğrulanmamış (`users.email_verified_at IS NULL`). | İlgili anahtarı `true` yapın; SMTP ayarlarını yapın (yerelde Mailpit: `SMTP_HOST=127.0.0.1`, `SMTP_PORT=1025`, `SMTP_AUTH=false`, `SMTP_STARTTLS=false`). Mevcut yöneticilerin alarm e-postası alması için `POST /api/v1/auth/email/verification` ile adreslerini doğrulaması gerekir. |
| Kaynak kartında `SECRET_UNREADABLE` hatası | `log_sources.config` içindeki şifreli kimlik bilgisi mevcut `SECRETS_ENCRYPTION_KEY` / `SECRETS_ENCRYPTION_OLD_KEYS` ile çözülemiyor. | Önceki anahtarı `SECRETS_ENCRYPTION_OLD_KEYS` listesine ekleyin (dev anahtarı kurtarma yolu için [ADR 0005](docs/adr/0005-workspaces-and-tenancy.md)) veya kaynağın kimlik bilgilerini yeniden girip kaydedin. |
