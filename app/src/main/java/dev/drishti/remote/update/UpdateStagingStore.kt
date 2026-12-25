package dev.drishti.remote.update

import android.content.Context
import java.io.File
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Small private store for a downloaded update and a pending automatic download. */
object UpdateStagingStore {
    private const val PREFS_NAME = "drishti_updates"
    private const val KEY_STAGED = "staged_update"
    private const val KEY_PENDING_RELEASE = "pending_release"
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadStaged(context: Context): StagedUpdate? {
        val raw = prefs(context).getString(KEY_STAGED, null) ?: return null
        val staged = try {
            json.decodeFromString<StagedUpdate>(raw)
        } catch (_: Exception) {
            clearStaged(context)
            return null
        }
        if (!File(staged.path).isFile) {
            clearStaged(context)
            return null
        }
        return staged
    }

    fun saveStaged(context: Context, staged: StagedUpdate) {
        prefs(context).edit().putString(KEY_STAGED, json.encodeToString(staged)).apply()
    }

    fun clearStaged(context: Context) {
        prefs(context).edit().remove(KEY_STAGED).apply()
    }

    fun loadPendingRelease(context: Context): UpdateRelease? =
        GitHubReleaseParser.decodeRelease(prefs(context).getString(KEY_PENDING_RELEASE, null))

    fun savePendingRelease(context: Context, release: UpdateRelease) {
        prefs(context).edit()
            .putString(KEY_PENDING_RELEASE, GitHubReleaseParser.encodeRelease(release))
            .apply()
    }

    fun clearPendingRelease(context: Context) {
        prefs(context).edit().remove(KEY_PENDING_RELEASE).apply()
    }

    fun updatesDir(context: Context): File =
        File(context.applicationContext.cacheDir, "updates").apply { mkdirs() }

    /** Deletes cached APK files at or below [installedVersionCode] and stale partial downloads. */
    fun cleanupCache(context: Context, installedVersionCode: Int) {
        val dir = updatesDir(context)
        val files = dir.listFiles() ?: return
        val staleBefore = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        for (file in files) {
            val name = file.name
            if (name.endsWith(".part")) {
                if (file.lastModified() < staleBefore) {
                    file.delete()
                }
                continue
            }
            if (!name.endsWith(".apk")) continue
            val code = name.removeSuffix(".apk").toIntOrNull()
            if (code == null || code <= installedVersionCode) {
                file.delete()
            }
        }
    }

    fun clearCachedApks(context: Context) {
        val dir = updatesDir(context)
        dir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".apk") || file.name.endsWith(".part")) {
                file.delete()
            }
        }
    }
}
