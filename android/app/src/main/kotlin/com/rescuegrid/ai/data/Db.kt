package com.rescuegrid.ai.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/** One mesh message: the signed bytes that are relayed, plus what this phone knows about it. */
@Entity(tableName = "messages", indices = [Index("expiresAt"), Index("ref")])
data class MessageRow(
    @PrimaryKey val id: String,
    val envelope: ByteArray,
    val type: Int,
    val senderKeyId: String,
    val recipientKeyId: String,
    val hopsLeft: Int,
    val createdAt: Long,
    val receivedAt: Long,
    val expiresAt: Long,
    val own: Boolean,
    val encrypted: Boolean,
    /** Verified role of the sender: 0 unverified, 1 rescuer, 2 officer. */
    val role: Int,
    val verifiedName: String?,
    val fromAuthority: Boolean,
    /** Payload JSON encrypted at rest with a Keystore key; null when addressed to someone else. */
    val content: ByteArray?,
    /** For status updates and receipts: the message they refer to. */
    val ref: String?,
    /** Comma-separated neighbour ids that confirmed they stored it. */
    val custodyPeers: String = "",
    val destinationAt: Long? = null,
    val destinationBy: String? = null,
    val cloudAt: Long? = null,
    val uploadedAt: Long? = null,
    val uploadNote: String? = null,
)

@Dao
interface MessageDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: MessageRow): Long

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun get(id: String): MessageRow?

    @Query("SELECT COUNT(*) FROM messages WHERE id = :id")
    suspend fun count(id: String): Int

    @Query("SELECT * FROM messages WHERE expiresAt >= :now ORDER BY receivedAt")
    suspend fun live(now: Long): List<MessageRow>

    @Query("DELETE FROM messages WHERE own = 0 AND expiresAt < :before")
    suspend fun purge(before: Long)

    @Query("SELECT * FROM messages ORDER BY createdAt DESC LIMIT 500")
    fun observe(): Flow<List<MessageRow>>

    @Query("UPDATE messages SET custodyPeers = CASE WHEN custodyPeers = '' THEN :peer ELSE custodyPeers || ',' || :peer END WHERE id = :id AND instr(custodyPeers, :peer) = 0")
    suspend fun addCustody(id: String, peer: String)

    @Query("UPDATE messages SET destinationAt = :at, destinationBy = :by WHERE id = :id AND destinationAt IS NULL")
    suspend fun setDestination(id: String, at: Long, by: String?)

    @Query("UPDATE messages SET cloudAt = :at WHERE id = :id AND cloudAt IS NULL")
    suspend fun setCloud(id: String, at: Long)

    @Query("UPDATE messages SET uploadedAt = :at, uploadNote = :note WHERE id = :id")
    suspend fun setUploaded(id: String, at: Long, note: String?)

    /** For messages downloaded from the server: uploadedAt 0 means "there, but not carried up by this phone". */
    @Query("UPDATE messages SET uploadedAt = 0 WHERE id = :id AND uploadedAt IS NULL")
    suspend fun markOnServer(id: String)

    /** Not yet on the server: everything except server receipts and local-area beacons. */
    @Query("SELECT * FROM messages WHERE uploadedAt IS NULL AND expiresAt >= :now AND fromAuthority = 0 AND type != 6 AND (own = 1 OR :relayOthers = 1) ORDER BY type = 1 DESC, createdAt LIMIT :limit")
    suspend fun pendingUpload(now: Long, relayOthers: Boolean, limit: Int): List<MessageRow>

    @Query("DELETE FROM messages")
    suspend fun clear()
}

@Database(entities = [MessageRow::class], version = 1, exportSchema = false)
abstract class RescueDb : RoomDatabase() {
    abstract fun messages(): MessageDao

    companion object {
        // Schema changes from here on need a Migration; never fall back to destructive recreation.
        fun open(context: Context): RescueDb =
            Room.databaseBuilder(context, RescueDb::class.java, "rescuegrid.db").build()
    }
}
