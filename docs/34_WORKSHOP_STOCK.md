# 34 — Atölye stoku: parça arama, barkod, stok girişi ve çıkışı

Durum: **taslak, 17.12.2026.** Backend dalı `feature/workshop-stock-simple` (DynamicONE, henüz yayında değil), Android dalı
`feature/workshop-stock`. Kaynak: backend `docs/api/Mobile-Stock-Claude-Handoff.tr.md` ve `MobileStockApiController`
(JSON biçimleri, durum kodları ve hata `code` değerleri için **controller esastır**). Android kararları: `ASSUMPTIONS.md`
**K1–K12**.

## 1. Amaç

Atölye teknisyeni telefondan bir parçayı adıyla, koduyla veya barkodunu okutarak bulur; stok girişi yapar ya da parçayı
bir araca, bir dorseye veya atölye sarfına çıkar. Kayıtlı olmayan barkod yeni parça olarak kaydedilir. **İş emri, fiyat,
tedarikçi, raf sorulmaz.** Stok sunucudadır; telefon hiçbir şey saymaz ve hiçbir şeyi sonraya bırakmaz.

## 2. Kapsam ve modül

`me.modules` içinde **`workshopStock`** gelir. Sunucu modülü İK kartındaki unvanı teknisyen olan aktif personele
kendiliğinden verir; diğer personelde `workshop.stock.move` yetkisi gerekir. Uygulama rol kararı vermez, yalnızca modüle
bakar. Modül yoksa tüm uçlar `403 workshop_stock_access_required` döner.

## 3. Uçlar

Kök `https://dynamicone.ai/api/mobile/v1/workshop/stock`, Mobile Bearer oturumu, JSON camelCase, yanıtlar `no-store`.

| Amaç | Uç |
| --- | --- |
| Parça arama / liste | `GET /parts?q=&low=` |
| Tek parça | `GET /parts/{id}` |
| Yeni parça | `POST /parts` |
| Araç ve dorse arama | `GET /targets?q=` |
| Son hareketler | `GET /movements?partId=` |
| Stok girişi | `POST /receipts` |
| Stok çıkışı | `POST /issues` |
| Hareketi geri alma | `POST /movements/{id}/undo` |

### 3.1 Parça

```json
{ "id": "…", "code": "P-0001", "name": "Yağ filtresi", "barcode": "5901234123457",
  "unit": "pcs", "stock": 12, "minimumStock": 5 }
```

`unit`: `pcs`, `set`, `l`, `kg`, `m`. Miktarlar ondalık sayıdır (en çok 3 basamak, en çok 100000). `barcode` yoksa `null`.
**Azaldı / bitti** rozeti sunucunun `low=true` süzgeciyle aynı kuraldır: `stock <= 0` → bitti; `minimumStock > 0` ve
`stock <= minimumStock` → azaldı.

### 3.2 `GET /parts?q=&low=`

```json
{ "items": [ /* Parça */ ], "exact": null, "total": 73 }
```

- `q`: barkod, parça kodu veya adın bir parçası (ayrıca OEM no ve üretici); boşsa ilk parçalar. En çok **60** satır,
  `total` eşleşen toplam.
- `exact`: `q` tam olarak tek bir parçanın barkodu ya da koduysa o parça, yoksa `null`. Okutulan barkod için karar
  alanıdır: dolu → parça açılır; `null` → "Bu barkod kayıtlı değil".
- `low=true`: yalnızca azalan/biten parçalar; `exact` bu durumda hep `null` (uygulama bu sürümde göndermez).

### 3.3 `POST /parts`

```json
{ "name": "Silecek", "barcode": "4006381333931", "unit": "set", "initialQuantity": 4 }
→ 201 { "part": { /* Parça */ }, "movementId": null }
```

`name` zorunlu (en çok 200), `barcode` isteğe bağlı (en çok 100, sunucu büyük harfe çevirir), `unit` bilinmiyorsa `pcs`,
`initialQuantity` 0–100000. Barkod başka bir parçanın barkodu ya da koduysa `409 barcode_in_use` + `part`.
`movementId` controller'da her zaman `null` gelir; başlangıç miktarı yine de bir giriş hareketi olarak yazılır ve parçanın
hareket listesinde (`canUndo` ile) görünür.
**Bu uçta `clientRequestId` yoktur** (§7, açık nokta 1).

### 3.4 `GET /targets?q=`

```json
[ { "kind": "Vehicle", "id": "…", "dynaCode": "Dyna042", "plate": "WGM 12345", "description": "DAF XF", "driverName": "…" },
  { "kind": "Trailer", "id": "…", "dynaCode": "DynaT07", "plate": "WGM 9988P", "description": null, "driverName": null } ]
```

En çok 40 satır. `driverName`: araca **o an** atanmış şoför; yoksa ve dorselerde `null`.

### 3.5 `POST /receipts` ve `POST /issues`

```json
POST /receipts  { "partId": "…", "quantity": 5, "note": null, "clientRequestId": "…" }
POST /issues    { "partId": "…", "quantity": 2, "targetKind": "Vehicle", "targetId": "…", "note": null, "clientRequestId": "…" }
→ 201 { "part": { /* stok güncel */ }, "movementId": "…" }
```

- `targetKind`: `Vehicle`, `Trailer`, `Workshop` (metin; sayı kabul edilmez). `Workshop` için `targetId` gönderilmez.
- `quantity` > 0 ve ≤ 100000. Stok yetmezse `409 not_enough_stock` + `available` (o anki stok) + `part`.
- **`clientRequestId`**: her kaydetme için bir kez üretilen UUID. Aynı kimlik tekrar gelirse sunucu ikinci kez stok
  yazmaz, ilk kaydın sonucunu döner.

