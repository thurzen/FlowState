package com.flowstate.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface RuleDao {
    @Query("SELECT * FROM rules ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<RuleEntity>>

    @Query("SELECT * FROM rules WHERE id IN (:ids)")
    fun observeByIds(ids: List<Long>): Flow<List<RuleEntity>>

    @Query("SELECT * FROM rules WHERE isActive = 1 AND enabled = 1 ORDER BY lastTriggeredAt DESC")
    fun observeActive(): Flow<List<RuleEntity>>

    @Query("SELECT templateId FROM rules WHERE templateId IS NOT NULL")
    fun observeTemplateIds(): Flow<List<String>>

    @Query("SELECT * FROM rules")
    suspend fun getAll(): List<RuleEntity>

    @Query("SELECT * FROM rules WHERE id = :id")
    suspend fun getById(id: Long): RuleEntity?

    @Query("SELECT * FROM rules WHERE templateId = :templateId LIMIT 1")
    suspend fun getByTemplate(templateId: String): RuleEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(rule: RuleEntity): Long

    @Update
    suspend fun update(rule: RuleEntity)

    @Query("DELETE FROM rules WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM rules")
    suspend fun deleteAll()

    @Query("UPDATE rules SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE rules SET isActive = :active, lastTriggeredAt = CASE WHEN :active THEN :ts ELSE lastTriggeredAt END WHERE id = :id")
    suspend fun setActive(id: Long, active: Boolean, ts: Long)

    @Query("UPDATE rules SET lastTriggeredAt = :ts WHERE id = :id")
    suspend fun markTriggered(id: Long, ts: Long)
}

@Dao
interface RevertSnapshotDao {
    @Upsert suspend fun upsert(snapshot: RevertSnapshotEntity)
    @Query("SELECT * FROM revert_snapshots WHERE ruleId = :ruleId") suspend fun get(ruleId: Long): RevertSnapshotEntity?
    @Query("DELETE FROM revert_snapshots WHERE ruleId = :ruleId") suspend fun delete(ruleId: Long)
    @Query("SELECT * FROM revert_snapshots") suspend fun getAll(): List<RevertSnapshotEntity>
}

@Dao
interface VariableDao {
    @Upsert suspend fun upsert(variable: VariableEntity)
    @Query("SELECT * FROM variables") suspend fun getAll(): List<VariableEntity>
    @Query("SELECT * FROM variables ORDER BY name") fun observeAll(): Flow<List<VariableEntity>>
    @Query("DELETE FROM variables WHERE name = :name") suspend fun delete(name: String)
    @Query("DELETE FROM variables") suspend fun deleteAll()
}

@Dao
interface ExecutionLogDao {
    @Insert suspend fun insert(log: ExecutionLogEntity)
    @Query("SELECT * FROM execution_logs ORDER BY timestamp DESC LIMIT :limit") fun observeRecent(limit: Int): Flow<List<ExecutionLogEntity>>
    @Query("DELETE FROM execution_logs WHERE id NOT IN (SELECT id FROM execution_logs ORDER BY timestamp DESC LIMIT :keep)")
    suspend fun trim(keep: Int)
}
