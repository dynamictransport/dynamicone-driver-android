# 30 — Uygulamanın varsayılan dili: vatandaşlık dili (backend sözleşme önerisi)

Durum: **backend canlıda (10.12.2026, PR #1080, dea8c3bc9)**: Mobile ve Driver API `me` yanıtında nullable
`languageCode`, `PayrollDocumentLanguage.ResolveOrNull(...)` ile; personel kaydı yoksa veya dil belirlenemezse `null`.
dea8c3bc9 için çalışan Production release 48587559369 "Blocked" kaldı; PR #1080'i içeren dba71bbd0 ise Production
release 48605402416 ile 10.12.2026 17:32 UTC'de yayınlandı. Gerçek hesapla canlı yanıt ayrıca denenmedi. Uygulama
tarafı hazır (0.5.2): alan gelmezse uygulama bugünkü gibi davranır (kişinin seçtiği dil, seçim yoksa telefonun dili).
Codex görevi §5'tedir.

Kullanıcı isteği (10.12.2026): Uygulamanın varsayılan dili personelin vatandaşlık dili olsun; kişi istediği dile
kendisi çevirebilsin. Bordro ayrı bir dilde gösterilmez, uygulamanın o anki dilinde görünür.

## 1. Kaynak ve sınırlar

- Dil, token'dan çözülen kullanıcının bağlı `EmployeeProfile` kaydından, bordro için kullanılan aynı kuralla hesaplanır:
  `PayrollDocumentLanguage.Resolve(CitizenshipCountryCode, Nationality, PreferredLanguageCode)` (TH-2026-0800,
  PR #1076). Bordro ile uygulama aynı dili gösterir.
- Uygulama dili ülke kodundan, isimden veya konumdan kendisi üretmez; yalnızca bu alanı kullanır.
- Personel kaydı olmayan veya dili belirlenemeyen hesap → `null`.
- Veritabanı değişikliği beklenmez.

## 2. `GET /api/mobile/v1/me` ve `GET /api/driver/v1/me` eki

Yanıta nullable `languageCode` alanı eklenir (BCP 47, ör. `uk`, `tr`, `uz-Latn`):

```json
{
  "userId": "7b2f7a0e-2d7e-4c1a-9a51-3a1f0f2c9d10",
  "employeeId": "c3a1d5f2-8e44-4b0e-a0b8-6f2b1c9e7a55",
  "driverId": "5d0c9a3e-1f2b-4c6d-8e9f-0a1b2c3d4e5f",
  "displayName": "Ivan Petrenko",
  "preferredLanguageCode": null,
  "modules": ["driver"],
  "languageCode": "uk"
}
```

| Alan | Kural |
| --- | --- |
| `languageCode` | Personelin vatandaşlığından hesaplanan dil, `me/payroll` yanıtındaki `languageCode` ile aynı değer. Belirlenemezse `null`. |

`preferredLanguageCode` anlamını korur; uygulama varsayılan dil için onu kullanmaz.

## 3. Uygulamanın davranışı

1. Kişi bu cihazda bu hesap için dili kendisi seçtiyse (Profil → Dil veya giriş ekranındaki dil düğmesi) her girişte
   o dil kullanılır. "Telefon dili" de bir seçimdir.
2. Seçim yoksa ve `languageCode` uygulamanın dillerinden biriyse (en, pl, tr, ru, uk, be, uz, ky, tg, az) uygulama o
   dilde açılır. Etiketin yalnızca dil kısmı eşleştirilir (`uz-Latn` → `uz`).
3. Seçim yoksa ve alan yoksa ya da desteklenmeyen bir dilse (ör. `ka`) uygulama telefonun dilinde açılır.
4. Bu sürümden önce cihazda seçilmiş dil, güncellemeden sonra ilk açılışta oturumdaki hesabın seçimi sayılır.
5. Giriş ekranında yapılan seçim, ardından giriş yapan hesabın seçimi olur. Çıkışta dil değişmez.
6. Seçimler cihazda hesap başına tutulur (araç telefonları paylaşılır); sunucuya gönderilmez.

## 4. Kabul ölçütleri

- Vatandaşlığı Ukrayna olan, seçim yapmamış şoför → uygulama Ukraynaca açılır.
- Aynı şoför Profil'den Türkçe seçer → çıkış/girişten sonra da Türkçe kalır.
- Aynı telefonda seçim yapmamış Türk şoför giriş yapar → Türkçe.
- Alanı göndermeyen eski sunucu → davranış değişmez.

## 5. Codex görevi

`MobileProfileResponse` ve Driver API `me` yanıtına `LanguageCode` ekle; değer
`PayrollDocumentLanguage.Resolve(...)` ile bordrodakiyle aynı hesaplansın. Personel kaydı yoksa `null`. Yeni alanı
OpenAPI'ye ve sözleşme testlerine ekle. Mevcut alanların anlamını değiştirme.
