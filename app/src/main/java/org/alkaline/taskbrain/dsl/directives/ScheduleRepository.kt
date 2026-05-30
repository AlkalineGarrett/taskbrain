package org.alkaline.taskbrain.dsl.directives

import android.util.Log
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.alkaline.taskbrain.data.FirestoreUsage
import org.alkaline.taskbrain.dsl.cache.DailyTimeTrigger
import org.alkaline.taskbrain.dsl.runtime.values.ScheduleFrequency
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date

/**
 * Repository for managing scheduled directive actions in Firestore.
 *
 * Schedules are stored under: users/{userId}/schedules/{scheduleId}
 *
 * This repository handles:
 * - Creating/updating schedules when directives with schedule() are saved
 * - Querying schedules that are due for execution
 * - Recording execution results and failures
 * - Pausing/cancelling schedules
 */
class ScheduleRepository(
    private val db: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {
    private fun requireUserId(): String =
        auth.currentUser?.uid ?: throw IllegalStateException("User not signed in")

    private fun schedulesCollection(userId: String) =
        db.collection("users").document(userId).collection("schedules")

    private fun scheduleRef(userId: String, scheduleId: String): DocumentReference =
        schedulesCollection(userId).document(scheduleId)

    private fun newScheduleRef(userId: String): DocumentReference =
        schedulesCollection(userId).document()

    /**
     * Creates or updates a schedule.
     *
     * If a schedule with the same directiveHash already exists on the same branch (line),
     * it will be updated. Otherwise, a new schedule is created. Dedup is per-branch so two
     * lines carrying the same directive text get independent schedules.
     *
     * @param branchId The branch (line) bearing the schedule directive
     * @param notePath The note's path for display purposes
     * @param directiveHash Hash of the directive source text
     * @param directiveSource The full directive source text (for re-parsing)
     * @param frequency The schedule frequency
     * @param atTime Optional specific time for daily/weekly schedules
     * @param precise Whether to use exact timing (AlarmManager) vs approximate (WorkManager)
     * @return The schedule ID
     */
    suspend fun upsertSchedule(
        branchId: String,
        notePath: String,
        directiveHash: String,
        directiveSource: String,
        frequency: ScheduleFrequency,
        atTime: String? = null,
        precise: Boolean = false
    ): Result<String> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()

            // Check if a schedule already exists for this directive on this branch
            val existing = findByBranchAndHash(branchId, directiveHash).getOrNull()

            if (existing != null) {
                // Update existing schedule
                val updates = mapOf(
                    "notePath" to notePath,
                    "directiveSource" to directiveSource,
                    "frequency" to frequency.identifier,
                    "atTime" to atTime,
                    "precise" to precise,
                    "nextExecution" to calculateNextExecution(frequency, atTime),
                    "status" to ScheduleStatus.ACTIVE.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                scheduleRef(userId, existing.id).update(updates).await()
                FirestoreUsage.recordWrite("upsertSchedule", FirestoreUsage.WriteType.UPDATE)
                Log.d(TAG, "Schedule updated: ${existing.id}")
                existing.id
            } else {
                // Create new schedule
                val ref = newScheduleRef(userId)
                val data = mapOf(
                    "userId" to userId,
                    // On-disk key stays "noteId" for data compatibility; the value is a branchId.
                    "noteId" to branchId,
                    "notePath" to notePath,
                    "directiveHash" to directiveHash,
                    "directiveSource" to directiveSource,
                    "frequency" to frequency.identifier,
                    "atTime" to atTime,
                    "precise" to precise,
                    "nextExecution" to calculateNextExecution(frequency, atTime),
                    "status" to ScheduleStatus.ACTIVE.name,
                    "lastExecution" to null,
                    "lastError" to null,
                    "failureCount" to 0,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                ref.set(data).await()
                FirestoreUsage.recordWrite("upsertSchedule", FirestoreUsage.WriteType.SET)
                Log.d(TAG, "Schedule created: ${ref.id}")
                ref.id
            }
        }
    }.onFailure { Log.e(TAG, "Error upserting schedule", it) }

    /**
     * Finds a schedule by branch and directive hash. Two equality filters need no composite index.
     */
    suspend fun findByBranchAndHash(branchId: String, directiveHash: String): Result<Schedule?> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            val result = schedulesCollection(userId)
                // On-disk key stays "noteId"; the value is a branchId.
                .whereEqualTo("noteId", branchId)
                .whereEqualTo("directiveHash", directiveHash)
                .limit(1)
                .get()
                .await()
            FirestoreUsage.recordRead("findScheduleByBranchAndHash", FirestoreUsage.ReadType.GET_DOCS, result.documents.size)
            result.documents.firstOrNull()?.let { doc ->
                mapToSchedule(doc.id, doc.data ?: emptyMap())
            }
        }
    }.onFailure { Log.e(TAG, "Error finding schedule by branch and hash", it) }

    /**
     * Gets all schedules attached to a specific branch (line). Mirrors AlarmRepository.getAlarmsForBranch.
     */
    suspend fun getSchedulesForBranch(branchId: String): Result<List<Schedule>> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            val result = schedulesCollection(userId)
                // On-disk key stays "noteId"; the value is a branchId.
                .whereEqualTo("noteId", branchId)
                .get()
                .await()
            FirestoreUsage.recordRead("getSchedulesForBranch", FirestoreUsage.ReadType.GET_DOCS, result.documents.size)
            result.documents.mapNotNull { doc ->
                try {
                    mapToSchedule(doc.id, doc.data ?: emptyMap())
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing schedule", e)
                    null
                }
            }
        }
    }.onFailure { Log.e(TAG, "Error getting schedules for note", it) }

    /**
     * Gets all active schedules for the current user.
     */
    suspend fun getAllActiveSchedules(): Result<List<Schedule>> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            val result = schedulesCollection(userId)
                .whereEqualTo("status", ScheduleStatus.ACTIVE.name)
                .get()
                .await()
            FirestoreUsage.recordRead("getAllActiveSchedules", FirestoreUsage.ReadType.GET_DOCS, result.documents.size)
            result.documents.mapNotNull { doc ->
                try {
                    mapToSchedule(doc.id, doc.data ?: emptyMap())
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing schedule", e)
                    null
                }
            }
        }
    }.onFailure { Log.e(TAG, "Error getting active schedules", it) }

    /**
     * Gets every schedule for the current user, regardless of status.
     * Used by the one-time branchId migration ([ScheduleManager.migrateSchedulesToBranchIds]).
     */
    suspend fun getAllSchedules(): Result<List<Schedule>> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            val result = schedulesCollection(userId).get().await()
            FirestoreUsage.recordRead("getAllSchedules", FirestoreUsage.ReadType.GET_DOCS, result.documents.size)
            result.documents.mapNotNull { doc ->
                try {
                    mapToSchedule(doc.id, doc.data ?: emptyMap())
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing schedule", e)
                    null
                }
            }
        }
    }.onFailure { Log.e(TAG, "Error getting all schedules", it) }

    /**
     * Gets schedules that are due for execution.
     *
     * @param beforeTime Get schedules with nextExecution before this time
     */
    suspend fun getDueSchedules(beforeTime: Timestamp = Timestamp.now()): Result<List<Schedule>> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            val result = schedulesCollection(userId)
                .whereEqualTo("status", ScheduleStatus.ACTIVE.name)
                .whereLessThanOrEqualTo("nextExecution", beforeTime)
                .orderBy("nextExecution", Query.Direction.ASCENDING)
                .get()
                .await()
            FirestoreUsage.recordRead("getDueSchedules", FirestoreUsage.ReadType.GET_DOCS, result.documents.size)
            result.documents.mapNotNull { doc ->
                try {
                    mapToSchedule(doc.id, doc.data ?: emptyMap())
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing schedule", e)
                    null
                }
            }
        }
    }.onFailure { Log.e(TAG, "Error getting due schedules", it) }

    /**
     * Marks a schedule as successfully executed and schedules the next execution.
     */
    suspend fun markExecuted(scheduleId: String, success: Boolean, error: String? = null): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            val ref = scheduleRef(userId, scheduleId)
            val doc = ref.get().await()
            FirestoreUsage.recordRead("markScheduleExecuted", FirestoreUsage.ReadType.DOC_GET)

            if (!doc.exists()) {
                throw IllegalStateException("Schedule not found: $scheduleId")
            }

            val schedule = mapToSchedule(doc.id, doc.data ?: emptyMap())
            val isOnce = schedule.frequency == ScheduleFrequency.ONCE

            val updates = if (success) {
                // ONCE schedules are done after a successful fire; recurring schedules advance.
                if (isOnce) {
                    mapOf(
                        "lastExecution" to FieldValue.serverTimestamp(),
                        "lastError" to null,
                        "failureCount" to 0,
                        "status" to ScheduleStatus.COMPLETED.name,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                } else {
                    mapOf(
                        "lastExecution" to FieldValue.serverTimestamp(),
                        "lastError" to null,
                        "failureCount" to 0,
                        "nextExecution" to calculateNextExecution(schedule.frequency, schedule.atTime),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                }
            } else {
                // ONCE schedules go straight to FAILED on any failure — there's no second chance.
                val newFailureCount = schedule.failureCount + 1
                val isTerminal = isOnce || newFailureCount >= Schedule.MAX_FAILURES
                val newStatus = if (isTerminal) ScheduleStatus.FAILED.name else ScheduleStatus.ACTIVE.name
                val base = mutableMapOf<String, Any?>(
                    "lastExecution" to FieldValue.serverTimestamp(),
                    "lastError" to error,
                    "failureCount" to newFailureCount,
                    "status" to newStatus,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (!isOnce) {
                    base["nextExecution"] = calculateNextExecution(schedule.frequency, schedule.atTime)
                }
                base
            }

            ref.update(updates).await()
            FirestoreUsage.recordWrite("markScheduleExecuted", FirestoreUsage.WriteType.UPDATE)
            Log.d(TAG, "Schedule marked executed (success=$success): $scheduleId")
            Unit
        }
    }.onFailure { Log.e(TAG, "Error marking schedule executed", it) }

    /**
     * Pauses a schedule.
     */
    suspend fun pauseSchedule(scheduleId: String): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            scheduleRef(userId, scheduleId).update(
                mapOf(
                    "status" to ScheduleStatus.PAUSED.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            FirestoreUsage.recordWrite("pauseSchedule", FirestoreUsage.WriteType.UPDATE)
            Log.d(TAG, "Schedule paused: $scheduleId")
            Unit
        }
    }.onFailure { Log.e(TAG, "Error pausing schedule", it) }

    /**
     * Resumes a paused schedule.
     */
    suspend fun resumeSchedule(scheduleId: String): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            val ref = scheduleRef(userId, scheduleId)
            val doc = ref.get().await()
            FirestoreUsage.recordRead("resumeSchedule", FirestoreUsage.ReadType.DOC_GET)

            if (!doc.exists()) {
                throw IllegalStateException("Schedule not found: $scheduleId")
            }

            val schedule = mapToSchedule(doc.id, doc.data ?: emptyMap())

            ref.update(
                mapOf(
                    "status" to ScheduleStatus.ACTIVE.name,
                    "failureCount" to 0,
                    "lastError" to null,
                    "nextExecution" to calculateNextExecution(schedule.frequency, schedule.atTime),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            FirestoreUsage.recordWrite("resumeSchedule", FirestoreUsage.WriteType.UPDATE)
            Log.d(TAG, "Schedule resumed: $scheduleId")
            Unit
        }
    }.onFailure { Log.e(TAG, "Error resuming schedule", it) }

    /**
     * Cancels a schedule (typically when the note is deleted).
     */
    suspend fun cancelSchedule(scheduleId: String): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            scheduleRef(userId, scheduleId).update(
                mapOf(
                    "status" to ScheduleStatus.CANCELLED.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            FirestoreUsage.recordWrite("cancelSchedule", FirestoreUsage.WriteType.UPDATE)
            Log.d(TAG, "Schedule cancelled: $scheduleId")
            Unit
        }
    }.onFailure { Log.e(TAG, "Error cancelling schedule", it) }

    /**
     * Deletes a schedule permanently.
     */
    suspend fun deleteSchedule(scheduleId: String): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            scheduleRef(userId, scheduleId).delete().await()
            FirestoreUsage.recordWrite("deleteSchedule", FirestoreUsage.WriteType.DELETE)
            Log.d(TAG, "Schedule deleted: $scheduleId")
            Unit
        }
    }.onFailure { Log.e(TAG, "Error deleting schedule", it) }

    /**
     * Updates a schedule's branch id (persisted on disk under the legacy key "noteId").
     * Used by the one-time branchId migration ([ScheduleManager.migrateSchedulesToBranchIds]).
     */
    suspend fun updateScheduleBranchId(scheduleId: String, branchId: String): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            scheduleRef(userId, scheduleId).update(
                mapOf(
                    // On-disk key stays "noteId"; the value is a branchId.
                    "noteId" to branchId,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            FirestoreUsage.recordWrite("updateScheduleBranchId", FirestoreUsage.WriteType.UPDATE)
            Unit
        }
    }.onFailure { Log.e(TAG, "Error updating schedule branchId", it) }

    /**
     * Cancels all schedules attached to a branch (line). Mirrors AlarmRepository's per-branch keying.
     */
    suspend fun cancelSchedulesForBranch(branchId: String): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            val result = schedulesCollection(userId)
                // On-disk key stays "noteId"; the value is a branchId.
                .whereEqualTo("noteId", branchId)
                .get()
                .await()
            FirestoreUsage.recordRead("cancelSchedulesForBranch", FirestoreUsage.ReadType.GET_DOCS, result.documents.size)

            val batch = db.batch()
            for (doc in result.documents) {
                batch.update(
                    doc.reference,
                    mapOf(
                        "status" to ScheduleStatus.CANCELLED.name,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.commit().await()
            FirestoreUsage.recordWrite("cancelSchedulesForBranch", FirestoreUsage.WriteType.BATCH_COMMIT, result.documents.size)
            Log.d(TAG, "Cancelled ${result.documents.size} schedules for branch: $branchId")
            Unit
        }
    }.onFailure { Log.e(TAG, "Error cancelling schedules for branch", it) }

    /**
     * Gets a single schedule by ID.
     */
    suspend fun getSchedule(scheduleId: String): Result<Schedule?> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            val doc = scheduleRef(userId, scheduleId).get().await()
            FirestoreUsage.recordRead("getSchedule", FirestoreUsage.ReadType.DOC_GET)
            if (doc.exists()) {
                mapToSchedule(doc.id, doc.data ?: emptyMap())
            } else {
                null
            }
        }
    }.onFailure { Log.e(TAG, "Error getting schedule", it) }

    /**
     * Gets all active schedules that are due within the next 24 hours.
     */
    suspend fun getSchedulesForNext24Hours(): Result<List<Schedule>> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            val now = Timestamp.now()
            val twentyFourHoursFromNow = Timestamp(
                Date(System.currentTimeMillis() + 24 * 60 * 60 * 1000)
            )

            val result = schedulesCollection(userId)
                .whereEqualTo("status", ScheduleStatus.ACTIVE.name)
                .whereGreaterThan("nextExecution", now)
                .whereLessThanOrEqualTo("nextExecution", twentyFourHoursFromNow)
                .orderBy("nextExecution", Query.Direction.ASCENDING)
                .get()
                .await()
            FirestoreUsage.recordRead("getSchedulesForNext24Hours", FirestoreUsage.ReadType.GET_DOCS, result.documents.size)

            result.documents.mapNotNull { doc ->
                try {
                    mapToSchedule(doc.id, doc.data ?: emptyMap())
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing schedule", e)
                    null
                }
            }
        }
    }.onFailure { Log.e(TAG, "Error getting schedules for next 24 hours", it) }

    /**
     * Advances the nextExecution time for a schedule without marking it as executed.
     *
     * Used when a schedule is too late to auto-execute and is marked as missed.
     */
    suspend fun advanceNextExecution(scheduleId: String): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            val ref = scheduleRef(userId, scheduleId)
            val doc = ref.get().await()
            FirestoreUsage.recordRead("advanceNextExecution", FirestoreUsage.ReadType.DOC_GET)

            if (!doc.exists()) {
                throw IllegalStateException("Schedule not found: $scheduleId")
            }

            val schedule = mapToSchedule(doc.id, doc.data ?: emptyMap())

            ref.update(
                mapOf(
                    "nextExecution" to calculateNextExecution(schedule.frequency, schedule.atTime),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            FirestoreUsage.recordWrite("advanceNextExecution", FirestoreUsage.WriteType.UPDATE)
            Log.d(TAG, "Schedule nextExecution advanced: $scheduleId")
            Unit
        }
    }.onFailure { Log.e(TAG, "Error advancing schedule nextExecution", it) }

    /**
     * Calculates the next execution time based on frequency.
     *
     * Uses DailyTimeTrigger for daily schedules with specific times,
     * consistent with the view caching refresh trigger infrastructure.
     */
    private fun calculateNextExecution(frequency: ScheduleFrequency, atTime: String?): Timestamp {
        val now = LocalDateTime.now()

        val nextTime = when (frequency) {
            ScheduleFrequency.HOURLY -> {
                // Next hour, at the start of the hour
                now.plusHours(1).withMinute(0).withSecond(0).withNano(0)
            }
            ScheduleFrequency.DAILY -> {
                if (atTime != null) {
                    // Use DailyTimeTrigger for time-specific daily schedules
                    val triggerTime = LocalTime.parse(atTime)
                    DailyTimeTrigger(triggerTime).nextTriggerAfter(now)
                } else {
                    // No specific time, schedule for same time tomorrow
                    now.plusDays(1)
                }
            }
            ScheduleFrequency.WEEKLY -> {
                // Weekly at the same day/time, or at specified time if given
                val targetTime = if (atTime != null) {
                    LocalTime.parse(atTime)
                } else {
                    now.toLocalTime()
                }
                // Schedule for same day next week at the target time
                now.plusWeeks(1).with(targetTime)
            }
            ScheduleFrequency.ONCE -> {
                // One-shot schedule at a specific datetime. `atTime` carries the ISO datetime.
                requireNotNull(atTime) { "ONCE schedule requires atTime" }
                LocalDateTime.parse(atTime)
            }
        }

        return Timestamp(Date.from(nextTime.atZone(ZoneId.systemDefault()).toInstant()))
    }

    private fun scheduleToMap(schedule: Schedule): Map<String, Any?> = mapOf(
        "userId" to schedule.userId,
        // On-disk key stays "noteId" for data compatibility; the value is a branchId.
        "noteId" to schedule.branchId,
        "notePath" to schedule.notePath,
        "directiveHash" to schedule.directiveHash,
        "directiveSource" to schedule.directiveSource,
        "frequency" to schedule.frequency.identifier,
        "atTime" to schedule.atTime,
        "precise" to schedule.precise,
        "nextExecution" to schedule.nextExecution,
        "status" to schedule.status.name,
        "lastExecution" to schedule.lastExecution,
        "lastError" to schedule.lastError,
        "failureCount" to schedule.failureCount,
        "createdAt" to schedule.createdAt,
        "updatedAt" to schedule.updatedAt
    )

    private fun mapToSchedule(id: String, data: Map<String, Any?>): Schedule = Schedule(
        id = id,
        userId = data["userId"] as? String ?: "",
        // On-disk key stays "noteId"; the value is a branchId.
        branchId = data["noteId"] as? String ?: "",
        notePath = data["notePath"] as? String ?: "",
        directiveHash = data["directiveHash"] as? String ?: "",
        directiveSource = data["directiveSource"] as? String ?: "",
        frequency = ScheduleFrequency.fromIdentifier(data["frequency"] as? String ?: "daily")
            ?: ScheduleFrequency.DAILY,
        atTime = data["atTime"] as? String,
        precise = data["precise"] as? Boolean ?: false,
        nextExecution = data["nextExecution"] as? Timestamp,
        status = try {
            ScheduleStatus.valueOf(data["status"] as? String ?: ScheduleStatus.ACTIVE.name)
        } catch (e: IllegalArgumentException) {
            ScheduleStatus.ACTIVE
        },
        lastExecution = data["lastExecution"] as? Timestamp,
        lastError = data["lastError"] as? String,
        failureCount = (data["failureCount"] as? Long)?.toInt() ?: 0,
        createdAt = data["createdAt"] as? Timestamp,
        updatedAt = data["updatedAt"] as? Timestamp
    )

    companion object {
        private const val TAG = "ScheduleRepository"
    }
}
