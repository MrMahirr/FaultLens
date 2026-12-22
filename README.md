# FaultLens 🔍

FaultLens, yapay zeka destekli, modern ve yüksek performanslı bir log analizi ve izleme (monitoring) platformudur. Geliştiricilerin ve sistem yöneticilerinin logları merkezi bir noktada toplamalarını, hataların kök nedenlerini (Root Cause Analysis) yapay zeka ile saniyeler içinde bulmalarını sağlar.

## 🚀 Temel Özellikler
- **Gerçek Zamanlı Log Akışı (Live Tail):** Logları anlık olarak süzülmüş ve formatlanmış bir şekilde izleyin.
- **Yapay Zeka ile Kök Neden Analizi:** Anlaşılmaz stacktrace'leri ve hataları saniyeler içinde analiz edin, çözüm önerileri alın.
- **Çoklu Kaynak Desteği:** Docker, Kubernetes, SSH (özel anahtar + doğrulanmış host key parmak izi ile uzak dosya veya Docker container logları), Local File ve HTTP / OTLP üzerinden kolayca log toplayın.
- **Gelişmiş Filtreleme ve Arama:** Milyonlarca satır log içerisinde saniyeler içinde arama yapın.
- **Modern Arayüz:** Kullanıcı dostu, animasyonlu ve "dark mode" destekli harika tasarım.

## 🏗️ Mimari ve Teknolojiler
Proje iki ana bileşenden oluşmaktadır:
1. **Frontend (Kullanıcı Arayüzü):** Next.js, React, TailwindCSS ve TypeScript kullanılarak geliştirilmiştir.
2. **Backend (Sunucu ve Veri İşleme):** Java 25, Spring Boot 4, Apache Kafka ve PostgreSQL kullanılarak yüksek veri hacimlerini işleyebilecek şekilde tasarlanmıştır.

## 🏃‍♂️ Kurulum ve Çalıştırma

Projeyi lokal ortamınızda çalıştırmak için aşağıdaki adımları izleyebilirsiniz. Veritabanı ve Kafka gibi bağımlılıklar için projenin kök dizinindeki `docker-compose.yml` dosyasını kullanabilirsiniz.

### 1. Altyapıyı Ayağa Kaldırma (Docker)
```bash
docker compose up -d
```
Bu komut PostgreSQL 18, Apache Kafka 4 (KRaft — Zookeeper yok), Redis 8, Kafka UI (http://localhost:8090) ve yerel e-posta yakalayıcı Mailpit'i (http://127.0.0.1:8025) başlatır; backend ve frontend imajlarını da derleyip çalıştırır. Geliştirme compose dosyasında backend varsayılan olarak Mailpit'e bağlanır ve kayıt/şifre sıfırlama akışı yerel olarak çalışır (`REGISTRATION_ENABLED=true`, `SMTP_HOST=mailpit`). Postgres 16'dan gelen eski bir yerel veritabanınız varsa: [deploy/POSTGRES_UPGRADE.md](./deploy/POSTGRES_UPGRADE.md). Postgres 18 volume'ünüz `faultlens_app` rolünden önce oluşturulduysa backend başlamaz; rolü bir kez oluşturun: [deploy/APP_ROLE.md](./deploy/APP_ROLE.md).

### 2. Backend'i Başlatma
Detaylı bilgi için [Backend README](./faultlens-backend/README.md) dosyasına göz atın. Lokal çalıştırmada `SPRING_PROFILES_ACTIVE=dev` (veya bir `SECRETS_ENCRYPTION_KEY`) tanımlayın (`docker-compose.yml` varsayılan olarak `SPRING_PROFILES_ACTIVE=dev` kullanır):
```bash
cd faultlens-backend
SPRING_PROFILES_ACTIVE=dev ./mvnw clean compile spring-boot:run -pl api
```

### 3. Frontend'i Başlatma
Detaylı bilgi için [Frontend README](./faultlens-frontend/README.md) dosyasına göz atın.
```bash
cd faultlens-frontend
pnpm install
pnpm dev
```

Uygulama başarıyla başlatıldığında **http://localhost:3000** adresinden arayüze erişebilirsiniz.

### Portlar (tek kaynak)
| Servis | Adres (host) | Not |
|---|---|---|
| Frontend (Next.js) | `http://localhost:3000` | `pnpm dev` / compose |
| Backend API | `http://localhost:3500/api/v1` | `PORT`, Swagger: `/swagger-ui/index.html` |
| Backend WebSocket | `ws://localhost:3500/ws/logs` | `NEXT_PUBLIC_WS_URL=ws://localhost:3500/ws` (`/logs` frontend ekler) |
| PostgreSQL | `localhost:5433` | compose `5433:5432`; container içinden `postgres:5432` |
| Redis | `localhost:6379` | |
| Kafka | `localhost:9092` | container içinden `kafka:29092` |
| Kafka UI | `http://localhost:8090` | |
| Mailpit (UI / SMTP) | `http://127.0.0.1:8025` / `127.0.0.1:1025` | yalnızca `127.0.0.1`; geliştirme e-postaları (kayıt, doğrulama, şifre sıfırlama) |

Nginx örneği (`deploy/nginx.conf`) aynı portlara yönlendirir: `/api/v1` ve `/ws` → 3500, geri kalan → 3000. Üretim compose dosyasında (`docker-compose.prod.yml`) backend ve frontend yalnızca `127.0.0.1` üzerinde yayınlanır; tek halka açık giriş Nginx'tir. `REGISTRATION_ENABLED=true` iken `TRUSTED_PROXIES` değerini sabitlenmiş Docker köprü ağ geçidine (`docker-compose.prod.yml` ağı `172.30.0.0/24`, geçit `172.30.0.1`; üretim compose dosyasında boş/atanmamış değer `172.30.0.1/32` olur, hiçbir proxy'ye güvenmemek için `none` yazın; doğrudan host kurulumda `127.0.0.1/32,::1/128`) ayarlayın; güvenilen proxy yoksa başlangıçta uyarı loglanır ve `X-Forwarded-For` yok sayılır. Üretim compose ağı `faultlens-prod-net` adıyla ayrıdır (geliştirme `faultlens_default` ağından bağımsız): bu değişiklikten sonraki ilk dağıtımda her zamanki `docker compose -f docker-compose.prod.yml up -d` yeterlidir; konteynerler yeni ağda yeniden oluşturulur, veri birimleri değişmez ve `TRUSTED_PROXIES` `172.30.0.1/32` kalır. Redis'te tutulan e-posta/kullanıcı adı özetleri için `FAULTLENS_IDENTITY_PEPPER` tanımlayın (boşsa `JWT_SECRET`'tan türetilir). Üretimde `JWT_SECRET` (`openssl rand -base64 48`) ile birlikte veritabanındaki kaynak kimlik bilgilerini ve webhook URL'lerini şifreleyen `SECRETS_ENCRYPTION_KEY` (`openssl rand -base64 32`) zorunludur (`docker-compose.prod.yml` boş değerle başlamaz; `dev`/`local`/`test` profilleri dışında anahtar olmadan backend açılmaz). Anahtarı veritabanı yedeklerinden ayrı saklayın.

## 📚 Entegrasyon Rehberi
Kendi projelerinizi FaultLens'e nasıl bağlayacağınızı öğrenmek için [INTEGRATION_GUIDE.md](./INTEGRATION_GUIDE.md) dosyasını inceleyebilirsiniz.
