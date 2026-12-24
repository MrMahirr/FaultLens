# Google ile Giriş (OIDC + PKCE) Kurulum Rehberi

FaultLens, harici kimlik sağlayıcı olarak **Google OpenID Connect (Authorization Code + PKCE)** destekler. `GOOGLE_CLIENT_ID` ve `GOOGLE_CLIENT_SECRET` ortam değişkenlerinden herhangi biri boş olduğunda özellik tamamen kapalıdır: uygulama normal şekilde başlar, `GET /api/v1/auth/config` cevabında `google_enabled=false` döner ve `/api/v1/auth/oauth2/**` uçları `404` verir.

---

## 1. Google Cloud Projesi ve OAuth Consent Screen

1. [Google Cloud Console](https://console.cloud.google.com/) üzerinde mevcut projenizi seçin veya yeni bir proje oluşturun.
2. **APIs & Services → OAuth consent screen** (veya **Google Auth Platform → Branding / Audience**) bölümüne gidin:
   - **User Type:** İç kullanım için *Internal* (yalnızca Google Workspace kuruluşunuz), herkes için *External*.
   - **App name:** `FaultLens` (veya kendi ürün adınız).
   - **User support email** ve **Developer contact information** alanlarını doldurun.
   - **Scopes:** `openid`, `email`, `profile` (temel OIDC kapsamları; ek hassas kapsam gerekmez).
   - *External* seçildiyse ve uygulama henüz *Testing* modundaysa, **Test users** listesine deneme yapacağınız Google hesaplarını ekleyin.

---

## 2. OAuth 2.0 Client ("Web application") Oluşturma

1. **APIs & Services → Credentials → Create Credentials → OAuth client ID** adımlarını izleyin.
2. **Application type:** `Web application`.
3. **Authorized redirect URIs** listesine aşağıdaki kalıpla callback adresinizi ekleyin:

```text
{API_PUBLIC_URL}/api/v1/auth/oauth2/callback/google
```

Örnekler:

| Ortam | `API_PUBLIC_URL` | Authorized redirect URI |
| --- | --- | --- |
| Yerel geliştirme | `http://localhost:3500` | `http://localhost:3500/api/v1/auth/oauth2/callback/google` |
| Üretim (Nginx arkasında) | `https://app.faultlens.com` | `https://app.faultlens.com/api/v1/auth/oauth2/callback/google` |

> **Not:** Redirect URI hiçbir zaman gelen HTTP isteğinin `Host` veya `X-Forwarded-*` başlıklarından türetilmez; yalnızca `API_PUBLIC_URL` ayarından oluşturulur. Google girişi açıkken `API_PUBLIC_URL` boş bırakılamaz ve `localhost`/`127.0.0.1` dışında `https://` olmalıdır (aksi hâlde uygulama başlangıçta hata vererek durur; `docker-compose.prod.yml` içinde varsayılan değer tanımlı değildir). `deploy/nginx.conf` `/api/v1/` yolunu zaten backend'e yönlendirdiği için ek Nginx kuralı gerekmez.
>
> **Alan adı / Same-Site gereksinimi:** `APP_URL` ve `API_PUBLIC_URL` aynı sitede (same-site, ör. `https://app.faultlens.com` ve `https://api.faultlens.com` veya aynı origin) olmalıdır; aksi hâlde tarayıcı `fl_oauth_link` çerezini göndermeyeceği için hesap bağlama `OAUTH_FAILED` ile başarısız olur (`faultlens_refresh` yenileme çereziyle aynı kısıt). Ayrıca bu site altında güvenilmeyen kardeş alt alan adları (untrusted sibling subdomains) barındırılmamalıdır; aksi hâlde kardeş alt alan adından `fl_oauth_link` çerezi enjekte edilebilir (cookie tossing).

4. Oluşturulan **Client ID** ve **Client secret** değerlerini güvenli biçimde saklayın.

---

## 3. Ortam Değişkenleri

Kök `.env` dosyasında (veya üretim ortam değişkenlerinde) şu değerleri tanımlayın:

```env
GOOGLE_CLIENT_ID=1234567890-xxxxxxxxxxxxxxxx.apps.googleusercontent.com
GOOGLE_CLIENT_SECRET=GOCSPX-xxxxxxxxxxxxxxxxxxxxxxxx
API_PUBLIC_URL=http://localhost:3500
APP_URL=http://localhost:3000

# Yeni Google kullanıcılarının otomatik hesap oluşturabilmesi için true olmalıdır.
# false iken yalnızca mevcut/bağlı hesaplar Google ile giriş yapabilir.
REGISTRATION_ENABLED=true
```

İsteğe bağlı hız sınırı ayarı:

- `AUTH_OAUTH_AUTHORIZE_RATE_LIMIT_PER_IP` (varsayılan `30`): İstemci IP başına saatlik `/api/v1/auth/oauth2/authorize/**` isteği sınırı. Sınır aşıldığında kullanıcı `{APP_URL}/auth/callback?error=RATE_LIMITED` adresine yönlendirilir.

---

## 4. Hesap Eşleştirme ve Bağlama Kuralları

- **Mevcut bağlı Google hesabı:** `user_identities(provider='google', subject=sub)` eşleşirse doğrudan oturum açılır.
- **Doğrulanmamış Google e-postası:** `email_verified != true` ise giriş/bağlama reddedilir (`GOOGLE_EMAIL_UNVERIFIED`).
- **Şirket yönetimli hesap (`managed_by_workspace_id` dolu):** Asla Google ile eşleştirilmez veya giriş yaptırılmaz (`ACCOUNT_MANAGED`).
- **Mevcut aktif ve e-postası doğrulanmış hesap:** Yalnızca `@gmail.com`, `@googlemail.com` adresleri veya Google Workspace `hd` claim'i taşıyan ID token'lar otomatik bağlanır; diğer alan adlarında (ve kullanıcı adı bu e-postaya eşit olan eski/legacy hesaplarda) kullanıcı önce şifresiyle giriş yapıp hesap ayarlarından bağlamalıdır (`LINK_REQUIRED`).
- **Aktif ancak e-postası doğrulanmamış hesap (ör. varsayılan `admin@faultlens.com`):** Asla otomatik devralınmaz (`LINK_REQUIRED`).
- **Hiç aktive edilmemiş bekleyen kayıt (`activated_at IS NULL`):** `REGISTRATION_ENABLED=true` ise bekleyen kayıt temizlenir ve Google sahibi için yeni hesap + kişisel çalışma alanı + `Genel` projesi oluşturulur.
- **Hesap ayarlarından bağlama / kaldırma:**
  - `GET /api/v1/account/identities`: Bağlı kimlikler ve `has_password` bilgisi.
  - `POST /api/v1/account/identities/google` (`{ "password": "..." }`): Mevcut şifreyi doğrular, Redis'te 2 dakikalık tek kullanımlık intent oluşturur, bunu `fl_oauth_link` (`HttpOnly; SameSite=Lax; Path=/api/v1/auth/oauth2; Max-Age=120`) çerezinde tarayıcıya bağlar ve düz `{API_PUBLIC_URL}/api/v1/auth/oauth2/authorize/google?mode=link` adresini (`authorize_url`, URL içinde intent yoktur) döner. **Önemli (Frontend — görev 16/17):** Tarayıcının `fl_oauth_link` çerezini saklayabilmesi için frontend bu `POST` isteğini mutlaka `withCredentials` (`credentials: "include"`) ile göndermelidir; yanlış şifre girildiğinde uç `401 INVALID_CREDENTIALS` döner ve bu yanıt süresi dolmuş oturum (expired session) gibi ele alınıp kullanıcıyı çıkış yaptırmamalıdır. `?mode=link` akışı Google'a `prompt=select_account consent` ile gider; geçerli çerez yoksa akış başlatılmadan `error=OAUTH_FAILED` döner. `POST /api/v1/auth/logout` yanıtı da hem `fl_oauth_link` hem `fl_oauth_state` çerezlerini `Max-Age=0` ile temizler. Başarılı callback `{APP_URL}/account?linked=google` adresine yönlendirir.
  - `DELETE /api/v1/account/identities/google`: Hesapta yerel şifre yoksa `409 PASSWORD_REQUIRED`, varsa bağlantıyı kaldırır (`204`).

---

## 5. Yerel Ortamda Test Etme

1. PostgreSQL ve Redis'in çalıştığından emin olun (`docker compose up -d postgres redis`).
2. `.env` dosyasına `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `API_PUBLIC_URL=http://localhost:3500`, `APP_URL=http://localhost:3000`, `REGISTRATION_ENABLED=true` değerlerini ekleyin.
3. Backend'i başlatın ve yetenek bayrağını doğrulayın:

```bash
curl -s http://localhost:3500/api/v1/auth/config
# {"success":true,"data":{"registration_enabled":...,"google_enabled":true,"password_reset_enabled":...}}
```

4. Tarayıcıda `http://localhost:3500/api/v1/auth/oauth2/authorize/google` adresine gidin:
   - Google onay ekranına `code_challenge` (`S256`) ve `fl_oauth_state` (`HttpOnly; SameSite=Lax`) çerezi ile yönlendirilirsiniz.
   - Onay sonrasında backend `faultlens_refresh` (`HttpOnly; SameSite=Strict`) çerezini yerleştirir ve `{APP_URL}/auth/callback` (`?new=1` yeni hesap için) adresine `302` ile yönlendirir; URL'de hiçbir token veya kod bulunmaz.
5. Gerçek Google kimlik bilgileri olmadan uçtan uca test etmek için `GoogleLoginIT` (süreç içi sahte OIDC sağlayıcı ile PKCE, state tekrar koruması, bağlama/kaldırma ve kapalı mod testleri) çalıştırılabilir:

```bash
cd faultlens-backend
TESTCONTAINERS_RYUK_DISABLED=true ./mvnw -B -ntp verify -DskipUTs -pl api -am -Dit.test=GoogleLoginIT -Dfailsafe.failIfNoSpecifiedTests=false
```
