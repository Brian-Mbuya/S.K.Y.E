package com.jarvis.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * What the phone keeps of its own signals (v5, 2026-09-20), so Jarvis runs
 * with the Dell away. Three small tables:
 *
 * - [LedgerRow]: one M-Pesa transaction, from the parser, keyed by its code.
 * - [ReadingRow]: one sensor reading (battery, place, screen) as published,
 *   kept two weeks so "usual" has a baseline on the phone.
 * - [DecisionRow]: what the phone's own rules decided, every evaluation,
 *   silence included — the same log the Dell keeps, written here first and
 *   synced when the link is back.
 */
@Entity(tableName = "ledger")
data class LedgerRow(
    @PrimaryKey val code: String,
    /** Epoch millis. */
    val at: Long,
    val kind: String,
    /** "in" or "out". */
    val direction: String,
    val amountKes: Double,
    val feeKes: Double?,
    val balanceKes: Double?,
    val fulizaOutstandingKes: Double?,
    val fulizaDue: String?,
    val counterparty: String?,
)

@Dao
interface LedgerDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun put(rows: List<LedgerRow>)

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun replace(row: LedgerRow)

    @Query("SELECT * FROM ledger WHERE code = :code") suspend fun byCode(code: String): LedgerRow?

    /**
     * Store a parsed transaction, merging a second message under the same
     * code (a purchase and its Fuliza notice) instead of dropping it. True
     * when the stored row changed — the caller only re-sends what is new.
     */
    @androidx.room.Transaction
    suspend fun record(row: LedgerRow): Boolean {
        val merged = com.jarvis.app.sensors.Money.merge(byCode(row.code), row) ?: return false
        replace(merged)
        return true
    }

    @Query("SELECT * FROM ledger WHERE at >= :sinceMillis ORDER BY at ASC")
    suspend fun since(sinceMillis: Long): List<LedgerRow>

    @Query("SELECT COUNT(*) FROM ledger") suspend fun count(): Int
}

@Entity(tableName = "readings")
data class ReadingRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val source: String,
    /** Epoch millis. */
    val at: Long,
    /** The published feature map, as JSON. */
    val json: String,
)

@Dao
interface ReadingDao {
    @Insert suspend fun put(row: ReadingRow)

    @Query("SELECT * FROM readings WHERE source = :source AND at >= :sinceMillis ORDER BY at ASC")
    suspend fun since(source: String, sinceMillis: Long): List<ReadingRow>

    @Query("DELETE FROM readings WHERE at < :beforeMillis") suspend fun prune(beforeMillis: Long)
}

@Entity(tableName = "decisions")
data class DecisionRow(
    @PrimaryKey val id: String,
    /** Epoch millis. */
    val at: Long,
    val action: String,
    /** Newline-joined. */
    val reasons: String,
    val spoke: Boolean,
    val suppressedBy: String?,
    val urgent: Boolean,
    /** accepted | dismissed | stop_this, once he has said. */
    val response: String?,
    /** Whether the Dell has this row (and its response) yet. */
    val synced: Boolean,
)

@Dao
interface DecisionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(row: DecisionRow)

    @Query("SELECT * FROM decisions WHERE at >= :sinceMillis ORDER BY at DESC")
    suspend fun since(sinceMillis: Long): List<DecisionRow>

    /**
     * What the gates count as said: delivered rows, and held ones he answered on
     * the card (a held nudge is on the screen, not in the shade), newest first.
     */
    @Query("SELECT * FROM decisions WHERE (spoke = 1 OR response IS NOT NULL) AND at >= :sinceMillis ORDER BY at DESC")
    suspend fun spokenSince(sinceMillis: Long): List<DecisionRow>

    @Query("SELECT * FROM decisions WHERE synced = 0 ORDER BY at ASC LIMIT 200")
    suspend fun unsynced(): List<DecisionRow>

    @Query("UPDATE decisions SET synced = 1 WHERE id IN (:ids)") suspend fun markSynced(ids: List<String>)

    @Query("UPDATE decisions SET response = :response, synced = 0 WHERE id = :id")
    suspend fun respond(id: String, response: String)

    @Query("SELECT * FROM decisions WHERE id = :id") suspend fun byId(id: String): DecisionRow?

    @Query("DELETE FROM decisions WHERE at < :beforeMillis AND synced = 1") suspend fun prune(beforeMillis: Long)
}
