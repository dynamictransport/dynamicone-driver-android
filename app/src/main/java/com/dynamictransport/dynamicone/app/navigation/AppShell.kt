package com.dynamictransport.dynamicone.app.navigation

import com.dynamictransport.dynamicone.domain.model.AppModule

/**
 * Top-level areas of the app and the modules that bring them (any one of [modules] is enough; empty: every account).
 * Declaration order is the bottom bar order; a lower [priority] wins a place in the bar when more areas are enabled
 * than fit. [personal] areas show data of the person, not of the truck: a vehicle tablet leaves them out (docs/34 §5).
 * [hiddenForDrivers] areas have no menu entry on a driver's account for now (owner decision, 2026-12-25); other
 * accounts keep them.
 */
enum class AppSection(
    val modules: Set<AppModule>,
    val priority: Int,
    val personal: Boolean = false,
    val hiddenForDrivers: Boolean = false,
) {
    HOME(setOf(AppModule.DRIVER), 0),
    TRIPS(setOf(AppModule.DRIVER), 2),
    DOCUMENTS(setOf(AppModule.DRIVER), 4),
    MESSAGES(setOf(AppModule.DRIVER), 3),
    ATTENDANCE(setOf(AppModule.OFFICE_ATTENDANCE), 1),

    /**
     * Workshop stock (docs/34): the technician's daily screen, so it gets a place in the bar right after attendance.
     * It shares its priority with DOCUMENTS, which is declared first and wins the tie: a driver's four daily areas
     * are never pushed out.
     */
    WORKSHOP_STOCK(setOf(AppModule.WORKSHOP_STOCK), 4),
    ATTENDANCE_RECORDS(setOf(AppModule.OFFICE_ATTENDANCE), 5),

    /** Personnel documents to sign (docs/17): in the office bar; drivers reach them only from the home card. */
    HR_DOCUMENTS(setOf(AppModule.HR_DOCUMENTS), 6, personal = true, hiddenForDrivers = true),

    /** Files of the own personnel file: the history (`hrDocuments`) and the driver's required documents (`driver`). */
    MY_DOCUMENTS(setOf(AppModule.HR_DOCUMENTS, AppModule.DRIVER), 7, personal = true),

    /** Files of the driver's assigned vehicle. */
    VEHICLE_DOCUMENTS(setOf(AppModule.DRIVER), 8),

    /** Cash approved by finance that this account hands over to personnel (docs/28). */
    CASH_DISBURSEMENTS(setOf(AppModule.CASH_DISBURSEMENTS), 9, personal = true),

    /** The account's own cash payments and signed receipts (docs/28). */
    MY_CASH_PAYMENTS(setOf(AppModule.CASH_PAYMENTS), 10, personal = true, hiddenForDrivers = true),

    /** The own leave requests (docs/31): from the profile and the home card. */
    LEAVE_PLANS(setOf(AppModule.LEAVE_PLANS), 11, personal = true),

    /** Every account; always the last item of the bar. */
    PROFILE(emptySet(), Int.MAX_VALUE),
}

data class ShellLayout(
    val bottomBar: List<AppSection>,
    /** Enabled areas without a place in the bar; the profile lists them. */
    val overflow: List<AppSection>,
) {
    /** The first screen after signing in. */
    val start: AppSection get() = bottomBar.first()
}

/** Builds the navigation of the signed-in account from its server modules (CLAUDE.md §7: at most 5 bar items). */
object AppShell {
    const val MAX_BOTTOM_BAR_ITEMS = 5

    fun layout(modules: Set<AppModule>): ShellLayout {
        val personalData = AppModule.showsPersonalData(modules)
        val driver = AppModule.DRIVER in modules
        val enabled = AppSection.entries.filter { section ->
            section.modules.any { it in modules } && (personalData || !section.personal) && !(driver && section.hiddenForDrivers)
        }
        val inBar = enabled.sortedBy { it.priority }.take(MAX_BOTTOM_BAR_ITEMS - 1).toSet()
        return ShellLayout(
            bottomBar = enabled.filter { it in inBar } + AppSection.PROFILE,
            overflow = enabled.filterNot { it in inBar },
        )
    }
}
