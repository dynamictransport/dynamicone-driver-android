package com.dynamictransport.dynamicone.core.mdm

import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.feature.mdm.ProvisioningScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Android's set-up of a factory-reset phone from the office's QR code (docs/29 §12). The system opens this activity
 * twice, and nobody else can (`BIND_DEVICE_ADMIN`):
 *
 * 1. `GET_PROVISIONING_MODE`: the app answers "fully managed device" and hands the QR code's extras on.
 * 2. `ADMIN_POLICY_COMPLIANCE`: the app is device owner now. It enrols the phone with the code from the QR code and
 *    gives the phone back to the set-up wizard.
 *
 * Every path ends with `RESULT_OK`: any other answer makes Android wipe the phone again. When the enrolment did not
 * get through in time, the code waits and [ProvisioningEnrollWorker] finishes the job.
 */
@AndroidEntryPoint
class ProvisioningActivity : ComponentActivity() {

    @Inject
    lateinit var enrollment: ProvisioningEnrollment

    private var state by mutableStateOf(ProvisioningState.WORKING)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.action) {
            DevicePolicyManager.ACTION_GET_PROVISIONING_MODE -> answerMode()
            DevicePolicyManager.ACTION_ADMIN_POLICY_COMPLIANCE -> enrol()
            else -> finish()
        }
    }

    private fun answerMode() {
        val answer = Intent()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            answer.putExtra(DevicePolicyManager.EXTRA_PROVISIONING_MODE, DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE)
        }
        ProvisioningExtras.adminExtras(intent)?.let { answer.putExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, it) }
        setResult(RESULT_OK, answer)
        finish()
    }

    private fun enrol() {
        enableEdgeToEdge()
        setContent { DynamicOneTheme { ProvisioningScreen(state) } }
        // Set before the work starts: leaving the screen any way must never read as a failure.
        setResult(RESULT_OK)
        val code = ProvisioningExtras.adminExtras(intent)?.getString(ProvisioningExtras.ENROLLMENT_CODE)
        lifecycleScope.launch {
            val accepted = enrollment.accept(code)
            val outcome = if (accepted || enrollment.hasPending()) tryEnrol() else ProvisioningEnrollOutcome.NONE
            state = when (outcome) {
                ProvisioningEnrollOutcome.ENROLLED -> ProvisioningState.ENROLLED
                ProvisioningEnrollOutcome.WAITING -> ProvisioningState.LATER
                ProvisioningEnrollOutcome.NONE, ProvisioningEnrollOutcome.GIVEN_UP -> ProvisioningState.BY_HAND
            }
            delay(RESULT_SHOWN_MILLIS)
            finish()
        }
    }

    /** The Wi-Fi of the set-up is up, but only just: a few attempts before the wizard goes on. */
    private suspend fun tryEnrol(): ProvisioningEnrollOutcome {
        var outcome = ProvisioningEnrollOutcome.WAITING
        withTimeoutOrNull(ENROL_WAIT_MILLIS) {
            while (true) {
                outcome = enrollment.enroll()
                if (outcome != ProvisioningEnrollOutcome.WAITING) break
                delay(RETRY_MILLIS)
            }
        }
        return outcome
    }

    private companion object {
        const val ENROL_WAIT_MILLIS = 45_000L
        const val RETRY_MILLIS = 4_000L
        const val RESULT_SHOWN_MILLIS = 2_500L
    }
}

/** What [ProvisioningScreen] tells the person holding the phone. */
enum class ProvisioningState {
    WORKING,
    ENROLLED,

    /** No answer from the office yet; the phone keeps trying by itself. */
    LATER,

    /** The QR code brought no usable code: the phone is enrolled with a typed code. */
    BY_HAND,
}
