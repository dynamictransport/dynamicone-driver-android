package com.dynamictransport.dynamicone.domain.model

import java.time.Instant

/** One question of the daily vehicle check (docs/16 §6). Titles by language code; `en` is the fallback. */
data class CheckItem(
    val key: String,
    val titles: Map<String, String>,
    val hints: Map<String, String> = emptyMap(),
    val photoRequiredOnDefect: Boolean = true,
    val notApplicableAllowed: Boolean = false,
) {
    fun title(language: String): String = titles[language] ?: titles[FALLBACK_LANGUAGE] ?: titles.values.firstOrNull() ?: key

    fun hint(language: String): String? = hints[language] ?: hints[FALLBACK_LANGUAGE]

    private companion object {
        const val FALLBACK_LANGUAGE = "en"
    }
}

data class CheckTemplate(
    /** Null: the built-in default of docs/16 §6.1, used until the server's list was read once. */
    val templateId: String?,
    val version: Int,
    val items: List<CheckItem>,
) {
    companion object {
        /** docs/16 §6.1, version 1. The backend accepts these keys also without a template id. */
        val Default = CheckTemplate(
            templateId = null,
            version = 1,
            items = listOf(
                CheckItem(
                    key = "no_new_damage",
                    titles = mapOf(
                        "en" to "No new damage on the truck or trailer",
                        "pl" to "Brak nowych uszkodzeń ciągnika i naczepy",
                        "tr" to "Çekici ve dorsede yeni hasar yok",
                        "ru" to "Нет новых повреждений тягача и прицепа",
                        "uk" to "Немає нових пошкоджень тягача і причепа",
                        "be" to "Няма новых пашкоджанняў цягача і прычэпа",
                        "uz" to "Tyagach va tirkamada yangi shikast yo‘q",
                        "ky" to "Тягачта жана прицепте жаңы зыян жок",
                        "tg" to "Дар тягач ва прицеп зарари нав нест",
                        "az" to "Dartıcıda və qoşquda yeni zədə yoxdur",
                    ),
                    hints = mapOf(
                        "en" to "Body, cab, glass, bumpers",
                        "pl" to "Nadwozie, kabina, szyby, zderzaki",
                        "tr" to "Kasa, kabin, camlar, tamponlar",
                        "ru" to "Кузов, кабина, стёкла, бамперы",
                        "uk" to "Кузов, кабіна, скло, бампери",
                        "be" to "Кузаў, кабіна, шкло, бамперы",
                        "uz" to "Kuzov, kabina, oynalar, bamperlar",
                        "ky" to "Кузов, кабина, айнектер, бамперлер",
                        "tg" to "Кузов, кабина, шишаҳо, бамперҳо",
                        "az" to "Kuzov, kabin, şüşələr, bamperlər",
                    ),
                ),
                CheckItem(
                    key = "tyres",
                    titles = mapOf(
                        "en" to "Tyres: pressure normal, no cuts or damage",
                        "pl" to "Opony: ciśnienie w normie, bez przecięć i uszkodzeń",
                        "tr" to "Lastikler: basınç normal, kesik veya hasar yok",
                        "ru" to "Шины: давление в норме, без порезов и повреждений",
                        "uk" to "Шини: тиск у нормі, без порізів і пошкоджень",
                        "be" to "Шыны: ціск у норме, без парэзаў і пашкоджанняў",
                        "uz" to "Shinalar: bosim me’yorida, kesik va shikast yo‘q",
                        "ky" to "Дөңгөлөктөр: басым нормада, кесилген жана бузулган жери жок",
                        "tg" to "Шинаҳо: фишор муқаррарӣ, бе буридагӣ ва зарар",
                        "az" to "Şinlər: təzyiq normaldır, kəsik və zədə yoxdur",
                    ),
                ),
                CheckItem(
                    key = "lights",
                    titles = mapOf(
                        "en" to "Lights and indicators work",
                        "pl" to "Światła i kierunkowskazy działają",
                        "tr" to "Işıklar ve sinyaller çalışıyor",
                        "ru" to "Фары и указатели поворота работают",
                        "uk" to "Фари та покажчики повороту працюють",
                        "be" to "Фары і паказальнікі павароту працуюць",
                        "uz" to "Faralar va burilish chiroqlari ishlaydi",
                        "ky" to "Фаралар жана бурулуш көрсөткүчтөрү иштейт",
                        "tg" to "Чароғҳо ва нишондиҳандаҳои гардиш кор мекунанд",
                        "az" to "İşıqlar və dönmə siqnalları işləyir",
                    ),
                ),
                CheckItem(
                    key = "mirrors_windows",
                    titles = mapOf(
                        "en" to "Mirrors and windows clean and intact",
                        "pl" to "Lusterka i szyby czyste i całe",
                        "tr" to "Aynalar ve camlar temiz ve sağlam",
                        "ru" to "Зеркала и стёкла чистые и целые",
                        "uk" to "Дзеркала та скло чисті й цілі",
                        "be" to "Люстэркі і шкло чыстыя і цэлыя",
                        "uz" to "Ko‘zgular va oynalar toza va butun",
                        "ky" to "Күзгүлөр жана айнектер таза жана бүтүн",
                        "tg" to "Оинаҳо ва шишаҳо тоза ва бутунанд",
                        "az" to "Güzgülər və şüşələr təmiz və salamatdır",
                    ),
                ),
                CheckItem(
                    key = "no_leaks",
                    titles = mapOf(
                        "en" to "No leaks (oil, fuel, air, AdBlue)",
                        "pl" to "Brak wycieków (olej, paliwo, powietrze, AdBlue)",
                        "tr" to "Sızıntı yok (yağ, yakıt, hava, AdBlue)",
                        "ru" to "Нет утечек (масло, топливо, воздух, AdBlue)",
                        "uk" to "Немає витоків (оливи, пального, повітря, AdBlue)",
                        "be" to "Няма ўцечак (масла, паліва, паветра, AdBlue)",
                        "uz" to "Oqish yo‘q (moy, yoqilg‘i, havo, AdBlue)",
                        "ky" to "Агып кетүү жок (май, күйүүчү май, аба, AdBlue)",
                        "tg" to "Ҷоришавӣ нест (равған, сӯзишворӣ, ҳаво, AdBlue)",
                        "az" to "Sızma yoxdur (yağ, yanacaq, hava, AdBlue)",
                    ),
                ),
                CheckItem(
                    key = "brakes_air",
                    titles = mapOf(
                        "en" to "Brakes and air pressure normal",
                        "pl" to "Hamulce i ciśnienie powietrza w normie",
                        "tr" to "Frenler ve hava basıncı normal",
                        "ru" to "Тормоза и давление воздуха в норме",
                        "uk" to "Гальма і тиск повітря в нормі",
                        "be" to "Тармазы і ціск паветра ў норме",
                        "uz" to "Tormozlar va havo bosimi me’yorida",
                        "ky" to "Тормоздор жана аба басымы нормада",
                        "tg" to "Тормозҳо ва фишори ҳаво муқаррарӣ",
                        "az" to "Əyləclər və hava təzyiqi normaldır",
                    ),
                ),
                CheckItem(
                    key = "coupling",
                    titles = mapOf(
                        "en" to "Trailer coupling, lines and connectors secure",
                        "pl" to "Sprzęg, przewody i złącza naczepy sprawne",
                        "tr" to "Dorse bağlantısı, hortumlar ve soketler sağlam",
                        "ru" to "Сцепка, шланги и разъёмы прицепа исправны",
                        "uk" to "Зчіпка, шланги та роз’єми причепа справні",
                        "be" to "Счэпка, шлангі і раздымы прычэпа спраўныя",
                        "uz" to "Tirkama ulagichi, shlanglar va razyomlar soz",
                        "ky" to "Прицептин илгичи, шлангдары жана туташтыргычтары бузук эмес",
                        "tg" to "Илгак, шлангҳо ва пайвасткунакҳои прицеп солиманд",
                        "az" to "Qoşqu bağlantısı, şlanqlar və rozetkalar sazdır",
                    ),
                    notApplicableAllowed = true,
                ),
                CheckItem(
                    key = "plates_reflectors",
                    titles = mapOf(
                        "en" to "Number plates and reflectors in place",
                        "pl" to "Tablice rejestracyjne i odblaski na miejscu",
                        "tr" to "Plakalar ve reflektörler yerinde",
                        "ru" to "Номерные знаки и светоотражатели на месте",
                        "uk" to "Номерні знаки та світловідбивачі на місці",
                        "be" to "Нумарныя знакі і святлоадбівальнікі на месцы",
                        "uz" to "Davlat raqamlari va nur qaytargichlar joyida",
                        "ky" to "Номер белгилери жана жарык чагылдыргычтар ордунда",
                        "tg" to "Рақамҳои давлатӣ ва нурбозгардонҳо дар ҷояшон",
                        "az" to "Nömrə nişanları və işıqqaytaranlar yerindədir",
                    ),
                ),
                CheckItem(
                    key = "dashboard_warnings",
                    titles = mapOf(
                        "en" to "No warning lights on the dashboard",
                        "pl" to "Brak kontrolek ostrzegawczych na desce",
                        "tr" to "Gösterge panelinde uyarı lambası yok",
                        "ru" to "Нет предупреждающих ламп на приборной панели",
                        "uk" to "На приладовій панелі немає попереджувальних ламп",
                        "be" to "На прыборнай панэлі няма папераджальных лямпаў",
                        "uz" to "Asboblar panelida ogohlantiruvchi chiroq yo‘q",
                        "ky" to "Приборлор панелинде эскертүү чырактары жок",
                        "tg" to "Дар панели асбобҳо чароғи огоҳкунанда нест",
                        "az" to "Cihazlar panelində xəbərdarlıq lampası yoxdur",
                    ),
                ),
                CheckItem(
                    key = "safety_equipment",
                    titles = mapOf(
                        "en" to "Safety equipment complete (vest, triangle, extinguisher, first aid)",
                        "pl" to "Wyposażenie bezpieczeństwa kompletne (kamizelka, trójkąt, gaśnica, apteczka)",
                        "tr" to "Güvenlik ekipmanı tam (yelek, üçgen, söndürücü, ilk yardım)",
                        "ru" to "Средства безопасности в комплекте (жилет, знак аварийной остановки, огнетушитель, аптечка)",
                        "uk" to "Засоби безпеки в комплекті (жилет, знак аварійної зупинки, вогнегасник, аптечка)",
                        "be" to "Сродкі бяспекі ў камплекце (камізэлька, знак аварыйнага прыпынку, вогнетушыцель, аптэчка)",
                        "uz" to "Xavfsizlik vositalari to‘liq (jilet, avariya belgisi, o‘t o‘chirgich, aptechka)",
                        "ky" to "Коопсуздук каражаттары толук (жилет, авариялык белги, өрт өчүргүч, аптечка)",
                        "tg" to "Воситаҳои бехатарӣ пурраанд (ҷилет, аломати истгоҳи садамавӣ, оташхомӯшкунак, қуттии доруворӣ)",
                        "az" to "Təhlükəsizlik vasitələri tamdır (jilet, qəza dayanma nişanı, yanğınsöndürən, ilk yardım qutusu)",
                    ),
                ),
                CheckItem(
                    key = "container_locks",
                    titles = mapOf(
                        "en" to "Container locks (twist-locks) closed",
                        "pl" to "Zamki kontenera (twist-locki) zamknięte",
                        "tr" to "Konteyner kilitleri (twist-lock) kapalı",
                        "ru" to "Замки контейнера (твистлоки) закрыты",
                        "uk" to "Замки контейнера (твістлоки) закриті",
                        "be" to "Замкі кантэйнера (твістлокі) закрытыя",
                        "uz" to "Konteyner qulflari (tvistloklar) yopiq",
                        "ky" to "Контейнердин кулпулары (твистлоктор) жабык",
                        "tg" to "Қулфҳои контейнер (твистлокҳо) пӯшидаанд",
                        "az" to "Konteyner kilidləri (tvistloklar) bağlıdır",
                    ),
                    hints = mapOf(
                        "en" to "Only when a container is loaded",
                        "pl" to "Tylko gdy kontener jest załadowany",
                        "tr" to "Sadece konteyner yüklüyse",
                        "ru" to "Только если загружен контейнер",
                        "uk" to "Лише якщо завантажено контейнер",
                        "be" to "Толькі калі загружаны кантэйнер",
                        "uz" to "Faqat konteyner yuklangan bo‘lsa",
                        "ky" to "Контейнер жүктөлгөн болсо гана",
                        "tg" to "Танҳо агар контейнер бор шуда бошад",
                        "az" to "Yalnız konteyner yüklənibsə",
                    ),
                    notApplicableAllowed = true,
                ),
            ),
        )
    }
}

