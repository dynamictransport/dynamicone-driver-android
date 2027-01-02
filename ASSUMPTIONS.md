# Assumptions

Bu başlangıç paketinde açıkça varsayılan konular:

1. İlk platform Android.
2. Giriş kullanıcı adı + şifre.
3. DynamicONE backend REST/JSON API sağlayacak.
4. Mobil uygulama SQL'e doğrudan bağlanmayacak.
5. Sefer state machine backend ile ortak sözleşme olacak.
6. Başlangıç dilleri EN/PL/TR; gerekirse genişletilecek. 30.09.2026: RU eklendi.
7. Ücretler backend tarafından hesaplanacak, mobil sadece gösterecek.
8. Background GPS ilk sprintte zorunlu değil.
9. NFC/Webfleet ilk sprintte zorunlu değil; mimari sonradan eklenebilir.
10. Fotoğraf ve evraklar private storage'a yüklenecek.

Business tarafından kesinleşmesi gerekenler:
- Sefer reddetme şoföre açık mı?
- Hangi belgeler seferi bitirmek için zorunlu?
- Container/seal fotoğrafı hangi adımda zorunlu?
- Ücret detayında şoföre hangi alanlar gösterilecek?
- Mesai başlangıcında araç/trailer seçimi şoför mü yapacak?
- GPS/background tracking kapsamı ne olacak?

## Sprint 1 kararları (ürün sahibi onayı, 2026-09-12)

1. **Offline ilerleme (demo modu):** Geçerli işlem önce local kaydedilir, UI bir sonraki duruma ilerler ve açıkça *Gönderilmeyi bekliyor* gösterilir. Her işlem `clientActionId` taşır; internet gelince sunucuyla uzlaştırılır. Sunucu reddederse işlem silinmez; *Gönderilemedi* olarak görünür ve sunucu durumu geçerli olur. Gerçek Driver API'de idempotency anahtarı olmadığı için bu kuyruk kullanılmaz (bkz. R8).
2. **Sefer reddetme:** `REJECT_TRIP` yalnızca backend `nextAllowedActions` içinde gönderirse gösterilir. Preset sebep zorunlu (`VEHICLE_PROBLEM`, `LEGAL_DRIVING_TIME`, `HEALTH`, `WRONG_ASSIGNMENT`, `OTHER`).
3. **minSdk 26**, compileSdk/targetSdk 37 (makinede kurulu stable Android 17 SDK, AGP 9.4 üst sınırı). *27.12.2026: minSdk 23 oldu, bkz. "Android 6 araç tabletleri".*
4. **Sorun Bildir Sprint 1'de:** 9 kategori, kategori zorunlu, not opsiyonel. Fotoğraf eki sonraki sprintte.

## Sprint 1 varsayımları (güvenli/default davranış)

Aşağıdakiler dokümanlarda net olmadığı için seçilen varsayılan davranışlardır; business onayıyla değişebilir.

### Sefer ve mesai
- **A1 — Red açıklaması:** `OTHER` seçilirse kısa açıklama **zorunlu** kabul edildi (en fazla 200 karakter). Diğer sebeplerde not opsiyonel.
- **A2 — Reddedilen sefer:** Kontratta `REJECTED` durumu yok. Red local olarak seferi `CANCELLED` (şoförün işinden çıktı) gösterir; sunucu cevabı geldiğinde sunucu durumu geçerlidir.
- **A3 — Seferi başlatmak için aktif mesai gerekir** (backend mesai takibi sağlıyorsa). Sefer kabulü mesaiden bağımsızdır (PROMPT_START_HERE sırası: Kabul → Mesaiyi Başlat → Seferi Başlat). Fake backend de aynı kuralı 409 ile uygular. Mesai endpoint'i olmayan gerçek API'de bu kapı uygulanmaz (bkz. R11).
- **A4 — Ana ekran öncelik sırası (tek baskın aksiyon):** devam eden seferin sıradaki adımı → yeni atanan sefer (*Seferi gör ve kabul et*) → *Mesaiyi başlat* → kabul edilmiş seferi başlat → *Mesaiyi bitir*. Devam eden sefer varken yeni atama sadece uyarı olarak görünür.
- **A5 — Kabul ekranı:** Kabul, yanlış dokunmayı önlemek için ana ekrandan değil sefer detayında yapılır (ana ekran *Seferi gör ve kabul et* ile detaya götürür).
- **A6 — Mesai bitirme:** Devam eden sefer varken mesai bitirilemez (01_DRIVER_JOURNEY G). Bekleyen senkronizasyon mesai bitirmeyi engellemez, açıkça gösterilir.
- **A7 — Mola:** Sadece devam eden sefer durumlarında (`STARTED` … `DELIVERY_COMPLETED`) açılabilir. Molada yalnızca *Molayı bitir* mümkündür; mola sefer durumunu değiştirmez.
- **A8 — Kritik onay:** *Teslimat tamamlandı*, *Seferi bitir*, *Mesaiyi bitir* ve *Seferi reddet* modal yerine ~0,9 sn **basılı tutarak** onaylanır. Diğer adımlar tek dokunuştur; çift dokunma hem ViewModel hem state machine seviyesinde engellenir.
- **A9 — Backend aksiyon koruması:** Sunucunun `nextAllowedActions` listesi local state machine ile kesiştirilir. Bilinmeyen (gelecekteki) aksiyon/durumlar gösterilmez ve uygulamayı çökertmez. Local bekleyen işlem seferi sunucu durumunun ötesine taşıdıysa local kurallar geçerlidir.
- **A10 — Backend adımı engellerse** (ör. zorunlu evrak eksik) buton kilitli gösterilir ve “planlamacınızla görüşün” mesajı verilir.
- **A11 — Seferler sekmeleri:** Aktif = `STARTED`…`DELIVERY_COMPLETED`; Yaklaşan = `ASSIGNED`, `ACCEPTED` (ve bilinmeyen durumlar); Tamamlanan = `FINISHED`, `CANCELLED`.
- **A12 — Mesai özeti “sefer sayısı”:** API'de özet olmadığı için bu cihazda mesai başlangıcından sonra bitirilen seferlerden hesaplanır.

### Evrak
- **A13 — Evrak durumları:** local kayıt → *Gönderilmeyi bekliyor*; gönderim hatası → *Gönderilemedi — tekrar çek*; sunucu `PENDING`/`UPLOADED` → *Yüklendi*; `VERIFIED` → *Onaylandı*; `REJECTED` → *Hatalı — tekrar çek*.
- **A14 — Zorunlu evrak kuralı tanımlı değil:** 7 belge tipi listelenir, sayaç bilgi amaçlıdır; seferi bitirmeyi client engellemez (backend engelleyebilir, bkz. A10).
- **A15 — Evraklar** yalnızca kabul edilmiş veya devam eden sefere eklenir. Alt menüdeki *Evraklar* devam eden (yoksa kabul edilmiş) seferi açar.
- **A16 — Metadata:** tip, sefer, çekim zamanı, `clientActionId`; konteyner/mühür fotoğraflarında seferin konteyner/mühür numarası otomatik eklenir. GPS Sprint 1'de toplanmaz.
- **A17 — Upload:** Demo modunda upload kuyrukta bekler ve fake backend'e gönderilir. Gerçek API modunda dosya hemen multipart olarak gönderilir ve başarı yalnızca sunucu onayıyla gösterilir (bkz. R10).
- **A18 — Düşük depolama:** 50 MB altında boş alan varsa fotoğraf çekme/ekleme engellenir ve şoföre söylenir.

### Oturum ve güvenlik
- **A19 — Token saklama:** Access ve refresh token birlikte tek bir değer olarak Android Keystore AES-GCM anahtarıyla şifrelenip DataStore'da tutulur; rotasyonda ikisi atomik olarak değişir. Plain SharedPreferences kullanılmaz, token loglanmaz. Şifre asla saklanmaz; son kullanıcı adı hatırlanır.
- **A20 — Offline açılış:** Token varsa oturum geçerli sayılır (şoför internetsiz de uygulamayı açabilir); ilk istek 401 alırsa token yenilenir.
- **A21 — Çıkış / oturum düşmesi bekleyen işlemleri silmez.** Kuyruk şoför kimliğine bağlıdır ve yalnızca aynı şoför tekrar giriş yapınca gönderilir. Aynı cihazda başka bir şoför giriş yaparsa önceki şoförün sunucu önbelleği (seferler, mesai, profil, ücret, gönderilmiş evrak) temizlenir; bekleyen işlemler ve gönderilmemiş evraklar korunur.
- **A22 — Yedekleme kapalı:** Keystore anahtarı başka cihaza taşınamadığından `allowBackup=false`.

### Senkronizasyon
- **A23 — WorkManager (demo):** tek (unique) iş, ağ kısıtı, 15 sn'den başlayan exponential backoff; uygulama açılışında, yeni işlemde, bağlantı geri geldiğinde ve manuel *Tekrar dene* ile tetiklenir.
- **A24 — Sıra (demo):** Aynı sefere ait işlemler oluşturulma sırasıyla gönderilir. Kalıcı hata (409/4xx) sonraki işlemleri *önceki işlem gönderilemedi* olarak işaretler; hiçbir kayıt silinmez, şoför *Anladım* ile uyarıyı kapatabilir (kayıt denetim için saklanır).
- **A25 — Uygulama kapanırken gönderilmekte olan işlemler (demo)** açılışta tekrar gönderilir; fake backend'in `clientActionId` idempotency'sine güvenilir. Gerçek API'de bu yapılmaz (bkz. R8).

### Ücret, zaman, dil, demo
- **A26 — Ücretler:** O8 ile değişti; demo modunda ücret gösterilmez (O10).
- **A27 — Zaman:** Tüm zamanlar UTC saklanır, cihaz saat diliminde 24 saat biçimiyle gösterilir. İş zaman damgaları sunucudan gelir; cihaz saati iş kaydı olarak kullanılmaz.
- **A28 — Dil:** Uygulama içi dil seçimi (EN/PL/TR/RU/telefon dili) Android per-app language ile yapılır. Rusça 30.09.2026'da eklendi; sunucudan gelen metinler (kontrol listesi başlıkları, push metinleri) Rusça yoksa İngilizce gösterilir. Yeni dil: `values-xx` dosyaları, `AppLanguage`, `locales_config.xml`, yerleşik kontrol listesi; `LocalizationTest` eksik çeviriyi yakalar.
- **A29 — Demo modu:** Yalnızca debug build'de ve açıkça seçildiğinde çalışır (`-Pdriver.demoMode=true`); varsayılan gerçek API'dir ve release build'de demo mümkün değildir. Gerçek API hata verdiğinde asla demo veriye düşülmez. Uygulama içi fake backend aynı state machine, 409 ve idempotency kurallarını uygular; durumu cihazda dosyada saklanır. Ekranlarda **DEMO** rozeti, girişte demo şifresi (`demo`) ve ücret ekranında “Demo verisi” uyarısı gösterilir. Profil → Demo ayarları: internet yok simülasyonu, veri sıfırlama.
- **A30 — Kontratta olmayan alanlar gösterilmez:** planlamacı telefonu (*Planlamacıyı ara*), şirket bilgisi, şoför telefonu, personel belge geçerlilikleri, ETA/km. Bkz. `docs/12_API_CONTRACT_GAPS.md`.

### Build
- **A31 — Java:** Bytecode hedefi Java 17. Gradle daemon ve testler JDK 21 ile çalışır (Robolectric SDK 37 gereksinimi); JDK 21 `gradle/gradle-daemon-jvm.properties` ile yerelde ve CI'da aynı sürüm olarak sağlanır.

## Gerçek DynamicONE Driver API entegrasyonu (2026-09-13)

Kaynak: backend OpenAPI `driver-v1` (`/api/driver/v1`). Backend kodu değiştirilmedi; aşağıdakiler sözleşmeye uyum için seçilen client davranışlarıdır.

- **R1 — Ortamlar:** Debug → development (`driver.devApiBaseUrl`, varsayılan `https://localhost:7167/api/driver/v1/`, emülatör/cihazdan `adb reverse tcp:7167 tcp:7167`). Release → `https://dynamicone.ai/api/driver/v1/`. URL'ler yalnızca `app/build.gradle.kts` içinde; HTTPS dışı adres build'i durdurur. Debug build, `tools/Export-DevHttpsCertificate.ps1` ile dışa aktarılan bu PC'nin ASP.NET geliştirme sertifikasına (yalnızca açık kısmı, Git'e girmez) ve kullanıcı CA'larına güvenir (`debug-overrides`); geliştirme sertifikası CA olmadığı için fiziksel cihazlara CA olarak yüklenemez. Release yalnızca sistem CA'larına güvenir, trust-all yoktur.
- **R2 — Oturum:** Giriş `userName` (Identity kullanıcı adı, ör. `ad.soyad`; personel no değil) + şifre (+ istenirse 6 haneli doğrulama kodu). Yetkilendirme yalnızca `Authorization: Bearer`; cookie yok. 401'de tek bir serileştirilmiş refresh yapılır, bekleyen istekler yeni token'la tekrar denenir. Refresh reddedilirse oturum temizlenir ve giriş ekranı açılır; sonsuz deneme yoktur. Refresh sonucu belirsizse (bağlantı koptu) tekrar denenmez. Çıkışta önce `auth/logout` çağrılır, sonra local token silinir; sunucuya ulaşılamazsa local oturum yine kapanır ve refresh token sunucuda süresi dolana kadar geçerli kalır.
- **R3 — Şifre değişikliği:** `mustChangePassword` veya `403 password_change_required` → *Şifre değiştir* ekranı. Başarılı değişiklikte backend tüm oturumları kapattığı için token'lar silinir ve yeniden giriş istenir. Şifre kuralları sunucuda uygulanır; client yalnızca boş alan ve tekrar eşleşmesini kontrol eder.
- **R4 — MFA:** Yalnızca `two_factor_required` gelince 6 haneli kod alanı gösterilir. Enrollment, recovery veya bypass yoktur.
- **R5 — Sefer adımları (yalnızca `workflow=LegacyStatuses`; diğer seferler için O3):** Atama `Confirmed` → *Yeni* (yalnızca Kabul). `Active` atamada adım, sunucudaki status geçmişinin sıradaki elemanıdır: Departed → ArrivedAtLoading → LoadingCompleted → ArrivedAtDelivery → DeliveryCompleted. Backend'de “teslimata yola çıktım” ve “seferi bitir” adımları yoktur: LoadingCompleted sonrası doğrudan *Teslimata varış* sunulur; sefer, backend kuralına göre (DeliveryCompleted + duraklar + CMR) kendiliğinden tamamlanır. Status adları büyük/küçük harfe duyarlı metin olarak gönderilir, sayı değil.
- **R6 — Mola:** `Resting` tek seferlik bir bildirimdir; backend'de mola bitişi olmadığından *Molayı bitir* gösterilmez ve sefer durumu değişmez.
- **R7 — Reddetme:** Driver API'de red endpoint'i yok; gerçek modda *Reddet* gösterilmez.
- **R8 — Offline davranış (kabul, legacy status ve evrak yükleme; trip işlemleri ve mesajlar için O5):** Bu uçlarda idempotency anahtarı olmadığından gerçek modda offline kuyruk yoktur. Kabul, status ve upload yalnızca online yapılır ve sunucu onayı gelmeden başarı gösterilmez. Sonucu belirsiz ağ hatasında ve 409'da işlem tekrar gönderilmez; sefer durumu yeniden okunur ve şoföre gösterilir. OkHttp'nin bağlantı hatasında otomatik tekrar denemesi kapalıdır. Okumalar (liste, detay, evrak) bağlantı gelince veya *Tekrar dene* ile yeniden yapılabilir.
- **R9 — Sorun Bildir:** Trip action seferinde sunucunun `Problem` seçeneğiyle (O3), legacy seferde `ProblemReported` status'u olarak yazılır. Backend not istediği için not `[KATEGORİ] açıklama` biçiminde gönderilir (en fazla 1000 karakter). Sefer yoksa gönderilmez.
- **R10 — Evrak:** Yükleme sunucunun slot listesine göre yapılır (O7); tip bazlı eski yükleme ucu kullanılmaz. Dosyalar içerik imzasına göre PDF/JPEG/PNG olmalı ve en fazla 10 MB'tır. Kamera/galeri fotoğrafları yön uygulanarak JPEG'e yeniden kodlanır (tüm EXIF silinir, en uzun kenar ≤ 4096 px). Belge içeriği yalnızca `content` endpoint'inden okunur, geçici olarak uygulama cache'ine yazılır ve FileProvider ile salt-okunur açılır; storage URL'si veya anahtarı cihazda yoktur. Gönderim denemesinden sonra çekilen fotoğraf cihazdan silinir.
- **R11 — Mesai:** Driver API'de mesai endpoint'i yoktur (ücret bilgisi için O8). Butonlar devre dışıdır ve “Bu özellik henüz sunucuya bağlanmadı.” mesajı gösterilir; sahte başarı veya uydurma endpoint yoktur.
- **R12 — Bağlantı göstergesi:** *Çevrimiçi* = cihazda doğrulanmış internet + son API çağrısının sunucuya ulaşması. *Son senkronizasyon* = son başarılı API okumasının zamanı.
- **R13 — Sefer listesi:** O2 ile değişti; açık seferlerin (en fazla 5) detayı, planı ve durakları arka planda okunur.
- **R14 — Profil:** İsim `me.displayName`'den gelir ve offline açılış için saklanır. Personel no Driver API'de yoktur ve gösterilmez. `driverId` olmayan hesap giriş yapamaz (sürücü eşleşmesi gerekir).
- **R15 — Rate limit:** 429'da `Retry-After` süresi dolana kadar yeni istek gönderilmez ve şoföre bekleme mesajı gösterilir.

## Belge tarayıcı (2026-09-13)

Ürün sahibi kararı: evrak fotoğrafları tarayıcı kalitesine yakın olmalı; şoför fotoğraf çekerken çerçeve çıkar ve fotoğraf düzgün olana kadar kabul edilmez. Uygulama içi tarayıcı (CameraX) seçildi; galeriden seçilen fotoğraf da aynı kontrolden geçer.

