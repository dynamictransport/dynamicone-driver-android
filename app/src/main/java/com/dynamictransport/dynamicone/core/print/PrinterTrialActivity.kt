package com.dynamictransport.dynamicone.core.print

import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/**
 * A technician's tool (docs/29 §23.5), not a screen of the app: it has no place in the menus and only a computer
 * on the USB cable can open it.
 *
 *     adb shell am start -n <package>/com.dynamictransport.dynamicone.core.print.PrinterTrialActivity
 *
 * prints the test page. `--es framing plain` sends the page unpacked; `--ez pdf true` prints `print-trial.pdf` from
 * the app's own folder on the shared storage instead. What happens is shown on the screen and written to the log
 * under `PrinterTrial`. The lines are for the technician and are not translated.
 */
@AndroidEntryPoint
class PrinterTrialActivity : ComponentActivity() {

    @Inject
    lateinit var printer: DocumentPrinter

    private lateinit var log: TextView

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { run() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        log = TextView(this).apply {
            textSize = TEXT_SP
            setPadding(PADDING_PX, PADDING_PX, PADDING_PX, PADDING_PX)
        }
        setContentView(ScrollView(this).apply { addView(log) })
        if (savedInstanceState != null) {
            say("Already ran; start the activity again for another page.")
            return
        }
        val missing = (BlePrinterLink.CONNECT_PERMISSIONS + BlePrinterLink.SCAN_PERMISSIONS)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) run() else askPermissions.launch(missing.toTypedArray())
    }

    private fun run() {
        val framing = if (intent.getStringExtra(EXTRA_FRAMING) == "plain") PageFraming.PLAIN else PageFraming.COMPRESSED
        val pdf = intent.getBooleanExtra(EXTRA_PDF, false)
        lifecycleScope.launch {
            val started = System.currentTimeMillis()
            val outcome = if (pdf) {
                val file = File(getExternalFilesDir(null), PDF_NAME)
                say("Printing ${file.path} (${file.length()} bytes), $framing …")
                printer.print(file, framing = framing)
            } else {
                say("Printing the test page, $framing …")
                printer.printTestPage(framing)
            }
            val seconds = (System.currentTimeMillis() - started) / MILLIS_PER_SECOND
            say(
                when (outcome) {
                    is PrintOutcome.Printed -> "PRINTED ${outcome.sheets} sheet(s) in $seconds s"
                    is PrintOutcome.Failed -> "FAILED ${outcome.failure.detail} after ${outcome.sheets} sheet(s), $seconds s"
                },
            )
        }
    }

    private fun say(line: String) {
        Log.i(TAG, line)
        log.append(line + "\n")
    }

    private companion object {
        const val TAG = "PrinterTrial"
        const val EXTRA_FRAMING = "framing"
        const val EXTRA_PDF = "pdf"
        const val PDF_NAME = "print-trial.pdf"
        const val TEXT_SP = 18f
        const val PADDING_PX = 48
        const val MILLIS_PER_SECOND = 1000
    }
}