enum class CheckResult {
    OK,
    DEFECT,

    /** Only for items that allow it (e.g. container locks without a container). */
    NOT_APPLICABLE,
}

/** A defect photo on the phone; [photoId] is the id the server expects for it (docs/16 §7, §8). */
data class CheckPhoto(val photoId: String, val filePath: String)

data class CheckAnswer(
    val key: String,
    val result: CheckResult,
    /** Defects only. */
    val note: String? = null,
    /** Defects only. */
    val photos: List<CheckPhoto> = emptyList(),
)

/** A vehicle as the server names it. */
data class VehicleInfo(
    val vehicleId: String?,
    val registrationNumber: String?,
    val displayName: String? = null,
    val trailerRegistrationNumber: String? = null,
)

enum class VehicleIdentification {
    /** The vehicle's tag was read. */
    NFC,

    /** The tag could not be read; the planned vehicle was chosen and the office reviews the shift. */
    MANUAL,
}

sealed interface VehicleLookup {
    data class Found(val vehicle: VehicleInfo, val isPlanned: Boolean) : VehicleLookup

    /** No active vehicle has this tag. */
    data object UnknownTag : VehicleLookup

    /** The server could not be asked now; it checks the tag when the start is sent. */
    data object Unverified : VehicleLookup
}

/** Everything the driver confirmed at the vehicle; stored on the phone before it is sent (docs/16 §7). */
data class ShiftStartDraft(
    val commandId: String,
    /** Exactly one of [tagUid] and [manualVehicle]. */
    val tagUid: String?,
    val manualVehicle: VehicleInfo?,
    val tagScannedAt: Instant,
    /** What the phone knows about the vehicle, for the screens until the server answers. */
    val vehicle: VehicleInfo?,
    val restWarningAcknowledged: Boolean,
    /** The list the driver answered, as it was when the check began. */
    val template: CheckTemplate,
    val answers: List<CheckAnswer>,
) {
    val defectCount: Int get() = answers.count { it.result == CheckResult.DEFECT }

    val photos: List<CheckPhoto> get() = answers.flatMap { it.photos }
}

/** Server summary of a shift's vehicle check. */
data class VehicleCheckSummary(
    val defectCount: Int,
    val photosExpected: Int,
    val photosReceived: Int,
)
