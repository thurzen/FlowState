package com.flowstate.app.data.repo

import com.flowstate.app.data.db.RuleDao
import com.flowstate.app.data.db.RuleEntity
import com.flowstate.app.domain.model.ActionSpec
import com.flowstate.app.domain.model.Block
import com.flowstate.app.domain.model.ConditionNode
import com.flowstate.app.domain.model.FlowJson
import com.flowstate.app.domain.model.Rule
import com.flowstate.app.domain.model.RuleMode
import com.flowstate.app.simple.SimpleRules
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RuleRepository @Inject constructor(private val dao: RuleDao) {

    fun observeAll(): Flow<List<Rule>> = dao.observeAll().map { list -> list.map { it.toDomain() } }
    fun observeByIds(ids: List<Long>): Flow<List<Rule>> = dao.observeByIds(ids).map { list -> list.map { it.toDomain() } }
    /** Leaves out the background half of a switch, which is active all day. */
    fun observeActive(): Flow<List<Rule>> = dao.observeActive().map { list -> list.map { it.toDomain() }.filterNot { it.templateId == SimpleRules.FIND_QUIET } }
    fun observeInstalledTemplateIds(): Flow<Set<String>> = dao.observeTemplateIds().map { it.toSet() }

    suspend fun getAll(): List<Rule> = dao.getAll().map { it.toDomain() }
    suspend fun get(id: Long): Rule? = dao.getById(id)?.toDomain()
    suspend fun findByTemplate(templateId: String): Rule? = dao.getByTemplate(templateId)?.toDomain()

    /** Inserts when id == 0, otherwise updates while keeping the engine-owned runtime fields. */
    suspend fun upsert(rule: Rule): Long {
        if (rule.id == 0L) return dao.insert(rule.toEntity())
        val existing = dao.getById(rule.id)
        dao.update(
            rule.toEntity().copy(
                isActive = existing?.isActive ?: false,
                lastTriggeredAt = existing?.lastTriggeredAt ?: 0,
                createdAt = existing?.createdAt ?: System.currentTimeMillis(),
            )
        )
        return rule.id
    }

    suspend fun delete(id: Long) = dao.delete(id)
    suspend fun setEnabled(id: Long, enabled: Boolean) = dao.setEnabled(id, enabled)
    suspend fun setActive(id: Long, active: Boolean) = dao.setActive(id, active, System.currentTimeMillis())
    suspend fun markTriggered(id: Long) = dao.markTriggered(id, System.currentTimeMillis())
}

internal fun RuleEntity.toDomain(): Rule = Rule(
    id = id,
    name = name,
    description = description,
    mode = runCatching { RuleMode.valueOf(mode) }.getOrDefault(RuleMode.BASIC),
    enabled = enabled,
    condition = runCatching { FlowJson.decodeFromString<ConditionNode>(conditionJson) }
        .getOrDefault(ConditionNode.All(emptyList())),
    actions = runCatching { FlowJson.decodeFromString<List<ActionSpec>>(actionsJson) }.getOrDefault(emptyList()),
    script = runCatching { FlowJson.decodeFromString<List<Block>>(scriptJson) }.getOrDefault(emptyList()),
    exitActions = runCatching { FlowJson.decodeFromString<List<ActionSpec>>(exitActionsJson) }.getOrDefault(emptyList()),
    autoRevert = autoRevert,
    isActive = isActive,
    cooldownMs = cooldownMs,
    iconKey = iconKey,
    templateId = templateId,
    lastTriggeredAt = lastTriggeredAt,
)

internal fun Rule.toEntity(): RuleEntity = RuleEntity(
    id = id,
    name = name,
    description = description,
    mode = mode.name,
    enabled = enabled,
    conditionJson = FlowJson.encodeToString<ConditionNode>(condition),
    actionsJson = FlowJson.encodeToString<List<ActionSpec>>(actions),
    scriptJson = FlowJson.encodeToString<List<Block>>(script),
    exitActionsJson = FlowJson.encodeToString<List<ActionSpec>>(exitActions),
    autoRevert = autoRevert,
    isActive = isActive,
    cooldownMs = cooldownMs,
    iconKey = iconKey,
    templateId = templateId,
    lastTriggeredAt = lastTriggeredAt,
)
