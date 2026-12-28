# DynamicONE App

Dynamic Transport çalışanları için tek Android uygulaması (eski adı DynamicONE Driver). Her hesap sunucunun açtığı modülleri görür: şoförler sefer ekranlarını, ofis personeli NFC ile mesai kaydını.

## Amaç

**Şoför modülü (`driver`)** — şoförün günlük iş akışının tamamını tek ve basit bir uygulamada toplar:

- Kullanıcı adı / şifre ile giriş
- Mesai başlatma / bitirme
- Atanan seferleri görme
- Yeni seferi kabul / reddetme (red sebebi zorunlu)
- Sefer adımlarını tek büyük butonla ilerletme
- Mola başlatma / bitirme
- Sunucunun sefer bazlı evrak listesine göre CMR, gümrük evrağı (A1 = `Customs`), Interchange, konteyner/mühür fotoğrafı ve diğer evrakları ayrı ayrı yükleme; kontrol durumu (eksik, kontrol bekliyor, onaylandı, reddedildi) ve PDF seçimi; fotoğraflar uygulama içi belge tarayıcıyla (çerçeve, canlı kalite kontrolü, otomatik çekim, perspektif düzeltme; okunaksız fotoğraf kabul edilmez — bkz. `ASSUMPTIONS.md` S1–S9)
- Konteyner ve mühür fotoğrafı çekme
- Sorun / gecikme / arıza bildirme
- Yayınlanan aylık ücret bilgilerini (para birimi bazında ek ödeme/kesinti) ve imzalı personel evraklarını görme
- Ofisle genel ve sefer bazlı mesajlaşma
- Sunucunun sefer planındaki işlem seçenekleriyle (durak/konteyner bazlı) ilerleme, koordinatlı navigasyon
- İnternet yokken işlemlere devam etme ve daha sonra otomatik senkronize olma

**Ofis mesaisi modülü (`officeAttendance`)** — ofis personeli için:

- *MESAİ BAŞLAT* / *MESAİYİ BİTİR* tek butonu ve ofisteki giriş veya çıkış NFC etiketini okutma
- Kaydın önce telefona yazılması; internet yokken bekleyip bağlantı gelince otomatik gönderilmesi (gönderildi / bekliyor / gönderilemedi ayrı gösterilir)
- Aylık *Mesai kayıtlarım*: gün gün giriş/çıkış saatleri, gün durumu ve sunucunun hesapladığı çalışılan süre

Backend sözleşmesi: [docs/15_MOBILE_APP_API.md](docs/15_MOBILE_APP_API.md). 30.09.2026'dan beri varsayılan `app.mobileApi=true`: şoförler dahil her hesap Mobile API ile girer ve modüllerini sunucudan alır. Eski yol (Driver API, yalnızca şoför modülü) için `gradlew.bat assembleDebug -Papp.mobileApi=false`. Yalnızca 400 ve 409 kalıcı hatadır; 403/404/429/5xx durumunda kayıt aynı `commandId` ile tekrar gönderilir (docs/15 §5.3).

**Şoför günlük mesaisi (şoför modülünde, `app.driverShift`)** — takograf dinlenmesi ve günlük araç kontrolü:

- Ana ekranda takograf kartı: dinlenmenin bitişi ve kalan süre; çalışırken kalan günlük sürüş ve sonraki mola (Webfleet, gösterge amaçlı)
- Dinlenme bitince telefonda kurulu uyandırma alarmı (kilit ekranında tam ekran, 10 dk erteleme, o dinlenme için kapatma; ayarlardan sadece bildirim, 15/30 dk önce)
- *MESAİ BAŞLAT* → araçtaki NFC etiketini okutma → maddeler tek tek *Tamam* / *Sorun var* (sorunda fotoğraf) → basılı tutarak gönderme; internet yoksa telefonda bekler
- Uzun seferde günlük dinlenme için mesaiyi bitirme; dinlenmeden sonra yeni mesaide aynı sefere devam

Backend sözleşmesi ve Codex görevi: [docs/16_DRIVER_SHIFT_REST_AND_VEHICLE_CHECK.md](docs/16_DRIVER_SHIFT_REST_AND_VEHICLE_CHECK.md). Backend uçları yayına alınana kadar `app.driverShift=false` (varsayılan) ile bugünkü davranış sürer; denemek için `gradlew.bat assembleDebug -Papp.driverShift=true`.

