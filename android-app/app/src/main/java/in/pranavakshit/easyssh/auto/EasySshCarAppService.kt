package `in`.pranavakshit.easyssh.auto

import android.content.Intent
import androidx.car.app.CarAppService
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator

/**
 * Android Auto entry point presenting a strictly read-only, multi-page
 * server statistics viewer for the SSH session connected on the phone.
 */
class EasySshCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator {
        // Personal/sideloaded build: accept Android Auto head units & Desktop Head Unit.
        return HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    }

    override fun onCreateSession(): Session {
        return object : Session() {
            override fun onCreateScreen(intent: Intent) = AutoDashboardScreen(carContext)
        }
    }
}
