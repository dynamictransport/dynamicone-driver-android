# 33 — Evrak fotoğrafının anında denetimi (imza, tarih-saat, okunabilirlik, konteyner numarası)

Durum: **öneri / Codex görevi (15.12.2026). Backend'de yok, uygulamada da uygulanmadı.** Uygulama bu alanları
beklemez; alanlar gelmezse bugünkü davranış sürer. Bağlam: `docs/32_SIMPLE_STOP_FLOW.md` §6.1.

Kullanıcı isteği (15.12.2026): şoför fotoğrafı çektiği anda "imza yok", "saat yok", "okunmuyor" denebilmeli;
**CMR'deki konteyner numarası da doğru okunmalı.**

## 1. Neden sunucuda

- İmza ve el yazısı tarih-saat tanıma cihazdaki hazır OCR ile güvenilir değil; görüntü modeli gerekir. Modelin
  anahtarı uygulamaya konamaz (CLAUDE.md §8).
- Seferin beklenen konteyner numaraları ve evrak türü sunucuda bilinir; karşılaştırma orada tek yerde yapılır.
- Planlamacının göreceği sonuç ile şoföre gösterilen sonuç aynı kaynaktan gelir.

Uygulamadaki mevcut yerel denetim (netlik, ışık, kesiklik; `ScanQuality`) çekim sırasında aynen kalır; bu
sözleşme onun üstüne, yükleme sonrası ikinci basamaktır.

## 2. API (mevcut uç, yeni isteğe bağlı alanlar)

Yeni uç yok. `POST trips/{tripId}/document-slots` cevabına ve `documents[]` / `document-requirements` slotlarına
isteğe bağlı `check` nesnesi eklenir. Eski istemciler alanı yok sayar.

```json
{
  "check": {
    "status": "Failed",
    "findings": ["signature_missing", "container_number_mismatch"],
    "readContainerNumbers": ["MSKU1234566"],
    "expectedContainerNumbers": ["MSKU1234565"],
    "checkedAtUtc": "2026-12-15T10:42:07Z"
  }
}
```

| Alan | Anlam |
|---|---|
| `status` | `Passed`, `Failed`, `Unavailable` (denetim yapılamadı ya da süre doldu), alan yoksa denetlenmedi |
| `findings[]` | Yalnız `Failed` iken dolu; aşağıdaki kodlar |
| `readContainerNumbers[]` | Fotoğraftan okunan numaralar (boş olabilir) |
| `expectedContainerNumbers[]` | Seferin (slot konteynere bağlıysa o konteynerin) numaraları |

Bulgu kodları (bilinmeyen kodu uygulama genel "evrakı kontrol edin" metniyle gösterir):

| Kod | Hangi evrakta | Şoföre metin |
|---|---|---|
| `unreadable` | hepsi | Evrak okunmuyor |
| `signature_missing` | `Cmr` | İmza yok |
| `datetime_missing` | `Cmr` | Tarih ve saat yok |
| `container_number_unreadable` | `Cmr` | Konteyner numarası okunmuyor |
| `container_number_mismatch` | `Cmr` | Konteyner numarası sefere uymuyor (okunan / beklenen gösterilir) |

Kurallar:

1. **Konteyner numarası:** ISO 6346 biçimi (4 harf + 7 rakam) ve kontrol hanesi doğrulanır; boşluk, tire ve
   satır kırılması yok sayılır. Kontrol hanesi tutmayan okuma "okunmuyor" sayılır, tahminle düzeltilmez.
   Sefer düzeyi CMR slotunda seferin konteynerlerinden en az biri okunmalı; birden çok konteynerli seferde
   eksik kalanlar `mismatch` değil, `readContainerNumbers` ile planlamacıya bırakılır.
2. **Süre:** denetim yükleme isteğinin içinde en çok ~8 sn sürer. Süre dolarsa `status="Unavailable"` döner,
   yükleme yine başarılıdır; sonuç sonradan slotta görünür (uygulama 60 sn'lik yenilemede okur).
3. **Yükleme reddedilmez:** `Failed` sonuçta da dosya kaydedilir (bkz. §4, K1). Slotun `state` değeri bu
   sözleşmeyle değişmez; ret kararı planlamacınındır.
4. **Gizlilik:** evrak görüntüsü ve okunan metin loglanmaz; görüntü sağlayıcısına yalnız görüntü gider, şoför
   kimliği gitmez.
5. **Idempotency:** aynı dosyanın yeniden denetimi yeni revizyon üretmez (ilgili: docs/12 satır 4).

## 3. Uygulama tarafı (backend yayına girince)

- Yükleme cevabında `check.status="Failed"` ise aynı ekranda uyarı kartı: bulgular ikon + metin, okunan ve
  beklenen konteyner numarası alt alta. Baskın buton **YENİDEN ÇEK**, ikincil **Yine de gönder** (dosya zaten
  sunucuda; yalnız uyarıyı kapatır).
- `Passed`: bugünkü "Fotoğraf gönderildi" mesajı. `Unavailable` / alan yok: bugünkü davranış, uyarı yok.
- Durak kartındaki evrak satırı `Failed` iken "Kontrol edin" rozeti taşır; *TAMAMLADIM* engellenmez (K1).
- Yeni metinler 10 dilde string resource; DTO alanları nullable.
- Testler: DTO ayrıştırma, bilinmeyen bulgu kodu, ViewModel (Failed / Passed / Unavailable), ekran.

## 4. Kullanıcı kararı bekleyenler

- **K1 — karar verildi (kullanıcı, 15.12.2026):** hatalı fotoğraf durağı **engellemez**, yalnız uyarır;
  planlamacı listede işaretli görür.
- **K2 — karar verildi (kullanıcı, 15.12.2026):** konteyner numarası denetimi yalnız CMR'de kalır; interchange,
  konteyner ve mühür fotoğrafına numara denetimi **eklenmez**. Okunabilirlik (`unreadable`) ise her evrak
  türünde denetlenir ve önemlidir.
- **K3 — Görüntü modeli sağlayıcısı ve maliyeti** backend tarafının seçimidir.