**Basit durak akışı (şoför modülünde, `app.simpleTrip`, 0.6.0)** — sefer ekranı durak durak ilerler: şoför yalnızca o duraktaki fotoğrafları (interchange, imzalı CMR, konteyner, mühür, "başka evrak") çeker ve **TAMAMLADIM**'a basar. "Seferi kabul et" ve "Sefere başla" adımları ekrandan kalktı; sunucuya arka planda gönderilir. Ayrıntı ve açık sorular: [docs/32_SIMPLE_STOP_FLOW.md](docs/32_SIMPLE_STOP_FLOW.md). Varsayılan `app.simpleTrip=true`; eski ekran için `gradlew.bat assembleDebug -Papp.simpleTrip=false`.

**Dorse onayı (şoför modülünde)** — sefer kabul edildikten sonra, başlamadan önce:

- Ofisin aktif dorse listesinden seçim: plakalar büyük satırlarda, uzun listede plaka/şirket kodu araması
- Planlanan dorse yalnızca *Planlanan* etiketiyle işaretlenir; otomatik onaylanmaz, şoför açıkça seçer
- Onaylanana kadar sefer ekranında *Sefere başladım* yerine *DORSEYİ SEÇ* görünür; engellenen adım sunucuya gönderilmez
- Onaylanan dorse sefer detayında görünür; sefer başladıktan sonra seçim kilitlenir

Backend sözleşmesi: [docs/20_DRIVER_TRAILER_CONFIRMATION.md](docs/20_DRIVER_TRAILER_CONFIRMATION.md). Fotoğraf veya serbest plaka girişi yoktur; liste boşsa şoför ofise yönlendirilir. Onay çevrimdışı kuyruğa alınmaz: istek okunan listenin sürümünü taşır.

**Personel evrakları modülü (`hrDocuments`)** — şoför ve ofis personeli için:

- Ofisin gönderdiği evraklar (ör. RODO bilgilendirmesi) *Personel evraklarım* ekranında: imza bekleyenler son güne göre, altında imzalananlar; ana ekranda ve mesai ekranında "İmzanızı bekleyen evrak" kartı
- PDF uygulama içinde, dil seçerek (PL/TR/EN/AZ…) okunur; belgenin sonunda beyan kutusu ve parmakla imza → *İMZALA VE GÖNDER*
- İmza önce telefona yazılır, internet yoksa sonra aynı `commandId` ile gönderilir; sunucu onaylayana kadar "gönderilmeyi bekliyor"
- Yeni evrak, son gün yaklaşınca ve geçince bildirim; dokununca evrak açılır. Son gün geçse de imza atılabilir, hiçbir ekran kilitlenmez

Backend sözleşmesi ve Codex görevi: [docs/17_HR_DOCUMENT_SIGNING.md](docs/17_HR_DOCUMENT_SIGNING.md). Ekranlar sunucu `me.modules` içinde `hrDocuments` gönderince açılır (Mobile API, `app.mobileApi=true` gerekir); ayrı bir ayar yoktur.

**Nakit ödeme modülleri (`cashDisbursements`, `cashPayments`)** — finansın webde onayladığı avans/maaş/mesai formları:

- *Personele yapılan nakit ödemeler* (teslim yetkisi olan görevli): teslim bekleyen onaylar, alıcı adı, sicil, tür, tutar + para birimi, planlanan tarih; *Teslim edilen* ve *İptal edilen* filtreleri
- Satıra dokununca detay sunucudan yeniden okunur; parayı alan personel görevlinin telefonunda beyanı işaretler, parmağıyla imzalar → *PARAYI ALDIM*; görevlinin oturumu açık kalır
- *Nakit ödemelerim* (personel): yalnızca kendi onayları ve imzalı makbuzları; bekleyen kendi formu aynı akışla tamamlanır
- İmza önce telefona yazılır, aynı `commandId` ile tekrar gönderilir; sunucu teyidi olmadan "teslim edildi" gösterilmez; başarıda imzalı makbuz uygulama içi görüntüleyicide Bearer ile açılır. Uygulama tutar belirlemez, kasa/bakiye hesaplamaz

