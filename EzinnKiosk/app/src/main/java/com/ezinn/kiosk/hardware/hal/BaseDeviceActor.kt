package com.ezinn.kiosk.hardware.hal

import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceStatusSnapshot
import com.ezinn.kiosk.domain.model.DeviceType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * Gives every physical COM/USB peripheral its own dedicated single-thread command queue
 * so status polls and critical transactions can NEVER collide on the same wire.
 */
abstract class BaseDeviceActor(val deviceType: DeviceType) {
    private val dispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "hal-${deviceType.name}").apply { isDaemon = true }
        }.asCoroutineDispatcher()

    @Volatile
    protected var currentSnapshot = DeviceStatusSnapshot(
        device = deviceType,
        state = DeviceHealthState.INITIALIZING,
        detail = "Initializing driver"
    )

    @Volatile
    var isBusyInTransaction: Boolean = false
        protected set

    fun snapshot(): DeviceStatusSnapshot = currentSnapshot

    suspend fun <T> execute(block: suspend () -> T): T =
        withContext(dispatcher) { block() }

    protected fun updateState(state: DeviceHealthState, detail: String, flag: String = "") {
        currentSnapshot = DeviceStatusSnapshot(
            device = deviceType,
            state = state,
            detail = detail,
            secondaryFlag = flag,
            lastUpdatedMs = System.currentTimeMillis()
        )
    }

    open fun shutdown() {
        dispatcher.close()
    }
}

/**
 * Shared Mifare Classic default/hotel transport key helper.
 */
object MifareKeyConfig {
    // Default factory transport key FF..FF; configurable per hotel deployment.
    val DEFAULT_KEY_A = byteArrayOf(
        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()
    )
    const val HOTEL_SECTOR = 1 // Sector 1: Blocks 4, 5, 6 (48 bytes; Block 4 = 16B unique room key, NEVER write Trailer Block 7!)
    const val LEGACY_HOTEL_SECTOR = 2 // Backwards-compatible read fallback for older Sector 2 cards
    const val TARGET_BLOCK_4 = 4 // Sector 1, Block 0 (safe 16-byte user data block)

    /** Guards against overwriting Block 0 (UID) or any Sector Trailer block (3, 7, 11, 15, ...). */
    fun isSafeDataBlock(absBlock: Int): Boolean =
        absBlock >= 4 && (absBlock % 4) != 3
}
