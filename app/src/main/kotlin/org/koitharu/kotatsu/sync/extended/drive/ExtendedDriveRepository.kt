package org.koitharu.kotatsu.sync.extended.drive

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.sync.drive.GoogleDriveApi
import org.koitharu.kotatsu.sync.drive.DriveRunStats
import org.koitharu.kotatsu.sync.extended.ExtendedReplicaPayloads
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ExtendedDriveStorage @Inject constructor(@ApplicationContext context: Context) {
    internal val store = ExtendedDriveStore(File(context.noBackupFilesDir, "sync_extended/drive"))
    fun configuration(): ExtendedDriveConfiguration = store.configuration()
}

@Singleton
class ExtendedDriveRepository @Inject constructor(
    @ApplicationContext context: Context, val storage: ExtendedDriveStorage, payloads: ExtendedReplicaPayloads,
    @BaseHttpClient publicClient: OkHttpClient,
) {
    private val coordinator = ExtendedDriveCoordinator(storage.store,
        ExtendedDriveHttp(publicClient, cacheDirectory = File(context.cacheDir, "extended-drive-objects")),
        object : ExtendedDrivePayloads {
            override val namespaces get() = payloads.namespaces
            override suspend fun export(namespace: String, checkCurrent: () -> Unit) = payloads.export(namespace, checkCurrent)
            override suspend fun merge(namespace: String, bytes: ByteArray, checkCurrent: () -> Unit) =
                payloads.merge(namespace, bytes, checkCurrent)
            override suspend fun validateSuccessor(namespace: String, predecessor: ByteArray, candidate: ByteArray) =
                payloads.validateSuccessor(namespace, predecessor, candidate)
        },
        onLimit = { error -> DriveRunStats.current.get()?.lastFailure = error },
    )

    suspend fun configure(user: GoogleDriveApi.DriveUser, selected: Set<String>, automatic: Boolean) = withContext(Dispatchers.IO) {
        val old = storage.configuration()
        storage.store.configure(old.copy(permissionId = user.permissionId, accountLabel = user.emailAddress ?: user.displayName,
            namespaces = selected, enabled = selected.isNotEmpty(), automatic = automatic))
        storage.store.result(ExtendedDriveResult(if (selected.isEmpty()) ExtendedDriveStatus.DISABLED else ExtendedDriveStatus.READY))
    }

    internal suspend fun run(token: String, owner: String, automatic: Boolean, resume: Boolean,
        availableBytes: Long?, guard: () -> Unit): ExtendedDriveResult {
        val result = coordinator.sync(ExtendedDriveSession(owner, token, availableBytes, guard), resume, automatic)
        guard()
        return result
    }
}
