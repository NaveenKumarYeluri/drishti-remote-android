package dev.drishti.remote.update

import android.content.Context
import dev.drishti.remote.BuildConfig
import java.io.File

/** UI-facing seam so the update card can be unit-tested without touching GitHub or Android. */
interface UpdateGateway {
    val currentVersionName: String
    val currentVersionCode: Int

    fun canInstallPackages(): Boolean
    fun loadStagedUpdate(): StagedUpdate?
    suspend fun checkForUpdates(
        includePrereleases: Boolean,
        skippedVersionCode: Int,
    ): UpdateCheckResult

    suspend fun downloadAndVerify(
        release: UpdateRelease,
        onProgress: (Int) -> Unit,
    ): UpdateDownloadResult

    suspend fun installDownloaded(file: File): UpdateInstallResult
    fun discardStagedUpdate()
}

object UnavailableUpdateGateway : UpdateGateway {
    override val currentVersionName: String = "0.1.0-dev"
    override val currentVersionCode: Int = 1
    override fun canInstallPackages(): Boolean = false
    override fun loadStagedUpdate(): StagedUpdate? = null
    override suspend fun checkForUpdates(
        includePrereleases: Boolean,
        skippedVersionCode: Int,
    ): UpdateCheckResult = UpdateCheckResult.Failed("Update checks are unavailable in this build.")

    override suspend fun downloadAndVerify(
        release: UpdateRelease,
        onProgress: (Int) -> Unit,
    ): UpdateDownloadResult = UpdateDownloadResult.Failed("Update downloads are unavailable in this build.")

    override suspend fun installDownloaded(file: File): UpdateInstallResult =
        UpdateInstallResult.Failed("Update installs are unavailable in this build.")

    override fun discardStagedUpdate() = Unit
}

/** Production gateway backed by GitHub Releases, OkHttp, cache staging and PackageInstaller. */
class AndroidUpdateGateway(context: Context) : UpdateGateway {
    private val appContext = context.applicationContext
    private val service = GitHubUpdateService()
    private val downloader = UpdateApkDownloader(appContext, service)

    override val currentVersionName: String = BuildConfig.VERSION_NAME
    override val currentVersionCode: Int = BuildConfig.VERSION_CODE

    override fun canInstallPackages(): Boolean = UpdateInstaller.canInstallPackages(appContext)

    override fun loadStagedUpdate(): StagedUpdate? {
        val staged = UpdateStagingStore.loadStaged(appContext) ?: return null
        if (staged.versionCode <= currentVersionCode) {
            UpdateStagingStore.clearStaged(appContext)
            runCatching { File(staged.path).delete() }
            return null
        }
        return staged
    }

    override suspend fun checkForUpdates(
        includePrereleases: Boolean,
        skippedVersionCode: Int,
    ): UpdateCheckResult = service.checkForUpdates(includePrereleases, skippedVersionCode)

    override suspend fun downloadAndVerify(
        release: UpdateRelease,
        onProgress: (Int) -> Unit,
    ): UpdateDownloadResult = downloader.downloadAndVerify(release, onProgress)

    override suspend fun installDownloaded(file: File): UpdateInstallResult {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            UpdateInstaller.install(appContext, file)
        }
    }

    override fun discardStagedUpdate() {
        val staged = UpdateStagingStore.loadStaged(appContext)
        UpdateStagingStore.clearStaged(appContext)
        if (staged != null) {
            runCatching { File(staged.path).delete() }
        }
    }
}
