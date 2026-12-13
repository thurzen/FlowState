package com.flowstate.app.engine

import com.flowstate.app.domain.model.Block
import com.flowstate.app.domain.model.CompareOp
import com.flowstate.app.domain.model.Predicate
import com.flowstate.app.domain.model.Rule
import com.flowstate.app.service.ActionExecutor
import com.flowstate.app.service.ActionResult
import com.flowstate.app.ui.catalog.ActionCatalog
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import javax.inject.Inject
import javax.inject.Singleton

class ExecutionContext(
    val rule: Rule,
    val scope: RunScope = RunScope(),
    val recorder: AutoRevertManager.RevertRecorder? = null,
)

@Singleton
class ScriptInterpreter @Inject constructor(
    private val executor: ActionExecutor,
    private val variables: VariableStore,
) {
    data class Outcome(val executed: Int, val failures: List<String>, val stopped: Boolean) {
        val success get() = failures.isEmpty()
        val summary get() = when {
            success -> "$executed aksi OK" + if (stopped) " (stop)" else ""
            else -> "${failures.size}/$executed gagal · ${failures.first()}"
        }
    }

    private class Counter {
        var executed = 0
        val failures = mutableListOf<String>()
        var stopped = false
    }

    suspend fun run(blocks: List<Block>, ctx: ExecutionContext): Outcome {
        val counter = Counter()
        runBlocks(blocks, ctx, counter)
        return Outcome(counter.executed, counter.failures, counter.stopped)
    }

    /** @return false when a Stop block ended the task. */
    private suspend fun runBlocks(blocks: List<Block>, ctx: ExecutionContext, c: Counter): Boolean {
        for (block in blocks) {
            currentCoroutineContext().ensureActive()
            if (!runBlock(block, ctx, c)) return false
        }
        return true
    }

    private suspend fun runBlock(block: Block, ctx: ExecutionContext, c: Counter): Boolean = when (block) {
        is Block.Run -> {
            ctx.recorder?.captureBefore(block.action)
            val result = executor.execute(block.action, ctx.scope)
            c.executed++
            if (result !is ActionResult.Success) c.failures += "${ActionCatalog.label(block.action)}: ${result.message}"
            true
        }

        is Block.If -> {
            val branch = block.branches.firstOrNull { evaluate(it.condition, ctx.scope) }
            runBlocks(branch?.body ?: block.otherwise, ctx, c)
        }

        is Block.For -> {
            val from = variables.interpolate(block.from, ctx.scope).trim().toIntOrNull() ?: 0
            val to = variables.interpolate(block.to, ctx.scope).trim().toIntOrNull() ?: 0
            val step = if (block.step == 0) 1 else block.step
            var i = from
            var iterations = 0
            var keepGoing = true
            while (keepGoing && (if (step > 0) i <= to else i >= to) && iterations < MAX_ITERATIONS) {
                variables.set(block.variable, i.toString(), ctx.scope)
                keepGoing = runBlocks(block.body, ctx, c)
                i += step
                iterations++
            }
            keepGoing
        }

        is Block.ForEach -> {
            val items = variables.interpolate(block.items, ctx.scope)
                .split(block.separator.ifEmpty { "," }).map { it.trim() }.filter { it.isNotEmpty() }
            var keepGoing = true
            for (item in items.take(MAX_ITERATIONS)) {
                variables.set(block.variable, item, ctx.scope)
                keepGoing = runBlocks(block.body, ctx, c)
                if (!keepGoing) break
            }
            keepGoing
        }

        is Block.While -> {
            val limit = block.maxIterations.coerceIn(1, MAX_ITERATIONS)
            var iterations = 0
            var keepGoing = true
            while (keepGoing && iterations < limit && evaluate(block.condition, ctx.scope)) {
                keepGoing = runBlocks(block.body, ctx, c)
                iterations++
            }
            keepGoing
        }

        is Block.Wait -> {
            delay(block.millis.coerceAtLeast(0))
            true
        }

        Block.Stop -> {
            c.stopped = true
            false
        }
    }

    fun evaluate(predicate: Predicate, scope: RunScope): Boolean = when (predicate) {
        is Predicate.AllOf -> predicate.items.all { evaluate(it, scope) }
        is Predicate.AnyOf -> predicate.items.any { evaluate(it, scope) }
        is Predicate.Not -> !evaluate(predicate.item, scope)
        is Predicate.Compare -> {
            val l = variables.interpolate(predicate.left, scope)
            val r = variables.interpolate(predicate.right, scope)
            val ln = l.trim().toDoubleOrNull()
            val rn = r.trim().toDoubleOrNull()
            val numeric = ln != null && rn != null
            when (predicate.op) {
                CompareOp.EQ -> if (numeric) ln == rn else l == r
                CompareOp.NEQ -> if (numeric) ln != rn else l != r
                CompareOp.LT -> numeric && ln!! < rn!!
                CompareOp.GT -> numeric && ln!! > rn!!
                CompareOp.LTE -> numeric && ln!! <= rn!!
                CompareOp.GTE -> numeric && ln!! >= rn!!
                CompareOp.MATCHES -> runCatching { Regex(r).containsMatchIn(l) }.getOrDefault(false)
                CompareOp.CONTAINS -> l.contains(r, ignoreCase = true)
                CompareOp.IS_SET -> l.isNotBlank() && !VariableStore.TOKEN.matches(l)
            }
        }
    }

    private companion object { const val MAX_ITERATIONS = 10_000 }
}
