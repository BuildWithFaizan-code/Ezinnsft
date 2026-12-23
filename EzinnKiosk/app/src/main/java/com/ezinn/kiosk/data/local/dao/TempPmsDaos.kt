package com.ezinn.kiosk.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.ezinn.kiosk.data.local.entities.BookingEntity
import com.ezinn.kiosk.data.local.entities.FolioItemEntity
import com.ezinn.kiosk.data.local.entities.GuestEntity
import com.ezinn.kiosk.data.local.entities.RoomEntity
import com.ezinn.kiosk.data.local.entities.RoomKeyEntity
import com.ezinn.kiosk.data.local.entities.RoomTypeEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TempPmsDao {
    @Query("SELECT * FROM temp_pms_room_types ORDER BY rateUsdCents ASC")
    suspend fun getRoomTypes(): List<RoomTypeEntity>

    @Query("SELECT * FROM temp_pms_room_types WHERE typeId = :typeId LIMIT 1")
    suspend fun getRoomType(typeId: String): RoomTypeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRoomTypes(types: List<RoomTypeEntity>)

    @Query("SELECT * FROM temp_pms_rooms WHERE typeId = :typeId ORDER BY roomNumber ASC")
    suspend fun getRoomsByType(typeId: String): List<RoomEntity>

    @Query("SELECT * FROM temp_pms_rooms WHERE roomNumber = :roomNumber LIMIT 1")
    suspend fun getRoom(roomNumber: String): RoomEntity?

    @Query("SELECT * FROM temp_pms_rooms ORDER BY roomNumber ASC")
    fun observeAllRooms(): Flow<List<RoomEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRooms(rooms: List<RoomEntity>)

    @Query(
        """
        UPDATE temp_pms_rooms
        SET lockOwnerKioskId = :kioskId, lockExpiresAtEpochMs = :expiresAt
        WHERE roomNumber = :roomNumber
          AND status = 'AVAILABLE'
          AND (lockExpiresAtEpochMs IS NULL OR lockExpiresAtEpochMs < :nowMs OR lockOwnerKioskId = :kioskId)
        """
    )
    suspend fun tryAcquireLock(roomNumber: String, kioskId: String, nowMs: Long, expiresAt: Long): Int

    @Query("UPDATE temp_pms_rooms SET lockOwnerKioskId = NULL, lockExpiresAtEpochMs = NULL WHERE roomNumber = :roomNumber AND lockOwnerKioskId = :kioskId")
    suspend fun releaseLock(roomNumber: String, kioskId: String)

    @Query("UPDATE temp_pms_rooms SET status = :status, lockOwnerKioskId = NULL, lockExpiresAtEpochMs = NULL WHERE roomNumber = :roomNumber")
    suspend fun updateRoomStatus(roomNumber: String, status: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGuest(guest: GuestEntity)

    @Query("SELECT * FROM temp_pms_guests WHERE guestId = :guestId LIMIT 1")
    suspend fun getGuest(guestId: String): GuestEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBooking(booking: BookingEntity)

    @Query("SELECT * FROM temp_pms_bookings WHERE bookingId = :bookingId LIMIT 1")
    suspend fun getBookingById(bookingId: String): BookingEntity?

    @Query(
        """
        SELECT * FROM temp_pms_bookings
        WHERE UPPER(confirmationCode) = UPPER(:query)
           OR roomNumber = :query
        ORDER BY CASE WHEN status = 'CHECKED_IN' THEN 0 ELSE 1 END, updatedAtEpochMs DESC LIMIT 1
        """
    )
    suspend fun findBookingByCodeOrRoom(query: String): BookingEntity?

    @Query("SELECT * FROM temp_pms_bookings WHERE status = 'CHECKED_IN' ORDER BY checkInEpochMs DESC")
    suspend fun getActiveCheckedInBookings(): List<BookingEntity>

    @Query("SELECT * FROM temp_pms_bookings ORDER BY updatedAtEpochMs DESC")
    fun observeAllBookings(): Flow<List<BookingEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolioItem(item: FolioItemEntity)

    @Query("SELECT * FROM temp_pms_folio_items WHERE bookingId = :bookingId ORDER BY createdAtEpochMs ASC")
    suspend fun getFolioItems(bookingId: String): List<FolioItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRoomKey(key: RoomKeyEntity)

    @Query("SELECT * FROM temp_pms_room_keys WHERE UPPER(cardUid) = UPPER(:cardUid) ORDER BY issuedAtEpochMs DESC LIMIT 1")
    suspend fun getLatestKeyByUid(cardUid: String): RoomKeyEntity?

    @Query("SELECT * FROM temp_pms_room_keys WHERE UPPER(roomAccessKey) = UPPER(:accessKey) ORDER BY issuedAtEpochMs DESC LIMIT 1")
    suspend fun getLatestKeyByAccessKey(accessKey: String): RoomKeyEntity?

    @Query("SELECT * FROM temp_pms_room_keys WHERE bookingId = :bookingId AND status = 'ACTIVE' ORDER BY issuedAtEpochMs DESC LIMIT 1")
    suspend fun getActiveKeyForBooking(bookingId: String): RoomKeyEntity?

    @Query("UPDATE temp_pms_room_keys SET status = :newStatus, revokedAtEpochMs = :nowMs WHERE bookingId = :bookingId AND status = 'ACTIVE'")
    suspend fun revokeKeysForBooking(bookingId: String, newStatus: String, nowMs: Long)

    @Query("UPDATE temp_pms_room_keys SET status = :newStatus, revokedAtEpochMs = :nowMs WHERE UPPER(cardUid) = UPPER(:cardUid) AND status = 'ACTIVE'")
    suspend fun revokeKeyByUid(cardUid: String, newStatus: String, nowMs: Long)

    @Query("UPDATE temp_pms_room_keys SET keySeq = :newKeySeq, payloadHex = :newPayloadHex, validUntilEpochMs = :newValidUntil WHERE UPPER(cardUid) = UPPER(:cardUid) AND status = 'ACTIVE'")
    suspend fun updateKeyValidity(cardUid: String, newKeySeq: Int, newPayloadHex: String, newValidUntil: Long)
}
