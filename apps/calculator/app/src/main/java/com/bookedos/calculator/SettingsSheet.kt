// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator

import android.widget.LinearLayout
import com.bookedos.ui.Rows
import com.bookedos.ui.Sheet
import com.bookedos.ui.Ui

/** Settings: rates when Currency opens, where the rates come from and what that one request carries, and About. */
class SettingsSheet(private val a: CalculatorActivity) : Sheet(a, "Settings", onCloseTap = { a.host.close() }) {
    init {
        val auto = Rows.Toggle(a, a.rates.autoUpdate, "Update rates when opened")
        row("Update rates when opened", "On Wi-Fi, once a day at most", auto) {
            a.rates.autoUpdate = !a.rates.autoUpdate; auto.on = a.rates.autoUpdate
        }
        body.addView(Ui.hairline(a))
        body.addView(Widgets.para(a, "Exchange rates: the European Central Bank's euro rates, published on working days.", 15f))
        body.addView(Widgets.para(a, "Privacy: amounts and currencies are never sent. The rate download is the only network " +
            "request; the European Central Bank's server sees the usual connection details (your address, the time) and " +
            "the user agent \"BookedCalculator\".", 15f))
        body.addView(Widgets.para(a, "Units: NIST SP 811, with the US survey foot retired (2023) and the imperial units of the " +
            "UK Weights and Measures Act 1985.", 15f))
        body.addView(Ui.hairline(a))
        body.addView(Widgets.para(a, "About", Ui.BODY_SP, 700).apply { isAccessibilityHeading = true; setPadding(paddingLeft, Ui.dp(a, 16f), paddingRight, paddingBottom) })
        body.addView(about())
    }

    /** The app's name and version and who made it, in a settings row's type. */
    private fun about(): LinearLayout = Ui.vertical(a).apply {
        setPadding(Ui.dp(a, Ui.MARGIN_DP), Ui.dp(a, 4f), Ui.dp(a, Ui.MARGIN_DP), Ui.dp(a, 16f))
        val version = try { a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
        addView(Ui.text(a, a.getString(R.string.app_name), Ui.BODY_SP))
        for (s in listOf("Version $version", "A BookedOS Development app, made in 2026"))
            addView(Ui.text(a, s, Ui.SMALL_SP).apply { setPadding(0, Ui.dp(a, 4f), 0, 0) })
    }
}