Backend sözleşmesi: [docs/28_EMPLOYEE_CASH_PAYMENTS.md](docs/28_EMPLOYEE_CASH_PAYMENTS.md) (canlı, 27.10.2026). Yetki kullanıcı adına göre kodlanmaz; ekranlar `me.modules` ile açılır.

**Atölye stoku modülü (`workshopStock`)** — atölye teknisyeni için:

- *Stok*: parça adı veya koduyla arama, büyük *Barkod okut* düğmesi (telefon kamerası; QR, EAN-13/EAN-8, Code 128, Code 39), parça satırında stok ve *Azaldı* / *Bitti* rozeti, *Yeni parça*
- Parçaya dokununca tek ekranda *Stok girişi* / *Stok çıkışı*, büyük − / + ile miktar, çıkışta *Nereye gidiyor?* (*Atölye sarfı* ya da Dyna kodu / plaka ile araç veya dorse; araç satırında o an atanmış şoför), isteğe bağlı not, *Kaydet*
- Okutulan barkod kayıtlı değilse *Yeni parça olarak kaydet* (barkod dolu gelir); kayıttan sonra listede yeni stok ve *Geri al*
- Yalnızca çevrimiçi: stok sunucuda denetlenir, hareket telefonda kuyruğa alınmaz; bağlantı yoksa form korunur ve aynı `clientRequestId` ile tekrar gönderilir (çift kayıt oluşmaz)

Backend sözleşmesi: [docs/34_WORKSHOP_STOCK.md](docs/34_WORKSHOP_STOCK.md) (backend henüz yayında değil). Ekranlar sunucu `me.modules` içinde `workshopStock` gönderince açılır; barkod ZXing ile telefonda çözülür, ML Kit / Google Play Services gerekmez (`ASSUMPTIONS.md` K1–K12).

## İlk platform

- Android
- Kotlin
- Jetpack Compose
- Offline-first yaklaşım
- DynamicONE REST API
- Azure tabanlı backend ile entegrasyon

## En önemli ürün ilkesi

Şoför uygulamayı yönetmez; uygulama şoföre sıradaki doğru işlemi gösterir.

Ana ekranda mümkün olduğunca:
1. Güncel durum
2. Aktif sefer
3. Tek ana aksiyon
4. Kritik uyarı
5. En fazla 4–6 büyük menü

görünmelidir.

## Repo kullanımı

İlk olarak `PROMPT_START_HERE.md` dosyasını Claude Code'a verin.

Claude Code projeyi oluştururken `CLAUDE.md` kurallarına ve `docs/` altındaki ürün sözleşmesine uymalıdır.

## Dosyalar

- `CLAUDE.md` — AI geliştirme kuralları
- `PROMPT_START_HERE.md` — ilk geliştirme promptu
- `docs/00_PRODUCT_VISION.md` — ürün vizyonu
- `docs/01_DRIVER_JOURNEY.md` — şoför akışları
- `docs/02_SCREEN_SPEC.md` — ekran spesifikasyonları
- `docs/03_STATE_MACHINE.md` — sefer durum makinesi
- `docs/04_OFFLINE_SYNC.md` — offline/senkronizasyon kuralları
- `docs/05_SECURITY.md` — güvenlik
- `docs/06_BACKEND_INTEGRATION.md` — DynamicONE entegrasyonu
- `docs/07_IMPLEMENTATION_PLAN.md` — fazlar
- `docs/08_ACCEPTANCE_TESTS.md` — kabul kriterleri
- `docs/09_DESIGN_SYSTEM.md` — mobil tasarım sistemi
- `docs/10_GIT_WORKFLOW.md` — Git çalışma biçimi
- `backend/openapi.yaml` — başlangıç API sözleşmesi
- `mockups/driver-app.html` — tarayıcıda açılabilen interaktif mockup

## Önerilen geliştirme sırası

### Faz 1 — Temel uygulama
Login → Ana ekran → Mesai → Sefer listesi → Sefer detayı → Sefer kabul → Sefer aksiyonları.

