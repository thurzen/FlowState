package com.flowstate.app.data.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.flowstate.app.BuildConfig
import com.flowstate.app.data.db.FlowDatabase
import com.flowstate.app.data.db.VariableEntity
import com.flowstate.app.data.repo.toDomain
import com.flowstate.app.data.repo.toEntity
import com.flowstate.app.domain.model.ActionSpec
import com.flowstate.app.domain.model.Block
import com.flowstate.app.domain.model.ConditionNode
import com.flowstate.app.domain.model.Rule
import com.flowstate.app.simple.isSimple
import com.flowstate.app.domain.model.RuleMode
import com.flowstate.app.domain.model.leaves
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/* ───────────── Versioned file schema ───────────── */

@Serializable
data class BackupFile(
    val format: String = FORMAT_ID,
    val schemaVersion: Int,
    val appVersion: String,
    val exportedAtTimestamp: Long,
    val rules: List<RuleBackup>,
    val variables: List<VariableBackup> = emptyList(),
)

/** Rule as stored in a backup: structures are real JSON objects, not escaped strings. */
@Serializable
data class RuleBackup(
    val name: String,
    val description: String = "",
    val mode: RuleMode,
    val enabled: Boolean = true,
    val condition: ConditionNode,
    val actions: List<ActionSpec> = emptyList(),
    val script: List<Block> = emptyList(),
    val exitActions: List<ActionSpec> = emptyList(),
    val autoRevert: Boolean = true,
    val cooldownMs: Long = 0,
    val iconKey: String = "bolt",
    val templateId: String? = null,
)

@Serializable
data class VariableBackup(@SerialName("name") val name: String, val value: String)

const val FORMAT_ID = "flowstate-backup"
const val CURRENT_SCHEMA_VERSION = 1

enum class ImportStrategy {
    /** Keep existing rules; add only rules that are not already present. */
    MERGE,
    /** Delete every rule (active ones are reverted first) and replace them with the file's rules. */
    OVERWRITE,
}

data class ImportReport(val imported: Int, val skipped: Int, val variables: Int)

sealed interface BackupResult<out T> {
    data class Ok<T>(val value: T) : BackupResult<T>
    data class Error(val message: String) : BackupResult<Nothing>
}

/**
 * JSON backup and restore through the Storage Access Framework. The caller gets a Uri from
 * CreateDocument / OpenDocument, so the file can live on Google Drive, local storage or any
 * document provider, with no storage permission.
 */