- **S1 — Akış:** *FOTOĞRAF ÇEK* uygulama içi tarayıcıyı açar; harici kamera uygulaması kullanılmaz. Canlı görüntüde belgenin köşeleri çizilir ve tek bir yönlendirme (ikon + metin) gösterilir. Kontrollerin hepsi geçmeden *FOTOĞRAFI ÇEK* pasiftir; belge ~0,7 sn sabit kalınca fotoğraf otomatik çekilir.
- **S2 — Kontroller (gösterim sırasıyla):** belge bulunamadı → kenarı kesik → çok uzak (kareyi %40'tan az dolduruyor) → eğik (köşe açısı 90°±20° dışında) → karanlık (kâğıdın ortalama parlaklığı < 85/255) → parlama (kâğıdın %4'ünden fazlası patlamış) → bulanık → düşük çözünürlük. Eşikler `ScanThresholds` içinde tek yerdedir; gerçek CMR'ler ve şoför telefonlarıyla sahada ayarlanmalıdır.
- **S3 — Tarayıcı işlemi:** Çekilen fotoğrafta belge tam çözünürlükte yeniden bulunur, perspektifi düzeltilir ve kırpılır; gölge ve ışık farkı giderilir (kâğıt beyazlaşır, mühür/imza/renkli baskı renkli kalır). Sonuç JPEG'dir, uzun kenarı en fazla 4096 px.
- **S4 — Son kontrol:** Kısa kenar ≥ 1400 px ve uzun kenar ≥ 2000 px (A4 için ~170 dpi); netlik ve ışık yeniden ölçülür. Geçmeyen fotoğrafta *KULLAN* yoktur; sebepler ve yalnızca *TEKRAR ÇEK* gösterilir. Geçen fotoğraf büyük önizlemeyle gösterilir ve şoför *BU FOTOĞRAFI KULLAN* ile onaylar; yükleme ancak bundan sonra başlar.
- **S5 — Galeri:** Galeriden seçilen fotoğraf aynı işlemden ve son kontrolden geçer (canlı çerçeve olmadan). Geçmezse kabul edilmez; şoför kamerayla tekrar çeker.
- **S6 — Konteyner ve mühür fotoğrafı:** Kâğıt olmadığı için çerçeve/kırpma ve otomatik çekim yoktur; netlik, karanlık ve çözünürlük (uzun kenar ≥ 1600 px) kontrol edilir. Parlama bu fotoğraflarda engel değildir. *Diğer* tipi kâğıt belge sayılır.
- **S7 — Belge tespiti:** Belge, üzerinde durduğu zeminden açık renkli olmalıdır; beyaz masa gibi açık zeminde belge bulunamaz ve şoföre “koyu bir zemin üzerine koyun” denir. OpenCV/ML Kit veya Google Play Services gerekmez; tamamen internetsiz çalışır.
- **S8 — Dosyalar:** İşlenmemiş fotoğraf yüklenmez ve kontrolden hemen sonra silinir. *TEKRAR ÇEK* veya tarayıcıdan çıkış çekilen fotoğrafı siler. Evrak fotoğrafları artık başka bir uygulamayla paylaşılmaz (FileProvider'daki `document_media` yolu kaldırıldı).
- **S10 — Çerçeve engel değil, yönlendirme (2026-12-15):** Şoförlerin gönderdiği gerçek örneklerde (CMR'nin üstüne konmuş HHLA fişi ve interchange, gri masada yakıt fişi, el gölgesi düşmüş CMR) beş fotoğrafın beşinde kâğıt bulunamadı ya da kesik/eğik sanıldı ve *FOTOĞRAFI ÇEK* hiç açılmadı; aynı fotoğraflar ışık ve netlik kontrolünü geçiyordu. Bu yüzden S1, S2, S4 ve S7 şöyle değişti: belge bulunamadı / kesik / uzak / eğik yalnızca yönlendirme metnidir (`ScanIssue.blocksPhoto = false`), düğmeyi ve *KULLAN*'ı kapatmaz; karanlık, parlama, bulanık ve düşük çözünürlük engellemeye devam eder. Otomatik çekim yalnızca bütün kontroller geçince yapılır. Kaydedilen fotoğrafta kâğıt temiz bulunursa kırpılıp düzeltilir; bulunamazsa ya da kesik/eğik bulunursa fotoğraf bütün olarak saklanır (yanlış kenardan kırpıp evrakın bir kısmını kaybetmemek için). Dar fişler (uzun kenar ≥ 1,8 × kısa kenar): kareyi %40 doldurması beklenmez, genişlik ya da yüksekliğin %70'ini kaplaması yeter; son kontrolde kısa kenar ≥ 540 px (80 mm fiş için ~170 dpi) aranır. Ürün sahibinin 13.09.2026 tarihli “düzgün olana kadar kabul edilmez” kararını gevşetir; ürün sahibi 15.12.2026'da onayladı.
- **S9 — Kamera izni:** Tarayıcı ilk açıldığında istenir. Reddedilirse *KAMERAYA İZİN VER*, kalıcı reddedilmişse *AYARLARI AÇ* gösterilir.

## Driver App operasyon sözleşmesi (TH-2026-0439, 2026-09-13)

Kaynak: `dynamictransport/DynamicONE` PR #83 (`codex/driver-app-workflows`, uygulama commit'i `72cd609`, kılavuz `41020ee`). Endpoint ve alanlar kılavuzun yanında `DriverOperationsApiController`, `DriverApiController`, `DriverAuthApiController`, `DriverApiContracts`, `DriverExecutionModels`, `DriverExecutionService`, `DriverMessageService` ve `DriverPersonnelService` kaynak kodundan doğrulandı. Backend değiştirilmedi.

- **O1 — Doğrulama durumu:** 13.09.2026'da bu PC'deki geliştirme sunucusunun OpenAPI dokümanında yeni uçlar yoktu (eski sürüm çalışıyor) ve `https://dynamicone.ai/api/driver/v1/health` 404 döndü. Yeni uçlar yalnızca MockWebServer ile sözleşme örneklerine karşı test edildi; gerçek sunucu ve gerçek cihaz entegrasyonu yapılmadı. Test örnekleri yalnızca `app/src/test` altındadır.
- **O2 — Sefer listesi:** Açık atamalar `includeCompleted=false` ile (en fazla 4 sayfa) okunur; tamamlanan seferler `includeCompleted=true` sayfalarından alınır, *Daha fazla sefer yükle* ile sonraki sayfa gelir. Listeden çıkan (iptal/erişilemeyen) sefer yerelde tutulmaz. Kartta sefer no, araç, başlangıç → bitiş, sıradaki durak ve durum gösterilir. `coordinateStatus=Missing`, yarım veya aralık dışı koordinat “Konum bilgisi eksik” olarak gösterilir; navigasyon yalnızca gerçek koordinatla `geo:lat,lng` bağlantısıyla açılır, adres araması veya `0,0` kullanılmaz.
- **O3 — Trip adımları:** Kabul mevcut `accept` ucuyla yapılır. Sonra `execution` okunur; `workflow=TripActions` ise yalnızca `availableActions` sunulur ve seçilen seçeneğin `code`, `stopId`, `containerId` değerleri aynen gönderilir. Bilinmeyen `code` gösterilmez. `CompleteStop` etiketleri backend'in İngilizce etiketine göre EN/TR/PL'ye çevrilir; bilinmeyen etiket sunucunun gönderdiği metinle gösterilir, dolu/boş durumu tahmin edilmez. Her seçeneğin üstünde durak sırası/aktivite/lokasyon ve konteyner numarası gösterilir (çoklu konteynerde her konteyner ayrı buton). Son açık durağın tamamlanması basılı tutarak onaylanır. `Rest` tek dokunuştur; `Problem` sorun bildirme ekranını açar ve not `[KATEGORİ] açıklama` biçiminde gönderilir. Ana ekranda bu seferler için tek buton *SEFERE DEVAM ET* sefer ekranını açar.
- **O4 — Legacy seferler:** `workflow=LegacyStatuses` ise R5–R9 status akışı ve `statuses` uçları kullanılır; trip action gönderilmez. Trip action seferlerinde legacy status gönderimi client tarafında reddedilir. Plan henüz okunmamış (`UNRESOLVED`) seferde hiçbir adım tahmin edilmez.
- **O5 — Komut deposu (trip işlemleri ve mesajlar):** Her yeni kullanıcı işlemi için UUID `commandId` üretilir ve tam payload ile Room `pending_commands` tablosuna gönderimden önce yazılır. Bağlantı koptu/5xx/geçersiz yanıt → komut “sonucu belirsiz” olarak kalır; şoför *AYNI İŞLEMİ TEKRAR GÖNDER* ile aynı id ve payload'ı gönderir ya da vazgeçip planı yeniler. Arka planda otomatik tekrar gönderim yoktur. 409 → komut silinir, plan yeniden okunur, “plan değişti” gösterilir; eski komut değiştirilerek gönderilmez. 400/404 → silinir. 401/403/429 → “gönderilmedi” olarak kalır. Sefer için bekleyen komut varken yeni işlem gönderilmez. Uygulama gönderim sırasında kapanırsa komut “sonucu belirsiz” gösterilir. Çıkış ve şifre değişikliğinde komutlar silinir (çıkış onayında uyarılır); oturum süresi dolunca aynı şoför için korunur; başka şoför giriş yaparsa önceki şoförün komutları silinir.
- **O6 — GPS:** Uygulama konum izni istemez ve konum toplamaz; `observedAtUtc`/koordinat alanları gönderilmez. Sözleşme kuralları (`LocationEvidence.takeIfValid`) ileride konum eklenirse diye modeldedir.
- **O7 — Evraklar:** Kontrol listesi `document-requirements` ucundan gelir; zorunluluk yalnızca `required` alanıdır, client kural hesaplamaz. Her kategori ayrı kartta, her slot (durak/konteyner) ayrı satırda gösterilir; `slot` anahtarı client'ta üretilmez. Durumlar: Eksik, Gerekli değil, Kontrol bekliyor, Onaylandı, Reddedildi (+ red nedeni). A1 = `Customs` (“Gümrük evrağı (A1)”). Yükleme `document-slots` ucuna multipart `slot` + `document` ile yapılır; `Container`/`Seal` slotlarına yalnızca JPEG/PNG gönderilir (client da kontrol eder), diğerlerine fotoğraf (tarayıcıdan) veya PDF dosyası seçilebilir. Kabul edilmiş, devam eden ve tamamlanmış sefere yüklenebilir; yeni atamaya yüklenemez. Yükleme sonucu belirsizse liste yeniden okunur, dosya otomatik tekrar yüklenmez. Tüm yüklenen dosyalar (eski revizyonlar dahil) ayrıca listelenir; slotun aktif dosyası `documentId` ile açılır. Tip bazlı eski `POST trips/{id}/documents` ucu client'tan kaldırıldı.
- **O8 — Ücretlerim:** `me/payroll?year&month`; ay seçici mevcut aydan ileri gitmez, 2000-01'den geri gitmez. `Unpublished` → “Bu ayın ücret bilgisi henüz yayınlanmadı”, tutar gösterilmez. Her para birimi ayrı kart; ek ödemeler ve kesintiler sunucunun koyduğu kategoride, tutarlar olduğu gibi (işaret/toplam yeniden hesaplanmaz). Ondalıklar JSON metninden `BigDecimal` olarak okunur ve basamak kaybı olmadan biçimlenir. Eksik tutar “—”. Bilinmeyen satır tipi ham adıyla gösterilir. `balanceBeforeStatutoryDeductions` altında “net maaş değildir” notu vardır; kesinleşmiş tutarlar ayrı kartta, toplama eklenmeden. Tutarlı olmayan yanıt (ör. `Published` ama `payroll=null`, farklı ay) hata sayılır. Ücret verisi diske yazılmaz; oturum bitince bellekten silinir.
- **O9 — İmzalı evraklar:** `me/signed-documents` sayfalı listelenir (tip + imza tarihi); içerik bearer ile özel cache'e indirilip salt-okunur açılır. Yeni imza toplanmaz.
- **O10 — Demo modu:** Uygulama içi demo backend yeni sözleşmeyi simüle etmez. Trip planı, ücret, imzalı evrak ve mesajlar demo modunda “Demo modunda kullanılamaz” gösterir; sahte veri üretilmez. Demo evrakları sefer seviyesinde, zorunluluk bilgisi olmayan kategori slotları olarak gösterilir. Room v2 geçişi demo ücret önbelleğini siler ve eski demo evrak tiplerini yeni kategorilere taşır (`A1`→`CUSTOMS`, `INTERCHANGE_EIR`→`INTERCHANGE`, `POD`→`OTHER`).
- **O11 — Mesajlar:** Alt menüdeki *Mesajlar* sohbet listesidir: en üstte *Genel mesajlar*, altında mesajı olan her sefer için bir satır (sefer numarası, son mesajın önizlemesi ve saati, okunmamış sayısı; en son mesajı olan sefer üstte). Liste, filtresiz `GET messages` gelen kutusunun (TH-2026-0440) en yeni 100 mesajının sefer kimliğine göre gruplanmasıdır. Toplu okunmamış sayısı endpoint'i olmadığından okunmamış sayısı bu mesajlardan ve açılan sohbetlerde okunan sayfalardan hesaplanır; okundu bilgisi gönderilen mesaj yerelde de okunmuş sayılır. Sefer listesinde olmayan seferin numarası mevcut `GET trips/{tripId}` ile okunur (her okumada en fazla 5 sefer); okunamazsa satır *Sefer mesajları* olarak gösterilir. Satır o sohbeti açar: genel sohbet `generalOnly=true`, sefer sohbeti `tripId` ile okunur ve yazılan mesaj o sohbete gider; okundu bilgisinin gövdesi her zaman `{}`'dir, sunucu mesajın sohbetini kendisi doğrular. Okunmamış toplamı alt menüdeki *Mesajlar* simgesinde, seferinki sefer ekranındaki *Sefer mesajları* kutucuğunda gösterilir. Gelen kutusu girişte, bağlantı dönünce, ana ekran veya sefer listesi yenilenince ve liste açıkken okunur. Gelen mesajda yazan kişinin adı-soyadı (`senderDisplayName`) sohbet balonunda, sohbet listesi önizlemesinde ve bildirimde gösterilir; alanı göndermeyen backend'de veya boş değerde *Ofis* yazar. Şoförün kendi mesajı *Siz* olarak kalır (kullanıcı kararı, 15.09.2026). Alan TH-2026-0450 ile yayında (docs/12 #10). TH-2026-0440 öncesi backend'de liste yalnız genel sohbeti gösterir. Açık sohbet ekranda görünürken 25 sn'de bir okunur (istemci tercihi), hatada aralık iki katına çıkar (en fazla 120 sn), ekran arka plandayken durur. Sayfalar id ile birleştirilir, en eski üstte. Okundu bilgisi yalnızca ekran öndeyken ve liste kaymıyorken en az yarısı 0,5 sn görünür kalan okunmamış gelen mesaj için gönderilir; bildirimin gelmesi okundu sayılmaz. POST mesaj nesnesi döndürmediği için gönderilen mesaj, sunucu listesinde aynı id (backend kodunda mesaj id'si `commandId`) görünene kadar yerel kayıt olarak gösterilir. Dosya eki ve toplu okunmamış sayısı yoktur; push için O15. Tek, çok alıcılı mesajlar ve tüm şoförlere duyurular (backend TH-2026-0453) her şoföre ayrı genel mesaj olarak gelir ve *Genel mesajlar*da gösterilir; grup sohbeti veya alıcı listesi yoktur, duyuru başlığı mesaj gövdesinin parçasıdır. Seferi olmayan şoför de Mesajlar sekmesinden genel sohbeti açar ve `tripId` göndermeden yanıtlar.
- **O12 — Şifre:** Zorunlu değişikliğe ek olarak Profil → Hesap → *Şifre değiştir* ile gönüllü değişiklik yapılabilir. Yeni şifre client'ta 12–128 karakter kontrol edilir; sunucunun Identity kodlarından `PasswordMismatch` “mevcut şifre yanlış”, `PasswordRequires*`/`PasswordTooShort` “şifre kurallara uymuyor” olarak gösterilir. Başarıda oturum kapanır.
- **O13 — Ortam adresi:** Debug `driver.devApiBaseUrl`, release `driver.prodApiBaseUrl` (varsayılan `https://dynamicone.ai/api/driver/v1/`) Gradle property'si ile verilir; HTTPS dışı adres build'i durdurur. Üretim adresinin yeni uçları sunduğu doğrulanmadı (O1).
- **O14 — Yazı tipi:** Kılavuzdaki Public Sans henüz uygulamaya eklenmedi (font dosyası veya Google Fonts sağlayıcısı gerekir); sistem yazı tipi kullanılıyor. Açık iş.
- **O15 — Bildirimler (FCM):** Cihaz kaydı ve FCM mesaj push'u backend'de yayında (TH-2026-0444, `docs/13_PUSH_NOTIFICATIONS.md`). Uygulama giriş yapmış şoförün cihazını `POST me/devices` ile her açılışta ve token yenilenince kaydeder; çıkışta oturum kapatılmadan önce `DELETE me/devices/{installationId}` çağırır. Kayıt en iyi çabadır, hatası oturumu etkilemez. Üretimde gönderimin etkinleştirilmesi backend'de ayrı adımdır. `app/google-services.json` yoksa push devre dışıdır. FCM kaydı yalnızca gerçek backend'e girişte başlar; çıkışta token silinir ve bildirimler temizlenir. Bildirim izni (Android 13+) girişten sonra uygulama süreci başına bir kez istenir; reddedilirse Mesajlar listesinde uyarı ve açma düğmesi görünür. Push yalnızca tetikleyicidir: `type=driver.message` gelince gelen kutusu okunur, ekranda açık sohbet hemen yeniden okunur ve ekranda açık olmayan her sohbetin en yeni okunmamış mesajı bildirilir. Gelen kutusu okuması başarılı olmuş bir `messageId` tekrar gelirse işlenmez. Aynı mesaj aynı süreçte ikinci kez bildirilmez; uygulama süreci yeniden başlarsa bir kez daha bildirilebilir. Kilit ekranında mesaj içeriği gizlenir.
- **O16 — Ücret ekranı sunumu:** Her para biriminde en üstte büyük rakam `balanceBeforeStatutoryDeductions`'tır ve "Yasal kesintiler öncesi kalan" olarak adlandırılır. API net veya ödenen tutar vermediği için "net" ya da "eline geçecek" denmez (kullanıcı kararı 14.09.2026; öneri docs/12 #11). Altında brüt kazanç ve toplam kesinti yan yana özetlenir; ayrıntıda kazanç satırları yeşil ve "+", kesinti satırları kırmızı ve "−" ile gösterilir (CLAUDE.md §7 istisnası). İşaret yalnızca sunucunun koyduğu kategoriden gelir; sıfır veya negatif tutar olduğu gibi gösterilir, tutarlar yeniden hesaplanmaz.

## DynamicONE App: modüller ve NFC ofis mesaisi (2026-09-17)

Kullanıcı kararı: DynamicONE Driver, şoförler ve ofis personeli için tek uygulama **DynamicONE App** oldu. Ofis personeli girişte ve çıkışta NFC etiketi okutarak mesai kaydeder ve kendi kayıtlarını görür. Backend API'si Codex tarafından `docs/15_MOBILE_APP_API.md` sözleşmesine göre hazırlanacak; bu tarihte backend'de yoktur ve uygulama tarafı yalnızca MockWebServer ile test edildi.

- **M1 — Kimlik:** Uygulama adı *DynamicONE*, applicationId ve Kotlin paketi `com.dynamictransport.dynamicone` (kullanıcı kararı 17.09.2026, Play'de yayımlanmadan önce). Telefondaki eski *DynamicONE Driver* ayrı uygulama olarak kalır. `app/google-services.json` yeni applicationId için Android uygulaması içermiyorsa build push olmadan devam eder; Firebase'de aynı projeye `com.dynamictransport.dynamicone` eklenip dosya yenilenmelidir.
- **M2 — Modüller sunucudan:** Ekranlar `me.modules` listesine göre açılır (`driver`, `officeAttendance`); uygulama rol çıkarımı yapmaz. Bilinmeyen modül anahtarı yok sayılır. `driver`, `driverId` olmadan kabul edilmez. Hiç modülü olmayan hesap giriş yapamaz (*Bu hesabın DynamicONE uygulamasına erişimi yok*). Oturum açıkken `me` modülleri değişirse menü yeniden kurulur; modül kalmazsa (boş liste veya backend'in döndürdüğü `403 mobile_access_required`) oturum kapanır.
- **M3 — Geçiş anahtarı:** `app.mobileApi=false` (varsayılan) iken giriş Driver API ile yapılır ve tek modül `driver`'dır; ofis personeli giriş yapamaz. `true` iken giriş/refresh/`me` Mobile API'den gelir. Backend yayına alınınca varsayılan `true` yapılacak.
- **M4 — Menü:** Alt menü modüllerin alanlarından kurulur, en fazla 5 öğe, *Profil* her zaman son. Şoför menüsü değişmedi. Ofis personeli: *Mesai · Kayıtlarım · Profil* (ilk ekran Mesai). Sığmayan alanlar (ör. ileride hem şoför hem ofis modülü olan hesap) Profil → *Diğer* altında listelenir. Ücretler, imzalı evraklar, senkronizasyon merkezi ve push yalnızca `driver` modülünde vardır.
- **M5 — Mesai akışı:** Ekranda tek ana buton vardır: *MESAİ BAŞLAT* veya *MESAİYİ BİTİR*. Butona basınca uygulama o yönün etiketini bekler (NFC reader mode yalnızca bu sırada ve ekran öndeyken açıktır); ilk okunan etiket kaydedilir, okuma hemen durur. Etiket okutmak fiziksel onay olduğu için basılı tutma/ek modal yoktur. *VAZGEÇ* beklemeyi bitirir. Hangi butonun gösterileceği sunucunun `nextAction`'ıdır; telefonda sunucunun henüz bilmediği daha yeni bir kayıt varsa bugünün (ofis saat dilimi) en son kaydı belirler: giriş → bitir, aksi halde başlat. Önceki günden açık kalan giriş ertesi güne taşınmaz (gece vardiyası kapsam dışı; backend kuralıyla aynı).
- **M6 — Etiket:** Standart NFC etiketi, kimlik olarak UID (kullanıcı kararı 17.09.2026). UID büyük harf hex, 4–10 bayt. Uygulama etiket listesini bilmez; etiketin kayıtlı olup olmadığını ve yönünü (giriş/çıkış etiketi) yalnızca sunucu doğrular. UID kopyalanabilir; kopyalanamaz okutma gerekirse NTAG 424 DNA ileride eklenebilir.
- **M7 — Offline ve gönderim:** Okutma önce Room `attendance_punches` tablosuna `commandId` ile yazılır, sonra gönderilir. Sunucuya ulaşılamazsa (bağlantı yok, 5xx, 401, 404, 429) kayıt *telefonda bekliyor* olarak kalır ve WorkManager ile (ağ kısıtı, 30 sn'den başlayan exponential backoff) aynı `commandId` ile otomatik gönderilir; uygulama açılışında, girişte ve bağlantı dönünce de tetiklenir. Sefer işlemlerinden (O5) farklı olarak otomatik tekrar gönderim vardır: mesai kaydı yalnızca eklenen bir olaydır, plan/sürüm çatışması yoktur ve sunucu `commandId` ile idempotenttir. Yalnızca 400 ve 409 kalıcı hatadır (docs/15 §5.3): *Kaydedilmedi* + sebep gösterilir, kullanıcı *Tekrar gönder* (aynı id) veya *Kaldır* seçer. 403 `attendance_access_required` kalıcı hata değildir: kayıt sebebiyle birlikte telefonda bekler (*Gönderilmedi: bu hesap için mesai kaydı açık değil…*) ve ofis izni açınca aynı `commandId` ile otomatik gider. 429'da sunucunun `Retry-After` süresi ilk yeniden deneme gecikmesi olarak kullanılır (en çok 15 dk). Başarısız kayıt başarılı gibi gösterilmez.
- **M8 — Oturum ve kayıtlar:** Gönderilmemiş mesai kayıtları hesaba bağlıdır; çıkışta ve oturum süresi dolunca silinmez, aynı hesap tekrar girince gönderilir. Aynı telefonda başka bir hesap giriş yaparsa önceki hesabın kayıtları silinir (başka oturumla gönderilmez). Sunucunun kaydettiği okutmalar 3 gün telefonda tutulur, böylece internet yokken bugünkü durum bilinir.
- **M9 — Zaman:** Telefon saati (UTC) ve okutmadan gönderime kadar geçen monotonic süre gönderilir; resmi saati sunucu belirler (`alınma zamanı − geçen süre`, docs/15 §5.4). Telefon yeniden başlatıldıysa geçen süre gönderilmez. Ekranda saatler cihaz saat diliminde, "bugün" ise sunucunun bildirdiği ofis saat diliminde hesaplanır.
- **M10 — NFC durumu:** NFC olmayan telefonda buton pasif ve *Bu telefonda NFC yok* yazar. NFC kapalıysa ana buton *NFC'Yİ AÇ* olur ve sistem ayarını açar; ekrana dönünce durum yeniden okunur.
- **M11 — Kayıtlarım:** Ay seçici (bulunulan aydan ileri gitmez); ay `attendance/days` ile ayın 1'i–son günü istenir. Günde giriş/çıkış saatleri, sunucunun gün durumu (Tamamlandı / Devam ediyor / Eksik kayıt / İnceleniyor) ve sunucunun hesapladığı çalışılan süre gösterilir; uygulama süre hesaplamaz, `workedMinutes` boşsa satır *Çalışılan süre — * olarak gösterilir (sıfır yazılmaz). Sunucu listesinde henüz olmayan telefon kayıtları gönderim durumuyla ilgili güne eklenir. Geç giriş, erken çıkış, fazla mesai gösterilmez (ürün kararı yok).
- **M12 — Demo:** Uygulama içi demo backend yalnızca şoför hesabı simüle eder; ofis mesaisi demo modunda yoktur (O10 ile aynı yaklaşım, sahte veri üretilmez).
- **M13 — Canlı API geçişi (17.09.2026):** `app.mobileApi` varsayılanı `false` kalır; backend sürümünün yayına alındığı doğrulanmadan `true` yapılmaz (docs/15 başlık). Eski Driver oturumu güncellemede kapatılmaz: saklanan refresh token Mobile API'de yenilenir ve `me` kullanıcı kimliğiyle döndüğünde oturum anahtarı sürücü kimliğinden kullanıcı kimliğine taşınır (bekleyen şoför komutları korunur, modüller sunucunun listesine göre yeniden kurulur). Mesai ekranı açık kalırken iş günü değişirse (gece yarısı/ofis saat dilimi) durum yeniden okunur; dünkü açık giriş bugünün butonunu *MESAİYİ BİTİR* yapmaz. Ofis erişimi kalkarsa (403 `attendance_access_required`) mesai ve kayıt ekranları "artık açık değil" mesajı gösterir, "sunucuya bağlı değil" değil; telefonda bekleyen kayıtlar silinmez.

## Şoför günlük mesaisi: takograf dinlenmesi, uyandırma, araç etiketi ve günlük kontrol (18.09.2026)

Kullanıcı isteği: şoför takografa göre günlük dinlenmesini bitirince uygulama uyarsın (bildirim, alarm sesi), *Mesai başlat* ile araca gidip araçtaki NFC etiketini okutsun, günlük kontrol formunu doldursun, sonra işe başlasın. Backend sözleşmesi ve Codex görevi: `docs/16_DRIVER_SHIFT_REST_AND_VEHICLE_CHECK.md`; bu tarihte backend'de yoktur, uygulama tarafı yalnızca MockWebServer ile test edildi. Kullanıcı kararları (18.09.2026, dört soru): dinlenme bitmeden başlatma **uyar, izin ver**; alarm **her günlük dinlenmede**, o dinlenme için kapatılabilir; biçim **alarm sesi**, şoför *sadece bildirim*e çevirebilir; kontrolde sorun **mesaiyi engellemez**, ofise bildirilir.

- **S1 — Bayrak ve kaynak:** `app.driverShift=false` (varsayılan) iken bugünkü davranış sürer (mesai "sunucuya bağlı değil", alarm yok). `true` iken mesai, takograf özeti ve kontrol Driver API'nin docs/16 uçlarından gelir. Sunucu `GET shift` için `404` (api_disabled olmayan) dönerse mesai yine "sunucuya bağlı değil" gösterilir; şoför gönderilemeyecek bir başlatmaya zorlanmaz. Demo modunda bu akış yoktur (sahte takograf/kontrol verisi üretilmez).
- **S2 — Takograf verisi:** Yalnızca backend'in kaydettiği Webfleet özeti kullanılır; uygulama Webfleet'e bağlanmaz. Değerler "gösterge amaçlı" etiketiyle gösterilir; 15 dakikadan eski veri "son bilinen" yazılır. Negatif kalan süre "aşıldı" olarak gösterilir, bilinmeyen değer gösterilmez (0 yazılmaz). Şoför Webfleet'e bağlı değilse (`NotLinked`) veya veri yoksa kart bunu söyler ve alarm kurulmaz.
- **S3 — Alarm zamanı:** Takograf `Resting` gösterdiğinde `dailyRest.endsAt` (bir sonraki vardiyanın en erken yasal başlangıcı) anına, şoför seçtiyse 15 veya 30 dakika önceye kurulur (varsayılan: bitişte). Yalnızca günlük dinlenmede kurulur; haftalık dinlenme bilgisi Webfleet'ten gelmediği için şoför o dinlenme için alarmı kapatabilir.
- **S4 — Aynı dinlenme:** Bir dinlenme başlangıç–bitiş aralığıyla tanınır; çakışan aralıklar aynı dinlenmedir (iki günlük dinlenme çakışmaz). Başlangıç bilinmiyorsa bitişten asgari süre (yoksa 9 saat) geri gidilir. "Bu dinlenme için kapat" ve "çaldı" bilgisi bu aralığa bağlıdır; bitiş birkaç dakika kaysa da geçerlidir, ertesi günün dinlenmesinde alarm yine çalar.
- **S5 — Çalma kuralı:** Alarm her dinlenmede bir kez çalar; *10 dk ertele* aynı dinlenme için tekrar çaldırır. Telefon bitişi en fazla 60 dakika geç öğrenirse (kapalıydı, internet yoktu) alarm hemen çalar; daha geç öğrenirse çalmaz. Alarm modunda ses şoför cevap verene kadar tekrar eder ve 20 dakika sonra kendiliğinden susar. Mesai başlayınca (telefonda bekleyen başlatma dahil) çalan alarm susar ve kurulu alarm iptal edilir.
- **S6 — Alarm tekniği:** "Alarmlar ve hatırlatıcılar" izni varsa AlarmManager alarm saati (Doze'dan muaf) kullanılır; yoksa birkaç dakika gecikebilen alarm kurulur ve bu ekranda uyarı olarak gösterilir. Kilit ekranında tam ekran Android 14+ izni ister; Rahatsız Etmeyin modu sesi kısabilir. *Dinlenme alarmı* ayarlarında izinlerin durumu, açma düğmeleri ve *Alarmı dene* vardır. Telefon yeniden başlayınca, uygulama güncellenince, saat/saat dilimi veya izin değişince alarm telefondaki son takograf özetinden yeniden kurulur. Takograf özeti uygulama açılınca, bağlantı gelince, ~30 dakikada bir (WorkManager, ağ gerekli), mesai bittikten 15 dakika sonra ve `driver.times` push'unda okunur. Manifest `SCHEDULE_EXACT_ALARM`, `USE_FULL_SCREEN_INTENT`, `RECEIVE_BOOT_COMPLETED` izinlerini ister; Play yayınında tam ekran izni için beyan gerekebilir.
- **S7 — Çevrimdışı gönderim:** Başlatma ve bitirme önce Room `shift_commands` tablosuna `commandId` ile yazılır, sonra gönderilir; sunucuya ulaşılamazsa aynı `commandId` ve aynı içerikle WorkManager üzerinden otomatik tekrar gönderilir (30 sn'den başlayan exponential backoff; `Retry-After` en çok 15 dk). Yalnızca 400/409 kalıcı hatadır; `403 driver_access_required` kaydı sebebiyle bekletir. Bitirme, başlatması gönderilmeden asla gönderilmez. Kayıtlar oturum kapanınca silinmez (M8 ile aynı), başka bir şoför girince silinir; sunucunun kaydettiği komutlar 3 gün tutulur.
- **S8 — Başlatma akışı:** Takografa göre dinlenme bitmemişse önce kalan süre gösterilir ve basılı tutarak onay istenir (kayıtta `restWarningAcknowledged`). NFC okuma yalnızca etiket beklenirken açıktır; okunabilen ilk etiket alınır. Çevrimiçiyse etiketin aracı hemen sorulur ve plaka gösterilir; kayıtlı olmayan etiket okutma adımında kalır. Çevrimdışıysa akış "araç internet gelince doğrulanacak" diye devam eder; etiketi sunucu gönderimde doğrular.
- **S9 — Etiket okunmazsa:** Yalnızca sunucunun bildirdiği planlanan araç (`plannedVehicle`, kimliğiyle) seçilebilir; kayıt `Manual` işaretiyle ofisin incelemesine düşer. Serbest araç seçimi yoktur. Planlanan araç bilinmiyorsa şoför ofise yönlendirilir.
- **S10 — Farklı araç:** Okutulan araç planlanandan farklıysa uyarı gösterilir ama başlatma engellenmez; sunucu kaydı ve planlamacı görür.
- **S11 — Kontrol listesi:** Maddeler sunucudan gelir ve telefonda saklanır; hiç alınamadıysa docs/16 §6.1 varsayılan listesi (sürüm 1) kullanılır. Liste kontrol başlarken dondurulur. Her ekranda tek madde: *TAMAM* (ana), *SORUN VAR*, izin verilen maddede *GEÇERLİ DEĞİL*. Sorunda fotoğraf zorunludur (madde ayarı), madde başına en fazla 3 fotoğraf, not isteğe bağlı ve en fazla 500 karakter. Özetten her madde değiştirilebilir. Fotoğraflar uygulamaya özel klasördedir (galeriye gitmez), gönderilince veya kontrol bırakılınca silinir. Kamera uygulaması uygulamayı bellekten atarsa kontrol ve komut kimliği kaydedilmiş durumdan geri gelir.
- **S12 — Sorun varsa:** Mesai başlar; sorunlar fotoğraflarıyla ofise gider, aracın kullanımına planlamacı karar verir (kullanıcı kararı). Uygulama aracı veya mesaiyi kilitlemez.
- **S13 — Mesai bitirme:** Günlük mesai devam eden sefer varken de bitirilebilir (A6 bu mesai türü için değişti: uzun seferde şoför günlük dinlenme için mesaiyi bitirir, yeni mesaide aynı sefere devam eder). Bitirme basılı tutularak onaylanır. Şoför bitirmeyi unutursa, mesai başladıktan sonra başlayan bir günlük dinlenme takografta görününce mesai telefonda "takografa göre bitti" gösterilir; backend de kapatır (docs/16 §9.1).
- **S14 — Önce mesai:** Günlük mesai çalışmıyorken (ör. dinlenmeden sonra) ana ekranın ve sefer ekranının tek ana aksiyonu *MESAİ BAŞLAT*'tır; kabul edilmiş veya devam eden seferin adımları mesai başlayınca gelir. Yeni sefer uyarısı görünür kalır, sefer kabulü mesaiden bağımsızdır (A3). Sunucu sefer adımları repository'de engellenmez; yönlendirme ekrandadır.
- **S15 — Fotoğraf gönderimi:** Başlatma sunucuda kaydedildikten sonra fotoğraflar tek tek gönderilir (JPEG, EXIF'siz, R10 ile aynı hazırlık; `photoId` ile idempotent). Sunucu bir fotoğrafı kesin reddederse tekrar denenmez, dosya silinir ve mesai ekranında "kabul edilmedi" sayısı gösterilir; ofis eksik fotoğrafı `photosExpected/photosReceived` ile görür.
- **S16 — Dorse:** Bu sürümde dorse etiketi yok; dorse maddeleri kontrol listesindedir, dorse plakası atamadan (`plannedVehicle`/mesai) gösterilir.

## Personel evrakı imzalatma: telefondan imza, bildirim ve son gün (18.09.2026)

Kullanıcı isteği: ofis DynamicONE'dan bir evrak (ilk örnek 4 dilli RODO bilgilendirmesi) gönderir; çalışan evrakı telefonunda görür, bildirim alır, ıslak imza yerine telefondan imzalar; evrakın son imza tarihi vardır. Backend sözleşmesi ve Codex görevi: `docs/17_HR_DOCUMENT_SIGNING.md`; bu tarihte backend'de yoktur, uygulama tarafı yalnızca MockWebServer/Robolectric ile test edildi. Kullanıcı kararları (18.09.2026): imza **parmakla imza + "okudum, anladım" onayı**; son gün geçince **hatırlatılır, engellenmez**; önce vardiya çalışması commit edilip yeni dal (`feature/hr-document-signing`) açıldı.

- **D1 — Modül:** Ekranlar sunucu `me.modules` içinde `hrDocuments` gönderince açılır (docs/15 M2 ile aynı); ayrı bir açma/kapama ayarı yoktur. Driver API oturumunda (`app.mobileApi=false`) modül listesi yalnızca `driver` olduğundan özellik görünmez. Demo modunda yoktur (sahte evrak üretilmez).
- **D2 — Ad ve yer:** Ekran adı *Personel evraklarım* (TR) / *My HR documents* / *Moje dokumenty kadrowe*; şoförün alt menüsündeki *Evraklar* sefer evrakıdır, karışmasın diye farklı ad. Ofis personelinde alt menüde *Evraklarım* (imza bekleyen sayısı rozetle), şoförde Profil → *Personel evraklarım* ve ana ekranda "İmzanızı bekleyen N evrak" kartı. Kart mesai ekranında da vardır; tek evrak varsa doğrudan onu açar.
- **D3 — Dil:** Evrakın her dili ayrı PDF + başlık + beyan metnidir. Önce uygulama dili, yoksa referans dil, yoksa ilk dil gösterilir; çalışan dil seçicisiyle (dilin kendi adıyla: *polski, Türkçe, English, azərbaycan*) değiştirebilir. Uygulama arayüzü Azerice değildir, evrak Azerice olabilir. Dil değişince beyan onayı sıfırlanır (başka metin), çizilen imza kalır. Tek PDF'te birden çok dil `mul` kodudur.
- **D4 — Okuma ve imza:** PDF uygulama içinde (Android `PdfRenderer`, ek kütüphane yok) sayfa sayfa gösterilir; dokunulan sayfa büyütülür (iki parmak, çift dokunma). Beyan ve imza alanı belgenin sonundadır; *İMZALA VE GÖNDER* yalnızca bu bölüm ekrandayken alt çubukta görünür, öncesinde "belgenin sonuna kadar okuyun" yazar. Beyan kutusu işaretlenmeden ve sunucunun tablet imzasındaki kurallara uyan bir imza çizilmeden (1–100 çizgi, en az 2 nokta, toplam ≤ 5000 nokta, kutunun en az %3 genişliği ve %1,5 yüksekliği) buton pasiftir. İmza alanı 2,5:1 oranındadır; oran imzayla gönderilir. Tablette olduğu gibi ayrıca "hold to confirm" yoktur: beyan + çizim yanlış dokunmayı zaten önler.
- **D5 — Son gün:** Son gün telefonun saat diliminde gösterilir: "Son gün: tarih", "Yarın son gün, saat", "Bugün son gün, saat" (uyarı rengi + ikon), geçtiyse "Süresi geçti (tarih)" — uyarıdır, kırmızı değildir, çünkü imza hâlâ kabul edilir. Sefer, mesai veya başka ekran hiçbir zaman kilitlenmez (kullanıcı kararı).
- **D6 — Hatırlatma (backend önerisi, docs/17 §7):** Atamada bir bildirim, son günden 24 saat önce bir hatırlatma, son gün geçince bir bildirim; sonrası yalnızca ofisin elle hatırlatması (12 saatte en çok bir). Uygulama telefonda ayrıca hatırlatma kurmaz.
- **D7 — Çevrimdışı imza:** İmza önce Room `hr_signatures` tablosuna `commandId` ile yazılır, sonra gönderilir. Sunucu almazsa (bağlantı yok, 5xx, 401, 403, 404 kodsuz, 429) aynı `commandId` ile WorkManager üzerinden otomatik gönderilir; yalnızca 400/409 kesin cevaptır. Beklerken evrak "Telefonda imzalandı, gönderilmeyi bekliyor" gösterilir, asla "İmzalandı" değil. Aynı evrak için bekleyen imza varken ikinci imza oluşmaz (çift dokunma, ikinci ekran). Sunucu onaylayınca çizgiler telefondan silinir.
- **D8 — Kesin cevaplar:** `hr_document_changed` → evrak yeniden okunur, çalışan yeni sürümü imzalar (yeni `commandId`); `hr_document_already_signed` (ör. ikinci telefon) → imzalı sayılır; `hr_document_withdrawn` → "ofis geri çekti", imza silinir; `hr_signature_invalid` / diğer 400 → "yeniden imzalayın". Reddedilen imza kendiliğinden tekrar gönderilmez.
- **D9 — Zaman:** Telefon saati ve imzadan gönderime kadar geçen monotonic süre gönderilir (M9 ile aynı); resmi zamanı sunucu belirler. Telefon saati yanlış diye imza reddedilmez (docs/17 §5.4-8).
- **D10 — Dosyalar ve oturum:** PDF'ler uygulamaya özel klasörde SHA-256 adıyla tutulur; indirilen baytlar evrakın özetiyle tutmazsa dosya gösterilmez. Kalan alan dosya + 50 MB'den azsa indirme başlamaz ("depolama alanı az"). Evrak imza beklemeye devam ettikçe dosya kalır (çevrimdışı tekrar okuma), imzalanınca/geri çekilince silinir. Çıkışta bekleyen evrak listesi ve PDF'ler silinir; telefondaki imzalar silinmez (M8 ile aynı), başka bir hesap girince silinir. İmzalı kanıt PDF'i harici görüntüleyicide açılır (mevcut korumalı indirme, geçici önbellek).
- **D11 — Bildirim:** `hr.document` push'unda uygulama evrakı API'den okur; hâlâ imza bekliyorsa (telefonda bekleyen imza yoksa) kendi bildirimini gösterir (kanal *İmzalanacak evraklar*, etiket `hr-document-<id>`), geri çekilmiş/imzalanmış evrakın bildirimini kaldırır. Bildirimde evrak başlığı yok. Dokununca evrak açılır. Bildirim izni artık yalnız şoföre değil, `hrDocuments` modülü olan her hesaba sorulur.
- **D12 — Cihaz kaydı:** Şoför hesapları push için Driver API `me/devices` ile kaydolmaya devam eder; şoför olmayan ve `hrDocuments` modülü olan hesaplar Mobile API `me/devices` ile (docs/17 §5.6, backend'de yok). Push, `driver` veya `hrDocuments` modülü olan her oturumda başlar.
- **D13 — Reddetme yok:** Çalışan evrakı "imzalamıyorum" diye reddedemez; itirazı ofisle konuşur (yeni iş kuralı icat edilmedi). Gerekirse sonraki sürümde hazır sebeplerle eklenebilir.
- **D14 — Hukuki sınır:** Uygulama içi imza kimliği doğrulanmış elektronik beyandır, nitelikli e-imza değildir; bilgilendirme/tebliğ/"okudum" belgeleri için. Yazılı veya nitelikli elektronik şekil şartı olan belgeler için kullanılmamalıdır (hukuk danışmanı teyidi önerildi). RODO metnindeki köşeli parantezli şirket bilgileri gönderimden önce doldurulmalıdır.
- **D15 — Mevcut "İmzalı evraklar":** Profil'deki Driver API *İmzalı evraklar* (tablette imzalanan ücret/izin belgeleri) değişmedi; yeni ekranla birleştirilmesi backend'in iki kaynağı tek listede vermesine bağlıdır (sonraki adım).

## Atanmış araç: DYNA kodu ve plaka (19.09.2026)

Kullanıcı isteği: şoföre atanan araç ana ekranda ve profilde "Dyna042 · WX 12345" olarak görünsün; seferlerde de seferin aracı DYNA koduyla gösterilsin. Backend canlıda (dynamictransport/DynamicONE PR #133, backend `docs/67_DriverAppApi.md` "Assigned vehicle identity"); backend değişikliği yapılmadı. MockWebServer/Robolectric testlerine ek olarak 19.09.2026'da Hammer telefonda üretim sunucusuyla (Mobile API, İK imza ve sefer kanıtı işleriyle birleşik test APK'sı) ana ekranda gerçek atama "Dyna49 · PZ8W582" olarak görüldü.

- **V1 — Kaynak:** Ana ekran ve profildeki araç yalnızca `me.assignedVehicle`'dır (Driver API ve Mobile API `me`, aynı alan): şoförün güncel filo ataması. Sefer aracı (`vehicleRegistration` / `vehicleCompanyCode`), günlük mesaide okutulan veya planlanan araç (docs/16 `plannedVehicle`, NFC etiketi) bunun yerine asla gösterilmez; atama yoksa seferin aracı olsa bile *Atanmış araç yok* yazar.
- **V2 — Gösterim:** DYNA kodu ve plaka `·` ile birlikte ("Dyna042 · WX 12345"). Kod `null` veya boşsa yalnız plaka, plaka yoksa yalnız kod, ikisi de yoksa "—". Sefer kartı ve sefer detayı aynı kuralla seferin kendi aracını gösterir (`vehicleCompanyCode` + `vehicleRegistration`; detayda varsa dorse "/" ile).
- **V3 — Durumlar:** *Araç bilgisi yükleniyor…* (bu hesap için henüz `me` cevabı yok), *Araç bilgisi alınamadı* + *Tekrar dene* (okuma başarısız ve bilinen cevap yok), *Atanmış araç yok* (sunucu `null` döndü) ve araç ayrı metin ve ikonlarla gösterilir. Okuma başarısız olur ama bu hesabın önceki bir cevabı varsa o cevap gösterilmeye devam eder (çevrimdışı çalışma); bağlantı durumu zaten üstteki rozet/bannerda görünür.
- **V4 — Yenileme:** Ana ekran ve profil her öne geldiğinde (sekme değişimi, sefer detayından geri dönüş, uygulamanın arka plandan dönmesi) `me` yeniden okunur; aynı anda gelen okumalar tek istekte birleşir (çift dokunma/eşzamanlı ekran dönüşü tek `GET me`). `me` bir bütün olarak işlenir: ad ve modüller de güncellenir, hesabın erişimi kalktıysa oturum kapanır (bu kontrol önceden yalnız uygulama açılışında yapılıyordu, artık bu dönüşlerde de yapılır).
- **V5 — Saklama ve temizleme:** Son `me` cevabındaki araç (veya "atanmamış" bilgisi) oturum tercihlerinde (DataStore, ad ve modüllerle birlikte) tutulur; uygulama internetsiz açılınca da görünür. Her yeni cevap öncekinin yerine geçer: atama kaldırıldıysa eski araç silinir. Çıkışta, oturum süresi dolunca ve şifre değişince silinir; başka hesap girince o hesabın cevabı yazılır. Hesap değiştikten sonra gelen önceki hesabın geç `me` cevabı atılır. Eski uygulama sürümünden kalan oturumda bilgi yoktur: ilk başarılı okumaya kadar *yükleniyor*, okuma başarısızsa *alınamadı* görünür.
- **V6 — Kime gösterilir:** Ana ekran şoför modülünündür. Profilde araç satırı yalnızca `driver` modülü olan hesaplarda görünür; ofis hesabına sunucu araç vermez (docs/15 §4, 19.09 eki).
- **V7 — Depolama:** Gerçek API seferleri bellekte tutulduğu için `vehicleCompanyCode` Room şemasını değiştirmez (demo seferlerinde kod yoktur). Demo şoföre demo plakası kodsuz atanmış görünür; demo filosunda DYNA kodu uydurulmaz.
- **V8 — Eski backend:** Yanıtta `assignedVehicle` alanı hiç yoksa (PR #133 öncesi backend) uygulama bunu "atanmamış" olarak gösterir; alanı ayırt edecek bir sürüm bilgisi yoktur. Üretim sunucusu PR #133'ü içeriyor (19.09.2026 telefonda görüldü).

### Atanmış aracın konumu (19.09.2026)

Kullanıcı isteği: aracın şu anki konumu ana sayfada görünsün. Kullanıcı kararı (tek soru, önerilen seçenek): gömülü harita yok; yer adı + konumun yaşı + *Haritada göster*. Backend'de şoföre açık bir konum ucu yoktur; sözleşme ve Codex görevi `docs/19_ASSIGNED_VEHICLE_POSITION.md`. Uygulama yalnızca MockWebServer/Robolectric ile test edildi.

- **V9 — Kaynak:** Yalnızca `GET assigned-vehicle/position` (docs/19): `me.assignedVehicle` ile aynı aracın Webfleet'ten gelen son koordinatlı konumu. Telefonun kendi GPS'i, sefer durağı veya mesai aracı konum yerine kullanılmaz; uygulama konum izni istemez.
- **V10 — Bayrak yok:** Uç yokken sunucu `404` (api_disabled değil) döner; satır hiç görünmez ve aynı oturumda uç bir daha sorulmaz. Backend yayına alınınca uygulama güncellemesi gerekmeden görünür. Demo modunda konum yoktur (uydurulmaz).
- **V11 — Ne zaman okunur:** Ana sayfa öne gelince hemen, öndeyken 60 saniyede bir (sunucunun Webfleet eşitlemesi de dakikalıktır); ana sayfa arka plana gidince durur. Uç yoksa, atama yoksa veya araç filo takibine bağlı değilse bir sonraki dönüşe kadar tekrar sorulmaz. *Konum alınamadı* durumunda *Tekrar dene* tek okuma yapar. Aynı anda gelen okumalar tek istekte birleşir.
- **V12 — Gösterim:** "Gliwice, PL · 12 dk önce" ve ikincil *Haritada göster* düğmesi (telefonun harita uygulaması, `geo:` bağlantısı, etiket DYNA kodu · plaka). Yaş: 1 dk altı *az önce*, 1 saat altı dakika, 1 gün altı saat+dakika, daha eskisi tarih-saat. Park halindeki aracın konum zamanı eski kalabildiği için "eski konum" uyarısı veya eşik yoktur; yaş olduğu gibi yazılır. Durumlar ayrı metin ve ikonla: *Konum alınıyor…*, *Konum alınamadı* (+ *Tekrar dene*), *Henüz konum bilgisi yok*, *Filo takibine bağlı değil*. Atama yoksa satır yoktur.
- **V13 — Doğru araç:** Konum yanıtındaki `vehicleId` ekrandaki atanmış aracınkinden farklıysa (iki okuma arasında atama değişti) konum gösterilmez, *Konum alınıyor…* yazar; sonraki okumalar düzeltir.
- **V14 — Yer adı:** Telefonun adres çözümü (Android `Geocoder`) kasaba/ilçe/il + ülke kodu verir; çözemezse (servis yok, internet yok) koordinat yazılır ("50.2945, 18.6714"). Bu servis çoğu telefonda Google'ındır: aracın koordinatları yer adı için Google'a gider (*Haritada göster* de harita uygulamasına verir). Yaklaşık 100 m içinde aynı nokta tekrar sorulmaz. Yeni nokta çözülürken önceki ad kısa süre görünebilir.
- **V15 — Gizlilik ve saklama:** Araç konumu şoförle ilişkili kişisel veridir: yalnızca bellekte tutulur, telefona yazılmaz, log'a girmez; çıkışta, oturum süresi dolunca ve başka şoför girince silinir. Uygulama yeniden açılınca ilk okuma yapılana kadar *Konum alınıyor…* görünür. Profil ekranında konum yoktur.

## Sefer kabulünden sonra dorse onayı (21.09.2026)

Kullanıcı isteği: şoför seferi kabul ettikten sonra, sefere başlamadan önce çekicinin altındaki dorseyi onaylasın. Backend sözleşmesi hazır ve dev backend'de çalışır durumdadır: `docs/20_DRIVER_TRAILER_CONFIRMATION.md` (kaynak: backend `docs/api/17_DRIVER_TRAILER_CONFIRMATION.md`, migration `20260921105414_DriverTrailerConfirmation`). Fotoğraf, OCR ve serbest plaka girişi sözleşme gereği yoktur. S16'daki "dorse etiketi yok" kararı sürüyor: dorse NFC ile değil, listeden seçilerek onaylanır.

- **T1 — Seçim şoförün kararıdır:** Planlanan dorse (`plannedTrailerId`) yalnızca *Planlanan* etiketiyle işaretlenir ve listenin başına alınır; hiçbir koşulda önceden seçili gelmez veya otomatik onaylanmaz (sözleşme kuralı). Daha önce onaylanmış dorse **kayıt** olduğu için seçili gösterilir, ama aynı seçimi tekrar onaylama düğmesi kapalıdır; şoför başka bir dorse seçerek değiştirebilir.
- **T2 — Liste ve arama:** Liste yalnızca sunucunun aktif dorseleridir; uygulama dorse yaratamaz, serbest plakayla devam edemez. Liste boşsa onay kapalıdır ve şoför ofise yönlendirilir. Plakası olmayan bir kayıt gösterilmez (şoför plakayı okuyarak eşleştirir). Liste 8 kayıttan uzunsa plaka/şirket kodu üzerinde istemci içi arama alanı görünür; kısa listede yazı yazmak gerekmez (CLAUDE.md §7).
- **T3 — Çevrimdışı yoktur:** Onay isteği, listenin okunduğu `version` değerini taşır; eski sürümle sonradan gönderim anlamsız ve tehlikelidir. Bu yüzden mesai/mesai kaydının aksine kuyruğa alınmaz (O5 ile aynı yaklaşım): bağlantı yoksa şoföre hata gösterilir, sefer başlatılamaz. Bağlantı belirsizse yeni yazma denenmez; `GET .../trailers` ile son onay okunur (sunucu aynı seçimi ikinci tarihçe kaydı yaratmadan kabul eder). 409'da liste ve sefer yeniden okunur, seçim tekrar şoföre bırakılır.
- **T4 — Engellenen aksiyon gönderilmez:** `execution.trailerConfirmationRequired` veya `Start` aksiyonunun `blockingReason="trailer_confirmation_required"` alanı, sefer ekranında başlatma düğmesi yerine *DORSEYİ SEÇ* adımını gösterir. Engellenen aksiyon repository katmanında da reddedilir, sunucuya hiç gitmez. Uygulamada yalnızca dorse sebebi engeller; başka bir `blockingReason` sunucunun kendi yanıtına bırakılır ve eksik evrak kuralı (docs/18) değişmeden sürer. Alan adı iki worktree'de de `ExecutionAction.blockedByTrailer`.
- **T5 — Nerede okunur:** Dorse listesi yalnızca kabul edilmiş, henüz başlamamış (TripActions) seferde okunur; başlamış seferde ek istek yapılmaz. Onaylı dorse sefer detayında *Dorse (onaylandı)* satırında görünür ve planlanan dorse plakasıyla karıştırılmaz. Demo (simülatör) backend'i bu ucu taşımaz: demo modunda dorse onayı "sunucuya bağlı değil" durumundadır (O10/M12 ile aynı yaklaşım).

## Personel unvanı (30.09.2026)

Kullanıcı isteği: Mesai ekranında ad soyadın altında unvan yazsın. Mobile API `me` unvan taşımıyor; sözleşme önerisi ve Codex görevi `docs/22_EMPLOYEE_JOB_TITLE.md` (docs/12 #19).

- **J1 — Kaynak:** Yalnızca Mobile API `me.jobTitle` (İK personel kartındaki unvan). Driver API ile giren hesaplarda unvan yoktur. Uygulama unvanı çevirmez, uydurmaz; boş değer yok sayılır.
- **J2 — Gösterim:** Mesai durum kartında ad soyadın altında (küçük, soluk, en fazla 2 satır) ve Profil başlığında addan sonra. Unvan yoksa satır hiç çizilmez. Şoför ana ekranı değişmedi (istenmedi).
- **J3 — Saklama:** Ad gibi DataStore'da tutulur (çevrimdışı açılış), yeni `me` ile güncellenir, çıkışta silinir.

## Belgelerim ve Araç belgeleri (30.09.2026)

Kullanıcı isteği: Mobile API v1'in personel dosyası ve atanmış araç belgesi uçlarıyla *Belgelerim* ve *Araç belgeleri* ekranları. Sözleşme ve backend karşılaştırması `docs/23_PERSONNEL_AND_VEHICLE_FILES.md`. Yalnızca MockWebServer/Robolectric ile test edildi.

- **F1 — Kim neyi görür:** *Belgelerim* `hrDocuments` **veya** `driver` modülüyle görünür. Zorunlu belgeler + özet yalnızca `driver`, belge geçmişi yalnızca `hrDocuments` ile okunur; modülün vermediği uç hiç çağrılmaz. *Araç belgeleri* yalnızca `driver`. Ofiste *Belgelerim* alt çubukta (Mesai, Kayıtlarım, Evraklarım, Belgelerim, Profil); şoförün 5'li çubuğu dolu olduğu için ikisi de Profil → *Daha fazla* altındadır.
- **F2 — Dosya açma:** Backend dosya içeriğini yalnızca `hrDocuments` modülüyle verir. Bu modülü olmayan şoför zorunlu belgelerin durumunu görür ama satır açılmaz (403 yerine hiç denenmez). `Missing` satırında belge kimliği gelse bile dosya/indirme gösterilmez; *Dosya yok* yazar. Süresi dolmuş belge açılabilir.
- **F3 — Görüntüleme:** Dosya yetkili istemciyle `cache/private_document_view/` altına indirilir ve uygulama içinde gösterilir (PDF sayfaları + yakınlaştırma, fotoğraf EXIF yönüyle + yakınlaştırma). Bu klasör FileProvider'da yoktur; dosya başka uygulamaya verilmez. Görüntüleyici kapanınca ve çıkışta silinir; gösterilemeyen dosya hemen silinir. Kalıcı önbellek, ETag ile tekrar kullanım veya çevrimdışı kopya yoktur.
- **F4 — Durum ve renk:** Durumlar sunucunundur, uygulama yeniden hesaplamaz (sayaçlar dahil). Rozetler ikon + metin + renk: Geçerli yeşil, Süresi yaklaşıyor/Tamamlanmamış sarı, Süresi dolmuş/Eksik kırmızı (zorunlu belgenin eksikliği veya süresinin dolması tehlike sayıldı), bilinmeyen durum gri *Durumu bilinmiyor*. Sıfır sayaçlı özet kutusu gridir.
- **F5 — Geçmiş listesi:** Tarih, yükleme zamanı ve *Güncel* rozeti gösterilir. `expiresOn` telefonun bugününden önceyse sarı *Süresi doldu: tarih* rozeti çıkar (son geçerlilik günü hâlâ geçerli sayılır). `verificationStatus` değerleri sözleşmede tanımlı olmadığı için gösterilmez. Bilinmeyen tür sunucunun `displayName` değeriyle, o da yoksa *Belge* adıyla gösterilir.
- **F6 — Araç ataması:** *Araç belgeleri* her açılışta ucu ve `me`'yi yeniden okur; uygulama araç veya personel seçmez. Yeni yanıt eskisinin yerine geçer. Okuma başarısız olur ve `me` artık başka bir aracı (veya hiç aracı) gösterirse önceki aracın belgeleri gizlenir; aynı araçsa eski veri *Yenilenemedi* uyarısıyla kalır. Araç dosyalarında tarih yoktur; geçerlilik gösterilmez, yalnızca yükleme zamanı yazar. Zorunlu üç türün dışındaki dosyalar *Diğer dosyalar* altında açılabilir.
- **F7 — Saklama:** Listeler yalnızca bellekte, hesap kimliğine bağlıdır: yeniden başlatmada, çıkışta, oturum süresi dolunca ve başka hesap girince yoktur. Demo modunda bu ekranlar "sunucuya bağlı değil" durumundadır.
- **F8 — Unvan:** docs/22 backend'de yayında (`EmployeeProfile.JobTitleDefinition.Name`, yoksa `JobTitle`). Profil'de de en fazla 2 satır + üç nokta (Mesai kartında zaten öyleydi); metin çevrilmez/kısaltılmaz.
- **F9 — Mobile API varsayılan (kullanıcı kararı, 30.09.2026):** `app.mobileApi=true` artık varsayılandır. Şoförler de Mobile API ile girer; sunucu aktif her personele `hrDocuments` verdiği için şoför Belgelerim'de geçmişi görür ve zorunlu belgelerini açabilir. Driver API ile açılmış eski bir oturum ilk `me` yanıtında Mobile API hesabına yükseltilir (fe8542f). Şoför ekranları Driver API'yi aynı token ile kullanmaya devam eder.
- **F10 — İmzalı PDF'ler uygulama içinde (08.10.2026):** Telefonda PDF görüntüleyici olmadığında *İmzaladıklarım* ve HR evrakının *İmzalı PDF'i aç* düğmesi "açacak uygulama bulunamadı" veriyordu. İkisi de artık Belgelerim'deki görüntüleyiciyi kullanır (`ViewedFileSource.SIGNED` / `HR_RECEIPT`): dosya `cache/private_document_view/` altına iner, başka uygulamaya verilmez, görüntüleyici kapanınca silinir (F3 ile aynı). HR kanıtında 404 "PDF hazırlanıyor" olarak gösterilir. Sefer evrakları (Evraklar ekranı) hâlâ dış uygulamayla açılır.

## Yatay tablet düzeni: Webfleet PRO X (21.10.2026)

Kullanıcı isteği: Araçlardaki Webfleet PRO X tableti (Android 13, 1280×800 px / 1024×640 dp) her zaman yatay kullanılacak; telefon düzeni yatayda içeriğe ~320 dp yükseklik bırakıyor, butonlar 1000 dp'ye yayılıyor, klavye açılınca giriş alanları kayboluyordu. Yalnızca Robolectric (w1024dp-h640dp-land) ve tablet üzerinde göz kontrolü ile doğrulandı.

- **W1 — Eşik:** Material 3 pencere sınıfı: genişlik ≥ 600 dp "geniş" düzen (`core/design/layout/WideScreen.kt`, `screenLayout()`). Yatay telefonlar da geniş sayılır; dikey telefonlar değişmez. Uygulamaya yönelim kilidi eklenmedi; tabletin kendisi sistem ayarıyla yataya kilitlendi.
- **W2 — Navigasyon:** Geniş ekranda alt çubuk yerine solda `NavigationRail`; aynı 5 öğe, aynı sıralama, aynı rozetler (`nav_<SECTION>` etiketleri korunur). Öğeler rayın ortasında (monte tablette el oraya uzanır). Detay ekranlarında ray da çubuk gibi gizlenir.
- **W3 — Baskın aksiyon (23.10.2026'da değişti):** Ana sayfa ve sefer detayı `ActionScaffold` kullanır. 21.10'daki ilk sürümde geniş ekranda aksiyon sağda 360 dp'lik bir `ActionPane`'deydi; tablette tek buton boş bir sütunda kaldı ve içeriği daralttı (kullanıcı geri bildirimi, 23.10.2026). Artık her cihazda aynı yer: altta `ActionBar`, butonlar en fazla 560 dp genişliğinde ortalanmış, içerik üstte tüm genişliği kullanır. Aksiyon alanı yokken (bitmiş sefer, yükleniyor) çubuk çizilmez.
- **W7 — İki sütunlu ana sayfa (23.10.2026):** İçerik genişliği ≥ 840 dp olunca (PRO X: 1024 − ray) ana sayfa iki sütun olur (`home_dashboard`): solda şoför, araç, konum ve takograf kartı; sağda uyarı bantları, günün seferi ve kısayollar. Telefon sırası aynen korunur (aynı bloklar alt alta). Toplam genişlik en fazla 1200 dp. Diğer ekranlar tek sütun kaldı.
- **W4 — İçerik genişliği:** Kaydırılan ekran kökleri `readableWidth()` ile en fazla 720 dp genişlikte ve ortalanmıştır (üst bar tam genişlikte kalır). Kamera/tarayıcı ve belge görüntüleyici gibi tam ekran görünümler sınırlanmaz. Liste ekranlarında iki sütunlu ızgara yapılmadı (istenmedi). Düzeltme 23.10.2026: `readableWidth` üstten gelen minimum genişliği (`Surface`, `fillMaxSize`) de kabul ettiği için sınır gerçek ekranlarda uygulanmıyordu (sefer detayı ve aksiyon butonları tablette tam genişlikteydi, Robolectric görüntüsüyle görüldü); artık yalnızca `max` ile sınırlanır, dış düğüm genişliği üst bileşene bırakır.
- **W5 — Giriş ekranı:** Geniş ekranda solda marka, sağda 480 dp genişliğinde form; klavye açıkken kullanıcı adı, şifre ve giriş düğmesi birlikte kalır. Telefonda tek sütun aynen.

## Duraktan TomTom navigasyonu (21.10.2026)

Kullanıcı isteği: Atanmış seferdeki durağın yanındaki düğme tabletteki TomTom'da koordinata rotayı başlatsın. Yalnızca Robolectric ile ve tablette `am start` denemesiyle doğrulandı; TomTom GO Fleet tablette henüz Partner app girişi yapılmadığı için gerçek rota görülmedi.

- **N1 — Hedef uygulama:** `NavigationLinks.TRUCK_NAVIGATION_PACKAGES` sırasıyla TomTom GO Fleet (`com.tomtom.gplay.navapp.gofleet`, Webfleet PRO X) ve TomTom GO Navigation denenir; kuruluysa `google.navigation:q=enlem,boylam` bağlantısı doğrudan o pakete gönderilir, rota ek dokunuş olmadan başlar. İkisi de yoksa eski davranış: `geo:` bağlantısı, telefon harita uygulamasını kendi seçer. Hiç uygulama yoksa "Navigasyon uygulaması bulunamadı".
- **N2 — Ne gönderilir:** Yalnızca koordinat; durak adı TomTom'a geçmez (google.navigation şeması etiket taşımaz). Koordinatsız durakta düğme çizilmez (docs/18 kuralı sürer). Paket görünürlüğü için manifest `<queries>` iki TomTom paketini bildirir.
- **N3 — Düğme:** Sefer detayındaki durak listesinde ikon düğmesi yerine durağın altında yazılı *Navigasyon* düğmesi (ikon + metin, 56 dp, `stop_navigate_<id>`); *Sonraki durak* kartındaki düğme aynen. Telefonlarda da aynı görünüm.
- **N4 — Tablet ön koşulu:** TomTom GO Fleet'in rota başlatabilmesi için Webfleet Partner app (PRO/Work App) girişi yapılmış olmalı; aksi halde TomTom kendi giriş ekranını açar. Bu uygulamadan bağımsızdır.
- **W6 — Telefon dikey, tablet serbest (kullanıcı kararı, 21.10.2026):** En kısa kenarı 600 dp altındaki cihazlarda (telefonlar) MainActivity ve uyandırma alarmı ekranı dikey yönelim ister (`ScreenOrientationPolicy`); kazara dönme ekranı yeniden dizmez. 600 dp ve üstü (tabletler) serbest döner, araçta yatay monte edilir. Eşik W1 ile aynıdır: geniş düzen fiilen yalnızca tabletlerde görülür.

## Uzaktan yol görüntüsü: uygulama tarafı (21.10.2026)

Backend docs/24 sözleşmesini canlıya aldı (TH-2026-0504, `docs/RemoteRoadSnapshots.md`); alan ve kod adları değişmedi. Uygulama tarafı yalnızca Robolectric/MockWebServer ile ve tablette göz kontrolüyle doğrulandı.

- **S1 — Hedef cihaz:** `me/devices` kaydına `deviceKind` (en kısa kenar ≥ 600 dp → `vehicleTablet`, aksi `phone`), `deviceModel` (üretici + model, ≤ 200 karakter) ve `hasCamera` eklenir; eşik W1/W6 ile aynıdır. Telefonlar push almaz; sunucu yalnızca kameralı araç tabletlerini hedefler.
- **S2 — Kamera seçimi:** İstek `External` tercih ederse önce harici (dock) kamera, sonra arka kamera denenir; her deneme 8 sn ile sınırlıdır (PRO X dock'ta kamera takılı olmasa da girişi "harici kamera" olarak listeler ve açılış `Function not implemented` ile düşer, 22.10.2026'da gerçek istekte görüldü). Ön kamera hiç kullanılmaz. Önizleme gösterilmez; CameraX `ImageCapture` yalnızca çekim anında bağlanır.
- **S3 — Önde/arkada:** Uygulama ekranda ve devam durumundayken push gelirse fotoğraf kendiliğinden çekilir; şoföre 5 sn üstte "… yol görüntüsü aldı" bandı görünür. Uygulama önde değilse tam ekran bildirim (*Fotoğrafı çek* / *Şimdi değil*); dokununca uygulama açılır ve fotoğraf hemen çekilir. Bildirim `expiresAt` geçince kendiliğinden kalkar.
- **S4 — Süre ve tekrar:** Push yalnızca tetikleyicidir; istek sunucudan okunur. `409/404` → yok sayılır. Süresi geçmiş istek çekilmez, `expired` bildirilir. Aynı istek için ikinci push (zaten cevaplanmış satır) yok sayılır.
- **S5 — Çevrimdışı ve kalıcılık:** İstek, fotoğraf ve sonuç Room `snapshot_requests` tablosunda (v6) tutulur; fotoğraf `files/road_snapshots/<requestId>.jpg` altında sunucu alana kadar kalır (çıkışta silinmez, CLAUDE.md §8). `WorkManager` (`road-snapshot-sync`) oturum başlangıcında, bağlantı gelince ve her kayıtta gönderir; `requestId` ile idempotenttir. 7 günden eski satırlar ve dosyaları silinir.
- **S6 — İzin:** Otomatik yolda kamera izni yoksa sürüş sırasında dialog açılmaz, `permission_denied` bildirilir; bildirim yolunda izin o anda istenir, reddedilirse `permission_denied`.
- **S7 — Yükleme hataları:** `409/404` → istek sunucuda kapanmış, sessizce silinir; `400/413/415` → fotoğraf bir daha gönderilmez, planlamacıya `camera_unavailable` (sözleşmenin en yakın nedeni) bildirilir; çevrimdışı/5xx/429 → yeniden denenir.
- **S8 — Gösterim ve gizlilik:** Ana sayfada son 4 saatin isteği bant olarak görünür (kim, saat, gönderildi/bekliyor/çekilemedi). Fotoğraf EXIF'siz JPEG, uzun kenar ≤ 1600 px, ≤ 600 KiB; log'a yazılmaz; yalnızca sefer evrakı olarak sunucuya gider. Demo modunda özellik yoktur (`UnavailableRoadSnapshotRepository`).

## Şoförü sesli uyandırma: uygulama tarafı (22.10.2026)

Kullanıcı isteği: planlamacı uyuyan şoförü tablet ve telefonundan sesli uyarabilsin. Sözleşme önerisi ve Codex görevi `docs/25_DRIVER_WAKE_UP_CALL.md`; bu tarihte backend'de yoktur, uygulama tarafı (aşama 1–3) yalnızca Robolectric/MockWebServer ile doğrulandı. Harf etiketi **U** (W1/W6 yatay tablet düzeninde kullanılıyor).

- **U1 — Hedef cihaz ve karar:** Şoförün her cihazı çalar; ilki cevaplayınca diğerleri `stop` push'u ile susar. `ring` push'unda çağrı önce `GET me/wake-up-calls/{callId}` ile okunur: `Pending`/`Ringing` değilse, `404/409/401/403` dönerse veya `expiresAt` geçmişse çalmaz. Sunucu o anda yanıt veremezse (çevrimdışı, 5xx, 429) push'un kendi `callId`/`reason`/`expiresAt` verisiyle çalar; push'ta `expiresAt` yoksa çalmaz. Aynı çağrının ikinci push'u (satır zaten cevaplanmış/susturulmuş) sunucuya sorulmadan yok sayılır.
- **U2 — Çalma biçimi:** Ayrı kanal `wake_up_call` (alarm sesi `USAGE_ALARM`, titreşim, `IMPORTANCE_HIGH`), bildirim `CATEGORY_ALARM` + `PRIORITY_MAX` + `FLAG_INSISTENT` + `ongoing` + tam ekran `WakeUpCallActivity`; `setTimeoutAfter = expiresAt`. Uygulama içinde de aynı anda `expiresAt`'te susar ve `Expired` sonucu kuyruğa yazar. Tek baskın düğme **UYANDIM** (≥ 72 dp), bildirimde aynı aksiyon; ertele yoktur. Yeni bir çağrı çalanın yerini alır.
- **U3 — Ekran metni:** "{ad} seni arıyor" (ad yoksa "Ofis seni arıyor") + sebep metni (`call_office`, `departure_time`, `loading_time_changed`, `trip_changed`, bilinmeyen kod → `other`) + saat; sefer numarası varsa gösterilir. Kilit ekranında da okunabilir (`VISIBILITY_PUBLIC`); push'ta kişisel veri taşınmaz, ad `GET` ile gelir.
- **U4 — Ses seviyesi:** Çalma başlarken alarm akışı en az %70'e çıkarılır (`AudioManager.STREAM_ALARM`), susunca önceki değere döner; sistem reddederse (Tam sessiz) sessizce geçilir. Şoför uygulamadan çağrı sesini kapatamaz.
- **U5 — İzinler:** Ana sayfada tek uyarı bandı, en önemlisi önce: bildirimler kapalı → tam ekran izni yok (Android 14+) → pil optimizasyonu muafiyeti yok (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, manifest izni `tools:ignore="BatteryLife"`) → Rahatsız Etmeyin *Tam sessiz*. *İZİN VER* ilgili sistem ekranını açar; ekran öne gelince yeniden okunur. DND erişim izni istenmez (varsayılan DND alarmlara izin verir).
- **U6 — Çevrimdışı ve kalıcılık:** Çağrı ve sonuç Room `wake_up_calls` tablosunda (v7) tutulur. `Acknowledged`/`Expired` sonucu `WorkManager` (`wake-up-call-sync`) ile oturum başlangıcında, bağlantı gelince ve her kayıtta gönderilir; `clientActionId = callId + "-ack"` / `"-expired"`. Kesin cevaplar (`400/403/404/409`) sonucu bir daha göndermez, cihazdaki cevap olduğu gibi kalır; çevrimdışı/5xx/429 yeniden denenir. `ringing` bildirimi en iyi çabadır, kuyruğa girmez. Çıkışta kuyruk silinmez (CLAUDE.md §8); 7 günden eski satırlar silinir. Backend `occurredAt` için `requestedAt`'ten önce ve sunucu saatinden 30 sn'den fazla ileride olan zamanı `400` ile reddeder: gönderilen zaman hiçbir zaman çağrının `requestedAt` değerinin altına düşürülmez (cihaz saati geride kalsa da cevap kaybolmaz); 30 sn'den fazla ileri saat için koruma yoktur, Android ağ saatine güvenilir.
- **U7 — Ana sayfa bandı:** Son 4 saatin çağrısı: *çalıyor* / *aradı · saat · cevap gönderilmeyi bekliyor* / *cevaplandı* / *cevaplanmadı* / *başka cihazdan cevaplandı*. Başarısız gönderim başarılı gösterilmez.
- **U8 — Yeniden başlatma:** Süreç çalarken öldürüldüyse açılışta `RINGING` satırlar yeniden çalar (süresi geçtiyse `Expired` yazılır). Araç hareket hâlindeyken de çalar; hareket bilgisi uygulamada yoktur.
- **U9 — Kapsam:** Ayrı build ayarı yoktur; demo modu dışında her oturumda çalışır (`UnavailableWakeUpCallRepository` demo için). Sesli okuma (TTS) ilk sürümde yoktur. Cihaz doğrulaması 22.10.2026'da yapıldı: PRO X tablette tek cihaz akışı ve tablet + emülatör ile iki cihaz akışı (ilk cevap diğerini `stop` push'u ile 10 sn içinde susturdu) gerçek kokpit çağrılarıyla doğrulandı. Denenmeyenler: kilit ekranı tam ekran yolu (tablet dock'ta ekranı kapatmıyor), Hammer telefon (Intune USB kısıtı), DND ve pil kısıtlaması senaryoları.

## Liman terminali duraklarında TAR kodu (22.10.2026)

Kullanıcı isteği: sefer detayındaki terminal duraklarında planlamacının kaydettiği TAR kodu, terminal yerel saatiyle aralığı, durumu ve geri sayımı; şoför için salt okunur. Backend canlıda hazır (`stops[].tar`); sözleşme `docs/26_TERMINAL_APPOINTMENT_TAR.md`. Harf etiketi **L**.

- **L1 — Eksik kayıt = TAR yok:** `tar` null/yok, kod boş, `startUtc`/`endUtc` ayrıştırılamıyor veya `timeZone` tanınmıyorsa blok hiç çizilmez; parça parça gösterim ve uydurma değer yoktur. Kod metin olarak, baştaki sıfırlarıyla saklanır.
- **L2 — Durum kuralı:** UTC anlarıyla: başlangıç öncesi *henüz başlamadı* (bilgi) + başlangıca sayaç; `[start, end)` içinde *geçerli* (olumlu) + bitişe sayaç; bitişe ≤ 30 dk *bitmek üzere* (uyarı); `now ≥ end` ve durak açıksa *süresi doldu* (kırmızı, sayaç yok); durak `Completed`/`Skipped` ise *geçmiş TAR* (nötr, sayaç yok). Her durumda icon + metin, yalnız renk değil.
- **L3 — Gösterim:** Aralık `dd.MM.yyyy HH:mm – HH:mm` terminal saat diliminde; gece yarısını aşıyorsa bitişte de tarih. *Terminal saati · <şehir>* satırı her zaman gösterilir (cihaz saat dilimi farklı olsa da karışıklık olmasın diye). Sayaç `S:DD:SS`, saat sınırsız. Kopyala düğmesi (48 dp) kodu düz metin olarak panoya koyar; Android 13+ sistemin kendi onayı, altında uygulama mesajı.
- **L4 — Sunucu saati:** Her API cevabının `Date` başlığı gidiş-dönüşün orta noktasına göre offset verir (`ServerTimeSync`); 2 sn altı fark sıfır, 30 sn'den uzun cevap yok sayılır. Cevap görülmeden offset sıfırdır; demo modunda HTTP yoktur, offset hep sıfır. Sayaçlar cihaz saati + offset ile hesaplanır; cihazın saat dilimi ayarına dokunulmaz.
- **L5 — Yenileme:** Ekran açıkken 60 sn'de bir, ön plana dönüşte hemen; `onPause` döngüyü iptal eder, ikinci `onResume` ikinci döngü açmaz. Açılış okuması ilk `onResume`'u karşılar. Döngü yenilemesi sessizdir: snackbar yok, yalnız bayat bant. Elle *Tekrar dene* eski davranışıyla mesaj gösterir.
- **L6 — Bayat veri:** Başarısız yenilemede sefer ve *son güncelleme* saati (cihaz saati, oturum içi) korunur; üstte sarı bant *Bağlantı yok / Güncellenemedi · son güncelleme HH:mm* + *Tekrar dene*. Sefer yalnız listeden biliniyorsa (ayrıntı hiç okunmadıysa) *sefer ayrıntıları henüz yüklenmedi*. Seferler bellekte tutulur (RealTripRepository); süreç ölümünden sonra ekran ilk okumayı bekler, bu mevcut davranıştır.
- **L7 — Push yok:** TAR için push türü yoktur; mevcut plan yenilemesi ve bu döngü yeterlidir. Backend `/stops` ucu ayrıca çağrılmaz; sefer detayı `stops` taşır, eski cevaplarda eksikse mevcut yedek çağrı kullanılır.
- **L8 — Kapsam:** TAR yalnız sefer detayındaki Duraklar kartında; ana sayfa/sefer listesi, bildirim veya alarm yoktur (istenmedi). Tüm diller (en/pl/tr/ru) `strings_tar.xml`.
- **L9 — Doğrulama:** Robolectric/MockWebServer testleri; emülatörde görsel kontrol gerçek API'de TAR'lı sefer olmadığı için sentetik veriyle yapılmıştır (bkz. docs/26 §5).
- **L10 — Bitiş uyarıları (ikinci istek, 22.10.2026):** Bitişe 60/30/15/5 dk kala cihaz alarmı (`AlarmManager`, tam zamanlı; izin yoksa yaklaşık) + alarm sesli yüksek öncelikli bildirim; tam ekran ve ısrarlı çalma yok, ses seviyesi zorlanmaz (uyandırma çağrısından farklı: hatırlatma, alarm değil). Dokununca sefer detayı açılır.
- **L11 — Uyarı kaynağı ve iptali:** Uyarılar bellekteki sefer okumasından kurulur ve Room `tar_warnings` (v8) ile yeniden başlatmayı atlatır. Taşınan pencere yeniden kurar; kaldırılan TAR, tamamlanan/atlanan durak, biten veya listeden düşen sefer iptal eder; boş liste ve durakları okunmamış sefer kararsızdır (dokunulmaz); çıkışta hepsi iptal. Geçmiş eşikler sonradan çalmaz.
- **L12 — Çalma anındaki kontrol:** Alarm çalınca durak yeniden kontrol edilir (aynı kod ve bitiş, durak açık, pencere bitmemiş). Süreç yeniden başladıysa sefer sunucudan okunur; ulaşılamazsa kayıtlı veriyle çalar (en iyi çaba). Aynı alarm iki kez teslim edilirse bir kez çalar.
- **L13 — Ekranda:** Ek bir ekran öğesi yoktur; bildirim uygulama açıkken de heads-up olarak görünür, kart zaten ≤30 dk'da sarıya döner.

## Export yüklemesinde mühür numarası ve fotoğrafı (23.10.2026)

Kullanıcı isteği (TH-2026-0519 aktarımı): Export yükleme durağında yükleme onayı, konteyner başına mühür numarası
ve mühür fotoğrafı; durak kapatma geçiş döneminde planlamacıda. Backend PR #608 (merge 453bcb33) `main`'de; uygulama
sözleşmesi `docs/27_EXPORT_LOADING_SEAL.md`. Harf etiketi **S**.

- **S1 — Export durağı sunucudan tanınır:** Sefer türü uygulamada saklanmaz/tahmin edilmez. Planda `ConfirmLoading`
  ya da `RecordSealNumber` sunulan durak, ya da `CompleteStop`'u `loading_confirmation_required` /
  `seal_number_required` ile engellenen durak "Export yükleme durağı"dır (`TripExecution.exportLoadingStopId`).
  Böyle bir durak yoksa hiçbir şey değişmez; diğer sefer türleri etkilenmez.
- **S2 — CompleteStop asla gönderilmez:** Bu durağın `CompleteStop` seçeneği ekranda çizilmez; `submit()` de
  `NOT_ALLOWED` ile reddeder (sunucu `canExecute=true` dönse bile). Daha önce saklanmış bir `CompleteStop` komutunun
  aynen tekrar gönderilmesi (yanıt kaybı) etkilenmez; o zaten gönderilmiş bir isteğin tekrarıdır.
- **S3 — Yükleme onayı basılı tutmalı:** `ConfirmLoading` geri alınamaz ve sunucuda hatırlatma mesajı doğurur;
  diğer kalıcı adımlar gibi *basılı tut* ile onaylanır. `containerId` null olduğundan JSON'da alan yazılmaz
  (`explicitNulls=false`); `Guid?` için eşdeğerdir. Ofis/eski akış zaten onayladıysa plan `ConfirmLoading` sunmaz,
  uygulama onay üretmez.
- **S4 — Mühür metni doğrulaması:** Kırpılmış 1–100 karakter, `Char.isISOControl()` (Unicode Cc = C# `char.IsControl`)
  içermez; harf büyüklüğü değiştirilmez. Metin alanı 100 karakterde kesilir. Geçersiz değer istek atılmadan
  reddedilir; sunucu `400 invalid_seal_number` dönerse komut silinir, düzeltme yeni UUID ile gider.
- **S5 — Her konteyner ayrı komut, güncel sürümle:** Her kayıt yeni `commandId`; `expectedVersion` o anki plan
  sürümü. Başarıda plan yeniden okunur, ikinci konteyner yeni sürümle gider. Tek bekleyen komut kuralı (docs/18)
  geçerlidir: yanıtı belirsiz bir mühür komutu çözülmeden başka komut gönderilmez.
- **S6 — Metin ve fotoğraf bağımsız:** `SealEntry.sealNumberRecorded` sunucunun `sealNumber` alanından,
  `photoDone` `Seal` slotunun durumundan (`PendingReview`/`Approved`/`NotRequired`) okunur. Biri diğerini
  tamamlanmış göstermez. Planda ilgili `Seal` slotu hiç yoksa fotoğraf "bu planda yok" sayılır ve sadece metin
  tamamlamayı belirler (güvenli varsayım; sunucu slot verirse kural slot durumuna döner).
- **S7 — Fotoğraf mevcut belge akışıyla:** Karttaki düğme belge ekranını ilgili slotla açar; kamera, galeri,
  önizleme/yeniden çekme, JPEG'e dönüştürme, 10 MiB sınırı ve yanıt kaybında kör tekrar yüklememe
  (`RealDocumentRepository`) olduğu gibi kullanılır. Yeni yükleme yolu yazılmadı.
- **S8 — Planlamacı bekleme durumu:** Listelenen tüm konteynerler `complete` ise eylem çubuğunda *Mühür bilgileri
  kaydedildi. Planlamacı onayı bekleniyor.* Durak yerelde tamamlanmış sayılmaz; mevcut 60 sn yenileme ve ön plana
  dönüş okuması kapanışı sunucudan getirir. Konteynersiz Export durağı (sunucu `seal_number_required` ile bloklar,
  eylem sunmaz) *Bu durağı planlamacı kapatır* ipucuyla gösterilir.
- **S9 — Gerekli evrak kartı:** Export yükleme durağının `Seal` slotları *Sıradaki adım için gerekli* kartında
  tekrar listelenmez (kartlarda gösterilir); CMR vb. diğer slotlar listelenmeye devam eder.
- **S10 — Hata kodları:** `409 seal_number_required` / `loading_confirmation_required` komutu siler, planı yeniden
  okur ve kendi mesajıyla açıklar; `required_documents_missing`/`conflict` mevcut davranış. Sunucu metni
  kullanılmaz.
- **S11 — Bildirim:** Yeni push türü yok; sunucunun ürettiği hatırlatma mevcut `driver.message` kanalı, messageId
  tekilleştirmesi ve dokununca seferi yeniden okuma davranışıyla gelir. Uygulama hatırlatma üretmez.
- **S12 — Doğrulama:** 21 yeni JVM testi (kural, mapping, MockWebServer repository, ViewModel, Robolectric Compose).
  Fiziksel cihaz kabulü teslim raporunda ayrı listelenir; iki konteynerli gerçek Export seferi gerektirir.

## Eski takograf verisinde saatlerin gizlenmesi (26.10.2026)

Tabletteki takograf kartı "Sonraki mola en geç 21 Ağu 18:02" gösterdi: sunucu en yeni kayıtlı Webfleet snapshot'ını
yaşına bakmadan döndürür (backend docs/82) ve `nextBreakDueUtc = reference_time + next_break` geçmişe düşer.
Kullanıcı kararı: veri 24 saatten eskiyse mola ve vardiya bitiş saatleri gizlenir, yalnızca uyarı gösterilir.

- **T1 — Eşik:** `DriverTimes.OUTDATED_AFTER` = 24 saat, `referenceTime` üzerinden; referans bilinmiyorsa da eski
  sayılır. 15 dakikalık "son bilinen" eşiği (`STALE_AFTER`) değişmedi.
- **T2 — Gizlenenler:** Yalnızca saat içeren satırlar (`nextBreakDueAt`, `latestShiftEnd`). *Kalan sürüş* süresi,
  ihlal işareti ve dinlenme kartı istek dışı olduğu için gösterilmeye devam eder; kalan sürüş de eski veride
  anlamsız olabilir, ayrı karar gerektirir.
- **T3 — Uyarı:** Çalışma kartında uyarı tonunda, ikonlu satır: *Takograf verisi güncel değil: son bilinen 21 Ağu
  13:30*. Alt bilgi satırı tarihi tekrar etmez, yalnızca "gösterge amaçlı" notunu yazar.
- **T4 — Veri kaynağı:** Sunucu tarafı değişmedi; şoförün Webfleet eşlemesi ve snapshot tablosundaki son kaydın
  kontrolü backend işidir.

## Personele nakit ödeme ve imza (28.10.2026)

Kullanıcı isteği (TH-2026-0562 aktarımı, `Employee-Cash-Approval-Claude-Handoff.tr.md` + `Yayin-dogrulamasi.txt`):
finans webde avans/maaş/mesai formunu hazırlayıp onaylar; parayı teslim eden görevli telefonunda personele
parmakla imza attırır, personel kendi hesabından da aynı akışla imzalayabilir. Backend 27.10.2026'da canlıda
(kaynak 89fa94a3, PR #651); uygulama sözleşmesi `docs/28_EMPLOYEE_CASH_PAYMENTS.md`. Harf etiketi **P**.
Uygulama tarafı yalnızca JVM/Robolectric/MockWebServer testleriyle doğrulandı; cihaz kabulü ayrı listelenir.

- **P1 — Erişim yalnızca modüllerden:** `me.modules` içindeki `cashDisbursements` *Personele yapılan nakit
  ödemeler* bölümünü (`AppSection.CASH_DISBURSEMENTS`), `cashPayments` *Nakit ödemelerim* bölümünü
  (`AppSection.MY_CASH_PAYMENTS`) açar. Kullanıcı adı/kimlik listesi yoktur. İki bölüm de bar önceliğinde en
  sondadır: barda yer kalmazsa profil menüsünden açılır (şoför ve ofis hesaplarında olağan durum budur).
- **P2 — Çalışma dizini:** HR imza altyapısı (`SignaturePad`, `HrDocumentRules` çizim kuralları, Room kuyruğu,
  `ProtectedFileDownloader`) ve cihazlardaki Room v8 yapısı yalnızca `C:\Dev\DynamicONE-Driver-combined`
  (feature/combined) worktree'sindedir; değişiklik orada yapıldı (commit yok). Room **v9**: `cash_signatures`.
- **P3 — İki kapsam, bir ekran:** `CashPaymentScope.DISBURSEMENTS` (`/cash-payments…`) ve `OWN`
  (`/me/cash-payments…`) aynı liste/detay/imza/makbuz ekranlarını kullanır; kapsam rotaya yazılır. Sunucu
  sahipliği denetler; uygulama alıcı filtresi uygulamaz (sözleşme: "Alıcı filtresi sunucu sahipliğinin yerine
  geçmez").
- **P4 — Liste ve detay bellekte, kuyruk telefonda:** Listeler (`state` filtresi başına sayfa 1, `pageSize=50`,
  *Daha fazla*) ve detaylar yalnızca bellekte tutulur ve oturum verisiyle silinir; çevrimdışı liste yoktur
  (çevrimdışı teslim "tamamlandı" gösterilemez). Yalnızca gönderilmeyi bekleyen imza Room'da saklanır.
- **P5 — İmza için güncel detay şart:** Satıra dokununca detay sunucudan yeniden okunur; *Parayı aldım* yalnızca
  bu ekranda başarılı bir sunucu okumasından sonra, `state=Approved` ve `canSign=true` ise etkinleşir. Liste
  satırındaki eski veri imza için kullanılmaz; `formHash` o okumadan alınır.
- **P6 — commandId kuralı:** Yeni imza işlemi = yeni UUID (`IdGenerator`); imza gönderilmeden önce Room'a
  yazılır. Çift dokunma, ekran dönüşü, uygulama yeniden başlaması ve *Tekrar gönder* aynı kaydı aynı
  `commandId`, `formHash`, `strokes` ve `aspectRatio` ile yeniden gönderir (`getWaitingSignature`). Sunucu 200
  (tekrar) ile 201 (ilk) aynı şekilde "teslim edildi" sayılır. Reddedilen (FAILED) imzadan sonra atılan yeni imza
  yeni UUID alır.
- **P7 — Hata eşlemesi (sözleşme):** `400 invalid_cash_signature` → yeniden imzala; `401` → mevcut token
  yenileme (OkHttp authenticator), yine olmazsa imza beklemede kalır ve yeniden girişte gönderilir;
  `403` (`cash_delivery_required`, `cash_access_required`) → imza FAILED/ACCESS_REQUIRED (arka planda yeniden
  denenmez), `me` yeniden okunur ve detay ekranı kapanır; `404 cash_payment_not_found` → yerel kayıt ve imza
  silinir, ekran "artık erişilemiyor" der; `409 cash_form_changed` / `cash_payment_conflict` → detay yeniden
  okunur, yeni form gösterilir, yeniden imzalanır; `409 cash_payment_already_received` / `cash_payment_cancelled`
  → yerel imza silinir, detay yeniden okunur ve gerçek durum gösterilir; `409 cash_employee_inactive`,
  `command_conflict` → FAILED; `429` → `Retry-After` kadar bekleyip aynı istek; çevrimdışı/5xx/okunamayan yanıt →
  beklemede, WorkManager ile tekrar. Kodsuz 404 (uç yok) de "beklemede" sayılır. Hiçbir hata yerelde "ödendi"
  üretmez.
- **P8 — Beklemedeki imza oturumla yaşar:** Oturum süresi dolunca (401) imza telefonda kalır ve aynı hesap yeniden
  girince gönderilir (`clearStoredCommands` çağrılmaz); açık *Çıkış* ve hesap değişimi imzaları siler
  (sözleşme: "oturum kapanınca hassas geçici verileri temizle"). Teslim edildiği sunucuca onaylanan imzanın
  çizimi hemen silinir.
- **P9 — Makbuz:** `receiptUrl` yalnızca "makbuz hazır" bilgisi olarak kullanılır; indirme her zaman sözleşmedeki
  `…/cash-payments/{id}/receipt` ucundan Bearer ile uygulama içi görüntüleyiciye yapılır (özel cache, dışa
  paylaşılmaz). URL'ye token eklenmez, halka açık bağlantı üretilmez. İlk başarılı imzadan sonra makbuz
  kendiliğinden açılır; teslim edilmiş kayıtta *İmzalı makbuzu aç* düğmesi vardır.
- **P10 — Form metni sunucudan:** `title`, `lines`, `declaration`, `approvedByName` aynen gösterilir; tutar
  `DriverFormats.money` ile para birimi koduna göre biçimlenir (EUR/PLN ayrı; kur/bakiye hesabı yok). `lines`
  sözleşmede tipi belirtilmemiş: dize listesi beklenir; nesne gelirse `label`/`value` (veya tüm ilkel alanlar)
  tek satıra birleştirilir. `kind` bilinmeyen değerse ham metin gösterilir.
- **P11 — Çizim kuralları HR ile ortak:** `HrDocumentRules` (en çok 100 çizgi, çizgi başına ≥2 nokta, ≤5000
  nokta, 0–1 normalize, en az genişlik/yükseklik) ve `PAD_ASPECT_RATIO=2.5` (1–6 aralığında) aynen kullanılır;
  `SignaturePad` bileşeni paylaşılır. Çizim VM durumunda tutulur: döndürme çizimi korur; kutu oranı sabit
  olduğundan çizim uzamaz.
- **P12 — Telefon yönelimi:** Kullanıcı kararı W6 (telefon dikey, tablet serbest) değiştirilmedi. Ekranlar
  yatay düzende de çalışır (tablet; Robolectric `w800dp-h400dp-land` testi); telefonlarda yatayı açmak W6'nın
  yeniden kararını gerektirir.
- **P13 — Gizlilik:** İmza ve tutar içeren DTO'ların `toString`'i alan yazmaz; loglara/analitiğe veri yazılmaz;
  push içeriği yoktur. Sözleşmede push tanımlı değildir.
- **P14 — Doğrulama:** Yeni JVM testleri: eşleme, MockWebServer repository (çift dokunma, çevrimdışı tekrar,
  401 token yenileme, 409/404/403/429, makbuz Bearer), Room DAO, ViewModel, Robolectric ekranlar (dikey + yatay),
  `AppShell`. Fiziksel cihaz kabul senaryoları (1–7) teslim raporunda listelenir; gerçek personel adına test
  imzası atılmadı.

## İzin planlama (10.12.2026)

Sözleşme: `docs/31_LEAVE_PLANNING.md`. Backend dalı `feature/leave-planning` (DynamicONE).

- **L1 — Modül ve menü:** Ekran yalnızca `me.modules` içinde `leavePlans` gelince vardır (`AppSection.LEAVE_PLANS`,
  sıra 11). Kapsam kuralı (yönetici/dış personel hariç, yönetici rolü her zaman dahil) sunucudadır; uygulama
  rol kararı vermez. Şoförde ve ofis hesabında alt çubuktaki günlük alanları itmez, profil menüsünden açılır.
- **L2 — Yalnızca tarih + sebep:** Çalışan izin türü seçmez, bakiye/kota görmez. Sebep 6 hazır seçenektir
  (`holiday`, `familyVisit`, `celebration`, `health`, `officialMatter`, `other`); yalnızca *Diğer* 2–200 karakter
  kısa metin ister. Seçili sebep tik işaretiyle de gösterilir (yalnız renk değil).
- **L3 — Kurallar telefonda da kontrol edilir:** İlk gün bugünden (Europe/Warsaw) önce olamaz, en çok 2 yıl ileri,
  bir aralık en çok 90 gün, çalışanın başka bekleyen/düzeltme istenen/onaylı talebiyle çakışamaz (onaylı bir izni
  değiştirirken o iznin kendi günleri hariç). Son karar sunucudadır (`409 leave_plan_overlap`).
- **L4 — Offline-first:** Gönder / tekrar gönder / geri çek önce Room'a (`leave_plan_commands`, v10) yazılır, sonra
  gönderilir; her işlem bir `commandId` taşır, bağlantı yoksa *Gönderilmeyi bekliyor* görünür ve WorkManager
  (`leave-plan-sync`) aynı kimlikle tekrar dener. Aynı talep için bekleyen ikinci geri çekme/tekrar gönderme yeni
  komut yazmaz (çift dokunma). Kalıcı ret (`409`, `400`, `403`, `404 leave_plan_not_found`) *Gönderilemedi* olur ve
  liste yeniden okunur; sözleşme kodu olmayan `404` (sunucu henüz güncel değil) komutu bekletir.
- **L5 — Liste önbelleği:** Son okunan liste kullanıcıya bağlı JSON olarak Room'da tutulur (`leave_plan_cache`);
  çıkışta silinir, başka hesapla girişte yalnızca o hesabınki kalır. Oturum süresi dolunca bekleyen komutlar kalır.
- **L6 — Düzeltme isteği:** Önerilen tarih varsa *Önerilen tarihi kabul et* ekranın tek birincil aksiyonudur ve
  tek dokunuşla aynı sebeple tekrar gönderir; *Başka tarih seç* ikincildir. Bu durumda alttaki *İzin tarihi ekle*
  ikincil görünür. `Superseded` talepler listede gösterilmez (sunucu da göndermez).
- **L7 — Ana sayfa kartı:** Düzeltme istenen talep varsa uyarı kartı, yoksa planlama dönemi açık ve hiç talep
  yoksa bilgi kartı gösterilir (şoför ana sayfası ve ofis mesai ekranı, İK imza kartıyla aynı yuva).
- **L8 — Push:** `type = leave.plan`, `event` = `Approved` / `ChangesRequested` / `Rejected` / `Reminder`, kanal
  `leave_plans`. Push yalnızca "değişti" sinyalidir: liste okunur, sonra bildirim gösterilir. Kilit ekranında tarih,
  sebep veya not yoktur. Dokununca *İzin taleplerim* açılır. `push_leave_plan_*` dizeleri kaynak küçültmede korunur.
- **L9 — Gizlilik:** DTO `toString`'leri sebep metnini ve onaylayıcı notunu yazmaz; loglara kişisel veri yazılmaz.
- **L10 — Doğrulama:** JVM testleri: MockWebServer repository (gönder, çevrimdışı tekrar, çakışma, çift dokunma,
  tekrar gönderme, eski sunucu 404, çıkış/hesap değişimi), ViewModel (geçmiş tarih, 90 gün, çakışma, sebep zorunlu,
  çift dokunma, önerilen tarihi kabul, onaylı izni değiştirme), ana sayfa kartı, `AppShell`, Room v10 migration.
  Robolectric ile ekranlar görsel olarak kontrol edildi. Gerçek sunucuda uçtan uca deneme backend yayına çıkınca.
## Cihaz yönetimi (MDM) ve uzaktan ekran oturumu: uygulama tarafı (11.11.2026)

Kullanıcı kararı: şirket telefonları Intune yerine DynamicONE'dan yönetilir; uygulama telefonun **device owner**'ıdır,
uzaktan oturum yalnızca şoför telefonda kabul edince başlar, cihaz kimse giriş yapmamışken de yönetilir. Sözleşme
`docs/29_DEVICE_MANAGEMENT.md`; backend aynı gün paralel yazılıyor, uygulama tarafı yalnızca JVM testleriyle
(MockWebServer, Robolectric) doğrulandı, gerçek cihaz testi ayrıca yapılacak. Harf etiketi **C** (cihaz).

- **C1 — Bayrak ve demo:** `app.deviceManagement` (varsayılan `true`) → `BuildConfig.DEVICE_MANAGEMENT_ENABLED` →
  `AppInfo.isDeviceManagementEnabled` (demo modunda her zaman kapalı). Kapalıyken hiçbir iş planlanmaz, profil ve
  giriş ekranında giriş görünmez, `device.command` push'u yok sayılır, repository `Unavailable…` olur.
- **C2 — Cihaz kimliği:** `deviceId` + `deviceSecret` tek JSON olarak `KeystoreCryptoBox` ile şifrelenir ve ayrı bir
  DataStore dosyasında (`device_management`) tutulur; çıkış bu dosyaya dokunmaz. MDM çağrıları `@BaseHttpClient`
  üzerine kurulan ayrı bir OkHttp istemcisinden gider: Bearer interceptor'ı ve token yenileme yoktur, tek yetki
  `Authorization: Device {32 hex}.{secret}` başlığıdır (`mdm/enroll` hariç). MDM'deki bir `401` hesap oturumunu
  etkilemez. Keystore'un okuyamadığı kayıt "kayıtlı değil" sayılır.
- **C3 — Kayıt:** Kod yerelde doğrulanır (8 karakter, `23456789ABCDEFGHJKLMNPQRSTUVWXYZ`; tire/boşluk/harf boyu
  önemsiz) ve `XXXX-XXXX` olarak gönderilir; geçersiz kod sunucuya gitmez. `404`/`400` → "kod geçerli değil",
  çevrimdışı/5xx → "bağlantı yok". Başarılı kayıt eski kayıttan kalan komut defterini ve politika sürümünü siler,
  periyodik işi kurar ve hemen bir check-in gönderir (olmazsa işçiye bırakır). Kayıt giriş yapmadan da yapılabilir:
  giriş ekranında *Cihaz yönetimi* bağlantısı, girişten sonra Profil → Hesap altında aynı ekran.
- **C4 — Check-in zamanları:** WorkManager periyodik işi (`checkInSeconds`, en az 900 sn; ilk çalışma bir aralık
  sonra) + "şimdi" için expedited tek seferlik iş (`APPEND_OR_REPLACE`: çalışan check-in kesilmez). Uygulama
  açılışında son check-in 1 dakikadan eskiyse istenir (periyodik işin kendi başlattığı süreç ikinci check-in
  üretmesin diye). `device.command` push'unda check-in önce push iş parçacığında denenir (15 sn), bitmezse
  expedited işe bırakılır: 90 saniyelik oturum isteği işçi kuyruğunda beklemesin. Bir komut bitince en çok iki
  ek tur check-in yapılır. Çevrimdışı işçi 5 denemeden sonra periyodik işe bırakır.
- **C5 — Komut bir kez çalışır:** Komut kimliği komut başlamadan önce deftere yazılır (aynı DataStore dosyası,
  süresi dolduktan 7 gün sonra silinir, en çok 200 kayıt). Sonucu olan komut geri gelirse yalnızca sonucu yeniden
  gönderilir. `reboot`: `succeeded` önce deftere yazılır, sonra yeniden başlatılır; sonuç ya hemen ya açılıştaki ilk
  check-in ile gider. `wipe`: `succeeded` önce gönderilir, sonra silinir; cihaz reddederse `failed` gönderilir.
  Süreç komutun ortasında öldüyse komut tekrar çalıştırılmaz: `failed`/`interrupted` (oturum isteğinde: decline +
  `succeeded`). `detail` alanı kısa makine kodlarıdır (`not_device_owner`, `notifications_off`, `busy`, `timeout`,
  `declined`, `accepted`, …), kişisel veri taşımaz.
- **C6 — `unsupported`:** Bilinmeyen komut türü; device owner değilken `reboot`/`wipe`; device admin de değilken
  `lock`; komut anında rol kaybı (`SecurityException`). `ring`/`message` bildirim gösterilemiyorsa `failed`
  (`notifications_off`) döner: "çaldı" denmez.
- **C7 — Android 14+ fabrika ayarı:** `targetSdk` 34+ uygulamalarda `wipeData(0)` ana kullanıcıda
  `IllegalStateException` atar; API 34+ cihazlarda `wipeDevice(0)`, altında `wipeData(0)` çağrılır (sözleşmeden
  sapma, rapor edildi). Bayrak 0 olduğu için FRP korunur.
- **C8 — Politika:** Yalnızca device owner iken, her check-in'de beş kısıt eklenir/kaldırılır (kendi kendini
  onarır); hepsi uygulanınca `version` saklanır ve `policyVersionApplied` olarak bildirilir, device owner değilse
  hiç bildirilmez. Kayıtlıyken `setUninstallBlocked(true)`; cihaz emekliye ayrılınca (`401 device_not_enrolled`)
  kimlik silinir, işler iptal edilir, beş kısıt ve kaldırma engeli kalkar.
- **C9 — Device owner'ın kendine verdiği izinler:** Kayıtlı device owner `POST_NOTIFICATIONS` (mesaj, zil,
  oturum bildirimi kimse "İzin ver"e basmadan görünsün) ve `READ_PHONE_STATE` (seri numarası; Android 10+ bunu
  device owner + bu izinle verir) izinlerini `setPermissionGrantState` ile kendine verir. Başka izin verilmez.
- **C10 — Push ve giriş yapılmamış cihaz:** FCM otomatik kaydı oturuma bağlı kalır; check-in token'ı doğrudan
  `FirebaseMessaging.token` ile ister, token saklanmaz/loglanmaz. Çıkışta token yine silinir (önceki şoförün
  bildirimleri gelmesin) ve yönetilen cihaz yeni token'ı hemen check-in ile bildirir. Kimse giriş yapmamışken
  süreç her açıldığında token silinmez (`account_push_active` bayrağı): aksi halde her 15 dakikada token değişirdi.
- **C11 — Durum alanları:** `networkType` yalnızca `wifi | cellular | none` olduğundan kablo/VPN gibi diğer
  bağlantılar `wifi` sayılır; `batteryPercent` okunamazsa gönderilmez; depolama uygulamanın veri bölümünden MB;
  `locale` uygulama dilinin BCP-47 etiketi. Konum, hesap ve kişisel veri gönderilmez.
- **C12 — Zil ve mesaj:** `ring` ayrı kanalda (`device_ring`, alarm sesi, `FLAG_INSISTENT`) çalar, alarm sesi en
  yükseğe çıkarılır ve durunca eski düzeyine döner; süre 5–600 sn (varsayılan 60). Bildirime dokunmak, kaydırmak
  veya *DURDUR* susturur. `message` komut başına ayrı bildirimdir (`device_message`).
- **C13 — Oturum onayı:** İstek tam ekran bildirim + `RemoteSessionActivity` (kilit ekranı üstünde) ile sorulur;
  aynı anda tek istek/oturum, ikincisi decline + `succeeded` (`busy`). Süre `expiresAt`'te dolar (sunucu saati
  farkı `ServerClock` ile düzeltilir): decline, sonra komut sonucu. *KABUL ET* önce kilidi açtırır, sonra sistemin
  ekran yakalama penceresini açar; o pencere reddedilirse decline sayılır. Kabulde komut sonucu `succeeded`
  (`accepted`) gönderilir (sözleşme kabul için sonucu belirtmiyor).
- **C14 — Akış:** `mediaProjection` türünde ön plan servisi, kalıcı bildirim "Ofis ekranınızı görüyor" + *DURDUR*.
  Görüntü hedef boyutta bir sanal ekrana yansıtılır (küçültme orada olur), `ImageReader` → JPEG → WebSocket ikili
  mesaj. Kural: soketin kuyruğunda bayt varken kare atlanır; 20 sn boşalmazsa `bye error`. Ekran değişmediyse kare
  gönderilmez. Dönme ve `quality` boyut değişimi sanal ekranı yeniden boyutlar (Android 14+ tek sanal ekran) ve
  `rotate` gönderir. `quality` sınırları: 1–15 fps, 240–1920 px, q 10–90. Kapanış 4401 → check-in istenir.
- **C15 — Dokunma servisi:** `RemoteControlService` hiçbir olayı dinlemez; girdi yalnızca `RemoteInputDispatcher`
  üzerinden, kabul edilmiş bir oturum akarken ve servis bağlıyken geçer. `hello.control` servisin o an bağlı
  olmasına bakar. Koordinatlar gerçek ekran pikseline çevrilir; `text` odaktaki düzenlenebilir alana
  `ACTION_SET_TEXT` ile yazılır. `WRITE_SECURE_SETTINGS` varsa uygulama servisi kendisi açar, yoksa Erişilebilirlik
  ayarlarını açar.
- **C16 — Doğrulama:** `MdmApiContractTest` (enrol, check-in, sonuç, decline, başlık biçimi, 401/404),
  `DeviceCommandExecutorTest`, `DevicePolicyAndCredentialTest`, `DeviceManagementRepositoryTest`,
  `RemoteStreamSessionTest`, `RemoteSessionControllerTest`, `DeviceManagementViewModelTest`,
  `DeviceManagementScreensTest`. MediaProjection, WebSocket ve erişilebilirlik servisinin Android tarafı arayüzlerin
  arkasında incedir ve yalnızca gerçek cihazda doğrulanabilir.

## Uygulamanın varsayılan dili: vatandaşlık dili (10.12.2026)

Kullanıcı kararı (10.12.2026): bordro ayrı bir dilde gösterilmez, uygulamanın o anki dilinde görünür. Uygulamanın
varsayılan dili personelin vatandaşlık dilidir; kişi dili kendisi değiştirebilir. Sözleşme önerisi:
`docs/30_APP_DEFAULT_LANGUAGE.md` (`me.languageCode`, backend'de henüz yok; bordrodaki `PayrollDocumentLanguage`
kuralı). `me/payroll` yanıtındaki `languageCode` uygulamada kullanılmaz.

- **D1 — Kaynak sunucu:** Varsayılan dil yalnızca `me.languageCode`'dan gelir; ülke, isim, cihaz konumu kullanılmaz.
  Etiket kanonik biçime çevrilir, yalnızca dil kısmı eşleştirilir (`uz-Latn` → Özbekçe).
- **D2 — Öncelik:** (1) kişinin bu cihazda bu hesap için seçtiği dil ("Telefon dili" de seçimdir), (2) sunucunun
  dili uygulamada varsa o dil, (3) telefonun dili. Seçimler hesap başına cihazda tutulur (paylaşılan araç
  telefonları), sunucuya gönderilmez. Giriş ekranındaki seçim sonra giriş yapan hesabın seçimi olur.
- **D3 — Geçiş:** Bu sürümden önce seçilmiş cihaz dili, ilk açılışta oturumdaki hesabın seçimi sayılır (güncelleme
  kimsenin dilini değiştirmez).
- **D4 — Diller:** Uygulamanın tamamı en, pl, tr, ru, uk, be, uz (Latin), ky, tg, az (Latin). Yeni 6 dilin
  çevirileri taslaktır, ana dili konuşan biri gözden geçirmelidir (`tools/i18n/check_translation.py` yer
  tutucuları, çoğul biçimlerini ve kaçışları denetler). Başka bir dil (ör. `ka`) → telefonun dili.
- **D5 — Kapatılan ay:** Tutarlar yalnızca bu ekrandan yapılan son sunucu kontrolü başarılıysa görünür. Ekrana
  giriş ve öne dönüş (`ON_RESUME`), ay değişimi ve yenileme sunucuya sorar; başka bir aydan geri dönülen ay yeniden
  onaylanana kadar gizlidir; kontrol başarısızsa (ağ hatası dahil) önceki bordro gösterilmez, hata + yeniden dene
  gösterilir ve depo o ayı bellekten siler. Geç gelen eski bir yanıt iptal edilir. Hesap değişiminde
  `RealSessionData` depoyu temizler ve oturum sayacını artırır: önceki hesabın geç dönen yanıtı yeni hesabın ayına
  yazılmaz (`SESSION_EXPIRED`).
- **D6 — Yeni kalem türleri:** Backend enum'undaki `OtherDeduction` ve `PayrollCashSettlement` etiketlendi; bilinmeyen
  türler sunucunun verdiği adla gösterilir. Satırlardaki `displayName` (finans ödeme adı) eskisi gibi gösterilmez.
- **D7 — Metin:** `payroll_unpublished` artık "yayınlanmadı" değil "erişime açık değil" der (finans kapatmış da
  olabilir).

## Mesai başlatmanın geçici olarak kapatılması (14.12.2026)

Kullanıcı isteği: şoförlerin telefondaki *Mesai başlat* özelliği kaldırılsın; şoförler uygulamaya alıştıktan sonra yeniden açılacak.

- **M1 — Kapsam:** Kod silinmedi; yeni derleme bayrağı `app.shiftStart` (varsayılan `false`). Kapalıyken mesai "izlenmiyor"
  sayılır (`Shift.Unavailable`): *MESAİ BAŞLAT* / mesai bitirme, NFC etiketi ve günlük araç kontrolü görünmez, sefer
  işlemleri mesaiyi beklemez.
- **M2 — Kalanlar (varsayım):** Takograf kartı ve dinlenme alarmı (`app.driverShift=true`) çalışmaya devam eder. Alarm
  ekranında ve bildiriminde *Mesaiyi başlat* yoktur; baskın aksiyon *Alarmı kapat* olur, bildirime dokunmak yalnızca
  uygulamayı açar.
- **M3 — Ana ekran:** Mesai izlenmiyorken mesai satırı hiç gösterilmez ("Mesai takibi henüz bağlı değil" yazısı da yok).
- **M4 — Her cihazda kapalı (kullanıcı kararı 14.12.2026):** Mesai başlatma telefonda da tablette de yoktur; bayrak
  derleme düzeyindedir ve hiçbir derlemeye `-Papp.shiftStart=true` verilmez. Tablet derlemeleri takograf kartı ve
  dinlenme alarmı için `-Papp.driverShift=true` almaya devam eder.
- **M5 — Bekleyen kayıtlar:** Güncellemeden önce telefonda bekleyen mesai başlat/bitir kayıtları silinmez, gönderilmeye
  devam eder. Sunucuda açık kalan bir mesai uygulamadan bitirilemez; backend'in bunu kendiliğinden kapatıp kapatmadığı doğrulanmadı.

## Basit durak akışı (15.12.2026)

Kullanıcı isteği: şoför için kullanım basitleşsin; atanan iş duraklarıyla görünsün, durakta fotoğraflar çekilip tek
butonla tamamlansın, *sefere başla* vb. kalksın (`docs/32_SIMPLE_STOP_FLOW.md`).

- **B1 — Kabul adımı yok (kullanıcı onayladı, 15.12.2026):** Yeni atanan sefer, şoför onu açtığında uygulama tarafından kabul edilir
  (`POST accept`). Sunucu kabul edilmemiş sefere evrak ve adım kabul etmediği için başka yol yok. Sonuç: basit akışta
  seferi reddetme butonu yoktur; şoför *Ofise yaz* ile bildirir. Reddetme ekranı silinmedi.
- **B2 — Başlat adımı yok (varsayım):** Sunucunun `Start` adımı şoförün o seferdeki ilk adımında (ilk fotoğraf ya da
  ilk *TAMAMLADIM*) gönderilir; sefer açılınca değil, çünkü `Start` kalkış zamanını kaydeder ve başka sefer sürerken
  reddedilir.
- **B3 — Evrak kuralları sunucunun:** Hangi durakta ne çekileceği sunucunun slot listesinden gelir; uygulama yalnızca
  nerede soracağına karar verir. CMR yükleme/boşaltma durağında sorulur ve çekilmeden *TAMAMLADIM* çıkmaz (sunucu
  CMR'yi yalnızca son durakta zorunlu tutar; uygulama kullanıcı isteğiyle daha erken ister). CMR yoksa planlamacı
  zorunluluğu kaldırabilir.
- **B4 — Tek buton, çok konteyner:** *TAMAMLADIM* o durağın bütün konteynerlerini sırayla tamamlar; biri reddedilirse
  durur ve nedeni gösterir.
- **B5 — Kaldırılanlar:** Basit ekranda *Mola bildir*, işlem geçmişi, koordinat kopyalama ve reddetme yoktur.
  `-Papp.simpleTrip=false` ile eski ekran geri gelir.
- **B6 — Mühür numarası:** Kullanıcı exportta yalnızca mühür fotoğrafı istedi; sunucu ayrıca mühür numarası istediği
  için (docs/27) yükleme onayından sonra numara kartı gösterilmeye devam eder.
- **B7 — Çeviriler:** 12 yeni metin 10 dilde; pl/ru dışındaki yeni diller taslaktır (D4).
- **B8 — Evrak fotoğrafı denetimi (15.12.2026):** imza, tarih-saat, okunabilirlik ve CMR'deki konteyner numarası denetimi sunucuda yapılır varsayıldı (`docs/33_DOCUMENT_PHOTO_CHECK.md`, öneri). Hatalı sonuç yalnız uyarır, durağı engellemez (K1: kullanıcı kararı, 15.12.2026). Kapsam yalnız CMR (K2, onay bekliyor). Uygulanmadı.

## Sadeleştirme: belge geçmişi ve Haritada göster (15.12.2026)

Kullanıcı kararı: şoför için *Belgelerim*'deki belge geçmişi kafa karıştırıyor, ana sayfadaki *Haritada göster* gereksiz.

- **S1 — Belge geçmişi:** `driver` modülü olan hesapta *Belgelerim* yalnızca zorunlu belgeleri ve özeti gösterir; geçmiş
  ucu (`me/documents`) şoför için hiç çağrılmaz. Zorunlu belgenin dosyası `hrDocuments` ile açılmaya devam eder (F1'in
  yerini alır).
- **S2 — Şoför olmayan hesap (varsayım):** yalnızca `hrDocuments` modülü olan hesapta (ofis) *Belgelerim*'in tek içeriği
  bu listedir; kaldırılırsa ekran boş kalırdı, bu yüzden orada liste durur. Ofiste de kalkması istenirse *Belgelerim*
  ofis menüsünden tümüyle çıkar.
- **S3 — Haritada göster:** araç konumu satırı yalnızca yer adı (ya da koordinat) ve konumun yaşını yazar; düğme, harita
  uygulamasına geçiş ve metni kaldırıldı (V12'nin düğme kısmının yerini alır). Duraklardaki navigasyon düğmeleri aynen
  durur.

## Atölye stoku (17.12.2026)

Sözleşme: `docs/34_WORKSHOP_STOCK.md`. Backend dalı `feature/workshop-stock-simple` (DynamicONE, henüz yayında değil);
kaynak `docs/api/Mobile-Stock-Claude-Handoff.tr.md` ve `MobileStockApiController` (çelişkide controller esas alındı).
Kullanıcı kararı: ekranlar **çok basit** olacak; iş emri, fiyat, tedarikçi, raf sorulmaz.

- **K1 — Modül ve menü:** Ekran yalnızca `me.modules` içinde `workshopStock` gelince vardır (`AppSection.WORKSHOP_STOCK`).
  Kimin teknisyen olduğu sunucudadır; uygulama rol kararı vermez. `403 workshop_stock_access_required` gelirse liste ve
  formlar *erişim kaldırıldı* durumuna geçer (izin planlamadaki gibi).
- **K2 — Menüdeki yeri (varsayım):** Stok teknisyenin günlük ekranıdır, bu yüzden alt çubukta mesainin hemen yanında yer
  alır (öncelik 4, DOCUMENTS ile eşit; eşitlikte önce tanımlanan DOCUMENTS kazanır). Şoför modülü de olan hesapta dört
  günlük alan yerinde kalır, stok profil menüsünden açılır. Yalnızca stok modülü olan hesap doğrudan stok listesiyle açılır.
- **K3 — Yalnızca çevrimiçi (kullanıcı kararı):** Stok hareketleri telefonda kuyruğa alınmaz, çünkü stok çıkışı canlı
  stoğa karşı denetlenir. Yeni Room tablosu, liste önbelleği ve WorkManager işi yoktur; `CLAUDE.md` §4'ün bilinçli
  istisnasıdır (dorse onayı gibi). Bağlantı yoksa açık bir mesaj gösterilir ve form olduğu gibi kalır.
- **K4 — Tekrar gönderim:** Giriş/çıkış her kaydetme için bir `clientRequestId` (UUID) taşır. Yanıt alınamayan kayıt
  başarılı gösterilmez; **aynı form** yeniden gönderilince aynı kimlik gider, sunucu bir kez sayar. Form değişirse
  (yön, miktar, hedef, not) ya da sunucu kesin ret verirse (ör. `not_enough_stock`) sonraki deneme yeni kimlik alır.
  *Kaydet* yanıt beklerken ikinci dokunuş yok sayılır.
- **K5 — Üç ekran:** (1) Liste: arama kutusu, tek birincil aksiyon *Barkod okut*, ikincil *Yeni parça*; satırda ad, kod,
  stok + birim, *Azaldı* / *Bitti* rozeti (ikon + yazı + renk). (2) Parça: Stok girişi / Stok çıkışı seçimi, büyük − / +
  ve elle yazılabilen miktar, çıkışta *Nereye gidiyor?*, isteğe bağlı not, tek *Kaydet*, altında son hareketler.
  (3) Yeni parça: ad (zorunlu), barkod (okut ya da yaz), birim, stoktaki miktar. El kitabındaki ayrı "Parça" ve
  "Stok girişi / Stok çıkışı" ekranları tek ekranda birleştirildi (daha az adım).
- **K6 — Varsayılan yön (varsayım):** Parça ekranı *Stok çıkışı* ile açılır (atölyede günlük iş parça vermektir); stokta
  hiç yoksa *Stok girişi* ile açılır. Çıkışta hedef seçilmeden *Kaydet* etkin olmaz, yanlış dokunuş kayıt üretmez.
- **K7 — Nereye gidiyor?:** İlk satır tek dokunuşla *Atölye sarfı*; altında Dyna kodu veya plaka ile arama (en az 2
  karakter). Araç satırı "Dyna kod · plaka" ve o an atanmış şoförün adını ya da *Şoför atanmamış* yazısını gösterir;
  dorse satırı *Dorse* diye etiketlenir. Seçim sonradan *Değiştir* ile değiştirilir.
- **K8 — Barkod:** Mevcut CameraX kurulumu + `ImageAnalysis` + ZXing core (`com.google.zxing:core` 3.5.3, saf Java).
  ML Kit / Google Play Services yok (belge tarayıcıdaki S7 duruşu); çözümleme internetsizdir. Biçimler: QR, EAN-13,
  EAN-8, Code 128, Code 39. Telefon dik tutulduğunda çizgi kodlar karede yan durduğu için her kare bir de 90° çevrilerek
  denenir. Kamera izni yalnızca *Barkod okut*'a basılınca istenir; verilmezse elle yazma çalışır.
- **K9 — Okutulan kod:** Sunucunun `exact` alanı doluysa parça ekranı doğrudan açılır; `null` ise "Bu barkod kayıtlı
  değil" ve *Yeni parça olarak kaydet* (barkod dolu gelir). Arama başarısız olduysa (bağlantı yok) kod "kayıtlı değil"
  sayılmaz. `409 barcode_in_use` gelirse o parça adıyla gösterilir ve *Parçayı aç* önerilir.
- **K10 — Kayıt sonrası:** Form kapanır, liste sunucunun döndürdüğü yeni stokla "Kaydedildi. {parça}: stokta {miktar}"
  bildirimini gösterir; bildirimde *Geri al* vardır. Ayrıca parça ekranındaki son hareketlerde `canUndo` olan satırlarda
  *Geri al* (onay sorar). Stok telefonda hesaplanmaz, her zaman sunucunun yanıtı gösterilir; `not_enough_stock` gelince
  "Mevcut: {available}" yazılır ve form durur.
- **K11 — Miktar ve birim:** Sıfırdan büyük, en çok 100000, en çok 3 ondalık; virgül ya da nokta kabul edilir, − / +
  tam adımdır ve 1'in altına inmez. Yeni parçada miktar boş bırakılabilir (0). Birimler çevrilir (`pcs` → adet,
  `set` → takım, `l` → litre, `kg`, `m` → metre); bilinmeyen birim sunucunun yazdığı gibi gösterilir.
- **K12 — Gizlilik, dil, doğrulama:** DTO `toString`'leri şoför/teknisyen adını ve notu yazmaz; loglara kişisel veri
  yazılmaz. Metinler 10 dilde (`strings_stock.xml`); yeni 6 dilin çevirileri taslaktır (D4). JVM testleri: MockWebServer
  repository (arama, hedefler, hareketler, giriş/çıkış gövdeleri, çevrimdışı + aynı kimlikle tekrar, `409
  not_enough_stock`, `409 barcode_in_use`, `403`, geri alma, eski sunucu 404), ViewModel (çift dokunma, çevrimdışı form
  korunur, kimlik tekrar kullanımı, miktar kuralları, okutma, erişim kaldırıldı, geri alma), ZXing çözücü (5 biçim, yan
  duran kod), `AppShell`, Compose ekran testleri (`StockScreensTest`; `STOCK_QA_DIR` ortam değişkeni verilirse ekran
  görüntülerini de yazar). Kamera ile gerçek barkod okuma ve gerçek sunucuda uçtan uca deneme backend yayına çıkınca
  cihazda yapılmalıdır.
- **Açık noktalar (backend):** `docs/34` §7: `POST /parts` idempotent değil (barkodsuz parça çift oluşabilir); yeni parça
  yanıtında `movementId` hep `null`.

## Kurulum yasağı: şoför telefonuna hiçbir program yüklenemesin (24.12.2026)

Kullanıcı isteği: şoför telefonlarında Google Play Store dahil hiçbir yerden program yüklenemesin.

- **Y1 — Yöntem:** Yeni politika alanı `blockAppInstall` (docs/29 §10) → Android `DISALLOW_INSTALL_APPS`. Yalnızca
  cihaz sahibi (yönetime alınmış) telefonlarda geçerlidir. Mağazaları gizlemek (docs/29 §8) ayrı bir şeydir ve
  kalır: gizleme şoförün ne gördüğünü, bu alan telefona neyin gelebileceğini belirler.
- **Y2 — Sözleşme öneridir:** Alan backend'de yok; `backend/openapi.yaml` içinde "PROPOSED" diye işaretlidir. Sunucu
  alanı göndermeden hiçbir telefonda bir şey değişmez (eksik alan = `false`).
- **Y3 — Kendi güncellememiz:** Android bu kısıtı cihaz sahibine de uygular. Uygulama kendi güncellemesini kurmadan
  hemen önce kısıtı kaldırır; kurulum başarısız olursa ya da 5 dakikada yanıt gelmezse aynı süreçte, başarılı olursa
  yeni sürümün ilk check-in'inde geri koyar. Kurulum sürerken gelen check-in kısıtı geri koymaz.
- **Y4 — Bilinen sonuç (kullanıcıya bildirildi):** Yasak açıkken telefondaki diğer uygulamalar da güncellenmez
  (TomTom, WhatsApp, tarayıcı, WebView, Google Play hizmetleri). Güncelleme için ofis yasağı o telefonda geçici
  kapatır. Varsayım: bunun için ayrı bir "bakım penceresi" özelliği istenmedi, yapılmadı.
- **Y5 — Doğrulama:** Yalnızca JVM testleri (`DevicePolicyAndCredentialTest`, `AppUpdateTest`,
  `DeviceManagementRepositoryTest`, `MdmApiContractTest`). Cihazda denenmedi: sunucu alanı göndermeden uçtan uca
  denenemez. Sürüm numarası artırılmadı (0.11.0 / 28, QR kurulum çalışmasında kullanılıyor).

## Uygulamayı uzaktan silme (24.12.2026)

Kullanıcı isteği: cihaz yönetiminden, telefondaki istenen bir uygulama silinebilsin.

- **U1 — Yöntem:** Yeni komut `app.uninstall` (docs/29 §11), yükte paket adı. Cihaz sahibi şoföre sormadan kaldırır;
  uygulamanın telefondaki verisi de gider. Sözleşme öneridir, backend'de komut ve "Kaldır" düğmesi henüz yok.
- **U2 — Silinmeyenler (varsayım):** DynamicONE'ın kendisi, ana ekran uygulaması, telefon (arama) uygulaması ve
  sistem arayüzü hiçbir zaman silinmez (`protected`). Fabrikadan gelen uygulamaları Android sildirmez
  (`system_app`); onlar için gizleme (docs/29 §8) kullanılır.
- **U3 — Onay:** Telefonda onay sorulmaz. Yanlış dokunmaya karşı onay, ofisteki düğmede olmalıdır (docs/29 §11.3);
  silinen veri geri gelmez.
- **U4 — Doğrulama:** Yalnızca JVM testleri (`AppUninstallTest`): çift komut, cihaz sahibi değil, bozuk yük, korunan
  ve sistem uygulaması, gizli uygulama, sistemin hata yanıtları, zaman aşımı, yeniden başlatma. Cihazda denenmedi.

## Telefon kurulumunun otomatikleştirilmesi (25.12.2026)

Kullanıcı isteği: telefon kurulumunda Gmail hesabı ekleme, WhatsApp, Conroo ve Passify kurulumu, diğer
uygulamaların silinmesi otomatik olsun. Sözleşme: docs/29 §13 (öneri; backend'de hiçbiri yok).

- **T1 — Neyin otomatik olduğu:** Uygulama kurulumu (`app.install`) ve liste dışı uygulamaların kaldırılması
  (`apps.removeUnlisted`) elle dokunmadan yapılır. Google hesabı ve WhatsApp numara doğrulaması otomatik
  OLAMAZ: Android hiçbir uygulamaya (cihaz sahibi dahil) şifreyle hesap ekletmez; şifreyi sunucuda/uygulamada
  taşımak `CLAUDE.md` §8'e aykırıdır; SMS kodu WhatsApp'ın kendi ekranında girilir. Bunlar için uygulama adımı
  gösterir, ekranı açar ve sonucu ofise bildirir.
- **T2 — Uygulama adı koda gömülmedi:** Paket adları ve listeler ofisten gelir. Conroo ve Passify'nin paket
  adları ve APK dosyalarının nereden alınacağı bilinmiyor; uydurulmadı, teslim raporunda kullanıcıya soruldu.
- **T3 — APK kaynağı (varsayım):** Managed Google Play kullanılmıyor (kendi cihaz sahibi uygulamamız, EMM kaydı
  yok). Öneri: ofisin APK yüklediği "diğer uygulamalar" listesi. Yalnızca tek dosyalı APK kurulabilir; yalnızca
  Google Play'de bölünmüş paket olarak yayınlanan uygulama için dosyayı üreticisinden istemek gerekir. APK'yı
  dağıtma hakkı ofisin sorumluluğundadır.
- **T4 — Kaldırma bir komuttur, politika değil (varsayım):** Liste dışını silmek veri kaybettirir; her
  check-in'de kendiliğinden çalışan bir politika, ofisteki tek bir liste hatasıyla bütün telefonlarda WhatsApp
  verisini silebilirdi. Bu yüzden tek seferlik komut; liste boş ya da bozuksa hiçbir şey silinmez. DynamicONE,
  ana ekran, telefon uygulaması ve fabrikadan gelenler silinmez (fabrikadan gelenler docs/29 §8 ile gizlenir).
- **T5 — Google hesabı bildirimi:** Yalnızca uygulamadaki "Google hesabı ekle" düğmesiyle eklenen hesabın adı
  bilinir ve ofise gider. Ayarlardan eklenen ya da sonradan silinen hesabı uygulama göremez (bunun için rehber
  izni gerekirdi; istenmedi, eklenmedi). Hesap adı loglara yazılmaz.
- **T6 — Kurulum engeli:** `app.install` sırasında `blockAppInstall` (docs/29 §10) kendi güncellememizde olduğu
  gibi geçici kaldırılır, kurulum bitince geri konur; aynı anda iki kurulum varsa sonuncusu bitince.
- **T7 — Bölüm numarası:** docs/29'da QR kurulum §12 oldu; §10 (kurulum engeli) ve §11 (kaldırma) backend'in ve
  PR #8'in kullandığı numaralarda kaldı.
- **T8 — Doğrulama:** Yalnızca JVM testleri. Cihazda hiçbiri denenmedi (sunucu henüz göndermiyor); denenecekler
  docs/29 §13.7'de. Sürüm 0.12.0 (29); cihazlara yayınlanmadı.
- **T9 — Telefonda kalacak uygulamalar (kullanıcı kararı, 25.12.2026):** "telefonda aktif görünecek olanlar whatsapp
  conroo, passify, dynamicone, kamera, aramalar, map, mesajlar, kişiler, fotoğraflar yeterli". Paket adları
  üreticiye göre değiştiği için (kamera, telefon, mesajlar, kişiler, fotoğraflar) listeye elle paket adı yazılmadı:
  ofis, her telefonun bildirdiği uygulama listesinden bu on uygulamayı "görünür" işaretler; `apps.removeUnlisted`
  bu listeyi korur. Varsayım: kullanıcının saymadığı ama telefonun çalışması için gereken uygulamalar (ana ekran,
  Ayarlar, klavye, Sistem arayüzü, Play Hizmetleri) zaten silinemeyen sistem uygulamalarıdır; uygulama bunları
  "korumalı" sayar ya da yalnızca gizlenebilir. Kullanıcı kararı (25.12.2026): "Ayarlar uygulaması gizlensin".
  Kod değişikliği gerekmedi: Ayarlar korumalı listede değil, ofis onu görünür işaretlemezse uygulama denetimi
  gizler. Sıra önemli: Wi-Fi, Google hesabı ve ekran kilidi Ayarlar ekranlarını kullanır; bunlar bittikten sonra
  gizlenmeli, sonradan gerekirse ofis geçici olarak açar. Android'in Ayarlar'ı gizlemeyi her üreticide kabul
  ettiği ve hızlı ayarlar panelinin nasıl davrandığı cihazda doğrulanmadı.
- **T10 — Conroo ve Passify yalnız Google Play'de (kullanıcı bilgisi, 25.12.2026):** `app.install` yalnızca tek
  dosyalı APK kurar. Play bu uygulamaları bölünmüş paket olarak dağıtıyorsa bu yol yetmez; hangisi olduğu
  doğrulanmadı, bu yüzden "kurulur" denmedi. Seçenekler: (a) uygulamaya bölünmüş paket kurulumu eklemek
  (parçalar ofisin elindeki bir telefondan alınır), (b) tek dosyalı APK'yı üreticiden istemek, (c) bu iki uygulama
  için kurulum engelini kapatıp Play'den elle kurmak. Kullanıcı kararı (25.12.2026): "Conroo ve Passify'yi
  Play'den elle kuralım" — (c). Sonuçları: bu ikisi için `app.install` kullanılmaz; kurulum engeli (§10) bu
  ikisi kurulduktan sonra açılır, açıkken Play onları güncellemez; Play Store kurulum bitince gizlenir. Kurulum
  kartında "henüz telefonda yok" metni artık "ofis gönderir" demiyor. Kartın bu iki uygulamayı da listelemesi
  için sunucunun elle kurulan uygulamaları da `policy.setup.apps` içinde göndermesi gerekir (backend işinde).
- **T11 — Telefonların Google hesabı (kullanıcı bilgisi, 25.12.2026):** her aracın bir Google Workspace hesabı var:
  `<araç kodu>_<plaka>@dynamictransport.pl`, küçük harf (ör. `dyna16_pz2c166@…`). Sunucu beklenen hesabı elle
  listeden değil, telefonun eşlendiği aracın kodu ve plakasından türetir; ofis cihaz sayfasında başka bir hesap
  yazarsa o geçerli olur. Araçsız telefonda hesap beklenmez. Şifre hiçbir yerde saklanmaz ve istenmez; hesabı
  telefonda bir kişi ekler. Bilinen kısıt: bu hesaplar eklenirken telefonda ekran kilidi ister (24.12.2026,
  DYNA16); kilidi de ekleyen kişi kurar, uygulama kurmaz.
- **T12 — Varsayılan kişiler (kullanıcı isteği, 25.12.2026):** "default olarak bazı telefon numaralarını
  kaydedebilirsek süper olur". Numaralar koda gömülmedi ve uydurulmadı: liste ofis sayfasından yönetilecek
  (`policy.contacts`, docs/29 §13.6, sunucu tarafı öneri). Uygulama yalnız kendi yazdığı kişilere dokunur; şoförün
  kişilerini okumaz. Kişiler hesaba değil telefonun kendi rehberine yazılır (Google hesabı eklenmeden de dursun,
  hesaba yüklenmesin diye). Kullanıcı onayladı (25.12.2026): "Kişileri ofis sayfasından biz gireriz". Tek liste tüm telefon ve tabletler için; araca özel liste istenmedi. Sürüm 0.13.0 (30).
  Cihazda denenmedi.

## Kullanım videoları (docs/35, 26.12.2026)

- **H1 — Kullanıcı kararları (26.12.2026):** videolar emülatörde uydurma veriyle kaydedilir; uygulamanın içinde
  durur ama sunucudan gelir; sessizdir, açıklamalar yazıdır; ilk konular sefer akışı ile giriş ve ana ekran.
  Önizlemeden sonra: dokunulan yerler belli olmalı, videolar Türkçe ve Rusça olmalı. Dört video onaylandı.
- **H2 — Dile göre ayrı çekim:** videodaki ekran da dile göre değiştiği için "tek video, yazılar uygulama
  dilinde" düşüncesinden vazgeçildi. Uygulama listeyi kendi diliyle ister; o dilde çekim yoksa hangi çekimin
  verileceğine sunucu karar verir (öneri: İngilizce, yoksa ilk çekim). Şu an yalnız Türkçe ve Rusça var.
- **H3 — Kullanıcı kararı (27.12.2026): 50 GB, 100 GB'tan ayrıdır.** İki kota ayrı ölçülür: Almanya sınırı
  yalnızca Almanya'da kullanılan veriyi (toplam − yurt dışı), roaming sınırı yalnızca yurt dışında kullanılanı sayar.
- **H4 — Her sınır yalnızca kendi bölgesinde kapatır:** yurt dışı kotası dolan telefon Almanya'ya dönünce, Almanya
  kotası dolan telefon yurt dışına çıkınca hotspot'u yeniden kullanır (öteki kota dolmadıysa). Yurt dışı kullanımı
  okunamazsa tamamı Almanya'da kullanılmış sayılır.
- **H5 — Kullanıcı kararı (27.12.2026): operatörün ayı ayın 7'sinde başlar.** Dönem başlangıcını sunucu gönderir
  (`dataPeriodStart` = son 7'si, ofis saatiyle 00:00); uygulamada değişiklik gerekmez. Aynı dönem mevcut
  `mobileDataLimitMb` kotası için de geçerli olur.
- **H6 — Kayıt derlemesi:** emülatör kamerası 1280×960 verdiği için yalnız kayıtta kullanılan yerel derlemede
  fotoğraf çözünürlük eşikleri düşürüldü; depoya işlenmedi, şoförlerin kullandığı kural değişmedi.
- **H8 — İstenen dil (26.12.2026, sahadan bulgu):** sistem dili İngilizce olan bir telefonda (Hammer, Android 14) uygulama
  Türkçe iken Rusça videolar geldi: uygulama telefonun dilini gönderiyordu. 0.15.2'den beri uygulamanın kendi dili
  gönderilir; telefon dili yalnızca uygulamanın kendi dili yokken kullanılır. Emülatörde (API 37) hata
  yeniden üretilemedi; düzeltme o telefonda doğrulanmadı.
- **H7 — Sunucu (kullanıcı onayı 26.12.2026: "hepsini yap ve bitir şimdiden onaylıyorum"):** `help/videos` uçları ve ofis
  yükleme sayfası yazıldı (DynamicONE PR #1179). Ayrı yetki eklenmedi, cihaz yönetimi yetkileri kullanıldı; liste ve
  dosyalar dosya deposunda, veritabanı değişikliği yok. Dil yedeği: istenen dil, yoksa İngilizce, yoksa ilk çekim.
  Sürüm 0.15.0 (34). Emülatörde yerel sahte sunucuyla uçtan uca denendi (indirme, oynatma, adım düğmeleri,
  uçak modunda yeniden başlatma); gerçek telefonda ve gerçek sunucuda denenmedi.

## SIM kartı takibi (docs/29 §15, 27.12.2026)

- **S1 — Kullanıcı isteği (27.12.2026):** "Telefondan sim kartın çıkarıldığını nasıl anlarız?" sorusundan sonra
  "Sözleşme + uygulama" seçildi; backend ayrı bırakıldı. Sunucu tarafı öneridir (docs/29 §15.4), henüz yazılmadı:
  uygulama alanı gönderir, sunucu şimdilik yok sayar.
- **S2 — Telefon kendi başına tepki vermez:** alarm, ekran kilidi ya da şoföre uyarı eklenmedi; bu bir iş kuralı
  ve kullanıcı karar vermedi. Uygulama yalnızca kaydeder ve bildirir.
- **S3 — Kart numarası (ICCID) gönderilir:** "çıkarıldı" ile "başka kart takıldı" ayrımı için. Yalnızca cihaz sahibi
  olan telefonlar okuyabilir; şirket telefonu ve şirket hattı olduğu için gönderildi, günlüğe yazılmaz.
- **S4 — Operatör adı kartları ayırt etmek için kullanılmaz:** yurt dışında ad değişebildiği için sahte "değişti"
  kaydı üretirdi. Cihaz sahibi olmayan telefonda yalnızca "çıkarıldı / takıldı" bildirilir.
- **S5 — Olay saati fark edildiği andır:** telefon kapalıyken yapılan değişiklik uygulama açılınca fark edilir.
- **S6 — İlk bakış başlangıçtır:** cihaz kaydolduğunda yuvada ne varsa o kabul edilir, olay üretilmez.
- **S7 — Sürüm 0.16.0 (37)**, 0.15.2 hattının üstünde. Hiçbir telefonda denenmedi (docs/29 §15.5).

## Geliştirici modu engeli (docs/29 §16, 27.12.2026)

- **G1 — Kullanıcı kararı (27.12.2026):** "varsayılan engelli olsun, test telefonu hariç". Uygulama
  `policy.blockDebugging` gelince `DISALLOW_DEBUGGING_FEATURES` kısıtlamasını uygular; alan gelmezse hiçbir şey
  değişmez. Varsayılan ve test telefonu istisnası sunucu tarafındadır (öneri, docs/29 §16.3), henüz yazılmadı.
- **G2 — Test telefonu:** kabloyla geliştirme yapılan Hammer Iron 6 5G (`20250507794`) olarak yazıldı; başka bir
  cihaz da hariç tutulacaksa panelden kutusu kaldırılır.
- **G3 — Engel açıkken kabloyla erişim yok:** uzaktan yardım izni gibi kabloyla verilen ayarlar için engel o
  cihazda geçici kaldırılır. Cihazda denenmedi.

## Çok parçalı uygulama kurulumu (docs/29 §13.1, 27.12.2026)

- **P1 — Kullanıcı isteği (27.12.2026):** Zoom, Flitsmeister ve Phomemo telefonlarda olmalı; üçü de Google Play'den
  parçalı paket olarak geliyor (test telefonunda `pm path` ile görüldü). Kullanıcı "Parçalı kurulumu geliştir"
  seçeneğini seçti.
- **P2 — Tek arşiv, yeni uç yok:** parçalar sunucuda sıkıştırılmamış tek bir zip olarak saklanır ve mevcut indirme
  ucundan gelir; komuta yalnızca `format: "apks"` alanı eklendi. Böylece boyut ve özet denetimi tek dosya için
  olduğu gibi çalışır.
- **P3 — Arşive güvenilmez:** klasör, `.apk` olmayan dosya, aynı ad, boş dosya, sıkıştırılmış içerik ya da 64'ten
  fazla parça varsa hiçbir şey kurulmaz (`install_failed:invalid`).
- **P4 — Parçalar alındıkları telefona göredir:** işlemci (arm64), ekran yoğunluğu ve dil parçaları test
  telefonundan (Hammer Iron 6 5G) gelir. Şoför telefonlarının hepsi arm64 olduğu için kurulması beklenir; Samsung
  A26 üzerinde denenmedi.
- **P5 — Yalnız Wi-Fi kuralı eklenmedi:** kullanıcı istemedi; 170–300 MB'lık indirme telefonun o anki bağlantısıyla
  yapılır. İstenirse ayrı bir kural olarak eklenir.
- **P6 — Sürüm 0.17.0 (38)**, 0.16.0 hattının üstünde. Sunucu parçalı paketi yalnızca 38 ve üstü sürüme gönderir.

## Kota içinde hotspot (docs/29 §17, 27.12.2026)

- **H1 — Kullanıcı kararı (27.12.2026):** hotspot'a izin verilecek, ama hatların aylık kotası aşılmamalı: Almanya
  için 100 GB, Avrupa roaming için 50 GB.
- **H2 — Kota dolunca yalnızca hotspot kapanır:** telefonun kendi uygulamaları (DynamicONE, harita, WhatsApp)
  internetini korur. Uygulamaların da kesilmesi ayrı bir karardır (mevcut `mobileDataLimitMb`, docs/29 §6.2).
- **H3 — 50 GB, 100 GB'ın içinde sayıldı:** toplam sınır yurt içi + yurt dışı kullanımın tamamını sayar. Güvenli
  taraf budur (erken kapatır, geç değil). Tarife "100 GB Almanya + ayrıca 50 GB roaming" ise kural değişmeli;
  kullanıcıya soruldu.
- **H4 — Roaming sınırı yalnızca yurt dışındayken kapatır:** yurt dışı kotası dolan telefon Almanya'ya dönünce
  hotspot'u yeniden kullanır (toplam sınır dolmadıysa).
- **H5 — Ay, takvim ayıdır:** mevcut `dataPeriodStart` (ayın ilk günü). Operatörün fatura dönemi başka günde
  başlıyorsa sunucu o tarihi göndermeli; kullanıcıya soruldu.
- **H6 — Ölçüm telefonun kendi sayacıdır,** 15 dakikalık check-in aralığıyla. Operatörün sayacıyla küçük fark
  olabilir; bu yüzden sınırların kotanın biraz altında (ör. 95 / 45 GB) tutulması önerildi. Değerler sunucudan
  gelir, uygulamada sabit sayı yoktur.
- **H7 — Şoföre bir bildirim:** hotspot kota yüzünden kapanınca nedenini söyleyen tek bildirim gösterilir.
- **H8 — Sürüm 0.18.0 (40)**, 0.17.1 hattının üstünde. Sunucu tarafı yazılmadı; hiçbir telefonda denenmedi
  (docs/29 §17.5).

## Android 6 araç tabletleri: TomTom PRO 8275 (docs/29 §18, 27.12.2026)

- **A1 — Kullanıcı kararı (27.12.2026):** "TomTom PRO 8275 tabletler için bir şey yapamaz mıyız? Onlarda Android
  sürümü düşük" → deneme derlemesi tablette çalışınca "Düzgün yap". Uygulamanın alt sınırı Android 8'den (sdk 26)
  Android 6'ya (sdk 23) indirildi. Sprint 1 kararı 3 (minSdk 26) bununla değişti.
- **A2 — Tarih/saat kodu desugaring ile gelir:** `java.time` Android 8'den önce yoktur; `desugar_jdk_libs` eklendi.
  Tek APK olduğu için bu kütüphane her Android sürümünde kullanılır (APK yaklaşık 2 MB büyüdü).
- **A3 — Navigation 2.10 alt sınırı zorlandı:** kütüphane sdk 24 ister; manifestte `tools:overrideLibrary` ile
  geçildi. Navigation'ın eski sürümüne dönmek tüm cihazları etkilerdi; bu yol yalnızca Android 6 cihazları etkiler.
  PRO 8275 üzerinde giriş, ana sayfa, sekmeler ve cihaz yönetimi ekranı arasında geçiş denendi. Navigation
  yükseltilirken Android 6 tablette yeniden denenmeli.
- **A4 — Android 6'da çalışmayanlar (sistem sınırı, uygulamada kapalı):** ofisin dokunarak yardımı (ekran yalnızca
  izlenir; "Aç" kartı gösterilmez), cihaz sahibi olsa bile yeniden başlatma komutu (`unsupported` /
  `android_too_old`), dorse etiketi taraması, kilit ekranı için ayrı duvar kâğıdı, SIM yuvası durumu, yurt dışı veri
  ayrımı (roaming ölçümü). Depolama kontrolünde temizlenebilir önbellek sayılmaz, boş alan esas alınır.
- **A5 — Push'suz cihaz sorar:** PRO 8275'te Google Play servisleri yoktur, push gelmez. Böyle bir cihaz, uygulama
  süreci yaşadığı sürece dakikada bir ofisle iletişim kurar (hızlı check-in: komutlar, oturum aç/kapat), şoförün
  mesajlarını ve (günlük mesai açıksa) takograf özetini okur. Süreç kapalıyken 15 dakikalık check-in devam eder.
  Aralık (60 sn) uygulamada sabittir; sunucudan gelen bir değer yoktur.
- **A6 — Push'suz cihaza ulaşmayanlar (sözleşme eksiği, uydurulmadı):** uyandırma çağrısı (docs/25) ve yol
  fotoğrafı isteği (docs/24) yalnızca push'un taşıdığı kimlikle okunabiliyor; "bekleyenleri listele" ucu yok. Öneri:
  ikisinin de `mdm/check-in` cevabında komut olarak gelmesi ya da `GET me/wake-up-calls?open=true` benzeri bir uç.
  Karar bekliyor.
- **A7 — Eski cihazlar için ikon:** uyarlanabilir ikon Android 8 ister; Android 6/7 için beyaz zeminli kare ve
  yuvarlak PNG ikonlar `tools/icons/make_legacy_launcher_icons.py` ile mevcut ön plan görselinden üretildi.
- **A8 — Sürüm 0.19.0 (41)**, 0.18.0 hattının üstünde. PRO 8275 `OJ5477I02413` (Dyna19) üzerinde denendi: kurulum,
  cihaz yönetimine bağlanma, ofisten oturum açma, ana sayfa ve sekmeler. Denenmeyenler: gerçek sefer akışı,
  fotoğraf/evrak çekimi, mola alarmı, ekran izleme oturumu. Tabletin belleği 1 GB'dır; kurulum birkaç dakika sürer.

## Tam yönetimde olmayan cihazlarda güncelleme: şoför onaylar (docs/29 §5.4, 27.12.2026)

Kullanıcı kararı (27.12.2026): PRO 8475 tabletler cihaz sahibi yapılamadığı için (üretici yazılımı ikinci kullanıcının silinmesine izin vermiyor, `NM6322W01519` üzerinde denendi) güncelleme şoförün onayıyla kurulacak.

- B1. Onay ekranı Android'in kendi kurulum sorusudur; uygulama ayrı bir onay ekranı çizmez. Şoför bildirime dokunur, sonra "Yükle"yi seçer: iki dokunuş. İlk seferde Android ayrıca "bu kaynaktan yüklemeye izin ver" ekranını gösterir.
- B2. Soru kendiliğinden açılmaz, yalnızca kalıcı bir bildirim gösterilir: şoför o an araç kullanıyor olabilir (CLAUDE.md §1). İstisna: bildirimler kapalıysa ve Android 10'dan eskiyse soru doğrudan açılır, yoksa güncelleme hiç görünmezdi.
- B3. Bekleme süresi için yeni bir kural uydurulmadı: komutun sunucudaki ömrü (24 saat, §5.1) kadar beklenir.
- B4. Şoför "İptal" derse komut `install_failed:aborted` ile biter ve yeniden sorulmaz; ofis yeniden gönderebilir.
- B5. Sunucu tarafı yazılmadı: ofis bugün tam yönetimde olmayan cihaza `app.update` göndermiyor ("Remote install only works on fully managed phones"). Sözleşme önerisi docs/29 §5.4'te; o yapılmadan akış cihazda uçtan uca denenemez.

## Uzaktan yardım varsayılan açık, şoför kapatamaz (docs/29 §4.3, 28.12.2026)

Kullanıcı kararı (28.12.2026): uzaktan yardım (erişilebilirlik hizmeti) yönetilen cihazda varsayılan açık olmalı, şoför kaldıramamalı.

- U1. Android hiçbir uygulamaya, cihaz sahibine bile, bu hizmeti kendi açma yetkisi vermez; tek yol adb ile verilen `WRITE_SECURE_SETTINGS`. İzin varsa uygulama hizmeti kendisi açar ve kapatılınca anında geri açar. İzin yoksa tam ekran "Uzaktan yardımı aç" adımı gösterilir.
- U2. Kural yalnızca ofise bağlı (enrolled) cihazda geçerlidir; bağlı olmayan cihaza dokunulmaz. Android 6 tabletlerde dokunma zaten yapılamadığı için sorulmaz.
- U3. Kaçış yolu: şoför ayarlara bir kez gidip hizmet hâlâ kapalı döndüyse "Şu an açamıyorum" ile uygulamaya girebilir; uygulama yeniden başlayınca tekrar sorulur. Gerekçe: ayarları hizmeti açmayı reddeden bir telefon şoförü seferinden alıkoymamalı (CLAUDE.md §1). Kullanıcı isterse bu düğme kaldırılır.
- U4. Ekran yine yalnızca şoförün kabul ettiği oturumda izlenir/kullanılır; onay kuralı değişmedi.
- U5. Sahadaki telefonlarda (Dyna28 dahil) izin yok: şoför adımı bir kez elle yapar. Kalıcı kilit için telefona bir kez kabloyla izin verilmesi gerekir.

## Bağlantı raporu ve veri dolaşımı (docs/29 §19, §20, 28.12.2026)

Kullanıcı isteği: şoförler "internet çekmiyor" diyor, suç uygulamaya kalıyor; ofis internetin çalışıp çalışmadığını anlık görebilmeli. Aynı gün: "tüm telefonlarda roaming açık olması gerekiyor".

- V1. "Anlık doğrulama" yeni bir komut değil, bilinen `sync` komutudur: cihaz saniyeler içinde bağlanır ve o anki bağlantı durumunu gönderir. Cevap gelmemesi de bir sonuçtur (telefonda internet yok ya da kapalı); nedeni sonradan kesinti kaydından okunur.
- V2. 30 saniyeden kısa kesintiler kaydedilmez (baz istasyonu / Wi-Fi geçişi). Eşik benim seçimim; yolda gürültü çıkarırsa değiştirilir.
- V3. Kesintinin nedeni başladığı andaki durumdur, sonradan değiştirilmez.
- V4. Telefonun interneti çalışırken (Android'in kendi denetimi) ofise bağlanamama `server_unreachable` olarak ayrı kaydedilir: DynamicONE'ı gösteren tek neden budur.
- V5. Şoföre yeni bir ekran ya da uyarı eklenmedi; şoförün kendi yapabileceği "bağlantı testi" ekranı istenmedi, yapılmadı.
- V6. Veri dolaşımı yalnızca tam yönetimdeki (device owner) telefonlarda uygulama tarafından açılır; ofis o cihazda "veri dolaşımını engelle" kutusunu işaretlemişse açılmaz. Şoförün anahtarı kapatması engellenmez (Android'de yalnızca tüm mobil ağ ayarlarını kilitleyen kısıt var, istenmedi); sonraki bağlantıda yeniden açılır.
- V7. (29.12.2026) V6'daki yöntem çalışmıyor: Android 10'dan beri telefon SIM başına ayrı bir anahtar tutuyor, cihaz sahibinin yazabildiği ayar o anahtar değil (Dyna31 ve Hammer Test'te görüldü). Kullanıcı kararı (29.12.2026): "Uygulama kendisi açsın". Uygulama uzaktan yardım hizmetiyle telefonun dolaşım sayfasını açar, anahtara ve "izin ver" sorusuna dokunur, geri döner (0.22.2).
- V8. Sayfa yalnızca ekran açık ve kilitsizken, görüşme yokken açılır; şoför sayfayı yaklaşık iki saniye görür. Bu koşullar benim seçimim: kilitli ekranda sayfa kullanılamaz, görüşmede Android sayfayı gri gösterir.
- V9. Uygulamanın kullanamadığı bir sayfa (farklı düzen, gri anahtar) altı saat yeniden açılmaz; süre benim seçimim, amaç şoförün ekranına her 15 dakikada ayar sayfası gelmemesi.
- V10. Mobil veri anahtarına dokunulmaz: istenmedi. Dolaşım açık olsa da mobil verisi kapalı telefonun Wi-Fi dışında interneti olmaz.

## Mobil veri anahtarını da uygulama açar (docs/29 §20, 29.12.2026, 0.22.4)

Bulgu (29.12.2026): sıfırlanıp yeniden kurulan Dyna01'de (Hammer Iron V) uzaktan yardıma izin verildiği an dolaşım açıldı, mobil veri kapalı göründü. Telefonun kendi kaydı ve iki tekrar, uygulamanın yalnızca dolaşım satırına dokunduğunu gösterdi; mobil veri bu modelde fabrika ayarı olarak kapalı başlıyor (çıkarım: telefon genelindeki varsayılan 0, SIM için kayıtlı değer yokken telefon kapalı okuyor; başka bir sıfırlamayla kanıtlanmadı). Kullanıcı kararı: "Evet, açsın". V10 bununla geçersiz.

- Z1. Ofiste bunun için ayar yok: tam yönetimli (device owner) her telefonda mobil veri açık tutulur. Gerekçe benim: mobil verisi kapalı araç telefonuna yolda ulaşılamaz. Şoför kapatırsa bir sonraki ekran açılışında ya da bağlantıda yeniden açılır.
- Z2. SIM kartı olmayan cihazda sayfa açılmaz.
- Z3. Android 12 ve sonrasında "mobil veri anahtarı" artık anahtarın kendisinden okunur (kullanıcı nedeni); ofisteki "Mobile data switch" satırı da bunu gösterir. Eskiden veriyi başka bir şey kapatsa da "kapalı" görünürdü.
- Z4. Anahtar açık görünürken telefon kapalı bildiriyorsa dokunulmaz (dokunuş kapatırdı); bu bir başarısızlık sayılır ve sayfa altı saat açılmaz.
- Z5. Sayfadan çıkış: yalnızca uygulamanın açtığı sayfa ya da soru öndeyken geri gidilir. Şoför zaten telefon ayarlarındaysa ve öndeki sayfa uygulamanınki değilse hiç geri gidilmez.
- Z6. Dyna01'de kabloyla üç durumda görüldü (ana ekran, erişilebilirlik sayfası, arka planda açık ağ sayfası). Görülmedi: Samsung, iki SIM'li telefon, Xiaomi (Dyna24'te dolaşım dokunuşu bugün de çalışmıyor).

## Kopan güncelleme indirmesi kaldığı yerden sürer (docs/29 §5.2.1, 29.12.2026)

Bulgu (29.12.2026): mobil verideki (EDGE) tam yönetimli iki TomTom PRO 8275 tableti 0.22.1 ve 0.22.2 için "indirilemedi" cevabı verdi; aynı model tablet ofis Wi-Fi'ında 0.22.2'yi dakikalar içinde kurdu. Kullanıcı kararı: "İndirmeyi düzelt".

- Y1. Sunucu bugün `Range` başlığını bilmiyor, her istekte dosyanın tamamını gönderiyor. Bu yüzden uygulama tarafı tek başına hiçbir şeyi hızlandırmaz; sunucu işi docs/29 §5.2.1'de sözleşme önerisi olarak yazıldı, uç uydurulmadı.
- Y2. Aynı komut içinde yeniden deneme sayıları benim seçimim: 5 saniye ara, en çok 20 deneme, art arda 3 denemede yeni bayt gelmezse bırakılır.
- Y3. Deneme sonunda dosya öncekinden kısa kalırsa (sunucu baştan göndermiş demektir) uygulama hemen bırakır. Gerekçe: SIM'in verisini aynı ilk baytlara harcamamak; dolaşımda bu para demek.
- Y4. Yarım dosya yalnızca bağlantı koptuğunda ya da sistem bağlantıyı durdurduğunda saklanır; 404/401, disk hatası ve sağlama uyuşmazlığında silinir. Başka bir sürüm duyurulursa eski yarım dosya silinir.
- Y5. Yalnızca uygulamanın kendi güncellemesi kaldığı yerden sürer; başka uygulamaların APK'sı (docs/29 §13.1) ve duvar kâğıdı bu değişikliğin dışında bırakıldı (istenmedi; en küçük değişiklik).
- Y6. 0.22.3'ü indirecek olan yine eski sürümdür ve o `Range` göndermez: bugün dosyayı bütün indiremeyen cihazın bir kez daha Wi-Fi'a (ya da kabloya) ihtiyacı var.
- Y7. Cihazda doğrulanmadı; davranış yalnızca testlerde çalıştırıldı.

## Kamera görünümü (docs/29 §21, 30.12.2026, 0.23.0)

- K1: Kamera (LookCam Wi-Fi mini kamera) Android'e kamera olarak görünmediği için görüntü telefonun ekranından
  alınır; kamera görünümü mevcut uzaktan oturumun (docs/29 §4) kendisidir. Kullanıcıya soruldu, itiraz gelmedi.
- K2: Onay değişmedi: oturumu telefonun başındaki kişi kabul eder. Kimse dokunmadan başlayan yayın kullanıcının
  kararına bırakıldı.
- K3: Ses tek yönlüdür (ofis → telefon). Telefonun mikrofonu kullanılmaz; kullanıcı yalnızca ofisten ses
  göndermeyi istedi.
- K4: Ses medya olarak çalınır (kulaklık varsa kulaklıktan, yoksa hoparlörden) ve telefonun medya ses düzeyine
  uyar; uygulama ses düzeyini değiştirmez.
- K5 (0.23.1): Kameranın internetsiz Wi-Fi'ında uygulama yalnızca kendi bağlantılarını mobil veriye taşır; diğer
  uygulamalara ve telefonun Wi-Fi ayarına dokunmaz. Bildirim gelemediği için komutlar 20 saniyede bir sorulur
  (oturum isteğinin 90 saniyelik süresine yetişmek için benim seçtiğim aralık).

## Liman giriş sınavı çalışma rehberi (docs/36, 0.24.0, 2026-12-30)

- L1: Kullanıcı kararı: kartlar + deneme sınavı; sorular İngilizce ve Almanca, altında Türkçe veya Rusça çeviri.
  "İngilizce ve Almanca"yı aynı anda değil, şoförün seçtiği tek sınav dili olarak uyguladım (üç metin üst üste
  telefonda okunmuyor); seçim bölüm listesinin üstünde.
- L2: Rehberde yalnızca doğru cevaplar var. Deneme sınavının yanlış şıklarını (soru başına iki) ben yazdım; Almanca
  ve Rusça metinler de benim çevirim. Hiçbiri o dili bilen biri tarafından gözden geçirilmedi.
- L3: Sorular uygulamayla gelir, ilerleme yalnızca cihazda durur; ofis kimin çalıştığını görmez. Sunucu tarafı
  istenmedi, sözleşme önermedim.
- L4: Deneme sınavı 20 soru, geçme notu yok (terminalin barajını bilmiyoruz). Sınavda yanlış yapılan soru
  kartlarda yeniden "bilinmiyor" olur.
- L5: Giriş yalnızca `driver` modülü olan hesapların profilinde; araç tabletinde de görünür. Uygulama aracın
  hareket edip etmediğine bakmaz, yalnızca "araç park halindeyken çalış" notunu gösterir.
- L6: Rehberin tarihli cümleleri (ör. "17 Ağustos 2026'dan itibaren") olduğu gibi alındı; içeriği güncellemek
  kullanıcının işi.
- L7 (0.24.1, 2026-12-30): Kullanıcı L1'deki tek sınav dili seçimini onayladı ve Hollandacayı üçüncü sınav dili
  olarak istedi. Hollandaca metinler İngilizceden benim çevirim; terminallerin kendi Hollandaca sınav metniyle
  karşılaştırılmadı ve Hollandaca bilen biri tarafından gözden geçirilmedi.

## Tam ekran güncelleme onayı (docs/29 §5.4, 0.25.0, 2026-12-31)

- G1: Kullanıcı kararı: cihaz sahibi olmayan cihazlarda (PRO 8475) güncelleme onayı tam ekran açılır, "Şimdi
  güncelle" ve "Sonra" vardır, "Sonra"dan sonra yeniden sorar.
- G2: Yeniden sorma aralığı 30 dakika: benim seçimim, kullanıcı süre söylemedi. Geri tuşu "Sonra" sayılır.
- G3: Ekran başka uygulamanın (navigasyon) üstüne de açılır; uygulama aracın hareket edip etmediğine bakmaz,
  metinde "araç park halindeyken yap" yazar. Ekran kilidini açmaz, kapalı ekranı uyandırmaz.
- G4: Android 10+ cihaz sahibi olmayan cihazlarda sistem arka plandan ekran açtırmayabilir; orada bildirim kalır
  (denenmedi). PRO 8475 Android 9, PRO 8275 Android 6: ikisinde de kısıt yok.

## Dinlenme alarmı ofisten açılır, varsayılan kapalı (docs/29 §22, 0.26.0, 2026-12-31)

- R1: Kullanıcı kararı: dinlenme (uyandırma) alarmını ofis uzaktan kapatıp açabilir; varsayılan kapalıdır, ofis
  istediği cihazda açar.
- R2: Anahtar cihaz başınadır (`policy.restAlarm`), şoför başına değil: kullanıcı "telefon ve tabletlerde" dedi.
  Hem telefonu hem tableti olan şoförü yalnızca ofisin açtığı cihaz uyandırır. Benim yorumum.
- R3: Cihaz yönetimine kayıtlı olmayan (elle kurulmuş) telefonlarda alarm kapalıdır ve açılamaz: ofisin ulaşacağı
  bir ayar yok. Benim seçimim; gerekirse şoför hesabına bağlı ikinci bir anahtar ayrı bir sözleşme ister.
- R4: Kapalıyken takograf kartı kalır; yalnızca alarm satırı ve profildeki "Uyandırma alarmı" girişi gizlenir.
  Şoföre "alarm kapalı" yazısı gösterilmez.
- R5: Tam yönetimde olmayan (Limited) tabletler de anahtara uyar: cihaz sahibi yetkisi gerekmez.
- R6: Backend tarafı (alan, cihaz sayfasındaki kutu) bu sürümde yok; o yayınlanana kadar 0.26.0 kurulan her
  cihazda alarm kapalıdır.

## Yakında duyulan şase önerisi (01.01.2027)

Kullanıcı isteği: sefer başlarken uygulama bir şase yakaladıysa "bu şase görünüyor, doğru mu" desin; değilse
şoför istediği şaseyi seçebilsin. Örnek ekran onaylandı ("Bu haliyle geliştir"). Sözleşme: docs/20.

- H1: Soru, mevcut şase (dorse) onayı adımında, sefer başlamadan hemen önce sorulur; başlamış seferde
  şase değiştirilemediği için sonrasında sorulmaz. Benim seçimim, örnek ekranla birlikte onaylandı.
- H2: Hangi şasenin sorulacağına sunucu karar verir (listenin ilk kaydı, en güçlü sinyal). Uygulama sinyal
  değerini yorumlamaz; eşik değişirse yeni sürüm gerekmez.
- H3: Sunucu son 5 dakikada duyulanları verir; kaynak seferin aracındaki cihaz ya da şoförün oturum açtığı
  cihazdır. 5 dakika benim seçimim: garaj testinin sayılarıyla değişebilir.
- H4: "Uzak" sinyalli bir şase de sorulur (yandaki park etmiş şase olabilir). Bu yüzden onay hep şoförde
  kalır; otomatik onay yoktur.
- H5: Sorulan şase duyulmaya devam ettikçe değişmez (yanlış dokunmayı önlemek için). Benim seçimim.
- H6: Türkçe arayüzde "Dorse" yerine "Şase" yazıldı (yalnızca bu adımın metinleri). Mesai, stok ve sefer
  özetindeki "dorse" sözcükleri değişmedi.
- H7: Azerbaycanca, Kırgızca, Tacikçe ve Özbekçe yeni metinler gözden geçirilmedi.
- H8: Cihaz yönetiminde olmayan ya da şase cihazı duymayan telefonlarda liste her zaman "Yakında şase
  duyulmadı" uyarısıyla açılır.

## Xiaomi Güvenlik uygulaması gizlenmez (docs/29 §8.3, 0.27.1, 01.01.2027)

- X1: Xiaomi telefonlarda "Veri dolaşımı" sayfası Güvenlik uygulamasının (`com.miui.securitycenter`) içindedir;
  uygulama gizliyken satır sayfayı bulamıyor ve ayarlar kapanıyordu (Dyna24'te görüldü). Bu uygulama artık
  hiç gizlenmez ve ofisten kaldırılamaz. Yalnızca bu tek paket eklendi; başka üreticilerde benzeri görülmedi.
- X2: Güvenlik uygulamasının simgesi şoförün ana ekranında görünür (temizleyici, pil, izinler de içinde).
  Gizlemenin bedeli ayarların bozulması olduğu için benim seçimim.
- X3: Uygulamanın roaming anahtarını kendisinin açması bu Xiaomi sayfasında hâlâ çalışmıyor; bu değişiklik
  yalnızca sayfanın açılabilmesini sağlar.


## Kısıtlı cihazlarda da şirket duvar kağıdı (docs/29 §6.3, 0.27.2, 01.01.2027)

- W1: Kullanıcı isteği (01.01.2027): cihaz sahibi olmayan ("Kısıtlı") telefon ve tabletler de şirket duvar
  kağıdını alır. Duvar kağıdını koymak rol gerektirmez; yalnızca şoförün değiştirmesini engellemek gerektirir.
- W2: Kısıtlı cihazda şoför duvar kağıdını değiştirebilir. Uygulama bunu fark edip geri koymaz; şirket duvar
  kağıdı ancak ofis yeni bir görsel yüklediğinde yeniden gelir. Her bağlantıda yeniden koymak benim
  seçmediğim yol: gereksiz indirme ve ekran titremesi olurdu.
- W3: Sunucuda değişiklik gerekmedi: duvar kağıdı her cihazın ilkesinde zaten var, bildirilen kimlik saklanıyor.


## Ofisten A4 yazıcıya PDF yazdırma (docs/29 §23, 0.28.0, 02.01.2027)

- P1: Kullanıcı isteği (02.01.2027): ofis Cihaz yönetimi sayfasından bir PDF seçer, aracın tableti yanındaki
  Fichero A4 termal yazıcıya (FICHERO_6181) Bluetooth ile basar. Şoför tablette hiçbir şey yapmaz.
- P2: Yazıcının dili üreticiye özeldir ve belgesi yoktur. Gönderilen baytlar üçüncü kişilerin çözümlemesinden
  (gueritta/fichero-protocol-re) alınan bilgidir. O depoda lisans yok: kod kopyalanmadı, bilgiye göre yeniden
  yazıldı. Gerçek yazıcıda henüz tek sayfa basılmadı.
- P3: Yazıcı kâğıt bitti / kapak açık bilgisini vermiyor. Bu yüzden sonuç "yazıcıya gönderildi" anlamına
  gelir, "kâğıda basıldı" anlamına gelmez. Ofis sayfasının metni buna göre yazılmalı.
- P4: Sınırlar benim seçimim: PDF en çok 20 MB, kopya 1–5, bir komutta en çok 30 yaprak. Kâğıt ve pil
  şoförün elinde olduğu için düşük tuttum; değişebilir.
- P5: Yarıda kesilen yazdırma yeniden başlatılmaz ("interrupted"); kâğıt çıkmış olabilir. Yeniden basmak
  ofisin kararıdır. Başarısızlıkta çıkan yaprak sayısı sonuca eklenir.
- P6: Cihaz sahibi olmak gerekmez. Bluetooth iznini cihaz sahibi kendine verir; kısıtlı cihazda izin bir kez
  USB'den açılan deneme ekranında istenir.
- P7: Yazıcıyı havada aramak için konum izni alınmaz. Şase cihazlarını dinleyen tabletlerde arama çalışır;
  diğerlerinde yazıcının tabletin Bluetooth ayarlarında eşleştirilmiş olması gerekir.
- P8: Gri ve renkli alanlar siyah nokta desenine çevrilir (Floyd–Steinberg). Yatay sayfa kâğıdı doldurması
  için çeyrek tur döndürülür. İkisi de benim seçimim.
- P9: Deneme sayfasında cümle yoktur (cetvel, gri tonlar, harfler); bu yüzden çevirisi de yoktur. Deneme
  ekranı uygulamanın bir ekranı değildir, yalnızca USB kablosundaki bilgisayar açabilir; satırları teknisyen
  içindir ve çevrilmedi.
- P10: "Deneme sayfası yazdır" komutu (print.test) istenmedi, ben ekledim: ofisin yazıcının çalıştığını
  şoföre sormadan görebilmesi için.

## Bluetooth hep açık (02.01.2027)

Kullanıcı kararı: telefonlarda ve tabletlerde Bluetooth kendiliğinden açık olsun, ofis açıp kapatabilsin.
Sözleşme: docs/29 §24.

- B1: Ayar cihaz başınadır (`policy.bluetoothOn`) ve varsayılan açıktır; alanı bilmeyen eski sunucu da "açık"
  sayılır. Böylece 0.29.0 kurulan her kayıtlı cihazda backend beklenmeden Bluetooth açık tutulur.
- B2: Şoför kapatırsa uygulama birkaç saniye içinde geri açar. Şoförün Bluetooth ayarlarına girmesi
  engellenmez (araç kiti ve yazıcı eşleştirmesi için). Benim seçimim.
- B3: Ofis "kapalı" derse uygulama Bluetooth'u bir kez kapatır, sonra şoföre bırakır (kapalı tutmaz). Benim
  yorumum: "açıp kapatabilmeliyiz" zorla kapalı tutmak anlamına gelmiyor diye okudum.
- B4: Android 13 ve üstünde cihaz sahibi olmayan (sınırlı yönetimdeki) cihazlarda Android buna izin vermez;
  bu cihazlar yalnızca durumu bildirir.
- B5: Cihaz yönetimine kayıtlı olmayan telefonlara dokunulmaz.
