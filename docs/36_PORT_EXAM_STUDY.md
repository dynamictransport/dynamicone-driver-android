# 36 — Liman giriş sınavı çalışma rehberi

Şoförler Rotterdam terminallerinin (ECT Delta, ECT Euromax, Hutchison Ports Delta II, APM Terminals Maasvlakte II,
RWG) güvenlik ve giriş sınavına uygulamanın içinden çalışır. Kaynak: Dynamic Transport'un hazırladığı
"Liman Giriş Sınavı Çalışma Rehberi v2" (11.08.2026, Türkçe/İngilizce, 223 soru). Rehber gayriresmîdir; gerçek sınav
soruları değildir.

## 1. Kapsam

- Profil → **Liman giriş sınavı** (`driver` modülü olan hesaplar; araç tabletinde de görünür).
- Bölümler: ECT Delta (105), ECT Euromax (71), uzun senaryo soruları (14), Hutchison Ports Delta II (10),
  APM Terminals Maasvlakte II (8), RWG (15).
- İki çalışma biçimi: **kartlar** ve **deneme sınavı**.
- Sunucu yok: sorular uygulamayla gelir, ilerleme yalnızca cihazda durur. Backend sözleşmesi gerekmez.

## 2. Diller

Gerçek sınav İngilizce, Almanca veya Hollandaca yapılır; şoförler Türkçe veya Rusça konuşur. Bu yüzden:

- **Sınav dili** (İngilizce / Almanca / Hollandaca): soru, cevap ve şıkların ana metni.
- **Çeviri** (Türkçe / Rusça): her metnin altında, daha küçük ve soluk.

İki seçim de bölüm listesinin üstündedir ve hesap başına saklanır. Seçilmeden önce sınav dili İngilizce'dir; çeviri
uygulama dili Türkçe (veya Azerice) ise Türkçe, diğer dillerde Rusça'dır.

Terminaldeki tabela ve ekranlarda geçen terimler (CargoCard, Photo Gate, RCI, bypass lane, transfer zone,
twistlock…) hiçbir dilde çevrilmez.

## 3. Kartlar

- Tur, şoförün henüz "biliyorum" demediği soruları rehberdeki sırayla sorar.
- Önce yalnızca soru görünür; **Cevabı göster** cevabı açar.
- **Biliyorum**: kart turdan çıkar ve kalıcı olarak bilinen sayılır. **Tekrar sor**: kart turun sonuna gider.
- Bütün kartlar bilinince tur biter; **Baştan başla** bölümün bütün kartlarını yeniden sorar (bölüm ekranında onay
  ister).

## 4. Deneme sınavı

- Bölümden rastgele 20 soru (`PortExamRules.EXAM_SIZE`); daha küçük bölümün tamamı sorulur.
- Her soruda üç şık: doğru cevap ve iki yanlış şık, rastgele sırada.
- İlk dokunuş cevaptır, değiştirilemez; doğru şık ve yanlış seçim hemen simge + yazıyla işaretlenir. Sonraki soruya
  geçmek için cevap vermek gerekir.
- Sonuç: "20 sorudan 17 doğru" ve yanlış yapılan soruların doğru cevaplarıyla listesi. Puan bölümün "son deneme
  sınavı" olarak saklanır; yanlış yapılan sorular kartlarda yeniden "bilinmiyor" olur.
- Geçme notu gösterilmez: terminalin gerçek barajı bilinmiyor.

## 5. İçerik dosyası

`app/src/main/res/raw/port_exam.json`:

```json
{"version": "2026-08-11", "sets": [
  {"id": "ect-delta", "title": {"en": "…", "de": "…", "tr": "…", "ru": "…"}, "questions": [
    {"n": 1, "q": {…}, "a": {…}, "wrong": [{…}, {…}]}
  ]}
]}
```

- Soru kimliği `<set id>-<n>` (`ect-delta-12`); ilerleme bu kimlikle tutulur, bu yüzden var olan bir sorunun `n`
  değeri değiştirilmez. Yeni soru yeni numara alır.
- Her metin beş dilde dolu olmalıdır; `PortExamContentTest` eksik dili, tekrarlanan numarayı ve bir dilde aynı
  okunan şıkları yakalar.
- İçerik güncellemesi yeni uygulama sürümü ister. Soruların sunucudan gelmesi (ofisin sürüm çıkarmadan
  güncellemesi) ve ofisin kimin çalıştığını görmesi bu sürümde yoktur.

Türkçe ve İngilizce metinler rehberden alınmıştır. Yanlış şıklar, Almanca, Hollandaca ve Rusça çeviriler rehberde yoktur;
uygulama için yazılmıştır ve o dilleri bilen biri tarafından gözden geçirilmemiştir.

## 6. Cihazdaki veri

DataStore dosyası `port_exam`, anahtarlar hesap kimliğiyle (`known:<id>`, `last_exam:<id>`, `exam_language:<id>`,
`translation:<id>`). Araç tabletini paylaşan şoförler birbirinin ilerlemesini görmez. Çıkış yapınca silinmez;
kişisel veri veya gizli bilgi içermez.

## 7. Güvenlik notu

Bölüm listesinin üstünde sabit not: rehber gayriresmîdir, terminalde ekran, tabela ve personel talimatı önceliklidir,
yalnızca araç park halindeyken çalışılır. Uygulama aracın hareketini denetlemez.