@Singleton
class BackupRestoreManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: FlowDatabase,
) {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
        classDiscriminator = "type"
    }

    fun suggestedFileName(now: Long = System.currentTimeMillis()): String =
        "flowstate-backup-${java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date(now))}.json"

    suspend fun export(uri: Uri): BackupResult<Int> = withContext(Dispatchers.IO) {
        try {
            // Main-screen switches live in settings, not in the backup of the user's own rules.
            val rules = database.ruleDao().getAll().map { it.toDomain() }.filterNot { it.isSimple }.map { it.toBackup() }
            val variables = database.variableDao().getAll().map { VariableBackup(it.name, it.value) }
            val file = BackupFile(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                appVersion = BuildConfig.VERSION_NAME,
                exportedAtTimestamp = System.currentTimeMillis(),
                rules = rules,
                variables = variables,
            )
            val stream = context.contentResolver.openOutputStream(uri, "wt")
                ?: return@withContext BackupResult.Error("Tidak bisa membuka file tujuan")
            stream.bufferedWriter().use { it.write(json.encodeToString(file)) }
            BackupResult.Ok(rules.size)
        } catch (e: IOException) {
            BackupResult.Error("Gagal menulis file: ${e.message}")
        } catch (e: SecurityException) {
            BackupResult.Error("Akses ke file ditolak")
        }
    }

    /** Reads and validates without touching the database, so the UI can show what the file contains. */
    suspend fun read(uri: Uri): BackupResult<BackupFile> = withContext(Dispatchers.IO) {
        val text = try {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                ?: return@withContext BackupResult.Error("Tidak bisa membuka file")
        } catch (e: IOException) {
            return@withContext BackupResult.Error("Gagal membaca file: ${e.message}")
        } catch (e: SecurityException) {
            return@withContext BackupResult.Error("Akses ke file ditolak")
        }
        if (text.length > MAX_FILE_CHARS) return@withContext BackupResult.Error("File terlalu besar untuk backup FlowState")

        val file = try {
            json.decodeFromString<BackupFile>(text)
        } catch (e: SerializationException) {
            return@withContext BackupResult.Error("Bukan file backup FlowState yang valid: ${e.message?.take(120)}")
        } catch (e: IllegalArgumentException) {
            return@withContext BackupResult.Error("Struktur JSON rusak: ${e.message?.take(120)}")
        }
        validate(file)?.let { return@withContext BackupResult.Error(it) }
        BackupResult.Ok(file)
    }

    suspend fun importBackup(file: BackupFile, strategy: ImportStrategy): BackupResult<ImportReport> = withContext(Dispatchers.IO) {
        validate(file)?.let { return@withContext BackupResult.Error(it) }
        val ruleDao = database.ruleDao()
        val variableDao = database.variableDao()

        val report = database.withTransaction {
            if (strategy == ImportStrategy.OVERWRITE) ruleDao.deleteAll()

            val existing = if (strategy == ImportStrategy.MERGE) ruleDao.getAll().map { it.toDomain().fingerprint() }.toMutableSet()
            else mutableSetOf()
            val existingTemplates = if (strategy == ImportStrategy.MERGE) ruleDao.getAll().mapNotNull { it.templateId }.toMutableSet()
            else mutableSetOf()

            var imported = 0
            var skipped = 0
            file.rules.forEach { backup ->
                val rule = backup.toRule()
                val duplicate = rule.fingerprint() in existing || (rule.templateId != null && rule.templateId in existingTemplates)
                if (duplicate) {
                    skipped++
                } else {
                    // id = 0: Room assigns a fresh id, so imported rules never collide with existing ones.
                    ruleDao.insert(rule.copy(id = 0, isActive = false).toEntity())
                    existing += rule.fingerprint()
                    rule.templateId?.let(existingTemplates::add)
                    imported++
                }
            }

            val knownVariables = variableDao.getAll().map { it.name }.toSet()
            var variables = 0
            file.variables.forEach { variable ->
                if (strategy == ImportStrategy.OVERWRITE || variable.name !in knownVariables) {
                    variableDao.upsert(VariableEntity(variable.name, variable.value))
                    variables++
                }
            }
            ImportReport(imported, skipped, variables)
        }
        BackupResult.Ok(report)
    }

    private fun validate(file: BackupFile): String? = when {
        file.format != FORMAT_ID -> "File ini bukan backup FlowState (format \"${file.format}\")"
        file.schemaVersion > CURRENT_SCHEMA_VERSION ->
            "Backup dibuat oleh versi FlowState yang lebih baru (schema ${file.schemaVersion}). Perbarui aplikasi dulu."
        file.schemaVersion < 1 -> "Versi schema tidak valid"
        file.rules.size > MAX_RULES -> "Terlalu banyak aturan dalam satu file (${file.rules.size})"
        file.rules.any { it.name.isBlank() } -> "Ada aturan tanpa nama"
        file.rules.any { it.condition.leaves().isEmpty() } -> "Ada aturan tanpa pemicu"
        file.rules.any { it.actions.isEmpty() && it.script.isEmpty() } -> "Ada aturan tanpa aksi"
        file.variables.any { !it.name.startsWith("%") || it.name.length < 2 } -> "Nama variabel harus diawali %"
        else -> null
    }

    private fun Rule.toBackup() = RuleBackup(
        name = name, description = description, mode = mode, enabled = enabled, condition = condition,
        actions = actions, script = script, exitActions = exitActions, autoRevert = autoRevert,
        cooldownMs = cooldownMs, iconKey = iconKey, templateId = templateId,
    )

    private fun RuleBackup.toRule() = Rule(
        name = name.trim(), description = description, mode = mode, enabled = enabled, condition = condition,
        actions = actions, script = script, exitActions = exitActions, autoRevert = autoRevert,
        cooldownMs = cooldownMs.coerceAtLeast(0), iconKey = iconKey, templateId = templateId,
    )

    /** Same name and same logic counts as a duplicate, whatever its id or runtime state. */
    private fun Rule.fingerprint(): String = buildString {
        append(name.trim().lowercase()).append('|').append(mode).append('|')
        append(json.encodeToString(condition)).append('|')
        append(json.encodeToString(entryBlocks()))
    }

    private companion object {
        const val MAX_FILE_CHARS = 5_000_000
        const val MAX_RULES = 2_000
    }
}
