# 32 — Basit durak akışı

Kullanıcı isteği (15.12.2026): şoför için kullanım olabildiğince basit olsun. Şoför atanan işi duraklarıyla
görür; her durakta istenen fotoğrafları çeker ve tek butonla **TAMAMLADIM** der. *Seferi kabul et*,
*Sefere başla* gibi adımlar ekrandan kalkar. Özellikler sonra yavaş yavaş eklenecek.

Yeni backend ucu **yoktur**. Uygulama mevcut Driver API sözleşmesini (`execution`, `actions`,
`document-slots`, `accept`) aynen kullanır; değişen yalnızca şoföre gösterilen akıştır.

![Durakta çekilecekler](img/32-stop-photos.png) ![Tamamladım](img/32-stop-done.png)

## 1. Ekran

`feature/tripdetail/StopFlowScreen.kt`, `StopFlowViewModel.kt`, model `domain/model/StopFlow.kt`.

- Üstte konteyner ve araç/dorse, varsa talimat.
- Duraklar sırayla. **Şimdiki durak** büyük karttır: ne yapılacağı, yer adı, adres, TAR, *Navigasyon* ve
  *Bu durakta çekilecekler* listesi. Biten ve sonraki duraklar tek satırdır.
- Altta her zaman **tek baskın buton** vardır:
  1. Eksik fotoğraf varsa: `FOTOĞRAF ÇEK: <evrak>` (sıradaki eksik).
  2. Hepsi çekildiyse: `TAMAMLADIM`.
- *Başka evrak ekle*: şoförün elinde farklı bir evrak varsa (seferin isteğe bağlı `Other` slotu).
- *Ofise yaz* (sefer mesajları) ve, sunucu sunuyorsa, *Sorun Bildir*.
- Biten bir durağın reddedilen ya da eksik fotoğrafı o durağın satırında kalır ve yeniden çekilir.

## 2. Hangi durakta ne çekilir

Hangi evrakın var olduğu ve zorunlu olup olmadığı **sunucunun** kararıdır (`execution.documents`); uygulama
yalnızca onu hangi durakta soracağına karar verir (`StopFlowBuilder`):

| Durak | Sunucudaki faaliyet | Çekilecekler (sunucu slotu) |
|---|---|---|
| Liman / terminal / depo | `Pickup`, `Deliver`, `EmptyReturn` | Limanın verdiği fiş: `Interchange` |
| İlk konteyner alımı | `Pickup` | Konteyner fotoğrafı: `Container` (önce bu, sonra fiş) |
| Yükleme / boşaltma yeri | `Load`, `Unload` | İmzalı, tarih-saatli CMR: seferin `Cmr` slotu |
| Export yükleme | `Load` | Mühür fotoğrafı: `Seal` |
| Her durak | — | *Başka evrak ekle*: seferin `Other` slotu (isteğe bağlı) |

Kurallar:
- Durağa bağlı slot o durakta gösterilir.
- Seferin `Cmr` slotu her yükleme/boşaltma durağında gösterilir; planda böyle bir durak yoksa son durakta.
- Zorunlu diğer sefer düzeyi slotlar son durakta gösterilir (sunucu da orada ister).
- Sunucunun şimdiki durağı engellediğini söylediği her slot (`blockingDocumentSlots`) o durakta gösterilir.
- Sunucunun istemediği (`NotRequired`) slot sorulmaz. Uygulama hiçbir evrakı kendiliğinden zorunlu yapmaz.

## 3. Arka planda sunucu adımları

Sunucu iş akışı değişmedi; şoför görmeden uygulama gönderir:

| Sunucu adımı | Ne zaman |
|---|---|
| `POST trips/{id}/accept` | Şoför yeni atanan seferi açtığında (bir kez; olmazsa *Tekrar dene*) |
| `Start` | Şoförün o seferdeki ilk adımında (ilk fotoğraf ya da ilk *TAMAMLADIM*) |
| `CompleteStop` | *TAMAMLADIM*: o durağın sunduğu her tamamlamayı (konteyner başına bir tane) sırayla |
| `ConfirmLoading` | Export yükleme durağında *TAMAMLADIM* (docs/27) |

