package com.jarvis.app.data.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.jarvis.app.data.local.JarvisDatabase
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A small encrypted seed so a dead Dell SSD is not a return to zero.
 *
 * Distinct from the Room cache, which is a working copy the app reads from. This
 * is a *recovery* artifact: the minimum needed to reconstitute a usable Jarvis —
 * the semester, the timetable, the current plan, upcoming reminders — small
 * enough to hand to a new server and be understood without the app that wrote
 * it.
 *
 * Deliberately not the whole database. A full local mirror is a second copy of
 * everything to keep correct and to lose, and the thing worth protecting is the
 * handful of facts that took a human to enter.
 *
 * **On the encryption.** Room already lives in app-private storage, so on an
 * unrooted device the encryption buys little *while the file stays there*. It
 * exists because a recovery seed is only useful if it can leave — copied to a
 * laptop, a drive, another phone — and the moment it leaves the sandbox it is a
 * plaintext record of someone's timetable and study history. Encrypting at
 * write time means there is never an unencrypted version to forget about.
 *
 * The key is generated in the Android Keystore and never leaves it, which also
 * sets the honest limit of this design: a snapshot copied off the phone cannot
 * be decrypted without the phone. That makes it a defence against a dead Dell,
 * not against a lost phone. Off-device recovery would need a passphrase the
 * user supplies, and that is a different feature with a different failure mode
 * — one worth building deliberately rather than implying by accident.
 */
class RecoverySnapshot(private val context: Context) {

    @Serializable
    data class Snapshot(
        val writtenAt: Long,
        val semesters: List<SemesterSeed> = emptyList(),
        val timetable: List<SlotSeed> = emptyList(),
        val plan: List<BlockSeed> = emptyList(),
        val reminders: List<ReminderSeed> = emptyList(),
    )

    @Serializable
    data class SemesterSeed(
        val label: String,
        val startsOn: String?,
        val endsOn: String?,
        val isCurrent: Boolean,
    )

    @Serializable
    data class SlotSeed(
        val courseCode: String,
        val courseTitle: String,
        val weekday: Int,
        val startTime: String,
        val endTime: String,
        val venue: String?,
        val tz: String,
    )

    @Serializable
    data class BlockSeed(
        val title: String,
        val planDate: String,
        val startAt: Long,
        val endAt: Long,
        val minutes: Int,
        val status: String,
    )

    @Serializable
    data class ReminderSeed(val kind: String, val fireAt: Long, val title: String, val body: String)

    private val json = Json { ignoreUnknownKeys = true }

    fun file(): File = File(context.filesDir, FILE_NAME)

    /** Write a fresh snapshot. Returns false rather than throwing — this is a backup. */
    suspend fun write(database: JarvisDatabase, now: Long = System.currentTimeMillis()): Boolean =
        try {
            val snapshot =
                Snapshot(
                    writtenAt = now,
                    semesters =
                        database.planDao().semesters().map {
                            SemesterSeed(it.label, it.startsOn, it.endsOn, it.isCurrent)
                        },
                    timetable =
                        database.academicDao().slots().map {
                            SlotSeed(
                                courseCode = it.courseCode,
                                courseTitle = it.courseTitle,
                                weekday = it.weekday,
                                startTime = it.startTime,
                                endTime = it.endTime,
                                venue = it.venue,
                                tz = it.tz,
                            )
                        },
                    plan =
                        database
                            .planDao()
                            .itemsFor(java.time.LocalDate.now().toString())
                            .map {
                                BlockSeed(
                                    title = it.title,
                                    planDate = it.planDate,
                                    startAt = it.startAt,
                                    endAt = it.endAt,
                                    minutes = it.minutes,
                                    status = it.status,
                                )
                            },
                    reminders =
                        database.reminderDao().upcoming(now).map {
                            ReminderSeed(it.kind, it.fireAt, it.title, it.body)
                        },
                )
            writeEncrypted(json.encodeToString(Snapshot.serializer(), snapshot).toByteArray())
            true
        } catch (e: Exception) {
            // A backup that can crash the thing it is backing up is worse than
            // no backup.
            false
        }

    /** Read it back. Null when there is none, or it cannot be decrypted on this device. */
    fun read(): Snapshot? =
        try {
            readEncrypted()?.let { json.decodeFromString(Snapshot.serializer(), String(it)) }
        } catch (e: Exception) {
            null
        }

    private fun writeEncrypted(plain: ByteArray) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val body = cipher.doFinal(plain)
        // IV first, length-prefixed, so the format stays readable if the cipher
        // parameters ever change.
        file().outputStream().use { out ->
            out.write(cipher.iv.size)
            out.write(cipher.iv)
            out.write(body)
        }
    }

    private fun readEncrypted(): ByteArray? {
        val source = file()
        if (!source.isFile) return null
        return source.inputStream().use { input ->
            val ivLength = input.read()
            if (ivLength <= 0) return null
            val iv = ByteArray(ivLength)
            if (input.read(iv) != ivLength) return null
            val body = input.readBytes()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv))
            cipher.doFinal(body)
        }
    }

    /** The Keystore key, created once. It never leaves the secure hardware. */
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                // Not tied to screen unlock: the snapshot is written by
                // background sync, and a key that needs the user present would
                // simply mean the backup silently stops being written.
                .setUserAuthenticationRequired(false)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val FILE_NAME = "jarvis-recovery.bin"
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "jarvis_recovery_snapshot"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
    }
}