### Faz 2 — Evraklar
Kamera, belge/fotoğraf, yükleme kuyruğu, fotoğraf doğrulama, CMR/EIR/A1.

### Faz 3 — Offline
Room/local DB, pending action queue, WorkManager sync, retry, bağlantı göstergesi.

### Faz 4 — Bildirim ve operasyon
Push notification, planlamacı mesajları, gecikme/sorun bildirimi, kritik uyarılar.

### Faz 5 — Ücretler ve personel
Kazanç/ücret görünümü, şoför belgeleri, geçerlilik tarihleri, profil.

### Faz 6 — İleri seviye
NFC mesai, Webfleet doğrulama, GPS/ETA, rota sapması, QR/barcode, otomatik belge sınıflandırma.

---

## Geliştirme ortamı ve build

### Gereksinimler

- Android Studio 2026.1 veya üzeri (stable)
- Android SDK Platform 37 (Android 17); build-tools 36.0.0 (AGP varsayılanı)
- JDK: elle kurulum gerekmez. Gradle daemon ve testler **JDK 21** ile çalışır (`gradle/gradle-daemon-jvm.properties`); makinede yoksa Gradle indirir. Bytecode hedefi **Java 17**.
- Sistem PATH'indeki Java sürümü build'i etkilemez; wrapper çağrılırken `JAVA_HOME` en az JDK 17 olmalıdır (ör. Android Studio JBR).

| Bileşen | Sürüm |
|---|---|
| Gradle (wrapper) | 9.7.1 |
| Android Gradle Plugin | 9.4.0 (built-in Kotlin) |
| Kotlin | 2.3.21 |
| Compose BOM | 2026.09.00 |
| minSdk / targetSdk / compileSdk | 23 / 37 / 37 (Android 6: TomTom PRO 8275 tablets, docs/29 §18) |

Tüm sürümler `gradle/libs.versions.toml` içindedir; yalnızca stable sürümler kullanılır.

### İlk kurulum

