package com.flowstate.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [RuleEntity::class, RevertSnapshotEntity::class, VariableEntity::class, ExecutionLogEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class FlowDatabase : RoomDatabase() {
    abstract fun ruleDao(): RuleDao
    abstract fun snapshotDao(): RevertSnapshotDao
    abstract fun variableDao(): VariableDao
    abstract fun logDao(): ExecutionLogDao
}
