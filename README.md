# FaultLens

FaultLens, uygulamaların ve altyapı bileşenlerinin ürettiği logları tek bir noktada toplayan, ayrıştırıp parmak iziyle gruplayan, kural tabanlı ve isteğe bağlı OpenAI destekli kök neden analizi yapan, çok kiracılı (multi-tenant) bir log izleme ve alarm platformudur. Java 25 / Spring Boot 4 tabanlı modüler bir backend, Next.js 16 / React 19 tabanlı bir web arayüzü ile PostgreSQL 18, Apache Kafka 4 ve Redis 8 altyapısı üzerinde çalışır.

## İçindekiler

- [Genel Bakış ve Hedef Kitle](#genel-bakış-ve-hedef-kitle)
- [Özellikler](#özellikler)
- [Mimari](#mimari)
- [Log Yaşam Döngüsü](#log-yaşam-döngüsü)
- [Çok Kiracılık ve Roller](#çok-kiracılık-ve-roller)
- [Alarm ve Bildirim Akışı](#alarm-ve-bildirim-akışı)
- [Hızlı Başlangıç](#hızlı-başlangıç)
- [Docker Dışında Çalıştırma](#docker-dışında-çalıştırma)
- [Uygulama Bağlama](#uygulama-bağlama)
- [Portlar](#portlar)
- [Üretim Kurulumu](#üretim-kurulumu)
- [Güvenlik Özeti](#güvenlik-özeti)
- [Gözlemlenebilirlik](#gözlemlenebilirlik)
- [CI ve Sürüm Süreci](#ci-ve-sürüm-süreci)
- [Testler](#testler)
- [Depo Yapısı](#depo-yapısı)
- [Dokümantasyon Dizini](#dokümantasyon-dizini)
- [Katkı Kuralları](#katkı-kuralları)

---

## Genel Bakış ve Hedef Kitle

FaultLens; yazılım geliştirme ekipleri, DevOps/SRE mühendisleri ve kendi sunucularında (self-hosted) merkezi log analizi işletmek isteyen kuruluşlar için tasarlanmıştır.

- **Uygulama kodu değişikliği gerekmeden toplama:** Docker container, Kubernetes pod, yerel dosya ve SSH (uzak dosya veya uzak Docker container) kaynaklarını doğrudan okuyabilir.
- **Uygulamadan doğrudan gönderim (push):** Collector'ın erişemediği serverless veya kapalı ağ ortamları için kapsamı sınırlı API anahtarlarıyla JSON ve OpenTelemetry (OTLP/HTTP) log gönderimini destekler.
- **Çoklu ekip ve proje ayrımı:** Kişisel (`PERSONAL`) ve şirket (`COMPANY`) çalışma alanları, proje bazlı rol yönetimi, günlük satır/kaynak/üye kotaları ve PostgreSQL düzeyinde veri izolasyonu sunar.

> **Not:** Proje henüz canlı ortamda yayında değildir. Bu dokümandaki tüm üretim örnekleri yer tutucu olarak `app.example.com` alan adını kullanır (`deploy/nginx.conf` ve entegrasyon rehberindeki `app.faultlens.com` / `api.faultlens.com` da yer tutucudur).

---

## Özellikler

Aşağıdaki özelliklerin tamamı mevcut kod tabanında uygulanmıştır:

- **Çoklu Log Kaynağı:** `DOCKER`, `KUBERNETES`, `SSH` (`mode=file` ve `mode=docker`, özel anahtar + TOFU host key parmak izi doğrulaması), `LOCAL_FILE` (izin verilen dizin listesiyle sınırlı) ve `HTTP` (JSON + OTLP/HTTP protobuf/JSON, `Content-Encoding: gzip` destekli). `HTTP` dışındaki kaynaklar arayüzde kaydedilmeden önce bağlantı testinden geçirilir.
- **Canlı Log Akışı ve Bağlam Görünümü:** Proje kapsamlı WebSocket (`/ws/logs`) üzerinden anlık akış; zaman aralığı (`1h`, `24h`, `7d`, `30d`, `all`), seviye (`TRACE`–`CRITICAL`), kaynak, namespace ve metin araması; bir log kaydının öncesini/sonrasını gösteren bağlam görünümü (`GET /api/v1/logs/{id}/context`).
- **Hata Gruplama ve Yaşam Döngüsü:** SHA-256 parmak iziyle otomatik gruplama; `UNRESOLVED`, `RESOLVED`, `IGNORED` (isteğe bağlı `ignore_until` ile) durum geçişleri; çözülen bir hata geri döndüğünde otomatik regresyon tespiti; atama (`assignee`), düz metin yorumlar, grup birleştirme/ayırma (`merge`/`unmerge`) ve grup zaman çizelgesi.
- **Kök Neden Analizi ve Deployment Korelasyonu:** Her zaman etkin kural tabanlı analiz motoru (`RuleBasedEngine`) ve isteğe bağlı OpenAI (`gpt-4o-mini`, `AiAnalysisEngine`) desteği; analizlerin son dağıtımlarla (`POST /api/v1/deployments`) ilişkilendirilmesi.
- **Alarm Kuralları ve Çoklu Bildirim Kanalları:** `THRESHOLD`, `PATTERN` (RE2/J doğrusal zamanlı düzenli ifade motoru), `NEW_GROUP` ve `REGRESSION` kural türleri; analiz tabanlı yerleşik alarmlar; `IN_APP` (WebSocket), `SLACK`, `EMAIL` (SMTP, yalnızca doğrulanmış adreslere) ve `WEBHOOK` bildirimleri; `ACTIVE` → `ACKNOWLEDGED` → `RESOLVED` alarm durumu yönetimi.
- **Çok Kiracılık, Hesap ve Kimlik Doğrulama:** JWT erişim token'ı (15 dk) + Redis'te tek kullanımlık dönen `HttpOnly` yenileme çerezi; isteğe bağlı kendi kendine kayıt ve şifre sıfırlama (SMTP gerektirir); isteğe bağlı Google OIDC + PKCE girişi ve hesap bağlama; çalışma alanı davetleri ve `COMPANY` çalışma alanları için yönetilen personel hesapları (`staff`); kapsamı sınırlı API anahtarları (`deployments:write`, `logs:ingest`, `logs:read`, `alarms:read`).
- **Veri Yaşam Döngüsü:** `log_entries` için günlük PostgreSQL partition bakımı, gece çalışan saklama süresi temizliği (`LogRetentionJob`) ve yumuşak silinmiş çalışma alanı/proje/davetler için süreli geri yükleme ve kalıcı temizleme (`WorkspacePurgeJob`).
- **Arayüz ve Diller:** Birbirinden bağımsız 10 renk teması (varsayılan Sahil), Türkçe (`tr`) ve İngilizce (`en`) arayüz ve hesap e-posta şablonları.

Backend modül iç yapısı ve veri modeli için [faultlens-backend/README.md](./faultlens-backend/README.md), frontend rotaları, bileşenleri ve durum yönetimi için [faultlens-frontend/README.md](./faultlens-frontend/README.md) dosyalarına bakın.

---

## Mimari

FaultLens, tüm backend modüllerini (`common`, `collector`, `processor`, `analyzer`, `api`) tek bir Spring Boot 4 çalıştırılabilir JAR içinde paketler ve yatay ölçeklenebilirlik için durumu PostgreSQL 18, Apache Kafka 4 ve Redis 8 üzerinde tutar. Çoklu backend örneğinde aynı kaynağın çift okunmaması için `collector` bileşeni Redis tabanlı kaynak kiralamaları (`SourceLeaseManager`) kullanır.

Aşağıdaki diyagram sistemin dış kaynaklar, ana konteynerler, veri depoları ve harici servislerle olan ilişkilerini gösterir.

```mermaid
flowchart TB
    Browser["Kullanıcı Tarayıcısı"]
    subgraph Sources["Log Kaynakları"]
        HostSrc["Docker / K8s / Local File"]
        SshSrc["Uzak Sunucular (SSH)"]
        AppPush["Uygulamalar / OTel<br/>(HTTP JSON ve OTLP)"]
    end

    Browser -->|"Arayüz dosyaları"| Frontend["Frontend<br/>(Next.js 16)"]
    Browser -->|"REST API ve WebSocket"| Backend["Backend (Spring Boot 4)<br/>api · collector · processor · analyzer"]

    HostSrc -->|"docker-proxy / dosya / K8s"| Backend
    SshSrc -->|"SSH tail / docker logs"| Backend
    AppPush -->|"POST /api/v1/ingest/logs<br/>POST /v1/logs"| Backend

    Backend <-->|"log-raw · log-errors<br/>log-analysis · log-raw-dlq"| Kafka["Apache Kafka 4<br/>(KRaft)"]
    Backend <-->|"Veri, RLS ve partitionlar"| Postgres["PostgreSQL 18"]
    Backend <-->|"Pub/Sub, kiralamalar, kotalar,<br/>oturum ve hız sınırları"| Redis["Redis 8"]
    Backend -->|"İsteğe bağlı analiz<br/>ve bildirimler"| External["Harici Servisler<br/>OpenAI API · SMTP · Slack · Webhook"]
```

---

## Log Yaşam Döngüsü

Hem collector adaptörlerinden okunan satırlar hem de HTTP/OTLP üzerinden gönderilen kayıtlar aynı `log-raw` Kafka başlığına yazılır; böylece ayrıştırma, gruplama, canlı yayın, alarm değerlendirmesi ve kök neden analizi tüm kaynak türleri için tek hattan yürür. Hatalı veya işlenemeyen kayıtlar `log-raw-dlq` kuyruğuna yönlendirilir.

Aşağıdaki sıra diyagramı bir log satırının kaynaktan kullanıcı ekranına ve analiz/alarm hattına uzanan yolculuğunu adım adım gösterir.

```mermaid
sequenceDiagram
    participant Src as Kaynak / Uygulama
    participant In as Collector / Ingest
    participant K as Kafka
    participant Proc as Processor
    participant PG as PostgreSQL 18
    participant R as Redis 8
    participant API as API / WS
    participant UI as Arayüz / Kanallar

    Src->>In: Log satırı veya HTTP/OTLP isteği
    In->>K: log-raw başlığına yayınla
    K->>Proc: Toplu okuma (proje bazlı izole işlem)
    Proc->>Proc: Ayrıştır, seviye belirle, SHA-256 parmak izi üret
    Proc->>PG: log_groups upsert ve log_entries kayıt
    Note over Proc,PG: Başarısız kayıtlar commit sonrası log-raw-dlq başlığına gider
    alt Seviye ERROR veya CRITICAL ve grup IGNORED değil
        Proc->>K: log-errors başlığına gönder
        K->>API: Analyzer (kural + isteğe bağlı OpenAI) analiz eder
        API->>PG: analyses tablosuna kaydet
        API->>K: log-analysis başlığına gönder
        K->>API: AnalysisEventListener (bekleme süresi uygunsa alarm üretir)
        API->>PG: alarms tablosuna kaydet
        API->>UI: Bildirim kanallarına ilet
    end
    Proc->>R: log-realtime:projectId kanalına yayınla
    R->>API: RealtimeLogListener mesajı alır
    API->>UI: /ws/logs üzerinden canlı ilet
    Proc->>API: Commit sonrası AlarmRuleEvaluator tetiklenir
```

Kafka topikleri, tüketici grupları ve yeniden deneme ayrıntıları için [Backend README](./faultlens-backend/README.md#veri-akış-hattı-pipeline) dosyasına bakın.

---

## Çok Kiracılık ve Roller

FaultLens'te yetkilendirme üç katmana ayrılır: platform yönetimi, çalışma alanı üyeliği ve proje erişimi. Proje kapsamlı API yollarında `X-FaultLens-Project` başlığı zorunludur; `TenantFilter` kullanıcının proje üyeliğini her istekte veritabanından doğrular ve token'daki global rolü proje rolüyle değiştirir. Böylece bir platform yöneticisi üye olmadığı bir çalışma alanının projelerine erişemez.

Aşağıdaki diyagram platform, çalışma alanı, proje ve kaynak hiyerarşisini gerçek rol adlarıyla birlikte özetler.

```mermaid
flowchart TB
    subgraph Platform["Platform Katmanı"]
        PA["PLATFORM_ADMIN<br/>(Global ADMIN: ayarlar, kullanıcılar,<br/>yeni çalışma alanı oluşturma)"]
        SO["Super Owner<br/>(platform_owners tablosu:<br/>kotasız sahiplik, yalnızca CLI)"]
    end

    Platform --> WS["Workspace<br/>(PERSONAL veya COMPANY)<br/>allow_host_sources bayrağı"]

    WS --> WSOwner["WorkspaceRole: OWNER<br/>(Devir, COMPANY dönüşümü,<br/>silme ve 30 gün geri yükleme)"]
    WS --> WSAdmin["WorkspaceRole: ADMIN<br/>(Proje, üye, davet ve<br/>staff hesap yönetimi)"]
    WS --> WSMember["WorkspaceRole: MEMBER<br/>(Yalnızca atandığı projeler)"]

    WSOwner -->|"Tüm projelerde etkin ADMIN"| Proj["Project"]
    WSAdmin -->|"Tüm projelerde etkin ADMIN"| Proj
    WSMember -->|"project_members"| Proj

    Proj --> PAdmin["Etkin Rol: ADMIN<br/>(Silme, unmerge, API anahtarları)"]
    Proj --> PEditor["ProjectRole: EDITOR<br/>(Kaynak, kural, alarm, grup,<br/>deployment, analiz tetikleme)"]
    Proj --> PViewer["ProjectRole: VIEWER<br/>(Salt okunur + kendi ayarları)"]

    Proj --> Data["Proje Kaynakları<br/>(LogSource · LogEntry · LogGroup<br/>AlarmRule · Alarm · ApiKey)"]
    WS -.->|"Yalnızca COMPANY"| Staff["Yönetilen Personel Hesabı<br/>(managed_by_workspace_id)"]
```

| Katman | Rol / Özellik | Yetki Özeti |
| --- | --- | --- |
| Platform | `PLATFORM_ADMIN` | `/api/v1/platform/**` altında kullanıcı yönetimi ve sistem ayarları (saklama süresi, analiz motoru, varsayılan dil, çalışma alanı kotaları); ayrıca `POST /api/v1/workspaces` ile yeni çalışma alanı oluşturma. |
| Platform | Super Owner (`platform_owners`) | Yalnızca şema sahibi tarafından [`deploy/super-owner.sh`](./deploy/super-owner.sh) ile atanır; sahip olduğu çalışma alanlarında kota uygulanmaz ve hak geri alınana kadar hesap silinemez. |
| Çalışma Alanı | `OWNER`, `ADMIN`, `MEMBER` | `OWNER`/`ADMIN` çalışma alanındaki tüm projelerde etkin `ADMIN` olur; `MEMBER` yalnızca `project_members` kaydı bulunan projelere erişir. `COMPANY` çalışma alanlarında yönetilen personel (`staff`) hesabı açılabilir; `PERSONAL` alan `OWNER` tarafından tek yönlü olarak `COMPANY`'ye çevrilebilir. |
| Proje | Etkin `ADMIN`, `EDITOR`, `VIEWER` | `VIEWER` salt okunur; `EDITOR` düzenleme, alarm yönetimi, grup işbirliği, deployment kaydı ve analiz tetikleme yapar; `ADMIN` ayrıca silme, `/unmerge` ve API anahtarı yönetimi yapar. |
| Kaynak İzni | `allow_host_sources` | `DOCKER`, `LOCAL_FILE` ve `KUBERNETES` kaynakları (ve `SSH_ALLOW_PRIVATE_TARGETS=true` iken özel ağ SSH hedefleri) yalnızca veritabanında bu izni açık çalışma alanlarında (varsayılan çalışma alanı dahil) kullanılabilir. |

---

## Alarm ve Bildirim Akışı

Alarmlar iki kaynaktan üretilir: işlemci sonrası çalışan kullanıcı tanımlı alarm kuralları (`AlarmRuleEvaluator`) ve hata analizlerini dinleyen yerleşik analiz alarmı (`AnalysisEventListener`). Her iki akış da alarmı önce senkron olarak PostgreSQL'e kaydeder, ardından bildirimleri `@Async` çalışan `AlarmNotifier` üzerinden dağıtır.

Aşağıdaki diyagram alarmın tetiklenmesinden kanal teslimine kadar olan akışı ve koruma mekanizmalarını gösterir.

```mermaid
flowchart TB
    ProcEvt["Processor Commit Sonrası Olaylar<br/>(LogProcessed · GroupCreated · GroupRegressed)"] --> Eval["AlarmRuleEvaluator<br/>(THRESHOLD · PATTERN/RE2J · NEW_GROUP · REGRESSION)"]
    Eval -->|"Kayan pencere ve bekleme süresi"| RedisState["Redis Sayaç ve Dedup<br/>(RuleWindowCounter · AlarmDeduplicator)"]
    RedisState -->|"Eşik / kural tetiklendi"| Dispatch["AlarmDispatcherService"]

    ErrTopic["Kafka: log-errors"] --> Analyzer["AnalyzerService<br/>(RuleBasedEngine + isteğe bağlı OpenAI)"]
    Analyzer -->|"Kafka: log-analysis"| AnaListener["AnalysisEventListener<br/>(AlarmCooldown: varsayılan 15 dk)"]
    AnaListener -->|"Bekleme süresi uygun"| Dispatch

    Dispatch -->|"Senkron kayıt"| PG["PostgreSQL: alarms"]
    Dispatch -->|"Asenkron dağıtım"| Notifier["AlarmNotifier (@Async)"]

    Notifier -->|"Proje kanalı (sınırsız)"| InApp["IN_APP<br/>(WebSocket /ws/logs)"]
    Notifier -->|"Proje başına semafor ve 500 uçuş sınırı"| Audience["ProjectAudienceLoader<br/>(O an projeye erişebilen üyeler)"]
    Audience --> Slack["SLACK<br/>(WebhookHttpClient)"]
    Audience --> Email["EMAIL<br/>(SMTP, yalnızca email_verified_at dolu)"]
    Audience --> Webhook["WEBHOOK<br/>(Public HTTPS + tek DNS çözümü)"]
```

Kural türleri, proje semaforları ve dış HTTP istemcisi ayrıntıları için [Backend README](./faultlens-backend/README.md#alarm-motoru-ve-teslim-akışı) dosyasına bakın.

---

## Hızlı Başlangıç

Gereksinimler: Git, Docker Engine ve Docker Compose v2; boş 3000, 3500, 5433, 6379, 8025, 1025, 8090, 9092 portları.

Yerel geliştirme ortamı PostgreSQL 18, Apache Kafka 4 (KRaft — ZooKeeper yok), Redis 8, Kafka UI, yerel e-posta yakalayıcı Mailpit, salt okunur Docker socket proxy (`docker-proxy`), backend ve frontend konteynerlerini başlatır:

```bash
git clone <depo-adresi> && cd FaultLens
docker compose up -d
```

- Yerel geliştirme için `.env` gerekmez. `.env.example` üretim odaklıdır; kopyalarsanız kayıt ve şifre sıfırlama kapanır. Ayar değiştirmek için `.env` dosyasına yalnızca ilgili satırları yazın.
- İlk çalıştırma imajları derlediği için birkaç dakika sürer. `curl -fsS http://localhost:3500/readyz` başarılı olunca arayüzü açın. `git pull` sonrası güncellenen imajlar için `docker compose up -d --build` kullanın.
- Geliştirme compose dosyasında `SPRING_PROFILES_ACTIVE=dev`, `REGISTRATION_ENABLED=true`, `PASSWORD_RESET_ENABLED=true` ve `SMTP_HOST=mailpit` varsayılan olarak tanımlıdır; kayıt, e-posta doğrulama ve şifre sıfırlama e-postaları yerel Mailpit arayüzüne (`http://127.0.0.1:8025`) düşer.
- Compose ile `LOCAL_FILE` yalnızca backend konteynerinin içindeki dosyaları okur; host loglarını okumak için dizini `backend` servisine salt okunur bağlayın.
- PostgreSQL 16'dan kalan eski bir yerel veritabanı biriminiz varsa yükseltme adımları için [deploy/POSTGRES_UPGRADE.md](./deploy/POSTGRES_UPGRADE.md) dosyasına bakın.
- Postgres 18 biriminiz `faultlens_app` rolünden önce oluşturulduysa backend başlamaz; rolü bir kez oluşturmak için [deploy/APP_ROLE.md](./deploy/APP_ROLE.md) adımlarını izleyin.

### İlk `admin` Şifresini Alma

Backend ilk açılışta (`DatabaseInitializer`) `admin` hesabının parolasını aşağıdaki kurala göre belirler; canlı bir platform yöneticisi ve `admin` hesabı yoksa hesabı oluşturur:

- `.env` içinde `ADMIN_INITIAL_PASSWORD` (en az 8 karakter; `admin123`, `admin` veya `password` olamaz) tanımlıysa o şifre atanır.
- `ADMIN_INITIAL_PASSWORD` boş bırakıldıysa 20 karakterli rastgele bir şifre üretilir ve backend loglarına **bir kez** yazdırılır:

```bash
docker compose logs backend | grep -A 5 "Generated initial admin password"
```

Her iki durumda da `must_change_password` etkin olduğundan ilk girişte yeni bir şifre belirlenmesi zorunludur (şifre değiştirilmeden diğer API uçları `403 PASSWORD_CHANGE_REQUIRED` döner ve WebSocket el sıkışması reddedilir).

### Yerel Erişim Adresleri

- **Web Arayüzü:** `http://localhost:3000`
- **Backend API:** `http://localhost:3500/api/v1` (Swagger UI: `http://localhost:3500/swagger-ui/index.html`)
- **Kafka UI:** `http://localhost:8090`
- **Mailpit (E-posta Yakalayıcı):** `http://127.0.0.1:8025`

> **Uyarı:** Geliştirme yığınını durdururken `docker compose stop` veya `docker compose down` kullanın; yerel veritabanı birimini koruyabilmek için geliştirme yığınında birimleri silen `-v` bayrağını kullanmayın. Geliştirme yığınını güvenilmeyen ağlarda çalıştırmayın.

---

## Docker Dışında Çalıştırma

Altyapıyı Docker'da tutup backend ve frontend'i doğrudan host üzerinde geliştirmek için:

### 1. Yalnızca Altyapıyı Başlatma

```bash
docker compose stop backend frontend   # hızlı başlangıç yığını açıksa
docker compose up -d postgres redis kafka kafka-ui mailpit
```

### 2. Backend'i Başlatma (Java 25)

```bash
cd faultlens-backend
./mvnw package -DskipUTs -DskipITs
DB_OWNER_USER=faultlens DB_OWNER_PASS=faultlens SPRING_PROFILES_ACTIVE=dev java -jar api/target/api-1.0.0-SNAPSHOT.jar
```

Yerel Mailpit için `SMTP_HOST=127.0.0.1`, `SMTP_PORT=1025`, `SMTP_AUTH=false`, `SMTP_STARTTLS=false` değişkenlerini ekleyebilirsiniz. Veritabanı rolleri ve yapılandırma ayrıntıları için [Backend README](./faultlens-backend/README.md#yerel-ortamda-çalıştırma) ve [faultlens-backend/.env.example](./faultlens-backend/.env.example) dosyalarına bakın.

### 3. Frontend'i Başlatma (Node.js >= 26, pnpm 10)

```bash
cd faultlens-frontend
npm install -g corepack@latest && corepack enable   # Node 26 Corepack'i hazır getirmez
pnpm install
pnpm dev
```

Frontend `http://localhost:3000`, backend `http://localhost:3500` adresinde dinler. Ayrıntılı kurulum notları için [Frontend README](./faultlens-frontend/README.md#kurulum-ve-çalıştırma) dosyasına bakın.

---

## Uygulama Bağlama

FaultLens; `DOCKER`, `KUBERNETES`, `SSH` ve `LOCAL_FILE` kaynaklarını collector üzerinden okur, `HTTP` kaynakları içinse doğrudan log gönderimi kabul eder. HTTP/OTLP gönderimi için arayüzden bir **HTTP / OTLP** kaynağı oluşturup o kaynağa bağlı `logs:ingest` kapsamlı bir API anahtarı (`flk_...`) üretin (kullanıcı JWT token'ları ingest uçlarında kabul edilmez).

Her iki ingest ucu (`POST /api/v1/ingest/logs` ve `POST /v1/logs`) `Content-Encoding: gzip` sıkıştırmasını destekler. 5 MB gövde sınırı (`faultlens.ingest.max-body-bytes`) hem gönderilen sıkıştırılmış gövdeye hem de açılmış (unpacked) gövdeye uygulanır; desteklenmeyen `Content-Encoding` değerleri `415 UNSUPPORTED_ENCODING` ile reddedilir. Yerelde adres olarak `http://localhost:3500` kullanın.

### Minimal JSON Ingest (`POST /api/v1/ingest/logs`)

Tek kayıt nesnesi, kayıt dizisi veya `{"logs": [...]}` gövdesi kabul edilir; yalnızca `message` alanı zorunludur (`202 {"data": {"accepted": n}}` döner):

```bash
curl -fsS -X POST https://app.example.com/api/v1/ingest/logs \
  -H "Authorization: Bearer $FAULTLENS_API_KEY" \
  -H "Content-Type: application/json" \
  -d '[{"timestamp":"2026-12-23T10:00:00Z","severity":"ERROR","message":"Payment failed","service_name":"orders"}]'
```

### OpenTelemetry Collector (`POST /v1/logs`)

`otlphttp` exporter'ı `/v1/logs` yolunu kendisi ekler; `application/x-protobuf` ve `application/json` desteklenir (varsayılan gzip sıkıştırmasıyla birlikte çalışır). İstek başına en fazla 5000 kayıt kabul edilir:

```yaml
receivers:
  otlp:
    protocols:
      grpc:
      http:

processors:
  batch:
    send_batch_size: 5000
    send_batch_max_size: 5000

exporters:
  otlphttp/faultlens:
    endpoint: https://app.example.com
    headers:
      Authorization: "Bearer ${env:FAULTLENS_API_KEY}"

service:
  pipelines:
    logs:
      receivers: [otlp]
      processors: [batch]
      exporters: [otlphttp/faultlens]
```

Docker, Kubernetes, SSH (host key doğrulama dahil), Local File, dil bazlı log yapılandırmaları ve CI/CD deployment bildirimleri için [INTEGRATION_GUIDE.md](./INTEGRATION_GUIDE.md) rehberine bakın.

---

## Portlar

Tüm servis portları bu tabloda tek kaynak olarak listelenmiştir:

| Servis | Adres (Host) | Yığın / Not |
| --- | --- | --- |
| Frontend (Next.js) | `http://localhost:3000` | `pnpm dev` / `docker-compose.yml`; üretimde yalnızca `127.0.0.1:${FRONTEND_PORT:-3000}` |
| Backend API | `http://localhost:3500/api/v1` | `PORT`, Swagger UI: `/swagger-ui/index.html`, OTLP: `/v1/logs`, sağlık uçları: `/livez`, `/readyz`; üretimde yalnızca `127.0.0.1:${BACKEND_PORT:-3500}` |
| Backend WebSocket | `ws://localhost:3500/ws/logs` | `NEXT_PUBLIC_WS_URL=ws://localhost:3500/ws` (`/logs` yolunu frontend ekler) |
| Backend Actuator (İzleme) | Yayınlanmaz (`backend:9464`) | `MANAGEMENT_PORT=9464` (`docker-compose.observability.yml` / Helm); Prometheus `/actuator/prometheus` ucunu kimliksiz tarar, asla halka açılmaz |
| PostgreSQL 18 | `localhost:5433` | `docker-compose.yml` (`5433:5432`); konteyner içinden `postgres:5432` |
| Redis 8 | `localhost:6379` | `docker-compose.yml` |
| Apache Kafka 4 | `localhost:9092` | `docker-compose.yml`; konteyner içinden `kafka:29092` |
| Kafka UI | `http://localhost:8090` | `docker-compose.yml` (`8090:8080`) |
| Mailpit (UI / SMTP) | `http://127.0.0.1:8025` / `127.0.0.1:1025` | Yalnızca `127.0.0.1`; geliştirme e-postaları (kayıt, doğrulama, şifre sıfırlama) |
| Docker Socket Proxy | Yayınlanmaz (`docker-proxy:2375`) | Salt okunur (`CONTAINERS=1`, `POST=0`); yalnızca iç ağdan erişilir |
| Grafana | `http://localhost:3001` | `docker-compose.observability.yml` |
| Prometheus | `http://localhost:9090` | `docker-compose.observability.yml` |
| Jaeger UI | `http://localhost:16686` | `docker-compose.observability.yml` (OTLP `4317`/`4318` iç ağda kalır) |

---

## Üretim Kurulumu

Üretim yığını ([`docker-compose.prod.yml`](./docker-compose.prod.yml)) PostgreSQL 18, Redis ve Kafka'nın yönetilen (managed) veya ayrı sunucularda çalıştığını varsayar. Backend ve frontend konteynerleri yalnızca `127.0.0.1` üzerinde yayınlanır; tek halka açık giriş noktası TLS sonlandırması yapan host Nginx'tir ([`deploy/nginx.conf`](./deploy/nginx.conf)).

> **Not:** Hazır yapılandırma Redis'e parolasız, Kafka'ya PLAINTEXT bağlanır. Bu servisleri yalnızca özel ağdan erişilebilir tutun; parola/TLS/SASL gerekiyorsa ilgili Spring ayarlarını compose dosyasına eklemeniz gerekir.

Aşağıdaki diyagram üretim ağ topolojisini, loopback yayınlarını, özel Docker ağını ve dış yönetilen bağımlılıkları gösterir.

```mermaid
flowchart TB
    Internet["İnternet / İstemciler"] -->|"HTTPS :443<br/>(HTTP :80 -> 301)"| Nginx["Host Nginx<br/>TLS · Güvenlik Başlıkları<br/>Bağlantı Sınırı · 5 MB Ingest"]

    Nginx -->|"/"| LoopUI["127.0.0.1:3000"]
    Nginx -->|"/api/v1/ · /v1/logs · /ws"| LoopAPI["127.0.0.1:3500"]
    Nginx -.->|"/actuator -> 404"| Blocked["Engelli"]

    subgraph ProdNet["faultlens-prod-net (172.30.0.0/24 · Geçit 172.30.0.1)"]
        FE["faultlens-frontend-prod"]
        BE["faultlens-backend-prod<br/>(BACKEND_MEMORY: 3g)"]
        Proxy["docker-proxy<br/>(CONTAINERS=1, POST=0)"]
        Backup["db-backup<br/>(Günlük pg_dump -Fc)"]
        BE -->|"TCP :2375 (RO)"| Proxy
    end

    LoopUI --> FE
    LoopAPI --> BE

    Proxy -->|"ro"| Sock["Host /var/run/docker.sock"]
    BE -->|"faultlens_app + owner"| ManagedPG["Yönetilen PostgreSQL 18"]
    Backup -->|"DB_OWNER_USER"| ManagedPG
    BE --> ManagedRedis["Yönetilen Redis"]
    BE --> ManagedKafka["Yönetilen Kafka"]
```

### Adım 1: Gizli Anahtarları Üretme

Depo kökünde `.env.example` dosyasından kendi üretim `.env` dosyanızı oluşturun ve aşağıdaki gizli değerleri üretin:

```bash
cp -n .env.example .env && chmod 600 .env
openssl rand -base64 48   # JWT_SECRET (>= 32 bayt)
openssl rand -base64 32   # SECRETS_ENCRYPTION_KEY (tam 32 bayt, AES-256-GCM)
openssl rand -base64 32   # FAULTLENS_IDENTITY_PEPPER (Redis özetleri için ayrı pepper)
```

- Üretimde (`dev`/`local`/`test` profilleri dışında) `SECRETS_ENCRYPTION_KEY` olmadan backend başlamaz ve `docker-compose.prod.yml` boş değerle açılmayı reddeder.
- `FAULTLENS_IDENTITY_PEPPER` boş bırakılırsa `JWT_SECRET`'tan türetilir ve başlangıçta uyarı loglanır; üretimde ayrı değer atanmalıdır.
- İlk yönetici şifresini kendiniz belirlemek için `ADMIN_INITIAL_PASSWORD` (en az 8 karakter) verin veya boş bırakıp ilk başlangıç logundan okuyun.

### Adım 2: Veritabanı Rolünü (`faultlens_app`) Hazırlama

Backend, normal isteklerde kısıtlı `faultlens_app` rolüyle (`DB_USER`/`DB_PASS`), göçler/partition/saklama/yedekleme işlemlerinde şema sahibiyle (`DB_OWNER_USER`/`DB_OWNER_PASS`) bağlanır. Önce `faultlens` veritabanını ve sahibi olacak kullanıcıyı (`DB_OWNER_USER`) oluşturun; betik yalnızca `faultlens_app` rolünü yaratır. Yönetilen veya harici PostgreSQL 18 üzerinde ilk başlatmadan önce rolü oluşturun:

```bash
read -rs FAULTLENS_APP_PASSWORD && export FAULTLENS_APP_PASSWORD
read -rs PGPASSWORD && export PGPASSWORD
PGHOST=db.example.com PGUSER=postgres PGDATABASE=faultlens sh deploy/postgres/01-app-role.sh
unset FAULTLENS_APP_PASSWORD PGPASSWORD
```

> Süper kullanıcı olmayan yönetilen veritabanı kullanıcılarında (RDS, Cloud SQL, Azure) sunucu logu şifreyi düz metin yazabilir; geçici bir şifreyle çalıştırıp ardından `psql -h db.example.com -U postgres -d faultlens -c '\password faultlens_app'` ile asıl şifreyi belirleyin. Şema hazırlığı, `btree_gin` uzantısı, PgBouncer (`session` modu gereksinimi) ve yükseltme ayrıntıları için [deploy/APP_ROLE.md](./deploy/APP_ROLE.md) dosyasına bakın.

### Adım 3: Üretim Ortam Değişkenlerini Ayarlama ve Konteynerleri Başlatma

Tek alan adı (`https://app.example.com`) arkasında çalışacak şekilde `.env` içinde temel değişkenleri tanımlayın:

- **Veritabanı / Altyapı:** `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER=faultlens_app`, `DB_PASS`, `DB_OWNER_USER`, `DB_OWNER_PASS`, `REDIS_HOST`, `REDIS_PORT`, `KAFKA_SERVERS`
- **Güvenlik ve Alan Adı:** `JWT_SECRET`, `SECRETS_ENCRYPTION_KEY`, `SECRETS_ENCRYPTION_KEY_ID=k1`, `FAULTLENS_IDENTITY_PEPPER`, `CORS_ORIGINS=https://app.example.com`, `APP_URL=https://app.example.com`, `REFRESH_COOKIE_SECURE=true`
- **Frontend Derleme Argümanları (derleme anında gömülür):** `NEXT_PUBLIC_API_URL=https://app.example.com/api/v1`, `NEXT_PUBLIC_WS_URL=wss://app.example.com/ws`. `NEXT_PUBLIC_API_URL` ve `NEXT_PUBLIC_WS_URL` değerlerini mutlaka kendi alan adınızla değiştirin.
- **Kaynak Sınırı:** `BACKEND_MEMORY` (varsayılan `3g`; JVM heap'i konteyner sınırının `%75`'i olarak `-XX:MaxRAMPercentage=75` ile ayarlanır)
- **Proxy Güveni (`TRUSTED_PROXIES`):** `docker-compose.prod.yml` kendi izole ağı `faultlens-prod-net` (`172.30.0.0/24`, geçit `172.30.0.1`) ile gelir; boş veya atanmamış `TRUSTED_PROXIES` bu dosyada otomatik olarak `172.30.0.1/32` olur. Hiçbir proxy'ye güvenmemek için açıkça `none` yazın; doğrudan host kurulumda `127.0.0.1/32,::1/128` kullanın. `REGISTRATION_ENABLED=true` iken güvenilen proxy yoksa başlangıçta uyarı loglanır ve `X-Forwarded-For` yok sayılır. (Geliştirme ağı `faultlens_default`'tan bağımsızdır; geçişte normal `up -d` komutu konteynerleri yeni ağda yeniden oluşturur ve veri birimlerini değiştirmez.)
- **İsteğe Bağlı Özellikler:** SMTP (`SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD`, `SMTP_FROM`), kendi kendine kayıt (`REGISTRATION_ENABLED`), şifre sıfırlama (`PASSWORD_RESET_ENABLED`), Google OIDC (`GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `API_PUBLIC_URL=https://app.example.com` — ayrıntılar [GOOGLE_LOGIN.md](./faultlens-backend/docs/GOOGLE_LOGIN.md)), OpenAI (`AI_ENABLED=true`, `OPENAI_API_KEY`).

Yığını derleyip başlatın:

```bash
docker compose -f docker-compose.prod.yml up -d --build
```

`NEXT_PUBLIC_API_URL` veya `NEXT_PUBLIC_WS_URL` değiştiğinde frontend imajını yeniden derleyin (`docker compose -f docker-compose.prod.yml build frontend && docker compose -f docker-compose.prod.yml up -d frontend`).

Kubernetes kurulumları için ayrıca [deploy/helm/faultlens/Chart.yaml](./deploy/helm/faultlens/Chart.yaml) ve [deploy/helm/faultlens/values.yaml](./deploy/helm/faultlens/values.yaml) Helm chart'ı mevcuttur.

### Adım 4: Nginx ve TLS Sertifikası

[`deploy/nginx.conf`](./deploy/nginx.conf) örneği `/api/v1/`, `/v1/logs` ve `/ws` yollarını `127.0.0.1:3500`'e, geri kalanını `127.0.0.1:3000`'e yönlendirir; `/actuator` yolunu `404` ile kapatır; iki ingest yolunda (`/api/v1/ingest/logs` ve `/v1/logs`) 5 MB gövdeye izin verir (diğer yollarda 2 MB) ve istemci adresi başına eşzamanlı bağlantı sınırı uygular (genel 300, `/ws` için ayrı 300, ingest yolları için ayrı 20).

```bash
sudo certbot certonly --nginx -d app.example.com
sudo cp deploy/nginx.conf /etc/nginx/sites-available/faultlens
sudo sed -i 's/app\.faultlens\.com/app.example.com/g' /etc/nginx/sites-available/faultlens
sudo ln -s /etc/nginx/sites-available/faultlens /etc/nginx/sites-enabled/
sudo nginx -t && sudo systemctl reload nginx
```

> **Not:** `http2 on;` yönergesi Nginx 1.25.1 veya üstünü gerektirir. Daha eski sürümde bu satırı silip `listen 443 ssl http2;` yazın.

### Adım 5: İlk Giriş ve Sağlık Kontrolü

1. Sunucudan hazır olma uçlarını kontrol edin:
   ```bash
   curl -fsS http://127.0.0.1:3500/readyz
   curl -fsS http://127.0.0.1:3000/api/health
   ```
2. `https://app.example.com` adresinden `admin` hesabıyla giriş yapın (şifre belirlemediyseniz `docker compose -f docker-compose.prod.yml logs backend` çıktısından alın) ve zorunlu şifre değişikliğini tamamlayın.
3. Alarm e-postaları yalnızca doğrulanmış e-posta adreslerine gönderilir (`email_verified_at IS NOT NULL`); `admin` hesabına gerçek bir e-posta tanımlayıp doğrulayın.

### Adım 6: Yedekleme ve Geri Yükleme

`docker-compose.prod.yml` içindeki `db-backup` servisi [`deploy/backup/pg-backup.sh`](./deploy/backup/pg-backup.sh) betiğini çalıştırır: her gün `BACKUP_HOUR` UTC'de (varsayılan `02`) şema sahibiyle (`DB_OWNER_USER`) sıkıştırılmış özel biçimli `pg_dump -Fc` alır, `pg_restore --list` ile doğrular ve `BACKUP_KEEP_DAYS` (varsayılan `14`) gün saklar.

Tek seferlik anlık yedek alma:

```bash
docker compose -f docker-compose.prod.yml run --rm db-backup --now
```

Yedekleri listeleyin, backend'i durdurun ve boş veritabanına `db-backup` konteynerinden geri yükleyin (önce `faultlens_app` rolünü `deploy/postgres/01-app-role.sh` ile oluşturun; `--no-privileges` / `--no-acl` **kullanmayın**, yoksa `faultlens_app` yetkisiz kalır):

```bash
docker compose -f docker-compose.prod.yml run --rm --entrypoint ls db-backup /backups
docker compose -f docker-compose.prod.yml stop backend
docker compose -f docker-compose.prod.yml run --rm --entrypoint pg_restore db-backup -d faultlens --no-owner /backups/faultlens-YYYYmmdd-HHMMSS.dump
```

### Yedeklerden Ayrı Saklanması Gerekenler

- **`SECRETS_ENCRYPTION_KEY` (ve anahtar rotasyonu sırasında `SECRETS_ENCRYPTION_OLD_KEYS`):** Veritabanı yedeklerinden **mutlaka ayrı** bir gizli yöneticide saklanmalıdır. Yedekle aynı yerde tutulursa şifrelenmiş SSH kimlik bilgileri ve webhook URL'leri çözülebilir; kaybolursa saklanan tüm kaynak kimlik bilgileri ve webhook adresleri geri döndürülemez biçimde okunamaz olur.
- **`JWT_SECRET`, `FAULTLENS_IDENTITY_PEPPER`, SMTP / Google OAuth2 / OpenAI anahtarları ve TLS özel anahtarları:** Veritabanı yedek arşivlerinin dışında tutulmalıdır.
- **Sunucu dışı kopya:** `faultlens_backups` birimi (veya `BACKUP_DIR`) düzenli olarak sunucu dışındaki ayrı bir depolamaya kopyalanmalıdır.

---

## Güvenlik Özeti

- **İki Katmanlı Kiracı İzolasyonu:** Uygulama katmanında `TenantFilter` + proje kapsamlı repository sorguları (ArchUnit ile doğrulanır); veritabanı katmanında kısıtlı `faultlens_app` rolü, 9 küçük kiracı tablosunda PostgreSQL RLS ve `log_entries` için `log_entries_scoped` görünümü.
- **Saklanan Verinin Şifrelenmesi (AES-256-GCM):** `log_sources.config` içindeki gizli alanlar (SSH özel anahtarı, parolası, passphrase, token'lar) ve `notification_settings` webhook URL'leri proje/kullanıcı ve JSON yoluna bağlı AAD ile şifrelenir; API yanıtlarında maskelenir (`••••••••`). Anahtar rotasyonu `SECRETS_ENCRYPTION_KEY_ID` ve `SECRETS_ENCRYPTION_OLD_KEYS` ile desteklenir ([ADR 0005](./faultlens-backend/docs/adr/0005-workspaces-and-tenancy.md)).
- **Oturum ve Kimlik Güvenliği:** 15 dakikalık kısa ömürlü JWT erişim token'ları + Redis'te tek kullanımlık dönen `HttpOnly; SameSite=Strict` yenileme çerezi (`faultlens_refresh`); oturum dönemi (`session epoch`) ile fail-closed toplu oturum iptali; `BCrypt` ile parola özetleme; başarısız giriş kilidi (5 hata / 15 dk); isteğe bağlı Google OIDC + PKCE (`S256`).
- **Kapsamı Sınırlı API Anahtarları:** `flk_...` anahtarları yalnızca tanımlandıkları projeye ve kapsamlara (`deployments:write`, `logs:ingest`, `logs:read`, `alarms:read`) erişir; anahtar başına dakikada 600 istek sınırı vardır.
- **SSRF, ReDoS ve Kaynak Tüketimi Korumaları:** Webhook ve Slack çağrıları tek DNS çözümüyle özel/iç adresleri reddeder, yönlendirmeleri kapatır ve 10 sn toplam zaman aşımı uygular (`WebhookHttpClient`). SSH hedefleri için TOFU host key parmak izi zorunludur ve özel ağlara yalnızca `SSH_ALLOW_PRIVATE_TARGETS=true` + `allow_host_sources` birlikte açıksa izin verilir. `LOCAL_FILE` kaynakları `COLLECTOR_FILE_ALLOWED_DIRS` ile sınırlıdır; Docker erişimi salt okunur `docker-proxy` üzerinden yapılır. Kullanıcı tanımlı `PATTERN` alarm kuralları doğrusal zamanlı RE2/J motoruyla ve toplu zaman bütçesiyle değerlendirilir. Ingest uçları gövde boyutu (5 MB sıkıştırılmış ve açılmış), kayıt sayısı (5.000), genişleme bütçesi (32 MiB) ve eşzamanlılık yuvalarıyla korunur.
- **HTTP Güvenlik Başlıkları ve Proxy Güveni:** `deploy/nginx.conf` HSTS, CSP, `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy`, `Permissions-Policy` ve `COOP` başlıklarını ekler; `X-Forwarded-For` yalnızca `TRUSTED_PROXIES` içindeki adreslerden kabul edilir.

---

## Gözlemlenebilirlik

Geliştirme veya test yığınına metrik ve dağıtık izleme (distributed tracing) eklemek için [`docker-compose.observability.yml`](./docker-compose.observability.yml) dosyasını birleştirin:

```bash
docker compose -f docker-compose.yml -f docker-compose.observability.yml up -d
```

- **Sağlık Uçları:** `/livez` ve `/readyz` her zaman ana portta (`3500`) kalır; konteyner sağlık kontrolleri `MANAGEMENT_PORT` ayarlı olsa da çalışmaya devam eder.
- **Prometheus Metrikleri (`http://localhost:9090`):** `MANAGEMENT_PORT=9464` ayarlandığında Actuator ayrı ve dışa yayınlanmayan bir portta açılır; Prometheus `/actuator/prometheus` ucunu kimliksiz tarar ([`deploy/observability/prometheus.yml`](./deploy/observability/prometheus.yml)). `MANAGEMENT_PORT` boşsa `/actuator/prometheus` ana portta kalır ve `ADMIN` rolü ister.
- **Grafana Panosu (`http://localhost:3001`):** Giriş: `admin` / `GRAFANA_ADMIN_PASSWORD` (varsayılan `admin`). Hazır `FaultLens` panosu ([`deploy/observability/grafana/dashboards/faultlens.json`](./deploy/observability/grafana/dashboards/faultlens.json)) log alım hızı (`faultlens_logs_ingested_total`), Kafka tüketici gecikmesi (`faultlens_kafka_consumer_lag`), alarmlar (`faultlens_alarms_fired_total`), DLQ sayısı (`faultlens_logs_dlq_total`), analiz p95 süresi (`faultlens_analysis_duration_seconds`), OpenAI token kullanımı (`faultlens_ai_tokens_total`), HTTP p95 gecikmeleri ve JVM heap kullanımını izler.
- **Dağıtık İzleme — Jaeger (`http://localhost:16686`):** `TRACING_EXPORT_ENABLED=true` ile OpenTelemetry OTLP izleri `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT` adresine (varsayılan `http://jaeger:4318/v1/traces`) gönderilir; örnekleme oranı `TRACING_SAMPLING_PROBABILITY` ile ayarlanır.

---

## CI ve Sürüm Süreci

GitHub Actions iş akışları [`.github/workflows/ci.yml`](./.github/workflows/ci.yml) (`master` ve `dev` dallarında her `push` ve `pull_request` için) ve [`.github/workflows/release.yml`](./.github/workflows/release.yml) (yalnızca deponun kendi `master` dalına yapılan push'ta `FaultLens CI` başarılı olduğunda) dosyalarında tanımlıdır. Bağımlılık güncellemeleri [`.github/dependabot.yml`](./.github/dependabot.yml) ile haftalık olarak `dev` dalına açılır.

Aşağıdaki diyagram CI doğrulama işlerini ve `master` üzerinde otomatik sürüm ile konteyner imajı yayınlama hattını gösterir.

```mermaid
flowchart TB
    Trigger["Push / PR<br/>(master, dev)"]

    Trigger --> BE["backend<br/>(JDK 25 · verify -DskipITs)"]
    Trigger --> BEIT["backend-it<br/>(Testcontainers *IT · OpenAPI)"]
    Trigger --> FE["frontend<br/>(Node 26 · audit · lint · format<br/>gen:api · typecheck · test · build)"]
    Trigger -->|"Yalnızca PR"| DepRev["dependency-review<br/>(high+ açık engeli)"]

    BE --> E2E["e2e<br/>(Playwright + faultlens-e2e)"]
    FE --> E2E

    E2E -->|"CI başarılı<br/>(deponun master push'ı)"| Rel["release.yml: release<br/>(semantic-release · tag · Release)"]
    BEIT -->|"CI başarılı<br/>(deponun master push'ı)"| Rel

    Rel -->|"Yeni sürüm yayınlandıysa"| Img["release.yml: images<br/>(backend ve frontend -> GHCR)"]
```

- **Sürümleme ([`.releaserc.json`](./.releaserc.json)):** `semantic-release`, `master` dalındaki Conventional Commits iletilerinden bir sonraki semver sürümünü (`v${version}`) hesaplar, Git etiketi ve GitHub Release notlarını oluşturur.
- **Konteyner İmajları:** `release.yml`, her yeni sürümde `faultlens-backend` ve `faultlens-frontend` imajlarını semver, `major.minor` ve `latest` etiketleriyle GitHub Container Registry'ye (`ghcr.io`) gönderir. Frontend imajları için depo değişkenleri (`vars.NEXT_PUBLIC_API_URL`, `vars.NEXT_PUBLIC_WS_URL`) derleme argümanı olarak aktarılır.

---

## Testler

Başlıca test komutları:

### Backend (Maven Wrapper)

```bash
cd faultlens-backend
# Birim testleri ve ArchUnit kuralları (Docker gerekmez)
./mvnw -B -ntp verify -DskipITs

# Tek bir birim test sınıfı
./mvnw test -pl api -am -Dtest=IngestSlotsTest -Dsurefire.failIfNoSpecifiedTests=false

# Entegrasyon testleri (*IT — Testcontainers ile gerçek PostgreSQL, Kafka ve Redis; Docker gerekir)
./mvnw -B -ntp verify -DskipUTs -pl api -am
```

JaCoCo kapsam raporları `verify` sonrası modül başına `target/site/jacoco/index.html`, tüm backend birleşik raporu ise `api/target/site/jacoco-aggregate/index.html` konumunda üretilir. `OpenApiContractIT`, çalışan API'nin [`contracts/openapi.json`](./contracts/openapi.json) sözleşmesiyle eşleştiğini doğrular.

### Frontend (pnpm)

```bash
cd faultlens-frontend
pnpm lint
pnpm format:check
pnpm gen:api && git diff --exit-code -- shared/api/schema.d.ts
pnpm typecheck          # DTO'ların schema.d.ts ile uyumunu da denetler
pnpm test               # Vitest birim testleri (MSW ile)
pnpm test:coverage      # Kapsam raporu -> coverage/index.html
```

OpenAPI sözleşmesi güncellendiğinde TypeScript tiplerini yeniden üretin:

```bash
cd faultlens-frontend && pnpm gen:api
```

### Uçtan Uca (E2E) Testler — Playwright

Playwright testleri, geliştirme veritabanıyla çakışmaması için kendi proje adı (`faultlens-e2e`) tanımlı izole Compose geçersiz kılmasıyla ([`docker-compose.e2e.yml`](./docker-compose.e2e.yml)) çalışır. Önce geliştirme yığınını durdurun (`docker compose stop`).

```bash
# 1. İzole E2E yığınını başlatın
docker compose -p faultlens-e2e -f docker-compose.yml -f docker-compose.e2e.yml up -d --build

# 2. Bağımlılıkları ve Chromium'u kurun, servisler hazır olunca testleri çalıştırın
cd faultlens-frontend
pnpm install
pnpm e2e:install
until curl -fsS http://localhost:3500/readyz && curl -fsS http://localhost:3000/login >/dev/null; do sleep 2; done
pnpm e2e

# 3. Yalnızca izole faultlens-e2e yığınını temizleyin (geliştirme projesinde down -v KULLANMAYIN)
cd ..
docker compose -p faultlens-e2e -f docker-compose.yml -f docker-compose.e2e.yml down -v --remove-orphans
```

Ayrıntılı E2E adımları: [Frontend README](./faultlens-frontend/README.md#uçtan-uca-e2e-testler--playwright).

### Performans ve İzolasyon Ölçümleri (`bench/`)

İzole çoklu örnek kıyaslama yığını ([`bench/docker-compose.yml`](./bench/docker-compose.yml), proje adı `faultlens-bench`) ve 50 proje / `faultlens_app` RLS + görünüm sorgu ölçüm betiği ([`bench/tenancy.sql`](./bench/tenancy.sql)) depo içinde yer alır.

---

## Depo Yapısı

```text
FaultLens/
├── faultlens-backend/        # Java 25 / Spring Boot 4 çok modüllü Maven projesi
│   ├── common/               # Ortak DTO'lar, enum'lar, kiracı bağlamı, metin temizleyiciler
│   ├── collector/            # Docker, K8s, SSH, Local File adaptörleri, Redis kiralamaları, Kafka producer
│   ├── processor/            # Kafka tüketici, ayrıştırıcı zinciri, SHA-256 gruplama, canlı yayın
│   ├── analyzer/             # Kural tabanlı ve OpenAI analiz motorları, deployment korelasyonu
│   ├── api/                  # REST controller'lar, güvenlik, WebSocket, alarmlar, Flyway göçleri
│   └── docs/                 # Mimari, Google OIDC ve ADR dokümanları
├── faultlens-frontend/       # Next.js 16 / React 19 / TypeScript arayüzü
│   ├── app/                  # App Router sayfaları ve /api/health
│   ├── features/             # İş alanları (logs, sources, alarms, analyses, deployments, dashboard, landing, workspaces, members, apiKeys, auth, settings, platform, users)
│   ├── shared/               # Ortak UI bileşenleri, API istemcisi ve OpenAPI tip kontrolleri
│   ├── design-system/        # Instrument tasarım sistemi notları ve kaynak CSS
│   ├── i18n/                 # next-intl yapılandırması (tr / en)
│   └── e2e/                  # Playwright uçtan uca testleri
├── contracts/                # Backend tarafından üretilen OpenAPI 3.1 sözleşmesi (openapi.json)
├── deploy/                   # Nginx, Postgres rol/yükseltme, yedekleme, super-owner, observability ve Helm chart
├── bench/                    # İzole kıyaslama Compose yığını ve tenancy SQL kıyaslaması
├── .github/                  # CI, Release iş akışları ve Dependabot yapılandırması
├── docker-compose.yml        # Yerel geliştirme yığını
├── docker-compose.prod.yml   # Üretim yığını (loopback yayın, BACKEND_MEMORY, docker-proxy, db-backup)
├── docker-compose.observability.yml  # Prometheus, Grafana ve Jaeger eklentisi
└── docker-compose.e2e.yml    # İzole Playwright E2E geçersiz kılması
```

---

## Dokümantasyon Dizini

| Doküman | Açıklama |
| --- | --- |
| [INTEGRATION_GUIDE.md](./INTEGRATION_GUIDE.md) | Uygulamaları Local File, Docker, SSH, Kubernetes, CI/CD deployment ve HTTP/OTLP üzerinden bağlama rehberi. |
| [faultlens-backend/README.md](./faultlens-backend/README.md) | Backend modülleri, veritabanı kimlik bilgileri, üretim anahtarları ve yerel backend geliştirme rehberi. |
| [faultlens-backend/docs/API.md](./faultlens-backend/docs/API.md) | REST uçları, WebSocket kanalları ve hata kodları referansı. |
| [faultlens-frontend/README.md](./faultlens-frontend/README.md) | Frontend yapısı, komutlar, OpenAPI tip eşitleme, Playwright E2E ve [bağlamsal yardım videoları/konuları](./faultlens-frontend/README.md#bağlamsal-yardım) rehberi. |
| [faultlens-frontend/design-system/](./faultlens-frontend/design-system/) | Arayüz tasarım sistemi notları. |
| [deploy/APP_ROLE.md](./deploy/APP_ROLE.md) | Kısıtlı `faultlens_app` veritabanı rolü, RLS doğrulaması, şema hazırlığı, V28–V32 yükseltmesi ve super owner kullanımı. |
| [deploy/POSTGRES_UPGRADE.md](./deploy/POSTGRES_UPGRADE.md) | Yerel geliştirme ve üretim ortamları için PostgreSQL 16 → 18 yükseltme ve veri taşıma adımları. |
| [bench/](./bench/) | Performans ölçüm betikleri; çalıştırma komutları dosya başlıklarındadır. |
| [faultlens-backend/docs/GOOGLE_LOGIN.md](./faultlens-backend/docs/GOOGLE_LOGIN.md) | Google OpenID Connect (Authorization Code + PKCE) kurulumu, hesap eşleştirme ve yerel test adımları. |
| [faultlens-backend/docs/ARCHITECTURE.md](./faultlens-backend/docs/ARCHITECTURE.md) | Backend çok modüllü mimari ve veri akışı tasarım notları (güncel detaylarda kod ve ADR'ler esastır). |
| [faultlens-backend/docs/adr/0001-alarm-rule-engine.md](./faultlens-backend/docs/adr/0001-alarm-rule-engine.md) | ADR 0001 — Sunucu taraflı alarm kural motoru, Redis kayan pencere ve bekleme süresi tasarımı. |
| [ADR 0002](./faultlens-backend/docs/adr/0002-notification-channels-and-sessions.md) | Bildirim kanalları, roller ve oturumlar. |
| [ADR 0003](./faultlens-backend/docs/adr/0003-scaling-and-observability.md) | Ölçekleme ve gözlemlenebilirlik. |
| [faultlens-backend/docs/adr/0004-log-group-lifecycle.md](./faultlens-backend/docs/adr/0004-log-group-lifecycle.md) | ADR 0004 — Hata grubu yaşam döngüsü (`UNRESOLVED`/`RESOLVED`/`IGNORED`), regresyonlar, atama, yorum ve birleştirme. |
| [faultlens-backend/docs/adr/0005-workspaces-and-tenancy.md](./faultlens-backend/docs/adr/0005-workspaces-and-tenancy.md) | ADR 0005 — Çalışma alanları, proje izolasyonu, RLS/görünüm, personel/davet, kotalar, şifreleme ve silme/temizleme kararları. |
| [contracts/openapi.json](./contracts/openapi.json) | Backend'den üretilen ve frontend tiplerine kaynak olan OpenAPI 3.1 API sözleşmesi. |

---

## Katkı Kuralları

- **Conventional Commits (zorunlu):** Sürüm numaraları ve sürüm notları [`.releaserc.json`](./.releaserc.json) üzerinden `semantic-release` ile otomatik üretilir. Commit iletilerinde `feat:`, `fix:`, `perf:`, `refactor:`, `docs:`, `test:`, `chore:` ön eklerini kullanın (`feat:` minor, `fix:`/`perf:` patch, `BREAKING CHANGE:` major sürüm çıkarır).
- **Dal akışı:** Günlük geliştirme ve Dependabot güncellemeleri `dev` dalına gider; `master` dalına geçen ve CI'ı başarıyla tamamlayan değişiklikler otomatik sürüm ve GHCR imaj yayını tetikler.
- **Kod biçimlendirme ve pre-commit hook:** `faultlens-frontend` altında `pnpm install` çalıştırıldığında Husky pre-commit hook'u kurulur; commit edilen dosyalarda `eslint --fix` ve `prettier --write` otomatik çalışır.
- **API sözleşmesi eşitlemesi:** Backend REST uçlarını veya DTO'larını değiştirdiğinizde [`contracts/openapi.json`](./contracts/openapi.json) dosyasını güncelleyin ve `faultlens-frontend` içinde `pnpm gen:api` çalıştırıp `shared/api/schema.d.ts` dosyasını commit'e ekleyin (CI bunu doğrular).
- **Gizli dosyalar:** `.env`, `.env.production`, özel anahtar (`*.pem`, `*.key`) veya `kubeconfig` dosyalarını asla commit etmeyin.