1. Repository'yi Android Studio ile açın; Gradle sync'i bekleyin.
2. SDK yolu için `local.properties` oluşturun (Git'e eklenmez):

   ```properties
   sdk.dir=C\:/Users/<kullanici>/AppData/Local/Android/Sdk
   ```

### Komutlar

```bash
./gradlew assembleDebug        # debug APK: app/build/outputs/apk/debug/
./gradlew testDebugUnitTest    # unit + Robolectric Compose UI + MockWebServer API testleri
./gradlew lintDebug            # Android lint (hata varsa build kırılır)
```

Windows'ta `gradlew.bat` kullanın. CI (`.github/workflows/android-ci.yml`) aynı üç komutu JDK 21 ile çalıştırır.

### API ortamları

| Build | Backend | Adres |
|---|---|---|
| Debug | development | `driver.devApiBaseUrl` (varsayılan `https://localhost:7167/api/driver/v1/`) |
| Release | production | `driver.prodApiBaseUrl` (varsayılan `https://dynamicone.ai/api/driver/v1/`) |

Build ayarları (`gradle.properties`, `~/.gradle/gradle.properties` veya `-P`):

| Property | Varsayılan | Açıklama |
|---|---|---|
| `driver.devApiBaseUrl` | `https://localhost:7167/api/driver/v1/` | Debug build'in API adresi. Yalnızca HTTPS ve `/api/driver/v1/` ile biten adres kabul edilir |
| `driver.prodApiBaseUrl` | `https://dynamicone.ai/api/driver/v1/` | Release build'in API adresi. Driver API uçları 15.09.2026'da üretime yayınlandı (backend TH-2026-0451) |
| `driver.demoMode` | `false` | `true` → debug build uygulama içi demo backend ile çalışır. Release build'de etkisizdir |

Uygulamada SQL bağlantısı, storage anahtarı, JWT imza anahtarı veya başka backend sırrı yoktur; yalnızca HTTPS REST API kullanılır. Kişisel değerler Git'e commit edilmez.

### Development backend ile çalıştırma

1. **Backend'de Driver API'yi açın** (varsayılan olarak kapalıdır ve her istek `404 api_disabled` döner): backend repository'sinde `./tools/Initialize-DriverApi.ps1` çalıştırın, sonra DynamicONE.Web'i Visual Studio'dan yeniden başlatın. `https://localhost:7167/api/driver/v1/health` 200 dönmelidir.
2. **Cihazdan PC'ye port yönlendirin:** `adb reverse tcp:7167 tcp:7167` (emülatör ve USB cihaz için; her `adb` yeniden başlatmasından sonra tekrarlayın).
3. **Geliştirme sertifikasını debug build'e ekleyin:** `powershell -ExecutionPolicy Bypass -File tools\Export-DevHttpsCertificate.ps1`. Script bu PC'nin ASP.NET Core geliştirme sertifikasının yalnızca açık kısmını (özel anahtar yok) `app/dev-https/res/raw/` altına yazar; dosya Git'e girmez. Dosya varsa yalnızca debug build bu sertifikaya güvenir (`app/dev-https/res/xml/network_security_config.xml` → `debug-overrides`). Telefona sertifika yüklemek gerekmez: ASP.NET geliştirme sertifikası CA olmadığı için Android ayarlarından CA olarak yüklenemez. Release build yalnızca sistem CA'larına güvenir; global SSL bypass yoktur.
4. **Kurun ve açın:** `gradlew.bat installDebug`.
5. **Giriş:** Identity kullanıcı adı (ör. `ad.soyad`, personel no değil) ve şifre. Hesabın `driver_access` yetkisi olmalı ve aktif bir sürücüye bağlı olmalıdır; MFA açık hesaplarda 6 haneli kod istenir.

### Push bildirimleri (Firebase)

- Firebase projesi `dynamicone-driver`, Android uygulaması `com.dynamictransport.dynamicone` (applicationId 17.09.2026'da `com.dynamictransport.driver`'dan değişti: aynı Firebase projesine bu paket adıyla Android uygulaması eklenmeli). Konsoldan indirilen `google-services.json` dosyasını `app/google-services.json` olarak koyun; dosya Git'e girmez. Dosya yoksa veya bu paket adını içermiyorsa uygulama push olmadan derlenir ve çalışır (`BuildConfig.PUSH_CONFIGURED = false`).
- FCM kaydı yalnızca gerçek backend'e giriş yapıldıktan sonra başlar; demo modunda push yoktur. Android 13+ cihazlarda girişten sonra bildirim izni istenir.
- Cihaz kaydı (`POST`/`DELETE me/devices`) ve FCM mesaj push'u backend'de yayında (TH-2026-0444). Uygulama girişten sonra cihazı kaydeder, çıkıştan önce kaydı siler. Üretimde gönderimin etkinleştirilmesi backend'de ayrı adımdır. Ayrıntı: [docs/13_PUSH_NOTIFICATIONS.md](docs/13_PUSH_NOTIFICATIONS.md). Firebase service account anahtarı yalnızca backend'in gizli ayarlarına konur, bu repoya girmez.
- Planlamacının şoförü tablet ve telefondan sesli uyandırması (docs/25): `driver.wakeup` push'u alarm sesiyle tam ekran çalar, *UYANDIM* cevabı `wake-up-call-sync` kuyruğuyla gider. Sözleşme önerisi ve Codex görevi [docs/25_DRIVER_WAKE_UP_CALL.md](docs/25_DRIVER_WAKE_UP_CALL.md); backend'de henüz yok, uygulama tarafı JVM testleriyle doğrulandı (ASSUMPTIONS U1–U9).
- Export yüklemesinde mühür numarası ve mühür fotoğrafı (docs/27): sunucu `ConfirmLoading`/`RecordSealNumber` sununca sefer detayı yükleme onayı ve konteyner başına mühür kartı gösterir; bu durakta *Durağı tamamla* yoktur, kapatma planlamacıdadır (ASSUMPTIONS S1–S12). Sözleşme: [docs/27_EXPORT_LOADING_SEAL.md](docs/27_EXPORT_LOADING_SEAL.md).

### Cihaz yönetimi (MDM) ve test telefonunu device owner yapma

Şirket telefonları DynamicONE'dan yönetilir ([docs/29_DEVICE_MANAGEMENT.md](docs/29_DEVICE_MANAGEMENT.md), ASSUMPTIONS C1–C16).
`app.deviceManagement=false` özelliği derlemeden çıkarır; demo modunda her zaman kapalıdır.

**Kablosuz kurulum (0.11.0, QR):** sıfırlanmış telefonun ilk ekranına 6 kez dokunun ve DynamicONE'daki *QR ile kur* sayfasının
kodunu okutun. Telefon uygulamayı kendisi indirir, device owner olur ve kod yazmadan ofise kaydolur; elle yalnızca uzaktan dokunma
servisi açılır (Ayarlar → Erişilebilirlik → DynamicONE uzaktan yardım). Ayrıntı: docs/29 §12. APK `gradlew.bat assembleDebug` ile
üretilmiş olmalı (Android Studio'nun Run düğmesiyle kurulan derleme test-only'dir, kurulum reddeder).

**Kurulum sonrası hazırlık (0.12.0, öneri — backend henüz göndermiyor):** ofisin yüklediği diğer uygulamalar (WhatsApp vb.)
`app.install` komutuyla sessizce kurulur, izinli listede olmayanlar `apps.removeUnlisted` ile kaldırılır. Google hesabının
şifresi ve WhatsApp numara doğrulaması elle yapılır: Cihaz yönetimi ekranındaki *Telefon kurulumu* kartı adımı gösterir ve
ekranı açar. Ayrıntı: docs/29 §13.

Kabloyla, test telefonunu device owner yapmak (bir kez, USB hata ayıklama açıkken):

1. Telefonda **hiç hesap olmamalı** (Ayarlar → Hesaplar: Google dahil hepsini kaldırın) ve başka device owner / iş profili
   bulunmamalı; Intune kaldırılmış olmalı. Aksi halde `dpm` "already several accounts on the device" hatası verir.
2. Uygulamayı kurun: `gradlew.bat installDebug` (veya imzalı release APK'sı `adb install`).
3. `adb shell dpm set-device-owner com.dynamictransport.dynamicone/.core.mdm.DeviceOwnerReceiver`
   → `Success: Device owner set to package …` görmelisiniz.
4. **Zorunlu adım (0.21.0):** uzaktan yardım varsayılan açık gelsin ve şoför kapatamasın diye
   `adb shell pm grant com.dynamictransport.dynamicone android.permission.WRITE_SECURE_SETTINGS`
   Bu izinle uygulama hizmeti cihaz bağlanınca kendisi açar ve Ayarlar'dan kapatılırsa anında geri açar. İzin yalnızca
   adb ile verilebilir (cihaz sahibi olmak yetmez) ve geliştirici modu engeli (docs/29 §16) gelmeden, yani cihaz ofise
   bağlanmadan önce verilmelidir. İzni olmayan cihazda (QR kurulumu, sahadaki telefonlar) uygulama, hizmet açılana kadar
   şoföre tam ekran "Uzaktan yardımı aç" adımını gösterir. Ayrıntı: docs/29 §4.3.
5. Uygulamada giriş ekranı → **Cihaz yönetimi** (veya Profil → Hesap → Cihaz yönetimi): ofisin verdiği 8 karakterlik kodu
   girin, **BAĞLA**. Ekranda "Ofise bağlı", "Tam yönetim: Açık" ve son bağlantı saati görünür.

Geri almak: önce ofis cihazı DynamicONE'da emekliye ayırır (uygulama kısıtları ve kaldırma engelini kendisi kaldırır).
Device owner rolünün kendisi `adb shell dpm remove-active-admin …` ile yalnızca `android:testOnly` build'lerde kaldırılabilir;
normal build'de rolü kaldırmanın yolu fabrika ayarıdır. Device owner iken ofisin *fabrika ayarına dön* komutu telefonu gerçekten
siler: yalnızca test cihazında deneyin.

### Demo modu (backend olmadan)

`gradlew.bat installDebug -Pdriver.demoMode=true` ile uygulama içi **fake backend** kullanılır; ekranlarda **DEMO** rozeti görünür. Demo, gerçek API hatalarında asla devreye girmez ve release build'de kullanılamaz.

- Giriş: herhangi bir kullanıcı adı, şifre `demo`
- Hazır veri: 1 yeni atanmış sefer, 1 kabul edilmiş yarınki sefer, 2 tamamlanmış sefer
- Profil → Demo ayarları: **İnternet yokmuş gibi davran** (offline akışı denemek için), **Demo verilerini sıfırla**
- Fake backend offline kuyruk, state machine, illegal geçişte 409 ve `clientActionId` idempotency kurallarını uygular

### Mimari özeti

```
UI (Compose) → ViewModel → UseCase (gerektiğinde) → Repository (domain arayüzü)
   gerçek API : Real*Repository → Retrofit DriverApi → DynamicONE Driver API v1 (bearer, tek refresh, problem+json)
   demo       : OfflineFirst*Repository → Room + PendingAction kuyruğu → WorkManager → FakeDriverBackend
```

- `core/common/BackendMode` — debug/release ve `driver.demoMode`'a göre gerçek/demo seçimi; DI (`RepositoryModule`) tek yerde seçer.
- `core/network` — OpenAPI DTO'ları, `DriverHttpClients` (header, bearer, serileştirilmiş refresh, otomatik tekrar yok), problem+json eşlemesi.
- `data/real` — gerçek API repository'leri, sefer adımı eşlemesi (`DriverApiMapping`), upload hazırlığı, `ApiActivityTracker` (Retry-After, çevrimiçi durumu, son senkronizasyon).
- `domain/statemachine/TripStateMachine` — tek merkezî geçiş tablosu; `NextActionResolver` ana aksiyonu sunucunun izin verdiği adımlar ∩ local kurallardan üretir.
- `data/sync/SyncEngine` — demo modunda FIFO gönderim, idempotent tekrar, 409 → görünür hata.
- `feature/*` — ekran başına ViewModel + stateless Compose ekranı.
- `data/real/RealTripExecutionRepository` + `PendingCommandStore` — sunucu planındaki işlemler; `commandId` gönderimden önce Room `pending_commands` tablosuna yazılır, sonucu belirsiz komut aynı id ve payload ile tekrar gönderilir.
- `data/real/RealDocumentRepository`, `RealPersonnelRepositories`, `RealMessageRepository` — evrak slotları, ücret ve imzalı evrak, mesajlar.
- `app/navigation/AppShell` — hesabın modüllerinden alt menü (en fazla 5 öğe) ve ilk ekran; `data/real/AccountRemote` girişi Driver API veya Mobile API (`app.mobileApi`) üzerinden yapar.
- `data/real/RealAttendanceRepository` + `core/nfc` — NFC etiketi okuma (reader mode), `attendance_punches` tablosu, `AttendanceSyncWorker` ile idempotent otomatik gönderim; kural: `domain/rules/AttendanceRules`.
- `data/real/RealHrDocumentRepository` + `core/pdf` — personel evrakları: `hr_signatures` (bekleyen imzalar) ve `hr_document_cache` tabloları, SHA-256 ile doğrulanan PDF deposu (`HrDocumentFileStore`), `HrDocumentSyncWorker`, uygulama içi PDF (`PdfRenderer`); kural: `domain/rules/HrDocumentRules`.
- Kararlar ve API boşlukları: `ASSUMPTIONS.md` (R1–R15, O1–O16, M1–M12, D1–D15), `docs/12_API_CONTRACT_GAPS.md`, `docs/15_MOBILE_APP_API.md`, `docs/17_HR_DOCUMENT_SIGNING.md`.

### Logo ve uygulama ikonu

Kaynak: `branding/dynamicone-mark.png` (şeffaf DynamicONE işareti, 572×384). Uygulama ikonu (uyarlanabilir ön katman ve Android 13 tek renkli katmanı), açılış ekranı ikonu ve giriş ekranındaki logo bu dosyadan üretilir; logo değişince dosyayı değiştirip şunu çalıştırın:

```powershell
powershell -ExecutionPolicy Bypass -File tools\Generate-AppIcons.ps1
```

### Sorun giderme

- `java.io.IOException: Unable to establish loopback connection`: JDK 16+ Windows'ta NIO pipe için geçici dizinde AF_UNIX soket açar. Geçici dizine erişim kısıtlıysa kısa ve yazılabilir bir dizin verin: `set JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:\Temp` (dizin mevcut olmalı).
