package com.ezinn.kiosk

import android.app.Application
import com.ezinn.kiosk.data.local.DatabaseSeeder
import com.ezinn.kiosk.data.local.KioskDatabase
import com.ezinn.kiosk.domain.payment.StripeCheckoutGateway
import com.ezinn.kiosk.domain.pms.LocalCardAuthority
import com.ezinn.kiosk.domain.pms.LocalTempPmsGateway
import com.ezinn.kiosk.hardware.service.HardwareClient
import com.ezinn.kiosk.orchestrator.KioskOrchestrator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class EzinnKioskApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: KioskDatabase
        private set
    lateinit var cardAuthority: LocalCardAuthority
        private set
    lateinit var pmsGateway: LocalTempPmsGateway
        private set
    lateinit var hardwareClient: HardwareClient
        private set
    lateinit var stripeGateway: StripeCheckoutGateway
        private set
    lateinit var orchestrator: KioskOrchestrator
        private set

    override fun onCreate() {
        super.onCreate()
        // Only initialize full UI orchestrator & DB inside the main :ui process (not :hardware daemon)
        val processName = getProcessNameCompat()
        if (!processName.endsWith(":hardware")) {
            database = KioskDatabase.getInstance(this)
            cardAuthority = LocalCardAuthority(database)
            pmsGateway = LocalTempPmsGateway(database)
            hardwareClient = HardwareClient(this)
            hardwareClient.bind()
            stripeGateway = StripeCheckoutGateway(this)
            orchestrator = KioskOrchestrator(database, pmsGateway, cardAuthority, hardwareClient, stripeGateway)

            appScope.launch {
                DatabaseSeeder.seedIfEmpty(database, cardAuthority)
            }
        }
    }

    private fun getProcessNameCompat(): String {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            return getProcessName()
        }
        return runCatching {
            java.io.File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n')
        }.getOrDefault(packageName).ifBlank { packageName }
    }
}
