package com.flowstate.app.data.repo

import com.flowstate.app.data.db.ExecutionLogDao
import com.flowstate.app.data.db.ExecutionLogEntity
import com.flowstate.app.domain.model.Rule
import kotlinx.coroutines.flow.Flow
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

enum class LogPhase { ENTER, EXIT, EVENT, MANUAL }

@Singleton
class LogRepository @Inject constructor(private val dao: ExecutionLogDao) {
    private val writes = AtomicInteger()

    fun observeRecent(limit: Int = 50): Flow<List<ExecutionLogEntity>> = dao.observeRecent(limit)

    suspend fun log(rule: Rule, phase: LogPhase, success: Boolean, message: String) {
        dao.insert(ExecutionLogEntity(ruleId = rule.id, ruleName = rule.name, phase = phase.name, success = success, message = message))
        if (writes.incrementAndGet() % 50 == 0) dao.trim(KEEP)
    }

    private companion object { const val KEEP = 500 }
}