Değişmeyen korumalar:
- Sunucunun engellediği adım gönderilmez; sunucu reddederse hiçbir şey tamamlanmış gösterilmez.
- Dorse onayı (docs/20) sunucu zorunluluğudur: gerekiyorsa tek buton *DORSEYİ SEÇ* olur.
- Export yükleme durağını planlamacı kapatır (docs/27): *TAMAMLADIM* yüklemeyi onaylar, ardından mühür
  numarası kartları gelir, sonra "Planlamacı onayı bekleniyor".
- Sonucu belirsiz kalmış kayıtlı adım önce çözülür (aynı komutu tekrar gönder / vazgeç).
- Son durak ve fotoğrafı olmayan durak basılı tutarak onaylanır (yanlış dokunma).
- Çift dokunuş tek işlem üretir (`SingleFlight`).

## 4. Fotoğraf çekimi

Fotoğraflar uygulama içi tarayıcıyla çekilir (`feature/documents/scan`). CMR, interchange ve diğer evraklarda
köşe çerçevesi, kağıt algılama ve canlı uyarılar vardır: kağıt yok, kesik, uzak, eğik, karanlık, parlama,
bulanık, düşük çözünürlük. Hepsi geçince fotoğraf kendiliğinden çekilir. Çerçeve uyarıları (kağıt yok, kesik,
uzak, eğik) yalnızca yönlendirir: dar terminal fişinde, açık renkli masada ya da gölgede kağıt bulunamasa da
şoför düğmeyle çekebilir. Okunmayı bozan sorunlar (karanlık, parlama, bulanık, düşük çözünürlük) çekimi ve
kullanımı engeller. Kaydedilen fotoğraf kağıdı temiz bulunursa düzeltilir, bulunmazsa bütün olarak saklanır
(`ASSUMPTIONS.md` S10).

Yeni: konteyner ve mühür fotoğraflarında da çerçeve gösterilir (netlik ve ışığın denetlendiği orta alan) ve
çekilebilir olunca yeşile döner.

## 5. Bayrak ve kapsam

- `app.simpleTrip` (varsayılan `true`). `-Papp.simpleTrip=false` eski sefer ekranını geri getirir.
- Yalnızca sunucu iş akışındaki (`TripActions`) seferler. Eski durum akışındaki (`LegacyStatuses`) seferler ve
  demo eski ekranı kullanır.
- Eski ekran, *Evraklar* sekmesi (PDF ve galeriden yükleme dahil) ve sefer reddetme ekranı silinmedi.

## 6. Açık konular (kullanıcı / backend kararı)

1. **İmza, tarih-saat var mı kontrolü.** Bugün uygulama okunabilirliği (netlik, ışık, kesiklik) denetler;
   imzayı ve el yazısı tarih-saati tanımaz. Öneri: fotoğraf yüklenince sunucuda görüntü modeliyle denetim
   ("imza yok", "tarih/saat yok", "okunmuyor") ve sonucun yükleme cevabında dönmesi; uygulama şoföre hemen
   gösterir. Yeni sözleşme alanı gerekir, bu yüzden uygulanmadı. Konteyner numarasının CMR'den okunup seferle
   karşılaştırılması da aynı denetime girer (istek 15.12.2026). Sözleşme önerisi: `docs/33_DOCUMENT_PHOTO_CHECK.md`.
2. **Çevrimdışı fotoğraf.** Gerçek API'de fotoğraf yüklemesi bağlantı ister; bağlantı yoksa fotoğraf kuyruğa
   alınmaz, şoför yeniden çeker. Liman içinde zayıf çekimde sorun olur. Öneri: yerel yükleme kuyruğu.
3. **Durak başına CMR.** Sunucuda CMR sefer düzeyinde tek slottur. Hem yükleme hem boşaltma durağı olan
   seferde ikinci durakta CMR "çekildi" görünür. Öneri: durağa bağlı CMR slotu.
4. **Ofis yazışmaları — netleşti (kullanıcı, 15.12.2026).** Kastedilen şoför–ofis mesajlaşmasıdır; uygulamada
   vardır ve durak ekranındaki *Ofise yaz* kutusundan açılır. Yeni sözleşme gerekmez.
