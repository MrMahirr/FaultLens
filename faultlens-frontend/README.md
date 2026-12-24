# FaultLens Frontend

FaultLens platformunun Next.js (App Router) ve React tabanlı web arayüzüdür; çoklu çalışma alanı (workspace) ve proje bağlamında log kaynaklarını yönetme, sanallaştırılmış tablo ve WebSocket akışıyla canlı log izleme, hata gruplarını takip etme, dağıtım (deployment) korelasyonu ile yapay zeka destekli kök neden analizlerini görüntüleme, alarm kuralları tanımlama ve hesap/platform yönetimini sağlar. Platformun genel mimarisi, üretim kurulumu, tüm servis portları ve güvenlik özeti için [kök README](../README.md), sunucu tarafı modülleri ve veri hattı için [Backend README](../faultlens-backend/README.md), dış uygulamaların log gönderimi için [Entegrasyon Rehberi](../INTEGRATION_GUIDE.md) incelenebilir.

## İçindekiler

- [Teknolojiler](#teknolojiler)
- [Hızlı Başlangıç](#hızlı-başlangıç)
- [Komutlar](#komutlar)
- [Klasör Yapısı ve Katman Bağımlılıkları](#klasör-yapısı-ve-katman-bağımlılıkları)
- [Sağlayıcı Ağacı](#sağlayıcı-ağacı)
- [Rota Haritası](#rota-haritası)
- [Veri Katmanı ve Durum Yönetimi](#veri-katmanı-ve-durum-yönetimi)
- [WebSocket ile Canlı Log ve Bildirim Akışı](#websocket-ile-canlı-log-ve-bildirim-akışı)
- [Çalışma Alanları ve Arayüz Yetkilendirmesi](#çalışma-alanları-ve-arayüz-yetkilendirmesi)
- [Çoklu Dil (i18n)](#çoklu-dil-i18n)
- [Tasarım Sistemi](#tasarım-sistemi)
- [API Sözleşmesi (OpenAPI ve TypeScript)](#api-sözleşmesi-openapi-ve-typescript)
- [Testler](#testler)
- [Bağlamsal Yardım](#bağlamsal-yardım)
- [Yeni Özellik Ekleme Rehberi](#yeni-özellik-ekleme-rehberi)
- [Docker Yapılandırması](#docker-yapılandırması)
- [Kod Kalitesi ve CI](#kod-kalitesi-ve-ci)

## Teknolojiler

Sürümler doğrudan [`package.json`](./package.json) dosyasından alınmıştır. Gerçek zamanlı log akışı ve uygulama içi bildirimler için harici bir istemci kütüphanesi (`socket.io-client` vb.) kullanılmaz; tarayıcının yerleşik `WebSocket` API'si ([`shared/hooks/useWebSocket.ts`](./shared/hooks/useWebSocket.ts)) kullanılır.

| Kategori                  | Paket / Araç                                                                                                  | Sürüm (`package.json`)                                             | Kullanım                                                        |
| ------------------------- | ------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------ | --------------------------------------------------------------- |
| Çalışma Zamanı            | Node.js / pnpm                                                                                                | `>=26` / `pnpm@10.34.9`                                            | Geliştirme, derleme ve Docker imajı                             |
| Framework                 | `next`                                                                                                        | `16.4.5`                                                           | App Router, `output: "standalone"`, `proxy.ts`                  |
| UI Kütüphanesi            | `react` / `react-dom`                                                                                         | `19.3.1`                                                           | Bileşen modeli                                                  |
| Dil                       | `typescript`                                                                                                  | `^6.0.3`                                                           | `strict: true`, derleme zamanı sözleşme kontrolü                |
| Stil & Tasarım            | `tailwindcss` / `@tailwindcss/postcss`                                                                        | `^4.3.4`                                                           | CSS değişken tabanlı Instrument tema haritalaması               |
| Yardımcı Stil             | `clsx` / `tailwind-merge`                                                                                     | `^2.1.1` / `^3.7.0`                                                | Koşullu sınıf birleştirme (`cn`)                                |
| Animasyon & İkon          | `framer-motion` / `lucide-react`                                                                              | `^14.9.1` / `^1.68.0`                                              | Hareket tercihine duyarlı geçişler ve SVG ikonlar               |
| Sunucu Durumu             | `@tanstack/react-query`                                                                                       | `^5.106.0`                                                         | Proje kapsamlı önbellek, polling ve mutasyonlar                 |
| Tablo & Sanallaştırma     | `@tanstack/react-table` / `@tanstack/react-virtual`                                                           | `^9.3.1` / `^3.14.26`                                              | Sıralanabilir `DataTable` ve binlerce satırlık `LogTable`       |
| İstemci Durumu            | `zustand`                                                                                                     | `^5.0.16`                                                          | Oturum (`useAuthStore`) ve arayüz tercihleri (`useUIStore`)     |
| HTTP İstemcisi            | `axios`                                                                                                       | `^1.21.0`                                                          | Interceptor'lar, `withCredentials`, tek uçuşlu yenileme         |
| WebSocket                 | Yerleşik `WebSocket` API                                                                                      | Tarayıcı standardı                                                 | `/ws/logs` canlı akış ve alarm/atama bildirimleri               |
| Form & Doğrulama          | `react-hook-form` / `@hookform/resolvers` / `zod`                                                             | `^7.91.0` / `^7.0.2` / `^4.6.7`                                    | Şema tabanlı form doğrulama                                     |
| Çoklu Dil                 | `next-intl`                                                                                                   | `^4.14.9`                                                          | Çerez tabanlı TR/EN çeviri ve `Intl` biçimlendirme              |
| Bildirim                  | `react-hot-toast`                                                                                             | `^2.6.1`                                                           | Tek bildirim yüzeyi (`AppToaster` ve özel alarm/atama kartları) |
| Sözleşme Üretimi          | `openapi-typescript`                                                                                          | `7.13.0`                                                           | `../contracts/openapi.json` → `shared/api/schema.d.ts`          |
| Birim / Entegrasyon Testi | `vitest` / `@vitest/coverage-v8` / `jsdom` / `msw` / `@testing-library/react` / `@testing-library/user-event` | `^5.1.0` / `^5.1.0` / `^30.1.3` / `^3.0.3` / `^16.3.3` / `^14.6.8` | Bileşen, hook ve API katmanı testleri                           |
| Uçtan Uca Test            | `@playwright/test`                                                                                            | `^1.52.0`                                                          | Tam yığına karşı Chromium E2E senaryoları                       |
| Kod Kalitesi              | `eslint` / `eslint-config-next` / `prettier` / `husky` / `lint-staged`                                        | `^9.39.5` / `16.4.5` / `^3.9.10` / `^9.1.7` / `^17.6.0`            | Statik analiz, biçimlendirme ve pre-commit hook                 |

## Hızlı Başlangıç

### Gereksinimler

- **Node.js `>=26`** (`package.json` içindeki `engines.node`)
- **pnpm `10.34.9`** (`packageManager` alanı üzerinden Corepack ile uyumlu)
- Çalışır durumda bir FaultLens backend örneği (tüm geliştirme yığınını Docker Compose ile başlatmak ve port haritasını görmek için [kök README](../README.md) dosyasına bakın)

### Ortam Değişkenleri

`faultlens-frontend/` dizininde bir `.env.local` dosyası oluşturabilirsiniz. Değişkenler boş bırakılırsa [`shared/api/endpoints.ts`](./shared/api/endpoints.ts) içindeki yerel varsayılanlar devreye girer:

| Değişken              | Varsayılan (`shared/api/endpoints.ts`) | Açıklama                                                                                                      |
| --------------------- | -------------------------------------- | ------------------------------------------------------------------------------------------------------------- |
| `NEXT_PUBLIC_API_URL` | `http://localhost:3500/api/v1`         | Tarayıcının kullandığı REST API taban adresi (`/v1/logs` OTLP yolu için `/api/v1` son eki otomatik çıkarılır) |
| `NEXT_PUBLIC_WS_URL`  | `ws://localhost:3500/ws`               | Tarayıcının kullandığı WebSocket taban adresi (`/logs` yolu `Endpoints.WS.LOGS` tarafından eklenir)           |

> [!IMPORTANT]
> `NEXT_PUBLIC_*` değişkenleri Next.js tarafından **derleme zamanında (build time)** istemci paketine gömülür; çalışan bir konteynerde ortam değişkeni olarak sonradan tanımlanmaları etkili olmaz. Docker derlemelerinde `--build-arg` ile geçilmeli ve adres değiştiğinde imaj yeniden derlenmelidir.

Örnek `.env.local`:

```env
NEXT_PUBLIC_API_URL=http://localhost:3500/api/v1
NEXT_PUBLIC_WS_URL=ws://localhost:3500/ws
```

### Kurulum ve Çalıştırma

```bash
cd faultlens-frontend
pnpm install
pnpm dev
```

- `pnpm install`, `prepare` betiği aracılığıyla monorepo kökündeki Git pre-commit hook'unu (`faultlens-frontend/.husky`) otomatik kurar.
- Geliştirme sunucusu varsayılan olarak `http://localhost:3000` adresinde başlar.

## Komutlar

[`package.json`](./package.json) içinde tanımlı tüm betikler (`faultlens-frontend/` dizininden çalıştırılır):

| Komut                | Ne yapar                                                                                            |
| -------------------- | --------------------------------------------------------------------------------------------------- |
| `pnpm dev`           | Next.js geliştirme sunucusunu `3000` portunda başlatır (`next dev -p 3000`)                         |
| `pnpm build`         | Üretim derlemesini oluşturur (`next build`, standalone çıktı)                                       |
| `pnpm start`         | Derlenmiş üretim uygulamasını `3000` portunda başlatır (`next start -p 3000`)                       |
| `pnpm lint`          | ESLint 9 kurallarını çalıştırır (`eslint`)                                                          |
| `pnpm typecheck`     | TypeScript tip ve derleme zamanı sözleşme kontrolünü çalıştırır (`tsc --noEmit`)                    |
| `pnpm test`          | Vitest testlerini tek seferde çalıştırır (`vitest run`)                                             |
| `pnpm test:watch`    | Vitest'i izleme (watch) modunda çalıştırır                                                          |
| `pnpm test:coverage` | V8 kapsam raporunu üretir → `coverage/index.html` ve `lcov`                                         |
| `pnpm e2e:install`   | Playwright Chromium tarayıcısı ve sistem bağımlılıklarını kurar                                     |
| `pnpm e2e`           | `e2e/**/*.spec.ts` Playwright uçtan uca testlerini çalıştırır                                       |
| `pnpm help:record`   | İzole E2E yığınına karşı yardım videolarını ve ekran görüntülerini `e2e/help/.out/` altına kaydeder |
| `pnpm help:check`    | Yardım kayıt senaryolarını kuru çalıştırır (`--dry`); seçici ve adım uyumunu yazmadan doğrular      |
| `pnpm help:build`    | Ham kayıtları `ffmpeg` ile `public/help/` altına işler ve `media.manifest.json` dosyasını günceller |
| `pnpm format`        | Tüm projeyi Prettier ile biçimlendirir (`prettier --write .`)                                       |
| `pnpm format:check`  | Prettier biçim kontrolü yapar (CI tarafından zorunlu tutulur)                                       |
| `pnpm gen:api`       | `../contracts/openapi.json` → `shared/api/schema.d.ts` üretir ve Prettier ile biçimlendirir         |
| `pnpm prepare`       | `pnpm install` sonrası repo kökünde Husky hook dizinini (`faultlens-frontend/.husky`) etkinleştirir |

## Klasör Yapısı ve Katman Bağımlılıkları

Kod tabanı, yönlendirmeyi (`app/`), iş alanlarını (`features/`) ve yeniden kullanılabilir altyapıyı (`shared/`) ayıran katmanlı bir modüler yapı kullanır. Yol takma adı olarak [`tsconfig.json`](./tsconfig.json) ve [`vitest.config.ts`](./vitest.config.ts) içinde `@/*` → proje kökü tanımlıdır.

```text
faultlens-frontend/
├── proxy.ts                 # Next.js 16 istek proxy'si (oturum çerezi kontrolü, yönlendirmeler)
├── next.config.ts           # output: "standalone" + next-intl eklentisi (./i18n/request.ts)
├── app/                     # Next.js App Router sayfaları, düzenler (layouts), error/loading, /api/health
│   ├── globals.css          # Instrument tema token'ları ve Tailwind v4 @theme haritalaması
│   ├── styles/instrument.css# Instrument bileşen ve hareket sınıfları (layer(components))
│   ├── (auth)/              # Giriş, kayıt, doğrulama, şifre sıfırlama ve davet rotaları
│   ├── (dashboard)/         # /account, /platform ve eski /settings yönlendirmesi
│   ├── (legacy)/            # Eski öneksiz proje adresleri (/dashboard, /logs/..., /sources/...)
│   ├── w/[workspace]/       # Çalışma alanı ana sayfası, ayarları ve p/[project]/* proje sayfaları
│   ├── auth/callback/       # Google OAuth2 geri dönüş sayfası (AuthLayout dışında)
│   ├── change-password/     # Zorunlu veya isteğe bağlı şifre değiştirme sayfası
│   ├── onboarding/          # Yeni Google hesabı ilk çalışma alanı kurulumu
│   └── api/health/          # Konteyner sağlık ucu (GET /api/health → 200 UP)
├── features/                # İş alanına göre ayrılmış modüller (api, components, hooks, lib, providers, store, types)
│   ├── alarms/              # Alarmlar, istatistikler ve alarm kuralları
│   ├── analyses/            # Kök neden analiz geçmişi ve tetikleme
│   ├── apiKeys/             # Proje bazlı API anahtar yönetimi
│   ├── auth/                # Kimlik doğrulama, oturum deposu (auth.store), useCan / usePlatformAdmin
│   ├── dashboard/           # Genel bakış bileşenleri ve canlı hata akışı (RealtimeFeed)
│   ├── deployments/         # Dağıtım zaman çizelgesi ve CI webhook örneği
│   ├── landing/             # Açık açılış (landing) sayfası
│   ├── logs/                # Log listesi, sanallaştırılmış tablo, gruplar, olaylar, yorumlar, bağlam, useLogStream
│   ├── members/             # Çalışma alanı üyeleri, personel hesapları, davetler ve sahiplik devri
│   ├── platform/            # Kurulum genel ayarları ve PlatformGate
│   ├── settings/            # Görünüm, hesap, bildirim tercihleri ve eski /settings yönlendirme yardımcıları
│   ├── sources/             # Log kaynakları ve host kaynağı politikası (useHostSourcePolicy)
│   ├── users/               # Platform yöneticisi kullanıcı yönetimi API istemcisi
│   └── workspaces/          # ProjectProvider, WorkspaceSettingsProvider, switcher'lar, kota kullanımı, geri yükleme
├── shared/                  # Uygulama geneli ortak katman
│   ├── api/                 # apiClient, endpoints, session, errors, methods, contract, contract.check, schema.d.ts
│   ├── components/          # layout (AppShell, AuthShell, Sidebar, Topbar, GlobalNotificationListener), ui, feedback, providers, route
│   ├── hooks/               # useWebSocket, useTheme, useMotionAllowed, useFocusTrap, useDateFormat, useUrlState, useDebounce
│   ├── lib/                 # queryClient, caseTransform, theme, locale, jwt, navigation, utils
│   ├── store/               # ui.store (tema, hareket, kenar çubuğu, kompakt mod)
│   └── types/               # api.types, common.types
├── i18n/                    # Dil yapılandırması (config.ts) ve sunucu istek çözümü (request.ts)
├── messages/                # tr/ ve en/ altında 16 alan dosyası + index.ts + messages.test.ts
├── design-system/instrument/# Instrument tasarım desenleri belgesi ve kaynak CSS
├── design-system/prism/     # Eski tasarım çalışması; uygulama kullanmaz
├── public/                  # Statik dosyalar
├── test/                    # Vitest/RTL sarmalayıcıları (rtl.tsx, utils.tsx) ve MSW sunucusu (msw/server.ts)
└── e2e/                     # Playwright fixture'ları, API/Mailpit yardımcıları ve *.spec.ts senaryoları
```

Aşağıdaki diyagram `app/`, `features/`, `shared/` ve uluslararasılaştırma katmanları arasındaki bağımlılık yönünü gösterir. Üst katmanlar alt katmanları içe aktarır. Bilinen istisnalar: uygulama kabuğu (`shared/components/layout/`) `features/auth`, `workspaces`, `alarms` ve `settings` modüllerini; `client.ts`/`session.ts` oturum deposunu; `contract.check.ts` ise (yalnızca tip olarak) feature DTO'larını içe aktarır.

```mermaid
flowchart TB
    APP["app/<br/>(Rotalar ve Layout'lar)"]
    FEAT["features/<br/>(İş Alanları)"]
    SHARED["shared/<br/>(Kabuk, UI, API, Hook'lar)"]
    I18N["i18n/ ve messages/"]

    APP --> FEAT
    APP --> SHARED
    APP --> I18N
    FEAT --> SHARED
    FEAT --> I18N
    SHARED --> I18N
    SHARED -. "layout: auth, workspaces,<br/>alarms, settings" .-> FEAT
    SHARED -. "client/session: auth.store" .-> FEAT
    SHARED -. "contract.check.ts<br/>(yalnızca tipler)" .-> FEAT
```

## Sağlayıcı Ağacı

Aşağıdaki diyagram, kök düzenden ([`app/layout.tsx`](./app/layout.tsx)) proje kapsamlı bir sayfaya kadar React sağlayıcı (provider) hiyerarşisini gösterir. Her proje değişiminde `ProjectProvider`, yeni bir `projectId` anahtarıyla iç `QueryProvider`'ı yeniden bağlayarak önceki projenin önbelleğini temizler.

```mermaid
flowchart TB
    HTML["html<br/>(data-theme, data-motion, THEME_BOOTSTRAP_SCRIPT)"] --> INTL["NextIntlClientProvider<br/>(locale, messages, Europe/Istanbul)"]
    INTL --> ROOTQ["QueryProvider<br/>(kök QueryClient: proje dışı sorgular ve çalışma alanı listesi)"]
    ROOTQ --> RESET["SessionCacheReset<br/>(kullanıcı değişiminde önbellek temizliği)"]
    ROOTQ --> THEME["ThemeProvider<br/>(data-theme, data-motion, MotionConfig)"]
    THEME --> TOAST["AppToaster<br/>(react-hot-toast)"]
    THEME --> ROUTE["Sayfa Grubu"]
    ROUTE --> AUTH["AuthGuard<br/>(useSession, mustChangePassword kontrolü)"]
    AUTH --> PROJ["ProjectProvider<br/>(WorkspacesListContext, WorkspaceClientContext, ProjectContext)"]
    PROJ --> SYNC["ProjectContextSync<br/>(useLayoutEffect: X-FaultLens-Project, lastProject, recentProjects)"]
    PROJ --> PROJQ["QueryProvider<br/>(key=projectId, bindToProject, unmount'ta clear)"]
    PROJQ --> SHELL["AppShell<br/>(Sidebar, GlobalNotificationListener, Topbar, main)"]
```

Çalışma alanı ayarları (`/w/[workspace]/settings/*`) ve çalışma alanı ana sayfası (`/w/[workspace]`) ise `ProjectProvider` yerine `AuthGuard` → `AppShell` → `WorkspaceSettingsProvider` sırasını kullanır; `/account` ve `/platform` doğrudan `AuthGuard` → `AppShell` içindedir (`/platform` ek olarak `PlatformGate` ile sarılır).

## Rota Haritası

İsteklerin ilk kapısı kök dizindeki [`proxy.ts`](./proxy.ts) dosyasıdır. `proxy.ts`, statik dosyaları (`/_next`, `/api`, `/favicon.ico` ve `/w/` dışındaki uzantılı yolları) doğrudan geçirir; oturum işaret çerezi olan `faultlens_session` (refresh çerezinin bitiş epoch saniyesini taşır; kimlik doğrulama kanıtı değil, gereksiz gidiş-dönüşü önleyen bir işarettir) kontrolüne göre yönlendirme yapar:

- Oturumu açık kullanıcılar `/`, `/login` ve `/register` adreslerinden `/dashboard` adresine yönlendirilir.
- Oturumu kapalı kullanıcılar açık yol listesi (`publicPaths`) dışındaki tüm adreslerden `/login` adresine yönlendirilir ve `faultlens_session` ile eski `faultlens_token` çerezleri silinir.
- Yalın proje kökü `/w/{workspace}/p/{project}`, otomatik olarak `/w/{workspace}/p/{project}/dashboard` adresine yönlendirilir.

Aşağıdaki diyagram uygulamadaki rota gruplarını ve yönlendirme akışını özetler.

```mermaid
flowchart TB
    REQ["Gelen İstek"] --> PROXY["proxy.ts"]
    PROXY --> PUB["Açık ve Kimlik<br/>/, /login, /register,<br/>/invite, /auth/callback, ..."]
    PROXY --> WS["Çalışma Alanı<br/>/w/workspace<br/>/w/workspace/settings/*"]
    PROXY --> PRJ["Proje Sayfaları<br/>/w/workspace/p/project/*"]
    PROXY --> LEG["Eski Yönlendirmeler<br/>/dashboard, /logs/*,<br/>/sources/*, /settings"]
    PROXY --> ACC["Hesap ve Platform<br/>/account, /platform,<br/>/change-password, /onboarding"]
    WS --> PRJ
    LEG --> PRJ
    LEG --> ACC
```

### Tüm Rotalar

| Grup              | Yol                                                                                                                                   | Dosya (`app/`)                                                            | Erişim / Davranış                                                                                                                                                                                                    |
| ----------------- | ------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Açık              | `/`                                                                                                                                   | `page.tsx`                                                                | Açılış sayfası (`LandingPage`); oturum varsa `proxy.ts` `/dashboard`'a yönlendirir                                                                                                                                   |
| Açık              | `/api/health`                                                                                                                         | `api/health/route.ts`                                                     | Sağlık kontrolü (`200 { status: "UP", timestamp }`), Docker healthcheck tarafından kullanılır                                                                                                                        |
| Kimlik `(auth)`   | `/login`                                                                                                                              | `(auth)/login/page.tsx`                                                   | Kullanıcı adı/e-posta + şifre (3 başarısız denemede 30 sn istemci kilidi) ve yapılandırıldıysa Google ile giriş                                                                                                      |
| Kimlik `(auth)`   | `/register`                                                                                                                           | `(auth)/register/page.tsx`                                                | `GET /auth/config` içindeki `registrationEnabled` değerine bağlı self-servis kayıt                                                                                                                                   |
| Kimlik `(auth)`   | `/verify-email`                                                                                                                       | `(auth)/verify-email/page.tsx`                                            | Kayıt sonrası e-posta doğrulama ve doğrulama e-postasını yeniden gönderme                                                                                                                                            |
| Kimlik `(auth)`   | `/confirm-email`                                                                                                                      | `(auth)/confirm-email/page.tsx`                                           | Mevcut hesap için e-posta doğrulama onay ekranı (oturum açıkken de erişilebilir)                                                                                                                                     |
| Kimlik `(auth)`   | `/confirm-email-change`                                                                                                               | `(auth)/confirm-email-change/page.tsx`                                    | Bekleyen e-posta değişikliğini onaylama (oturum açıkken de erişilebilir)                                                                                                                                             |
| Kimlik `(auth)`   | `/cancel-email-change`                                                                                                                | `(auth)/cancel-email-change/page.tsx`                                     | Bekleyen e-posta değişikliğini token ile iptal etme (oturum açıkken de erişilebilir)                                                                                                                                 |
| Kimlik `(auth)`   | `/confirm-account-deletion`                                                                                                           | `(auth)/confirm-account-deletion/page.tsx`                                | Hesap silme onay akışı (oturum açıkken de erişilebilir)                                                                                                                                                              |
| Kimlik `(auth)`   | `/forgot-password`                                                                                                                    | `(auth)/forgot-password/page.tsx`                                         | `passwordResetEnabled` etkinse şifre sıfırlama talebi                                                                                                                                                                |
| Kimlik `(auth)`   | `/reset-password`                                                                                                                     | `(auth)/reset-password/page.tsx`                                          | Sıfırlama bağlantısıyla yeni şifre belirleme (oturum açıkken de erişilebilir)                                                                                                                                        |
| Kimlik `(auth)`   | `/invite`                                                                                                                             | `(auth)/invite/page.tsx`                                                  | `#token=...` ile davet önizleme, mevcut hesapla kabul veya davetli kayıt (`pendingInvite` ile giriş/OAuth boyunca korunur)                                                                                           |
| Kimlik (Bağımsız) | `/auth/callback`                                                                                                                      | `auth/callback/page.tsx`                                                  | Google OAuth2 geri dönüşü (`(auth)` grubu dışındadır, böylece oturumu açık kullanıcının hesap bağlama hataları kesilmez); `refreshSession({ adopt: true })` çalıştırır                                               |
| Kimlik (Korumalı) | `/change-password`                                                                                                                    | `change-password/page.tsx`                                                | Kenar çubuksuz şifre değiştirme ekranı; `mustChangePassword` etkinse `AuthGuard` buraya yönlendirir                                                                                                                  |
| Kimlik (Korumalı) | `/onboarding`                                                                                                                         | `onboarding/page.tsx`                                                     | Google ile ilk kez kayıt olan kullanıcı (`/auth/callback?new=1`) için ilk çalışma alanı/profil kurulumu                                                                                                              |
| Çalışma Alanı     | `/w/[workspace]`                                                                                                                      | `w/[workspace]/page.tsx`                                                  | `WorkspaceHome`: bu alandaki son veya ilk projenin `/dashboard` sayfasına yönlendirir; proje yoksa açıklama gösterir                                                                                                 |
| Çalışma Alanı     | `/w/[workspace]/settings`                                                                                                             | `w/[workspace]/settings/page.tsx`                                         | Genel çalışma alanı ayarları, kota kullanımı (`WorkspaceUsageCard`), şirkete dönüştürme, ayrılma ve silme                                                                                                            |
| Çalışma Alanı     | `/w/[workspace]/settings/projects`                                                                                                    | `w/[workspace]/settings/projects/page.tsx`                                | Çalışma alanı projelerini listeleme ve yönetme                                                                                                                                                                       |
| Çalışma Alanı     | `/w/[workspace]/settings/members`                                                                                                     | `w/[workspace]/settings/members/page.tsx`                                 | Üye listesi, personel hesabı açma, rol atama, şifre sıfırlama, sahiplik devri (`ManagersOnly`: `OWNER`/`ADMIN`)                                                                                                      |
| Çalışma Alanı     | `/w/[workspace]/settings/invitations`                                                                                                 | `w/[workspace]/settings/invitations/page.tsx`                             | Bekleyen davetleri oluşturma, yeniden gönderme ve iptal etme (`ManagersOnly`: `OWNER`/`ADMIN`)                                                                                                                       |
| Proje             | `/w/[workspace]/p/[project]/dashboard`                                                                                                | `w/[workspace]/p/[project]/dashboard/page.tsx`                            | Proje genel bakış: KPI kartları, AI özeti, önem dağılımı, `RealtimeFeed`, en sık hatalar, sistem sağlık haritası                                                                                                     |
| Proje             | `/w/[workspace]/p/[project]/logs`                                                                                                     | `w/[workspace]/p/[project]/logs/page.tsx`                                 | URL tabanlı filtreler (`?q=&sev=&src=&range=&page=&group=&from=`), sanallaştırılmış `LogTable`, canlı mod ve detay çekmecesi                                                                                         |
| Proje             | `/w/[workspace]/p/[project]/logs/[id]`                                                                                                | `w/[workspace]/p/[project]/logs/[id]/page.tsx`                            | Tekil log detayı, stack trace, çevresel bağlam (`±50` satır `LogContext`) ve ilişkili analizler                                                                                                                      |
| Proje             | `/w/[workspace]/p/[project]/logs/groups`                                                                                              | `w/[workspace]/p/[project]/logs/groups/page.tsx`                          | Hata grupları listesi (`?status=unresolved\|resolved\|ignored\|all`, `?mine=1`, 15 sn polling)                                                                                                                       |
| Proje             | `/w/[workspace]/p/[project]/logs/groups/[id]`                                                                                         | `w/[workspace]/p/[project]/logs/groups/[id]/page.tsx`                     | Grup detayı, durum/birleştirme eylemleri, atama, yorumlar, olay zaman çizelgesi ve son kayıtlar                                                                                                                      |
| Proje             | `/w/[workspace]/p/[project]/analyses`                                                                                                 | `w/[workspace]/p/[project]/analyses/page.tsx`                             | Kök neden analiz geçmişi (`?source=&page=`) ve proje `ADMIN` için geçmiş temizleme                                                                                                                                   |
| Proje             | `/w/[workspace]/p/[project]/sources`                                                                                                  | `w/[workspace]/p/[project]/sources/page.tsx`                              | Log kaynakları yönetimi ve çalışma alanının `allowHostSources` politikasına göre kaynak türü filtreleme                                                                                                              |
| Proje             | `/w/[workspace]/p/[project]/deployments`                                                                                              | `w/[workspace]/p/[project]/deployments/page.tsx`                          | Dağıtım zaman çizelgesi (`?q=&env=&page=`), manuel kayıt ve CI webhook `curl` örneği                                                                                                                                 |
| Proje             | `/w/[workspace]/p/[project]/alarms`                                                                                                   | `w/[workspace]/p/[project]/alarms/page.tsx`                               | Alarm istatistikleri, alarmlar ve alarm kuralları sekmeleri (30 sn polling)                                                                                                                                          |
| Proje             | `/w/[workspace]/p/[project]/api-keys`                                                                                                 | `w/[workspace]/p/[project]/api-keys/page.tsx`                             | Proje kapsamlı API anahtar yönetimi (yalnızca proje `ADMIN`)                                                                                                                                                         |
| Hesap             | `/account`                                                                                                                            | `(dashboard)/account/page.tsx`                                            | Kişisel ayarlar sekmeleri: görünüm, hesap/kimlikler, bildirim tercihleri, silinen çalışma alanlarını geri yükleme                                                                                                    |
| Platform          | `/platform`                                                                                                                           | `(dashboard)/platform/page.tsx`                                           | Kurulum ayarları (`system`) ve tüm kullanıcı yönetimi (`users`); yalnızca global `ADMIN` (`PlatformGate`)                                                                                                            |
| Eski Yönlendirme  | `/dashboard`, `/logs/[[...slug]]`, `/sources/[[...slug]]`, `/analyses/[[...slug]]`, `/deployments/[[...slug]]`, `/alarms/[[...slug]]` | `(legacy)/**/page.tsx`                                                    | `LegacyProjectRedirect`: sekmenin son kullandığı veya erişilebilen ilk projenin `/w/{ws}/p/{proj}{path}{?query}` adresine yönlendirir                                                                                |
| Eski Yönlendirme  | `/settings`                                                                                                                           | `(dashboard)/settings/page.tsx`                                           | `?tab=apiKeys` → `ADMIN` yetkili projenin `/api-keys` sayfasına; `system`/`users` → `/platform?tab=...` (yetkisizse `/account`); `appearance`/`account`/`notifications` → `/account?tab=...`; diğerleri → `/account` |
| Hata / Yükleme    | `*`                                                                                                                                   | `not-found.tsx`, `global-error.tsx`, segment `error.tsx` ve `loading.tsx` | Özel 404 sayfası, kök düzen hatasında iki dilli `GlobalError`, segment `error.tsx` (`RouteError`) ve `loading.tsx` (`RouteLoading`) dosyaları                                                                        |

## Veri Katmanı ve Durum Yönetimi

### HTTP İstemcisi (`shared/api/client.ts`)

REST çağrıları [`apiClient`](./shared/api/client.ts) ve [`endpoints.ts`](./shared/api/endpoints.ts) içindeki `Endpoints.*` sabitleriyle yapılır; metod, `apiClient({ method: HttpMethod.*, ... })` ([`shared/api/methods.ts`](./shared/api/methods.ts)) ya da `apiClient.get/post/put` yardımcılarıyla verilir. Tek istisna [`session.ts`](./shared/api/session.ts) içindeki yenileme ve çıkış çağrılarıdır: interceptor döngüsüne girmemek için düz `axios` kullanır. Feature dosyalarında ham URL bulunmaz.

`apiClient` yapılandırması (`timeout: 10_000`, `withCredentials: true`):

- **İstek interceptor'ı:**
  - `useAuthStore.getState().token` varsa ve `config.skipAuth` tanımlı değilse `Authorization: Bearer <token>` başlığını ekler (`skipAuth`, davet önizleme/kayıt gibi açık uçların kısıtlı bir oturumdan etkilenmesini önler).
  - Etkin proje kimliğini (`activeProjectId`, yalnızca sekme içi modül belleğinde tutulur; `localStorage`'a yazılmaz) `X-FaultLens-Project` başlığına ekler. Başlık zaten tanımlıysa (örneğin 401 sonrası tekrarlanan bir istekte) veya URL `PROJECTLESS_PREFIXES` (`/api/v1/auth`, `/api/v1/account`, `/api/v1/workspaces`, `/api/v1/projects`, `/api/v1/invitations`, `/api/v1/platform`, `/api/v1/settings`) altındaysa ekleme yapılmaz.
  - Gövde nesnelerini backend'in `@JsonNaming(SnakeCaseStrategy.class)` beklentisine uygun olarak `camelToSnake` ([`shared/lib/caseTransform.ts`](./shared/lib/caseTransform.ts)) ile dönüştürür.
- **Yanıt interceptor'ı:**
  - Gelen JSON gövdelerini `snakeToCamel` ile derinlemesine camelCase'e çevirir.
  - `403` + `error.code === "PASSWORD_CHANGE_REQUIRED"` durumunda `useAuthStore` içindeki `mustChangePassword` bayrağını `true` yapar; `AuthGuard` kullanıcıyı `/change-password` sayfasına yönlendirir.
  - `401` durumunda `isSessionExpired401(url, errorCode)` kontrolünden geçen (açık kimlik uçları ve `INVALID_CREDENTIALS` hariç) istekler için oturumu tek sefer yenileyip isteği tekrarlar.

Aşağıdaki diyagram bir UI bileşeninden backend API'sine kadar standart veri akışını gösterir.

```mermaid
flowchart TB
    COMP["Feature Bileşeni"] --> HOOK["Query / Mutation Hook<br/>(useLogsQuery, useApiKeysQuery)"]
    HOOK --> RQ["Proje Kapsamlı QueryClient<br/>(bindToProject + runInProject)"]
    RQ --> API["Feature API Modülü<br/>(Endpoints.*, HttpMethod.* / apiClient.*)"]
    API --> AXIOS["apiClient (Axios)<br/>Bearer + X-FaultLens-Project<br/>camelToSnake / snakeToCamel"]
    AXIOS --> BE["Backend REST API<br/>(/api/v1/*)"]
    BE -. "JSON yanıt" .-> AXIOS
    AXIOS -. "camelCase veri" .-> RQ
    RQ -. "önbellek / durum" .-> COMP
```

### Oturum ve Token Yenileme (`shared/api/session.ts`)

Erişim belirteci (access token, 15 dk ömürlü) hiçbir zaman `localStorage`'a veya çereze yazılmaz; yalnızca bellek içi Zustand deposunda tutulur. Yenileme belirteci (refresh token, 7 gün ömürlü) `/api/v1/auth` kapsamlı `HttpOnly` çerezdir ve tarayıcı tarafından `withCredentials: true` ile gönderilir.

Sayfa yenilendiğinde `useSession` ([`features/auth/hooks/useSession.ts`](./features/auth/hooks/useSession.ts)), kalıcı `user` kaydını görüp `refreshSessionResult()` çağırarak erişim belirtecini geri yükler. Paralel gelen birden çok 401 yanıtı aynı `inFlight` promise'ini paylaşır (**single-flight**); çünkü backend yenileme belirteçlerini tek kullanımlık rotasyonla işletir.

Aşağıdaki sıra diyagramı süresi dolan erişim belirtecinin yenilenmesini ve isteğin tekrarlanmasını gösterir.

```mermaid
sequenceDiagram
    participant C as Bileşen / React Query
    participant A as apiClient (Axios)
    participant S as session.ts (inFlight)
    participant B as Backend (/api/v1)
    participant ST as useAuthStore

    C->>A: Proje isteği (süresi dolmuş Bearer)
    A->>B: HTTP isteği
    B-->>A: 401 UNAUTHORIZED
    A->>S: refreshSessionResult()
    Note over S: Paralel 401 istekleri aynı inFlight promise'ini bekler
    S->>B: POST /api/v1/auth/refresh (HttpOnly çerez)
    alt Yenileme başarılı
        B-->>S: 200 yeni access token + dönen refresh çerezi
        S->>ST: login(yeniToken, user) + faultlens_session güncelle
        S-->>A: token
        A->>B: Orijinal isteği bir kez tekrarla (_retried=true)
        B-->>A: 200 yanıt (snakeToCamel)
        A-->>C: Veri
    else Yenileme başarısız (401/403, ağ hatası veya 5xx)
        B-->>S: hata
        S-->>A: token=null (expired yalnızca 401/403 için true)
        A->>ST: logout() (ve etkin proje kimliğini sıfırla)
        A-->>C: navigateTo("/login")
    end
```

İstek `onSessionExpired` tanımlıyorsa davranış farklıdır: oturum yalnızca sunucu kesin olarak reddettiğinde (401/403) bitmiş sayılır ve `/login` yönlendirmesi yerine bu geri çağrı çalışır.

### TanStack Query ve Proje Bazlı Önbellek İzolasyonu

[`shared/lib/queryClient.ts`](./shared/lib/queryClient.ts) içindeki `createQueryClient(projectId?)` varsayılan ayarları:

- `queries.staleTime`: `30_000` ms (30 sn)
- `queries.gcTime`: `300_000` ms (5 dk)
- `queries.retry`: `2`
- `queries.refetchOnWindowFocus`: `false`
- `mutations.retry`: `0` (idempotent olmayan yazma işlemleri tekrarlanmaz)

Önbellek izolasyonu üç mekanizmayla güvenceye alınır:

1. **Proje başına ayrı `QueryClient`:** [`ProjectProvider`](./features/workspaces/providers/ProjectProvider.tsx) içinde `QueryProvider` bileşeni `key={projectId}` ile bağlanır. Kullanıcı başka bir projeye geçtiğinde önceki `QueryClient` unmount olur, `client.clear()` çalışır ve yeni proje sıfır önbellekle başlar. Bu yüzden proje içi sorgu anahtarları (`logKeys`, `alarmKeys`, `sourceKeys`, `analysisKeys`, `deploymentKeys`, `apiKeyKeys`, `dashboardKeys`) temiz bir hiyerarşiyle tutulurken projeler arası sızıntı oluşmaz.
2. **İstek bağlama (`bindToProject` + `runInProject`) ve iptal yoksayma (`ignoreCancellations`):** Proje kapsamlı istemcideki her `queryFn` ve `mutationFn`, `runInProject(projectId, ...)` ile sarmalanır. Bir yeniden deneme veya gecikmiş bir geri alma (undo) mutasyonu kullanıcı başka projeye geçtikten sonra tetiklenirse istek ağa çıkmadan `CanceledError` ile iptal edilir ve `ignoreCancellations` bu iptallerin hata toast'u göstermesini engeller.
3. **Kök önbellekte kullanıcı anahtarları:** Çalışma alanı listesi, üyeler ve davetler kök `QueryClient`'ta tutulur (proje içinden `useWorkspaceQueryClient()` ile erişilir). Profil sorgusu ise bulunduğu ağacın istemcisini kullanır (proje sayfalarında proje istemcisi). Bu sorgular kullanıcı kimliğiyle (`userId`, JWT `sub`) anahtarlanır: `workspaceKeys.list(userId)`, `workspaceKeys.deleted(userId)`, `workspaceKeys.usage(userId, workspaceId)`, `memberKeys.members(userId, workspaceId)`, `memberKeys.invitations(userId, workspaceId)`, `profileKeys.detail(userKey)`. Kullanıcı çıkışı veya değişimi durumunda [`SessionCacheReset`](./features/auth/components/SessionCacheReset.tsx) kök önbelleği, son kullanılan projeyi ve son ziyaret edilen projeleri otomatik temizler.

### Zustand Depoları ve Tarayıcı Depolaması

| Depo / Modül                                                                                                  | Depolama                                                 | Tutulan Veriler                                                                                                                  | Notlar                                                                                                                                                   |
| ------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `useAuthStore` ([`features/auth/store/auth.store.ts`](./features/auth/store/auth.store.ts))                   | Bellek + `localStorage` (`faultlens-auth`, `version: 1`) | Bellek: `token`; kalıcı: yalnızca `user` (`username`, `email`, `role`, `mustChangePassword`)                                     | `partialize` token'ı dışarıda bırakır; v0→v1 geçişi eski kalıcı token'ları siler; `logout()` çerezleri, profil dil işaretini ve bekleyen daveti temizler |
| `useUIStore` ([`shared/store/ui.store.ts`](./shared/store/ui.store.ts))                                       | `localStorage` (`faultlens-ui`)                          | `sidebarOpen`, `theme` (`ThemeId`, varsayılan `sahil`), `motion` (`on` \| `off`), `compactMode`; kalıcı olmayan: `mobileNavOpen` | `THEME_BOOTSTRAP_SCRIPT` ilk boyamadan önce aynı anahtarı okur                                                                                           |
| `lastProject` ([`features/workspaces/hooks/lastProject.ts`](./features/workspaces/hooks/lastProject.ts))      | `sessionStorage` (`faultlens:last-project`)              | `{ workspaceSlug, projectSlug }`                                                                                                 | Sekmeye özgüdür; iki farklı sekmedeki projeler birbirini ezmez                                                                                           |
| `recentProjects` ([`features/workspaces/lib/recentProjects.ts`](./features/workspaces/lib/recentProjects.ts)) | `localStorage` (`faultlens:recent-projects:<userId>`)    | En fazla 5 son açılan proje (`ProjectLocation[]`)                                                                                | Kullanıcıya göre ayrılır; çıkışta silinir                                                                                                                |
| `pendingInvite` ([`features/auth/lib/pendingInvite.ts`](./features/auth/lib/pendingInvite.ts))                | `sessionStorage` (`faultlens:pending-invite`)            | Davet token'ı + zaman damgası (30 dk TTL)                                                                                        | URL fragment'ından okunup adres çubuğundan silinir; yalnızca giriş/OAuth süresince sekmede tutulur                                                       |

## WebSocket ile Canlı Log ve Bildirim Akışı

Canlı loglar ve gerçek zamanlı uygulama içi bildirimler aynı WebSocket uç noktası (`Endpoints.WS.LOGS` → `NEXT_PUBLIC_WS_URL + "/logs"`) üzerinden tarayıcının yerleşik `WebSocket` sınıfıyla alınır ([`shared/hooks/useWebSocket.ts`](./shared/hooks/useWebSocket.ts)).

- **Kimlik doğrulama:** Tarayıcılar WebSocket handshake isteğine `Authorization` başlığı ekleyemediği ve sorgu parametresi token'ı erişim/proxy loglarına sızdırabileceği için JWT, WebSocket alt protokolü (sub-protocol) olarak gönderilir: `new WebSocket(socketUrl, ["bearer", token])`. Ayrı bir tek kullanımlık ticket uç noktası kullanılmaz.
- **Proje kapsamı:**
  - `projectId: number` verildiğinde URL'ye `?project={id}` eklenir; `projectId` değiştiğinde bağlantı yeni proje için yeniden açılır.
  - `projectId: null` verildiğinde (`useLogStream` proje dışındayken) soket kapalı kalır.
  - `projectId: undefined` verildiğinde (`GlobalNotificationListener` proje dışı sayfalardayken, örn. `/account`) sunucu bunu kullanıcının kendi proje-bağımsız kanalı olarak ele alır ve yalnızca bu kullanıcıya yönelik bildirimleri iletir.
- **İki tüketici:**
  - [`useLogStream`](./features/logs/hooks/useLogStream.ts): Yalnızca proje içindeyken çalışır; `"type" in raw` taşıyan alarm/atama mesajlarını ayıklar, ham log kayıtlarını `snakeToCamel<LogEntryDto>` ile dönüştürür. Loglar sayfasında canlı mod açıksa (sayfa 1'deyken) önem, kaynak ve arama filtrelerine uyan satırları (zaman aralığı ve grup filtresi canlı satırlara uygulanmaz) en fazla `5000` satırlık bellek tamponuna (`LIVE_BUFFER_MAX`), Dashboard `RealtimeFeed` bileşeninde ise en fazla `30` `ERROR`/`CRITICAL` satırına (`MAX_FEED_ITEMS`) ekler.
  - [`GlobalNotificationListener`](./shared/components/layout/GlobalNotificationListener.tsx): `AppShell` içinde sürekli bağlıdır; `{ type: "ALARM" }` mesajlarında Web Audio iki tonlu uyarı sesi ve kırmızı kenarlı `role="alert"` toast'u, `{ type: "GROUP_ASSIGNED" }` mesajlarında ise gruba doğrudan bağlantı içeren `role="status"` toast'u gösterir.
- **Kapanış kodları ve yeniden bağlanma:**
  - `4401` (`TOKEN_EXPIRED_CLOSE_CODE`): Tekrar bağlanma döngüsüne girmez; `refreshSession()` çağırır. Yeni token store'a yazıldığında `token` bağımlılığı değişir ve soket otomatik olarak yeni token ile açılır.
  - `4403` (`ACCESS_LOST_CLOSE_CODE`): Proje erişimi iptal edilmiştir; yeniden bağlanmayı durdurur.
  - Diğer kapanışlarda üstel geri çekilme (exponential backoff) uygulanır: `baseDelay = 1000` ms, her denemede 2 kat artarak `maxDelay = 30000` ms sınırına kadar en fazla `maxRetries = 10` deneme. Bağlantı açıldığında sayaç sıfırlanır.

Aşağıdaki sıra diyagramı canlı log bağlantısının açılışını, mesaj ayrıştırmasını ve `4401` / `4403` / ağ kopması durumlarını gösterir.

```mermaid
sequenceDiagram
    participant UI as LogsPage / RealtimeFeed / Listener
    participant WS as useWebSocket
    participant S as session.ts
    participant BE as Backend /ws/logs

    UI->>WS: Bağlan (token, projectId)
    WS->>BE: WebSocket Upgrade ?project=id, subprotocol bearer + token
    BE-->>WS: 101 Switching Protocols
    WS-->>UI: status = connected

    BE-->>WS: JSON mesaj (log kaydı veya ALARM / GROUP_ASSIGNED)
    WS-->>UI: onMessage(parsed) (useLogStream snakeToCamel uygular)

    alt Kapanış kodu 4401 (token süresi doldu)
        BE-->>WS: Close 4401
        WS->>S: refreshSession()
        S-->>WS: Yeni token (useAuthStore güncellenir)
        WS->>BE: Yeni token ile yeniden bağlan
    else Kapanış kodu 4403 (proje erişimi kalktı)
        BE-->>WS: Close 4403
        WS-->>UI: status = disconnected (yeniden deneme yok)
    else Ağ kopması veya diğer kapanış
        BE-->>WS: Close (diğer kod)
        Note over WS: Üstel geri çekilme 1s -> 2s -> ... -> 30s (en fazla 10 deneme)
        WS->>BE: Yeniden bağlan
    end
```

## Çalışma Alanları ve Arayüz Yetkilendirmesi

FaultLens arayüzünde üç düzey rol ayrımı vardır; arayüzdeki tüm rol kontrolleri yalnızca kullanıcı deneyimi içindir, gerçek yetki sınırı backend API'sidir (`403`/`404`).

| Kapsam            | Roller                                          | Yardımcı / Kapı                                                | Arayüzdeki Etkisi                                                                                                                                                                                                                                                                                                |
| ----------------- | ----------------------------------------------- | -------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Platform (global) | JWT global rolü `ADMIN` (`ROLE_PLATFORM_ADMIN`) | `usePlatformAdmin()`, `PlatformGate`                           | Kenar çubuğunda `/platform` bağlantısını ve `WorkspaceSwitcher` altında yeni çalışma alanı oluşturmayı gösterir; yetkisiz girişte `403` ekranı döner                                                                                                                                                             |
| Çalışma Alanı     | `OWNER`, `ADMIN`, `MEMBER` (`WorkspaceRole`)    | `canManageWorkspace()`, `ManagersOnly`, `WorkspaceSettingsNav` | `OWNER`/`ADMIN`: proje oluşturma/yönetme, kota kullanımı, Üyeler ve Davetler sekmeleri (`ManagersOnly` yetkisiz üyeyi genel ayarlara yönlendirir). `OWNER`: kişisel alanı şirkete dönüştürme, sahiplik devri, (varsayılan olmayan) şirket alanını silme ve `/account` altında 30 günlük süre içinde geri yükleme |
| Proje             | `ADMIN`, `EDITOR`, `VIEWER` (`ProjectRole`)     | `useRole()`, `useCan(permission)`                              | `ProjectProvider` içindeyken global rol yerine **her zaman** etkin projenin üyelik rolü kullanılır; kenar çubuğundaki `SidebarRoleBadge` çalışma alanı sahibi için `OWNER`, diğerleri için proje rolünü gösterir                                                                                                 |

### Proje İzin Matrisi (`features/auth/hooks/useCan.ts`)

| İzin (`Permission`) | `ADMIN` | `EDITOR` | `VIEWER` | Örnek Kullanım                                                                                                    |
| ------------------- | ------- | -------- | -------- | ----------------------------------------------------------------------------------------------------------------- |
| `edit`              | Evet    | Evet     | Hayır    | Kaynak/kural/dağıtım ekleme, alarm üstlenme/çözme, log grubu aksiyonları                                          |
| `delete`            | Evet    | Hayır    | Hayır    | Alarm ve kaynak silme, bir kaynağın loglarını ve analiz geçmişini temizleme                                       |
| `manageApiKeys`     | Evet    | Hayır    | Hayır    | Kenar çubuğunda `/api-keys` bağlantısı ve `ApiKeysView`                                                           |
| `manageUsers`       | Evet    | Hayır    | Hayır    | "Proje yöneticisi" kontrolü: başkasının yorumunu silme, grup birleştirmesini geri alma, ingest anahtarı oluşturma |
| `manageSystem`      | Evet    | Hayır    | Hayır    | Tanımlı, şu an arayüzde kullanılmıyor (platform ekranları `PlatformGate` ile korunur)                             |

### Diğer Çalışma Alanı ve Erişim Kuralları

- **Varlık gizleme (anti-enumeration):** Var olmayan veya kullanıcının üyesi olmadığı bir `/w/{ws}/p/{proj}` ya da `/w/{ws}/settings` adresinde [`ProjectNotFound`](./features/workspaces/components/ProjectNotFound.tsx) her iki durum için birebir aynı `404` ekranını gösterir.
- **Host kaynak politikası (`allowHostSources`):** [`features/sources/lib/hostSources.ts`](./features/sources/lib/hostSources.ts) ve [`useHostSourcePolicy`](./features/sources/hooks/useHostSourcePolicy.ts), çalışma alanının `allowHostSources === true` bayrağına göre `DOCKER`, `LOCAL_FILE` ve `KUBERNETES` kaynak türlerini kaynak ekleme sihirbazında sınırlar ve engellenmiş/kota duraklatılmış (`QUOTA_EXCEEDED`) kaynakları işaretler.
- **Değiştiriciler:** Üst çubuktaki [`ProjectSwitcher`](./features/workspaces/components/ProjectSwitcher.tsx), proje değiştirirken güvenli üst bölümleri (`/dashboard`, `/logs`, `/logs/groups`, `/analyses`, `/sources`, `/deployments`, `/alarms`) korur ve arama kutusu boşken son kullanılan en fazla 3 projeyi üstte gösterir. [`WorkspaceSwitcher`](./features/workspaces/components/WorkspaceSwitcher.tsx) ise seçilen alanın son/ilk projesinin `/dashboard` sayfasını açar; ayarlar sayfasındayken ayarlarda kalır, proje yoksa `/w/{ws}` adresine gider.

## Çoklu Dil (i18n)

Uygulama `next-intl` ile **Türkçe (`tr`, varsayılan)** ve **İngilizce (`en`)** dillerini destekler ([`i18n/config.ts`](./i18n/config.ts), [`i18n/request.ts`](./i18n/request.ts)). URL'lerde `/tr` veya `/en` dil segmenti yoktur; sunucu tarafı her istekte `NEXT_LOCALE` çerezini okur ve zaman dilimini `Europe/Istanbul` olarak geçirir.

### Dil Seçimi ve Senkronizasyon Önceliği

1. Kullanıcı üst çubuktaki dil menüsünden veya Hesap/Görünüm ayarlarından dil seçtiğinde [`useLocalePreference`](./features/auth/hooks/useLocalePreference.ts) `NEXT_LOCALE` çerezini yazar, `fl-locale-explicit` işaretini kaydeder, `router.refresh()` ile sunucu ağacını yeniler ve oturum açıksa tercihi profil API'sine (`PUT /api/v1/auth/profile`) kaydeder (kayıt başarısız olursa önceki dile geri döner).
2. Oturum açıldığında [`LocaleSync`](./shared/components/layout/LocaleSync.tsx), kullanıcının profilinde kayıtlı bir `locale` varsa sekme ve kullanıcı başına bir kez uygular; yoksa ve kullanıcı bu tarayıcıda açık bir seçim yapmadıysa `GET /api/v1/settings/language` üzerinden kurulum varsayılanını uygular.
3. Tarih, saat, göreli zaman ve sayı biçimlendirmesi [`shared/hooks/useDateFormat.ts`](./shared/hooks/useDateFormat.ts) (`useFormatter` + `useNow`) üzerinden seçili dile (`tr` / `en`) göre yapılır. Log önem değerleri (`ERROR`, `CRITICAL` vb.) çevrilmeden gösterilir; rol ve alarm kuralı tipi gibi değerlerin arayüz etiketleri çevrilir.

### Yeni Metin veya Ad Alanı (Namespace) Ekleme

Çeviri dosyaları `messages/<locale>/<alan>.json` biçiminde 16 alan dosyasına bölünmüştür (`common`, `shell`, `alarms`, `logs`, `analyses`, `dashboard`, `sources`, `deployments`, `settings`, `apiKeys`, `auth`, `landing`, `workspaces`, `account`, `platform`, `members`) ve [`messages/index.ts`](./messages/index.ts) içinde birleştirilir. Türkçe ağaç (`Messages = typeof tr`) referans tiptir.

1. Yeni anahtarı hem `messages/tr/<alan>.json` hem `messages/en/<alan>.json` dosyalarına aynı ICU yer tutucularıyla (`{count}`, `{name}` vb.) ekleyin.
2. Yeni bir alan dosyası eklediyseniz her iki dil dosyasını da [`messages/index.ts`](./messages/index.ts) içindeki `tr` ve `en` nesnelerine yayın.
3. Bileşende `const t = useTranslations("<namespace>")` (veya sunucu bileşeninde `await getTranslations("<namespace>")`) ile kullanın.
4. `pnpm typecheck && pnpm test` çalıştırın.

### İki Dili Denetleyen Testler

[`messages/messages.test.ts`](./messages/messages.test.ts) her `pnpm test` koşumunda üç kuralı doğrular:

- `en` ve `tr` ağaçlarındaki tüm yaprak anahtar yollarının birebir aynı olması,
- Her anahtardaki ICU yer tutucu adlarının (`{name}`, `{count, plural, ...}`) iki dilde aynı olması,
- Hiçbir dilde boş (yalnızca boşluk içeren) çeviri metni bulunmaması.

## Tasarım Sistemi

Uygulamada aktif tasarım sistemi **Instrument**'tır (kaynak belge: [`design-system/instrument/DESIGN_PATTERNS.md`](./design-system/instrument/DESIGN_PATTERNS.md)). Görsel yönü yüksek kontrastlı yüzeyler, gölge yerine 1px ince çizgiler (`--line*`, katmanlar hariç `--pop`), tek sinyal rengi ve yoğun ama okunabilir geliştirici arayüzü üzerine kuruludur.

### Token'lar ve Temalar

- **Tek token kaynağı:** Tüm tema değişkenleri [`app/styles/themes.css`](./app/styles/themes.css) içinde her bağımsız tema için ayrı bir `[data-theme="<id>"]` bloğu altında tanımlıdır (varsayılan `sahil`) ve [`app/globals.css`](./app/globals.css) içindeki Tailwind v4 `@theme inline` bloğuyla semantik sınıflara (`bg-bg-primary`, `text-text-secondary`, `bg-primary`, `text-accent`, `color-severity-*`, `color-heat-0..4`) eşlenir. `features/` ve `shared/` bileşenlerinde ham hex renk kodu kullanılmaz (tek istisna Google marka logosu, `GoogleButton.tsx`).
- **Bileşen katmanı:** [`app/styles/instrument.css`](./app/styles/instrument.css), `globals.css` tarafından `@layer components` içine aktarılır; böylece Tailwind utility sınıfları gerektiğinde bileşen sınıflarını ezebilir. Bu dosya `design-system/instrument/instrument.css`'ten uyarlanmıştır; temalar `app/styles/themes.css`'tedir.
- **Tipografi:** Yazı tipleri `app/fonts/` içinde yereldir (OFL) ve `next/font/local` ile yüklenir; derleme Google Fonts erişimi istemez. `Inter` (`--font-inter`), `JetBrains Mono` (`--font-jetbrains`, `.mono`, `.num` ile `tabular-nums`) ve yalnızca açılış sayfasının başlıklarında `Gabarito` (`--font-gabarito`).
- **Tema seçimi ve FOUC önleme:** Kullanıcı `shared/lib/theme.ts` (`THEMES`) içinde tanımlı 10 bağımsız temadan birini seçebilir (`useUIStore.theme`, varsayılan `sahil`); eski veya bilinmeyen kayıtlar `normalizeTheme` ile eşlenir (`"light"` → `"beyaz"`, `"dark"` → `"siyah"`, `"system"` ve diğerleri varsayılana). İlk boyamada tema parlaması (FOUC) olmaması için [`THEME_BOOTSTRAP_SCRIPT`](./shared/lib/theme.ts) `<head>` içinde senkron çalışır ve hidrasyon öncesi `data-theme` ile `data-motion` özniteliklerini `<html>` üzerine yazar (`suppressHydrationWarning`).

### Hareket Azaltma (Reduced Motion)

Hareket kontrolü hem işletim sistemi (`prefers-reduced-motion: reduce`) hem de uygulama içi ayar (`useUIStore.motion = "off"` → `<html data-motion="off">`) üzerinden üç katmanda uygulanır:

1. **CSS:** [`app/styles/instrument.css`](./app/styles/instrument.css), `:root[data-motion="off"]` altında tüm animasyon ve geçişleri kapatır; `@media (prefers-reduced-motion: reduce)` altında süreleri sıfırlar ve `.skel` parıltısını durağan dolguya çevirir.
2. **Framer Motion:** [`ThemeProvider`](./shared/components/providers/ThemeProvider.tsx), `<MotionConfig reducedMotion={motion === "off" ? "always" : "user"}>` ile tüm Framer Motion bileşenlerini sarar.
3. **JS/React hook'u:** [`useMotionAllowed`](./shared/hooks/useMotionAllowed.ts), `matchMedia` ve `MutationObserver` ile her iki kaynağı dinler; sunucu tarafında `false` döner.

### Erişilebilirlik

- **Kontrast ve odak:** Tüm temalarda metin kontrastı en az `4.5:1` olacak şekilde seçilmiştir (`--fg-4` dahil). Tüm etkileşimli elemanlarda `:focus-visible` halkası vardır; programatik odak alan başlıklar (`[data-focus-target]`) odak halkasını bastırır.
- **Atlama bağlantısı ve anlamsal yapı:** `AppShell` ve `LandingPage` başında `#main` hedefine odaklanan ekran okuyucu atlama bağlantısı bulunur; yükleme durumları `role="status"` + `.sr` metinleriyle duyurulur.
- **Odak tuzağı ve diyaloglar:** [`Modal`](./shared/components/ui/Modal.tsx) ve mobil kenar çubuğu çekmecesi [`useFocusTrap`](./shared/hooks/useFocusTrap.ts) kullanır (Tab döngüsü, `Esc` ile kapatma, kapanışta önceki tetikleyiciye odak dönüşü). Yıkıcı onaylar ([`ConfirmDialog`](./shared/components/ui/ConfirmDialog.tsx)) `role="alertdialog"` ve varsayılan odak "Vazgeç" düğmesinde olacak şekilde açılır.
- **Aranabilir değiştiriciler (`SwitcherPopover`):** Combobox + listbox deseni uygular; odak arama kutusunda kalır, etkin seçenek `aria-activedescendant` ile bildirilir, sonuç sayısı sürekli bağlı bir `role="status"` bölgesinde okunur ve `↑`/`↓`/`Home`/`End`/`Esc` klavye kısayollarını destekler.
- **Sanallaştırılmış tablo ve rozetler:** [`LogTable`](./features/logs/components/LogTable.tsx) `role="table"` / `row` / `cell` / `aria-rowcount` ile okunabilir; satırlar `↑`/`↓` ve `Enter`/`Space` ile gezilir. [`SeverityBadge`](./shared/components/ui/SeverityBadge.tsx) önemi asla yalnızca renkle değil renk + nokta + metin etiketiyle gösterir. [`PasswordInput`](./shared/components/ui/PasswordInput.tsx) Caps Lock durumunu canlı durum bölgesinde duyurur.
- **Dokunmatik hedefler:** `<=760px` ekranlarda kontrol yüksekliği `--h-ctl: 44px`, satır yüksekliği `--h-row: 48px` olur.

## API Sözleşmesi (OpenAPI ve TypeScript)

Backend'in ürettiği OpenAPI 3.1 belgesi repoda [`../contracts/openapi.json`](../contracts/openapi.json) olarak saklanır. Frontend tarafında sözleşme doğrulaması üç dosya üzerinden derleme zamanında yapılır:

1. `shared/api/schema.d.ts`: `pnpm gen:api` komutuyla `openapi-typescript` tarafından üretilir ve Prettier ile biçimlendirilir. Elle düzenlenmez; CI'da `pnpm gen:api` sonrası `git diff --exit-code -- shared/api/schema.d.ts` ile güncel olduğu doğrulanır.
2. [`shared/api/contract.ts`](./shared/api/contract.ts): `ApiSchema<"LogEntryDto">` ve `ApiField<"LogEntryDto", "severity">` yardımcı tiplerini sağlar. Tip düzeyindeki `SnakeToCamel` dönüşümü, `caseTransform.ts`'nin çalışma zamanı davranışını birebir yansıtır (`source_id` → `sourceId`, `TRACE` → `TRACE`).
3. [`shared/api/contract.check.ts`](./shared/api/contract.check.ts): Çalışma zamanında hiçbir kod üretmez; `features/*` (types, api, hooks) ve `shared/types` içindeki elle yazılmış DTO'ların alan adlarını (`FieldChecks` / `SameKeys`) ve enum değerlerini (`EnumChecks` / `SameValues`) üretilen şemayla karşılaştırır. Backend tarafında bir alan adı değiştiğinde veya bir enum'a yeni değer eklendiğinde `pnpm typecheck` hangi anahtarın yalnızca frontend'de veya yalnızca API'de bulunduğunu göstererek başarısız olur.

DTO'ların elle yazılmaya devam etmesinin nedeni, OpenAPI belgesinin taşımadığı TypeScript enum tanımlarını ve hangi alanların `null` olabileceğini açıkça ifade etmeleridir.

Aşağıdaki diyagram OpenAPI belgesinden tip doğrulamasına kadar sözleşme hattını gösterir.

```mermaid
flowchart TB
    OAS["../contracts/openapi.json"] --> GEN["pnpm gen:api<br/>(openapi-typescript + prettier)"]
    GEN --> SCHEMA["shared/api/schema.d.ts<br/>(otomatik üretilen, salt okunur)"]
    SCHEMA --> DIFF["CI: pnpm gen:api +<br/>git diff --exit-code"]
    SCHEMA --> HELPER["shared/api/contract.ts<br/>(SnakeToCamel, ApiSchema, ApiField)"]
    HELPER --> CHECK["shared/api/contract.check.ts<br/>(FieldChecks ve EnumChecks)"]
    DTOS["features/* (types, api, hooks) ve shared/types<br/>(elle yazılan DTO ve Enum'lar)"] --> CHECK
    CHECK --> TSC["pnpm typecheck"]
```

## Testler

### Birim ve Entegrasyon Testleri (Vitest + MSW)

Yapılandırma [`vitest.config.ts`](./vitest.config.ts) ve [`vitest.setup.ts`](./vitest.setup.ts) dosyalarındadır:

- **Ortam:** `jsdom` (`url: "http://localhost:3500/"` — jsdom 30 tarayıcı gibi CORS preflight uyguladığı için API ile aynı origin ayarlanmıştır). `NEXT_PUBLIC_API_URL` ve `NEXT_PUBLIC_WS_URL` test ortamında sabitlenir.
- **Node 25+ uyumu:** `vitest.setup.ts`, Node 25+ sürümlerinin `undefined` gelen yerleşik `localStorage`/`sessionStorage` global'lerini jsdom'un `Storage` uygulamasıyla geri yükler.
- **Ağ taklidi (MSW):** [`test/msw/server.ts`](./test/msw/server.ts) ortak MSW sunucusunu ve backend zarf yardımcılarını (`ok`, `fail`) sağlar. `beforeAll` içinde `server.listen({ onUnhandledFrame: "error" })` çalışır; her test sonrası handler'lar, DOM (`cleanup()`) ve `localStorage` temizlenir.
- **Test yardımcıları:**
  - [`test/rtl.tsx`](./test/rtl.tsx): Bileşen ve hook testleri için Türkçe `NextIntlClientProvider` sarmalayıcısı (`render`, `renderHook`).
  - [`test/utils.tsx`](./test/utils.tsx): Yeniden denemesiz `createTestQueryClient`, `renderWithQuery`, imzasız test JWT üretici `fakeToken`, `signInAs` ve `waitForQuerySettled`.

```bash
pnpm test            # Tüm *.test.{ts,tsx} testlerini çalıştırır (e2e/ hariç)
pnpm test:watch      # İzleme modu
pnpm test:coverage   # coverage/index.html ve lcov raporu (app, features, shared, design-system)
```

### Uçtan Uca (E2E) Testler — Playwright

Playwright testleri (`e2e/**/*.spec.ts`) canlı backend, frontend, PostgreSQL, Redis, Kafka ve Mailpit yığınına karşı çalışır; [`playwright.config.ts`](./playwright.config.ts) kendi `webServer`'ını başlatmaz (`workers: 1`, `fullyParallel: false`, `timeout: 60_000`, `expect.timeout: 15_000`, CI'da `retries: 1`, tarayıcı `Desktop Chrome`).

[`e2e/fixtures.ts`](./e2e/fixtures.ts) her tarayıcı bağlamında `NEXT_LOCALE=en` çerezi ve `fl-locale-explicit=1` ayarlayarak seçicilerin `messages/en/*.json` ile deterministik eşleşmesini sağlar; ayrıca test verisi hazırlığı için [`e2e/helpers/api.ts`](./e2e/helpers/api.ts) (`FaultLensApi`) ve e-posta doğrulama/davet bağlantıları için [`e2e/helpers/mailpit.ts`](./e2e/helpers/mailpit.ts) (`MailpitClient`) fixture'larını sunar.

| Senaryo             | Kapsam                                                                               |
| ------------------- | ------------------------------------------------------------------------------------ |
| `register.spec.ts`  | Self-servis kayıt, Mailpit ile e-posta doğrulama, giriş ve kişisel çalışma alanı     |
| `invite.spec.ts`    | Yeni ve mevcut kullanıcıyı e-postayla davet etme ve kabul                            |
| `staff.spec.ts`     | Şirket personel hesabı: açma, giriş, şifre sıfırlama, kaldırma                       |
| `isolation.spec.ts` | Çapraz çalışma alanı 404 izolasyonu, silme/geri yükleme ve silme sonrası yönlendirme |
| `google.spec.ts`    | Google butonu/yetkilendirme yönlendirmesi ve callback hata ekranları                 |
| `help.spec.ts`      | Bağlamsal yardım paneli, adım oynatma, klavye akışı, tek panel ve Range/önbellek     |

1. Repo kökünden izole `faultlens-e2e` Compose projesiyle tam yığını başlatın ([`../docker-compose.e2e.yml`](../docker-compose.e2e.yml) üst düzeyde `name: faultlens-e2e` tanımlar, böylece geliştirme veritabanı ve birimleriyle asla çakışmaz; PostgreSQL/Redis/Kafka/SMTP host portlarını açmadan yalnızca `:3000`, `:3500` ve `127.0.0.1:8025` portlarını yayınlar; `SPRING_PROFILES_ACTIVE=dev`, `REGISTRATION_ENABLED=true`, `PASSWORD_RESET_ENABLED=true`, Mailpit SMTP yakalayıcısı, yükseltilmiş localhost hız limitleri ve sahte Google OAuth2 test ayarları dahildir):

   ```bash
   docker compose -p faultlens-e2e -f docker-compose.yml -f docker-compose.e2e.yml up -d --build
   ```

2. Servislerin hazır olmasını bekleyin:
   - Backend: `http://localhost:3500/readyz`
   - Frontend: `http://localhost:3000/login`
   - Mailpit (e-posta doğrulama/davet bağlantıları için HTTP API): `http://127.0.0.1:8025/api/v1/info`

3. Playwright Chromium'u kurun (ilk seferde) ve testleri çalıştırın:

   ```bash
   cd faultlens-frontend
   pnpm e2e:install
   pnpm e2e
   ```

   İsteğe bağlı ortam değişkenleri ([`e2e/helpers/env.ts`](./e2e/helpers/env.ts)):
   - `E2E_BASE_URL` (varsayılan `http://localhost:3000`)
   - `E2E_API_URL` (varsayılan `http://localhost:3500/api/v1`)
   - `E2E_MAILPIT_URL` (varsayılan `http://127.0.0.1:8025`)

4. İşiniz bitince repo köküne dönün (`cd ..`) ve **yalnızca** izole `faultlens-e2e` yığınını temizleyin:

   ```bash
   docker compose -p faultlens-e2e -f docker-compose.yml -f docker-compose.e2e.yml down -v --remove-orphans
   ```

> [!CAUTION]
> Geliştirme Compose projesine karşı (`-p faultlens-e2e -f docker-compose.e2e.yml` olmadan) asla `docker compose down -v` çalıştırmayın — yerel PostgreSQL veri birimini kalıcı olarak siler.

## Bağlamsal Yardım

Uygulamadaki bağlamsal yardım konuları [`features/help/lib/topics.ts`](./features/help/lib/topics.ts) içinde tanımlıdır; metinler `messages/<dil>/help.json` dosyalarında, video ve işaretli ekran görüntüleri ise `public/help/` ve [`features/help/lib/media.manifest.json`](./features/help/lib/media.manifest.json) altında tutulur. Sürümlü medya adresleri (`?v=<sha256[:10]>`) [`next.config.ts`](./next.config.ts) üzerinden `Cache-Control: public, max-age=31536000, immutable` ile önbelleklenir.

> [!CAUTION]
> Yardım kayıtlarını **asla** geliştirme veya canlı (üretim) verisine karşı almayın. Senaryolar her zaman izole `faultlens-e2e` yığınına (`docker compose -p faultlens-e2e -f docker-compose.yml -f docker-compose.e2e.yml up -d --build`) karşı çalıştırılmalıdır. Tüm konuların baştan kaydedilmesi (tüm temalar ve iki dil) Git geçmişine yaklaşık **110 MB** ekler; bu nedenle yalnızca değişen konuyu kaydedin.

### Bir ekran değişti: yardım videosu nasıl yenilenir?

Gereksinimler: ayakta duran izole `faultlens-e2e` yığını, Playwright Chromium (`pnpm e2e:install`) ve kodlama için `PATH` üzerinde kurulu `ffmpeg` (beraberindeki `ffprobe` ile).

1. Önce senaryonun yeni ekranla uyumlu olduğunu hızlıca doğrulayın (`--dry` medya yazmaz, varsayılan temada iki dili yürür):

   ```bash
   pnpm help:check <konu>
   ```

2. Gerekirse `e2e/help/scenarios/` altındaki senaryoyu güncelleyin. `pnpm help:build` `e2e/help/.out/` klasöründeki **tüm** ham kayıtları kodlar; eski kayıtların güncel medyaların üzerine yazılmaması için başlamadan önce `e2e/help/.out/` klasörünü boşaltın, ardından **yalnızca değişen konuyu** kaydedin (tek tema veya tek dil denemesi için `--theme` ve `--locale` verilebilir):

   ```bash
   pnpm help:record <konu>
   # İsteğe bağlı daraltma:
   pnpm help:record <konu> --theme sahil --locale tr
   ```

3. Ham kayıtları (`e2e/help/.out/`, Git'e girmez) `public/help/` altına kodlayıp manifesti güncelleyin (tek tema yenilemesinde eksik temalara izin vermek için `--partial` ekleyin):

   ```bash
   pnpm help:build
   # Tek tema denemesinde:
   pnpm help:build --partial
   ```

4. Ortam değişkenleri ve sınırlar:
   - `E2E_BASE_URL` (varsayılan `http://localhost:3000`), `E2E_API_URL` (varsayılan `http://localhost:3500/api/v1`), `E2E_MAILPIT_URL` (varsayılan `http://127.0.0.1:8025`) — kayıtların bağlandığı yığın adresleri.
   - `HELP_WORKERS` (varsayılan `4`) — tek Playwright koşumunda paralel kaydedilecek varyant sayısı.
   - `--theme <tema>` ve `--locale tr|en` — yalnızca seçilen tema/dil varyantlarını kaydeder (`scripts/help/record.ts`).
   - Boyut ve süre sınırları (`scripts/help/manifest.ts` ve `features/help/lib/topics.test.ts`): video en fazla **900 KB** ve **60 sn**, işaretli ekran görüntüsü en fazla **100 KB**, dil başına `messages/<dil>/help.json` en fazla **64 KB**.

### Yeni bir yardım konusu nasıl eklenir?

1. **Konu kimliğini ve yapısını tanımlayın:** [`features/help/types/help.types.ts`](./features/help/types/help.types.ts) içindeki `HelpTopicId` birleşimine yeni kimliği, [`features/help/lib/topics.ts`](./features/help/lib/topics.ts) içindeki `HELP_TOPICS` kaydına `media` (`"video"` veya `"image"`), `steps`, `problems`, `related` ve gerekiyorsa `requires` alanlarını ekleyin (proje dışı sayfalarda `requires` vermeyin).
2. **İki dilde metinleri yazın:** `messages/tr/help.json` ve `messages/en/help.json` dosyalarına aynı konu/adım/sorun anahtarlarını ekleyin (özet en fazla 140 karakter, ICU `{}` yer tutucusu olmadan, dosya başına en fazla **64 KB**).
3. **Tetikleyiciyi bağlayın:** İlgili sayfa başlığına (`PageHeader`), pencereye (`Modal`) veya karta `<HelpButton topic="<konu>" />` ekleyin.
4. **Kayıt senaryosunu yazın:** `e2e/help/scenarios/` altında [`e2e/help/recorder.ts`](./e2e/help/recorder.ts) içindeki `recordHelp` (video) veya `captureHelp` (işaretli görsel) ile `<konu>.record.ts` dosyasını oluşturun.
5. **Doğrulayın ve yalnızca yeni konuyu kaydedin:** Eski ham kayıtları yeniden kodlamamak için `e2e/help/.out/` klasörünü boşaltın; izole `faultlens-e2e` yığınına karşı `pnpm help:check <konu>`, ardından `pnpm help:record <konu>` ve `pnpm help:build` çalıştırın; son olarak `pnpm test && pnpm typecheck && pnpm lint && pnpm format:check` ile tüm kontrolleri geçin.

## Yeni Özellik Ekleme Rehberi

Proje kapsamlı yeni bir iş alanı (örneğin `features/<ozellik>/`) eklerken izlenecek adımlar:

1. **API uç noktalarını ekleyin:** [`shared/api/endpoints.ts`](./shared/api/endpoints.ts) içine yeni uç sabitlerini ekleyin. Uç proje bağımsızsa `shared/api/client.ts` içindeki `PROJECTLESS_PREFIXES` listesini kontrol edin.
2. **Sözleşmeyi güncelleyin:** Backend `contracts/openapi.json` dosyasını güncellediyse `pnpm gen:api` çalıştırın.
3. **Feature klasörünü oluşturun:** `features/<ozellik>/` altında `types/`, `api/` (API istemcisi + React Query anahtar fabrikası ve hook'lar), `hooks/` (varsa URL durumu/iş mantığı) ve `components/` klasörlerini açın. HTTP çağrılarında yalnızca `apiClient` ve `Endpoints.*` kullanın; yeni kodda `HttpMethod.*` tercih edilir.
4. **Sözleşme kontrolüne kaydedin:** Yeni DTO ve enum'ları [`shared/api/contract.check.ts`](./shared/api/contract.check.ts) içindeki `FieldChecks` ve `EnumChecks` dizilerine ekleyin.
5. **Çevirileri ekleyin:** `messages/tr/<ozellik>.json` ve `messages/en/<ozellik>.json` dosyalarını oluşturup [`messages/index.ts`](./messages/index.ts) içinde birleştirin.
6. **Rota ve navigasyonu bağlayın:**
   - Proje kapsamlı sayfa için `app/w/[workspace]/p/[project]/<rota>/page.tsx` oluşturun (URL filtreleri için `useUrlState` + `<Suspense>` kullanın).
   - Gerekiyorsa `shared/components/layout/Sidebar.tsx` (`GROUPS`), `Topbar.tsx` (`SECTION_KEYS`) ve `features/workspaces/components/ProjectSwitcher.tsx` (`PRESERVABLE_SECTIONS`) listelerini güncelleyin.
   - Yetki kısıtı varsa `useCan(...)` / `canManageWorkspace(...)` / `usePlatformAdmin()` ile kontrolleri koruyun.
7. **Tasarım kurallarını doğrulayın:** Ham hex yerine `globals.css` / Instrument token ve sınıflarını kullanın; yükleme (`skel` / `RouteLoading`), boş (`EmptyState`), hata (`ErrorState`) ve azaltılmış hareket (`useMotionAllowed`) durumlarını kapsayın.
8. **Test ve doğrulama yazın:** Feature yanına `*.test.{ts,tsx}` (RTL `@/test/rtl` + MSW `server.use`) testleri ekleyin ve commit öncesi şu kontrolleri çalıştırın:

```bash
pnpm typecheck && pnpm lint && pnpm format:check && pnpm test
```

## Docker Yapılandırması

[`Dockerfile`](./Dockerfile) iki aşamalı bir `node:26-alpine` yapısı kullanır:

1. **`builder` aşaması:**
   - Node 25+ Corepack'i paketlemediği için `npm install -g corepack@latest && corepack enable` çalıştırır (pnpm sürümü `package.json` içindeki `packageManager` alanından gelir).
   - `pnpm install --frozen-lockfile` ile bağımlılıkları kurar.
   - `ARG NEXT_PUBLIC_API_URL` ve `ARG NEXT_PUBLIC_WS_URL` derleme argümanlarını ortam değişkeni olarak atar ve `pnpm build` çalıştırır.
2. **`runner` aşaması:**
   - `NODE_ENV=production`, `PORT=3000`, `HOSTNAME="0.0.0.0"` ayarlar.
   - Yalnızca `public/`, `.next/standalone` ve `.next/static` çıktılarını kopyalar; imajı root olmayan `node` kullanıcısıyla (`USER node`) çalıştırır (`CMD ["node", "server.js"]`).

Örnek derleme komutu (repo kökünden çalıştırılır; proje henüz canlı bir alan adında yayınlanmamıştır, kendi alan adınızla değiştirin):

```bash
docker build \
  --build-arg NEXT_PUBLIC_API_URL=https://app.example.com/api/v1 \
  --build-arg NEXT_PUBLIC_WS_URL=wss://app.example.com/ws \
  -t faultlens-frontend:local \
  ./faultlens-frontend
```

Üretim Compose tanımında ([`../docker-compose.prod.yml`](../docker-compose.prod.yml)) frontend yalnızca `127.0.0.1:3000` üzerinde yayınlanır (dış erişim `deploy/nginx.conf` üzerinden sağlanır) ve sağlık kontrolü `GET http://localhost:3000/api/health` ucuyla yapılır.

## Kod Kalitesi ve CI

### Yerel Hook ve Biçimlendirme

- **Husky + lint-staged:** [`faultlens-frontend/.husky/pre-commit`](./.husky/pre-commit) commit öncesi `cd faultlens-frontend && pnpm exec lint-staged` çalıştırır.
  - `*.{ts,tsx,js,mjs,cjs}`: `eslint --fix --no-warn-ignored` ve `prettier --write --ignore-unknown` (ESLint hatası commit'i durdurur).
  - `*.{json,css,md,yml,yaml}`: `prettier --write --ignore-unknown`.
- **ESLint:** [`eslint.config.mjs`](./eslint.config.mjs) Next.js `core-web-vitals` ve `typescript` kurallarını kullanır; `e2e/**/*.ts` altında Playwright `use` fixture çağrısı için `react-hooks/rules-of-hooks` kapatılmıştır.
- **Prettier:** [`.prettierrc.json`](./.prettierrc.json) (`printWidth: 100`, `semi: true`, `singleQuote: false`, `trailingComma: "all"`).

### GitHub Actions Frontend İşleri

[`../.github/workflows/ci.yml`](../.github/workflows/ci.yml) dosyası `master` ve `dev` dallarına yapılan push ve pull request'lerde şu frontend işlerini çalıştırır:

1. **`frontend` işi** (Node 26, `package.json` içindeki pnpm sürümü):
   - `pnpm install --frozen-lockfile`
   - `pnpm audit --prod --audit-level=high` (yalnızca üretim bağımlılıkları)
   - `pnpm lint`
   - `pnpm format:check`
   - `pnpm gen:api` + `git diff --exit-code -- shared/api/schema.d.ts` (API tiplerinin sözleşmeyle güncelliği)
   - `pnpm typecheck`
   - `pnpm test`
   - `pnpm build` (yer tutucu `NEXT_PUBLIC_*` değerleriyle)
2. **`e2e` işi** (`backend` ve `frontend` işlerinden sonra):
   - `pnpm e2e:install` ile Chromium'u kurar,
   - `faultlens-e2e` izole Compose yığınını ayağa kaldırır, Mailpit/Backend/Frontend hazırlığını bekler,
   - `CI=true` ile `pnpm e2e` ve ardından `pnpm help:check` çalıştırır, hata durumunda Playwright raporunu/izlerini ve Compose loglarını yükler,
   - `if: always()` adımında `faultlens-e2e` yığınını `-v --remove-orphans` ile temizler.
3. **`dependency-review` işi** (yalnızca PR'larda): `high` ve üzeri güvenlik açıkları için manifest denetimi yapar.

[`../.github/workflows/release.yml`](../.github/workflows/release.yml): `master` üzerinde CI başarılı olunca semantic-release yeni sürüm yayınlarsa frontend imajı GHCR'ye (`faultlens-frontend`, sürüm ve `latest` etiketleri) gönderilir. `NEXT_PUBLIC_API_URL` ve `NEXT_PUBLIC_WS_URL` depo değişkenlerinden (`vars`) derleme argümanı olarak gelir.
