package com.ezinn.kiosk.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.ezinn.kiosk.data.local.dao.AuditLogDao
import com.ezinn.kiosk.data.local.dao.CashInventoryDao
import com.ezinn.kiosk.data.local.dao.EscrowVoucherDao
import com.ezinn.kiosk.data.local.dao.HardwareHealthDao
import com.ezinn.kiosk.data.local.dao.ReceiptJobDao
import com.ezinn.kiosk.data.local.dao.TempPmsDao
import com.ezinn.kiosk.data.local.dao.TxWalDao
import com.ezinn.kiosk.data.local.entities.AuditLogEntity
import com.ezinn.kiosk.data.local.entities.BookingEntity
import com.ezinn.kiosk.data.local.entities.CashInventoryEntity
import com.ezinn.kiosk.data.local.entities.EscrowVoucherEntity
import com.ezinn.kiosk.data.local.entities.FolioItemEntity
import com.ezinn.kiosk.data.local.entities.GuestEntity
import com.ezinn.kiosk.data.local.entities.HardwareHealthEntity
import com.ezinn.kiosk.data.local.entities.ReceiptJobEntity
import com.ezinn.kiosk.data.local.entities.RoomEntity
import com.ezinn.kiosk.data.local.entities.RoomKeyEntity
import com.ezinn.kiosk.data.local.entities.RoomTypeEntity
import com.ezinn.kiosk.data.local.entities.TxWalEntity

@Database(
    entities = [
        // Permanent Kiosk Core Tables
        TxWalEntity::class,
        CashInventoryEntity::class,
        EscrowVoucherEntity::class,
        ReceiptJobEntity::class,
        HardwareHealthEntity::class,
        AuditLogEntity::class,
        // Swappable Temporary Hotel PMS Tables
        RoomTypeEntity::class,
        RoomEntity::class,
        GuestEntity::class,
        BookingEntity::class,
        FolioItemEntity::class,
        RoomKeyEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class KioskDatabase : RoomDatabase() {
    abstract fun txWalDao(): TxWalDao
    abstract fun cashInventoryDao(): CashInventoryDao
    abstract fun escrowVoucherDao(): EscrowVoucherDao
    abstract fun receiptJobDao(): ReceiptJobDao
    abstract fun hardwareHealthDao(): HardwareHealthDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun tempPmsDao(): TempPmsDao

    companion object {
        @Volatile
        private var INSTANCE: KioskDatabase? = null

        fun getInstance(context: Context): KioskDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    KioskDatabase::class.java,
                    "ezinn_kiosk_core.db"
                )
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
