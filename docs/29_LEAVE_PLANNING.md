# 29 — İzin planlama: çalışan izin talebi, onay, plan ↔ gerçekleşen

Durum: **taslak, 10.12.2026.** Backend ve Android aynı görevde geliştiriliyor (backend dalı `feature/leave-planning`,
Android dalı `feature/leave-planning`, `feature/combined` tabanlı). Tasarım: `mockups/leave-planning.html`.
Android kararları: `ASSUMPTIONS.md` **L1–L10**.

## 1. Amaç

Çalışan (şoför veya ofis personeli) uygulamadan istediği izin tarihlerini ve sebebini girer. Bir çalışan birden fazla
tarih aralığı girebilir; **her aralık ayrı bir taleptir ve ayrı karar alır.** Onaylayıcı (ör. Adem Uzun) DynamicONE
web'de **İzin planlama** sayfasındaki takvimde talebe tıklar: **Onayla**, **Düzeltme iste** (not zorunlu, isteğe bağlı
önerilen tarih) veya **Reddet** (not zorunlu). Çalışan düzeltme istenen talebi yeni tarihle tekrar gönderir ya da
önerilen tarihi tek dokunuşla kabul eder.

**Onaylı plan bir niyettir; bordroyu ve yıllık izin bakiyesini etkilemez.** Gerçekleşen izin bugünkü gibi İK'nın
**İzin yönetimi** sayfasında girdiği izin kaydıdır (`EmployeeLeaveRequests`, türü, açık uçlu ücretsiz izin ve bordro
etkisi değişmez). Plan ile gerçekleşen kayıt tarih çakışmasıyla eşleştirilir; fark sayfada gösterilir (§7).

Çalışan **izin türü seçmez, kotasını/bakiyesini görmez.** Tür, gerçekleşen kaydı giren İK tarafından seçilir.

## 2. Kapsam ve modül

`me.modules` içinde **`leavePlans`** gelir. Koşul:

1. Kullanıcı etkin, bağlı çalışan kaydı var ve çalışan **Aktif**;
2. çalışan **iç personel** (`PersonnelEmploymentType = InternalPersonnel`; dış personel hariç);
3. çalışan **yönetici değil**: departmanın operasyon kategorisi `Management` değil ve görev unvanı (büyük harf,
   aksansız) `MUDUR`, `YONETICI`, `MANAGER`, `DIRECTOR`, `DYREKTOR`, `KIEROWNIK`, `PREZES`, `CEO` içermiyor.

İstisna: **SuperAdmin / Administrator** rolündeki kullanıcı, bağlı aktif çalışan kaydı varsa 2–3'e bakılmadan modülü
alır (deneme için). Kapsam kuralı uygulamaya kodlanmaz; uygulama yalnızca modüle bakar.

## 3. Uçlar

Kök `https://dynamicone.ai/api/mobile/v1`, Mobile Bearer oturumu. Modül yoksa tüm uçlar `403 leave_plans_access_required`.

| Amaç | Uç |
| --- | --- |
| Liste + planlama dönemi | `GET /me/leave-plans` |
| Yeni talep (veya onaylı talep için değişiklik) | `POST /me/leave-plans` |
| Düzeltme istenen talebi tekrar gönder | `POST /me/leave-plans/{id}/resubmit` |
| Bekleyen / düzeltme istenen talebi geri çek | `POST /me/leave-plans/{id}/withdraw` |

### 3.1 `GET /me/leave-plans`

```json
{
  "period": { "year": 2027, "deadline": "2027-01-31", "isOpen": true, "hasRequests": false },
  "items": [ /* LeavePlan */ ]
}
```

- `period`: İK'nın açtığı **en yeni açık** planlama dönemi, yoksa `null`. `hasRequests`: çalışanın o yıla düşen
  (Withdrawn/Superseded hariç) en az bir talebi var mı. Uygulama ana sayfa kartını `isOpen && !hasRequests` iken gösterir.
