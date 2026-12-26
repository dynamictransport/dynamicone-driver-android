# 35 — Kullanım videoları ("Nasıl kullanılır")

Durum (26.12.2026): uygulama tarafı 0.15.0; sunucu tarafı yazıldı ve ana dala birleşti
(dynamictransport/DynamicONE PR #1179, sunucu belgesi `docs/105_HelpVideos.md`). Sunucuda video yokken uygulamada
hiçbir şey görünmez (bkz. §4).

## 1. Amaç

Şoförler (ve diğer modüllerin kullanıcıları) uygulamanın nasıl kullanılacağını telefonda, uygulamanın içinde
kısa videolarla görür. Kullanıcı kararları (26.12.2026):

- Videolar emülatörde, gerçek kişi/müşteri verisi olmadan kaydedilir.
- Videolar uygulamanın içinde durur ama **sunucudan** gelir: yeni video ya da düzeltme için yeni APK gerekmez.
- Videolar **sessizdir** ve dokunulan yer her dokunuşta halkayla işaretlenir.
- Videolar **dile göre ayrı çekilir**: videodaki uygulama ekranı da o dildedir. İlk diller Türkçe ve Rusça.
- Her adımın açıklaması videoya gömülmez; uygulama onu videonun altında yazı olarak gösterir.
- İlk konular: giriş ve ana ekran, sefer akışı.

## 2. Mobile API

Taban: `/api/mobile/v1/`. Bearer token zorunlu; hesap token'dan çözülür.

### 2.1 `GET help/videos?language={kod}`

Hesabın **modüllerine** uyan videolar, gösterim sırasıyla. `language` uygulamanın o anki dilidir
(`en tr pl ru uk be az ky tg uz`). Sunucu her video için o dildeki çekimi verir; o dilde çekim yoksa `en`, o da
yoksa eldeki ilk çekim. Hangi videonun hangi modüle ait olduğuna ve dil yedeğine sunucu karar verir.

```json
{
  "items": [
    {
      "id": "trip-flow",
      "title": "Sefer adım adım",
      "summary": "Duraklar, fotoğraflar ve seferi bitirme.",
      "language": "tr",
      "durationSeconds": 139,
      "sizeBytes": 7962116,
      "sha256": "5F2A…(64 hex)",
      "steps": [
        { "atSeconds": 0, "text": "Yeni seferiniz ana ekranda görünür. Alttaki yeşil düğmeye dokunun." },
        { "atSeconds": 3.3, "text": "Duraklar sırayla gelir. Alttaki düğme her zaman sıradaki işi söyler." }
      ]
    }
  ]
}
```

| Alan | Zorunlu | Açıklama |
|---|---|---|
| `id` | evet | Kalıcı kısa ad (`[a-z0-9-]`, en çok 64). Dil ve içerik değişse de aynı kalır. |
| `title` | evet | Verilen çekimin dilinde başlık. |
| `summary` | hayır | Listede başlığın altında tek satır. |
| `language` | evet | Verilen çekimin dili; uygulama dosyayı isterken aynen geri gönderir. |
| `durationSeconds` | hayır | Listede süre olarak gösterilir. |
| `sizeBytes` | hayır | İndirme ilerlemesi için; 80 MB'tan büyük dosyayı uygulama indirmez. |
| `sha256` | evet | Dosyanın SHA-256'sı, 64 hex. Uygulama dosyayı bu adla saklar ve bununla doğrular. |
| `steps` | hayır | `atSeconds` (ondalıklı olabilir) + `text`. Adım, bir sonraki adım başlayana kadar ekranda kalır. |

`id`, `title` ya da geçerli `sha256` olmayan kalem uygulamada gösterilmez. Bilinmeyen alanlar yok sayılır.

Hatalar: `401`; videosu olmayan hesap için boş liste (`403` değil).

### 2.2 `GET help/videos/{id}/content?language={kod}`

`language`, listedeki kalemin `language` değeridir. Videonun baytları: `Content-Type: video/mp4`,
`Content-Length` zorunlu, `ETag` = `sha256`. Bearer token ile; herkese açık bağlantı yok.
`404 help_video_not_found`: video kaldırılmış, o dilde yok ya da hesabın modülünde değil.

## 3. Ofis tarafı

Videoları ofis yükler; uygulama yüklemez. Sayfa: **Cihaz yönetimi → Kullanım videoları** (`/HelpVideos`; açmak için
cihaz yönetimi sayfa yetkisi, yüklemek ve kaldırmak için ayrıca yönetme yetkisi). Bir videonun **tanım dosyası**
(`help/<id>/definition.json`) ve dil koduyla adlandırılmış mp4 dosyaları (`tr.mp4`, `ru.mp4`) yüklenir. Yeni dosya
verilmeyen dil eldeki dosyasını korur; tanımdan çıkarılan dil dosyasıyla birlikte silinir. Liste ve dosyalar sunucunun
dosya deposunda durur, veritabanı tablosu yoktur.

```json
{ "id": "trip-flow", "modules": ["driver"], "sortOrder": 20,
  "languages": {
    "tr": { "title": "…", "summary": "…", "durationSeconds": 139, "steps": [ { "atSeconds": 0, "text": "…" } ] },
    "ru": { "title": "…", "summary": "…", "durationSeconds": 139, "steps": [ { "atSeconds": 0, "text": "…" } ] }
  } }
```

`sha256` ve `sizeBytes` sunucuda dosyadan hesaplanır. Adım saniyeleri çekime bağlıdır, bu yüzden dil başınadır.

## 4. Uygulama davranışı

- **Giriş noktası:** Profil → "Nasıl kullanılır". Yalnızca sunucu en az bir video verdiğinde görünür; uç yokken
  (`404`) ya da liste boşken düğme çıkmaz. Ayrı bir derleme bayrağı yok. Liste, profil her açıldığında okunur.
- **Liste:** telefonda saklanır, çevrimdışı da görünür. Uygulamanın dili değişince yeni dilde yeniden okunur.
- **İndirme:** liste ekranı açıldığında telefonda olmayan videolar sırayla indirilir (iki video ≈ 11 MB).
  İndirme başarısız olursa kendiliğinden yinelenmez; şoför videoya dokununca yeniden denenir. Dosya `sha256` ile
  doğrulanır, uymayan dosya saklanmaz. Dosyalar uygulamanın özel alanında durur.
- **Çevrimdışı:** indirilmiş video internet olmadan, uygulama yeniden başlatıldıktan sonra da oynar.
- **Güncelleme:** başarılı bir liste okumasından sonra listede adı geçmeyen dosyalar silinir (değişen video,
  kaldırılan video, başka dile geçiş).
- **Oturum:** videolar uydurma veri gösterir; oturum kapanınca dosyalar kalır. Liste, okunduğu hesaba bağlıdır.
- **Oynatıcı:** video, altında o anki adım ("Adım 2 / 8" + metin), tek baskın düğme (duraklat / oynat / baştan
  izle), "Önceki" ve "Sonraki" adım. Ses yok; ses odağı istenmez (navigasyon sesi kesilmez). Ekran açık kalır.

## 5. Videoların üretimi (`tools/help-recording/`)

- Uygulama, yalnızca kayıt için yazılmış yerel bir sahte sunucuya (`fake_api.py`, uydurma veri) bağlanan debug
  derlemesiyle emülatörde çalışır; gerçek ad, plaka, müşteri, konteyner numarası görünmez. Kamera, çizilmiş örnek
  konteyner ve evrakları gösterir (`make_props.py`).
- `record.py <login-home|trip-flow> <klasör> <dil>` akışı kendisi yürütür, ekranı kaydeder ve her adımın saniyesini,
  her dokunuşun yerini yazar. Düğme metinleri uygulamanın kendi dil dosyalarından okunur: aynı betik her dilde çeker.
- Metinler depoda: `help/<id>/<dil>.json` (başlık, özet, adım metinleri).
- `build_help.py <id> <dil> <çekim>` dokunma halkalı videoyu `help/out/videos/<id>/<dil>.mp4` olarak üretir
  (depoya girmez) ve `help/<id>/definition.json` içindeki dil bölümünü saniyelerle doldurur.
  `build_preview.py` aynı videoyu alt yazı şeridiyle, uygulama dışında göstermek için üretir.
- Biçim: mp4 (H.264), 720 piksel genişlik, ses yok, saniyede bir anahtar kare (adım atlamada doğru yere sarmak için).
- Emülatör kamerası en çok 1280×960 verdiği için kayıt derlemesinde fotoğraf çözünürlük eşikleri
  (`ScanQuality.kt`) geçici olarak düşürülür; bu değişiklik depoya işlenmez.

## 6. Açık konular

- Türkçe ve Rusça dışındaki diller için çekim yok; o dillerde sunucunun yedeği (§2.1) geçerli olur.
- Rusça adım metinleri anadili Rusça olan biri tarafından okunmadı.
- Video yayınlandığında şoföre bildirim gönderilmiyor; ana ekranda kısayol yok (yalnız Profil).