### 3.6 `GET /movements?partId=`

Son 50 giriş/çıkış, yeniden eskiye; `partId` verilirse o parçanın. Geri alınmış hareketler listede yoktur.

| Alan | Anlam |
| --- | --- |
| `id`, `occurredAtUtc` | Hareket UUID, zamanı (ISO UTC, `Z`) |
| `isReceipt` | `true` giriş, `false` çıkış |
| `quantity`, `unit` | Miktar ve parçanın birimi |
| `partId`, `partName`, `partCode` | Parça |
| `targetKind` | Çıkışta `Vehicle` / `Trailer` / `Workshop`; girişte `null` |
| `targetDynaCode`, `targetPlate`, `driverName` | Hedef araç/dorse; `driverName` hareket anındaki şoför |
| `note`, `actorName`, `stockAfter` | Not, kaydeden kişi, hareketten sonraki stok |
| `canUndo` | Sunucunun izin verdiği geri alma (kendi kaydı, son 24 saat; POST'ta tekrar denetlenir) |

### 3.7 `POST /movements/{id}/undo`

Gövde yok → `200 { part, movementId }`. Yalnızca kendi kaydı ve son 24 saat (`403 undo_not_allowed`); bulunamayan ya da
zaten geri alınmış hareket `404 movement_not_found`.

## 4. Hatalar

`application/problem+json`, `code` alanı:

| HTTP | `code` | Uygulama |
| --- | --- | --- |
| 422 | `name_required`, `name_too_long`, `barcode_too_long` | Parça adını yazın / çok uzun |
| 422 | `quantity_invalid` | Sıfırdan büyük bir miktar girin |
| 422 | `target_required` | Araç, dorse veya atölye sarfı seçin |
| 404 | `part_not_found`, `target_not_found`, `movement_not_found` | Bulunamadı / zaten geri alınmış |
| 409 | `barcode_in_use` (+ `part`) | "Bu barkod zaten kayıtlı: {ad}", *Parçayı aç* |
| 409 | `not_enough_stock` (+ `available`, `part`) | "Stokta yeterli yok. Mevcut: {miktar}"; form durur |
| 403 | `undo_not_allowed` | Yalnızca son 24 saatteki kendi kaydınız |
| 403 | `workshop_stock_access_required` | Erişim kaldırıldı ekranı |
| 401 | `unauthorized` | Oturum yenilenir / yeniden giriş |

Kod taşımayan `404` (sunucuda bu uçlar henüz yok) → "Bu özellik henüz sunucuya bağlı değil".

## 5. Çevrimdışı ve tekrar gönderim

**Yalnızca çevrimiçi.** Stok çıkışı canlı stoğa karşı denetlendiği için hareketler telefonda kuyruğa alınmaz, Room
tablosu yoktur, liste önbelleği tutulmaz. Bu, `CLAUDE.md` §4'ün (offline-first) bilinçli istisnasıdır (dorse onayı gibi).

- Bağlantı yoksa "Bağlantı yok…" gösterilir, form olduğu gibi kalır; teknisyen *Kaydet*'e yeniden basar.
- Yanıt alınamayan kayıt **başarılı gösterilmez**. Aynı form yeniden gönderilirse aynı `clientRequestId` gider; ilk istek
  sunucuya ulaşmış olsa bile stok bir kez yazılır. Form değiştirilirse (miktar, yön, hedef, not) yeni kimlik üretilir.
- *Kaydet* yanıt beklerken ikinci dokunuş yok sayılır.

## 6. Barkod okuma

Telefon kamerası, CameraX `ImageAnalysis` + **ZXing core** (`com.google.zxing:core`, saf Java). ML Kit / Google Play
Services yoktur; çözümleme tamamen telefonda ve internetsizdir. Biçimler: **QR, EAN-13, EAN-8, Code 128, Code 39**.
Kamera izni yalnızca *Barkod okut*'a basılınca istenir; izin verilmezse arama kutusuna elle yazmak çalışmaya devam eder.
Okunan ilk kod bir kez teslim edilir ve okuyucu kapanır.

## 7. Açık noktalar (backend)

1. `POST /parts` idempotent değil: yanıtı kaybolan bir kayıt yeniden gönderilirse barkodsuz parça iki kez oluşabilir
   (barkodlu parçada ikinci istek `409 barcode_in_use` + `part` döner ve uygulama o parçayı önerir). Öneri: bu uca da
   `clientRequestId`.
2. El kitabı `POST /parts` yanıtında `movementId` olduğunu söyler; controller her zaman `null` döner. Sonuç: yeni parça
   onayında *Geri al* gösterilemez; başlangıç miktarı ancak parçanın hareket listesinden geri alınabilir.
3. El kitabı `401`'i saymaz; controller kullanıcı bulunamazsa `401 unauthorized` döner (uygulama standart oturum akışı).
4. `GET /parts` araması el kitabındaki "barkod, kod veya ad"a ek olarak OEM numarası ve üreticide de arar; `exact` yalnızca
   barkod veya parça kodu tam eşleşmesidir.
5. Tekrar gönderim yalnızca parça + `clientRequestId` ile eşleşir, içerik karşılaştırılmaz ve `409 command_conflict`
   yoktur: aynı kimlik farklı miktarla gelirse ilk hareket geçerli kalır. Yanıt `201` ve parçanın **o anki** stoğudur
   (ilk kayıttaki değil). Uygulama form değişince yeni kimlik ürettiği için bu duruma düşmez.