- `items`: çalışanın bitişi bugünden (Europe/Warsaw) en çok 365 gün önce olan talepleri; `Superseded` dahil değil.
  Sıra: `startDate` artan, sonra `submittedAtUtc`.

### 3.2 `LeavePlan`

| Alan | Anlam |
| --- | --- |
| `id` | Talep UUID |
| `startDate` / `endDate` | `yyyy-MM-dd`, ikisi dahil |
| `calendarDays` | Takvim günü (bitiş − başlangıç + 1) |
| `reasonCode` | `holiday`, `familyVisit`, `celebration`, `health`, `officialMatter`, `other` |
| `reasonText` | Yalnızca `other` için çalışanın yazdığı metin, diğerlerinde `null` |
| `state` | `Pending`, `ChangesRequested`, `Approved`, `Rejected`, `Withdrawn` |
| `submittedAtUtc` | Son gönderim (ISO UTC, `Z`) |
| `decidedAtUtc` / `decidedByName` | Son kararın zamanı / veren kişinin adı; karar yoksa `null` |
| `decisionNote` | Düzeltme/red notu (onaylayan dili, olduğu gibi gösterilir); yoksa `null` |
| `suggestedStartDate` / `suggestedEndDate` | Düzeltme isteğinde önerilen tarih; yoksa `null` (ikisi birlikte) |
| `replacesRequestId` | Bu talep onaylı bir talebin değişikliği ise o talebin ID'si |
| `pendingChangeRequestId` | Onaylı talep için karar bekleyen değişiklik talebinin ID'si; yoksa `null` |
| `canResubmit` / `canWithdraw` / `canRequestChange` | Sunucunun izin verdiği eylemler (POST'ta tekrar denetlenir) |

### 3.3 Komutlar

Her POST bir `commandId` (UUID) taşır. Aynı kullanıcı + aynı `commandId` + aynı içerik → ilk yanıt tekrar döner
(`200`). Aynı `commandId` farklı içerikle → `409 command_conflict`.

```json
POST /me/leave-plans
{ "commandId": "…", "startDate": "2027-03-01", "endDate": "2027-03-20",
  "reasonCode": "holiday", "reasonText": null, "replacesRequestId": null }
→ 201 LeavePlan   (replay 200)

POST /me/leave-plans/{id}/resubmit
{ "commandId": "…", "startDate": "2027-08-16", "endDate": "2027-09-30", "reasonCode": "familyVisit", "reasonText": null }
→ 200 LeavePlan   (state = Pending)

POST /me/leave-plans/{id}/withdraw
{ "commandId": "…" }
→ 200 LeavePlan   (state = Withdrawn)
```

Kurallar:

- `startDate` ≥ bugün (Europe/Warsaw), `endDate` ≥ `startDate`, en çok **90 takvim günü**, `startDate` ≤ bugün + 2 yıl.
- `reasonCode` zorunlu; `other` için `reasonText` 2–200 karakter zorunlu, diğerlerinde gönderilse bile yok sayılır.
- Aynı çalışanın `Pending` / `ChangesRequested` / `Approved` talepleriyle tarih çakışması → `409 leave_plan_overlap`.
  Değişiklik talebi, değiştirdiği onaylı talepten muaftır.
- `replacesRequestId` yalnızca çalışanın kendi `Approved` talebi için ve o talebin bekleyen değişikliği yokken
  (`canRequestChange`). Değişiklik onaylanınca eski talep `Superseded` olur ve listeden düşer; reddedilir ya da geri
  çekilirse eski onay geçerli kalır.
- `resubmit` yalnızca `ChangesRequested`; `withdraw` yalnızca `Pending` / `ChangesRequested`. Aksi `409 leave_plan_state_conflict`.

Hatalar problem+json `code`: `400 invalid_leave_plan`, `403 leave_plans_access_required`, `404 leave_plan_not_found`,
`409 leave_plan_overlap`, `409 leave_plan_state_conflict`, `409 command_conflict`. `400/403/404/409` kesindir;
uygulama aynı komutu tekrar denemez, kullanıcıya sebebi gösterir. Ağ hatası / 5xx / 429 → aynı `commandId` ile tekrar.

## 4. Durum makinesi

```
           submit                    approve
  (yeni) ─────────► Pending ─────────────────────► Approved ──(değişiklik onaylandı)──► Superseded
                     │  ▲  │ reject                    │
      requestChanges │  │  └──────► Rejected           └─ requestChange (yeni talep, replacesRequestId)
                     ▼  │ resubmit
              ChangesRequested
   Pending / ChangesRequested ──withdraw──► Withdrawn
```

Karar yalnızca `Pending` talebe verilir. Onaylayıcı kararı web'de geri almaz (yanlış onayda çalışan değişiklik ister
ya da İK gerçekleşen kaydı farklı girer).

## 5. Bildirimler (FCM, mevcut cihaz kaydı)

| Olay | Kime | `data.type` | `data.event` |
| --- | --- | --- | --- |
| Onaylandı / Düzeltme istendi / Reddedildi | Talep sahibi | `leave.plan` | `Approved` / `ChangesRequested` / `Rejected` |
| Girmeyenlere hatırlatma (web düğmesi) | Açık dönemde talebi olmayan kapsamdaki çalışanlar | `leave.plan` | `Reminder` |

`data.requestId` olay talebe aitse UUID, hatırlatmada boş. Bildirim kanalı `leave_plans`; metin anahtarları
`push_leave_plan_approved_title/_body`, `push_leave_plan_changes_requested_title/_body`,
`push_leave_plan_rejected_title/_body`, `push_leave_plan_reminder_title/_body` (uygulama dilinde).
Dokunulunca uygulama **İzinlerim** ekranını açar (talep varsa onun detayını).

## 6. Web: İzin planlama sayfası

- Yol `/LeavePlanning`, menüde İş gücü → **İzin planlama**. Yetki **`workforce.leave-plans.manage`**
  ("İzin planı onaylama"): sayfayı görme + karar verme + dönem açma + hatırlatma. Administrator / CompanyOwner
  rollerinde varsayılan açık; Adem Uzun'a Roller ve yetkiler'den verilir.
- Ay takvimi: satır = kapsamdaki çalışan, çubuk = talep (bekliyor / düzeltme istendi / onaylı); üst satırda her gün
  izinde ya da planlı kişi sayısı (onaylı + bekleyen talepler + gerçekleşen izin kayıtları, kişi başına tekil).
- Çubuğa tıklayınca karar penceresi: tarih, takvim/iş günü, sebep, o yılın yıllık izin bakiyesi (yalnızca web),
  aynı günlerde izinde/planlı olanlar, geçmiş; Onayla / Düzeltme iste / Reddet.
- Sekmeler: **Takvim**, **Talepler** (liste), **Girmeyenler** (açık dönemde talebi olmayanlar + hatırlat),
  **Plan / gerçekleşen**.
- Planlama dönemi: yıl + son gün; açık/kapalı. Dönem kapalıyken de talep gelebilir.

## 7. Plan ↔ gerçekleşen

- İzin yönetimi → **Yeni izin** penceresinde çalışan seçilince o çalışanın bugünden sonra biten onaylı planları
  listelenir; **Bu tarihleri kullan** başlangıç ve bitişi doldurur. Kayıt bugünkü gibi kaydedilir.
- Eşleştirme: onaylı plan ile aynı çalışanın kayıtlı (iptal edilmemiş) izin kaydı en az bir gün kesişiyorsa eşleşir.
  Durumlar: **Plana uygun** (aynı tarihler), **Farklı gerçekleşti** (başlangıç/bitiş farkı gün olarak),
  **Gerçekleşmedi mi?** (plan başlangıcı geçti, kesişen kayıt yok), **Plansız izin** (kaydın kesiştiği plan yok),
  **Gitmedi** (İK işaretledi), **Bekleniyor** (plan başlangıcı gelmedi).
- İK "Gitmedi" der → plan `NotTaken` işaretlenir (durum `Approved` kalır, yalnızca gerçekleşme bilgisi).
