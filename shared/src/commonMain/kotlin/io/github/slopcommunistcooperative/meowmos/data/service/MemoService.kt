package io.github.slopcommunistcooperative.meowmos.data.service

import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.MemoSpace
import io.github.slopcommunistcooperative.meowmos.data.model.mapSuccess
import io.github.slopcommunistcooperative.meowmos.data.model.SyncStatus
import io.github.slopcommunistcooperative.meowmos.data.repository.AbstractMemoRepository
import io.github.slopcommunistcooperative.meowmos.data.repository.SyncingRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

@OptIn(ExperimentalCoroutinesApi::class)
class MemoService(
    private val accountService: AccountService,
) {
    private var lastSyncedRepository: AbstractMemoRepository? = null
    private var lastSyncTime = 0L
    private val syncThreshold = 5000L
    private val syncMutex = Mutex()

    suspend fun getRepository(): AbstractMemoRepository {
        return accountService.getRepository()
    }

    val syncStatus: Flow<SyncStatus> = accountService.currentAccount.flatMapLatest {
        accountService.getRepository().syncStatus
    }

    val memos: Flow<List<MemoEntity>> = accountService.currentAccount.flatMapLatest {
        accountService.getRepository().observeMemos()
    }

    enum class SyncMode { FULL, READ_ONLY }

    private suspend fun canAutoSync(): Boolean =
        accountService.checkCurrentAccountSyncCompatibility(isAutomatic = true) is AccountService.SyncCompatibility.Allowed

    suspend fun syncSpace(repo: SyncingRepository, space: MemoSpace): ApiResult<SyncMode> =
        if (canAutoSync()) repo.syncSpace(space).mapSuccess { SyncMode.FULL }
        else repo.probeSync(space).mapSuccess { SyncMode.READ_ONLY }

    /**
     * For a sync the system runs while the app is not in use. Does nothing unless the server is a
     * confirmed one: the read-only check would download every memo and keep none.
     */
    suspend fun syncInBackground(repo: SyncingRepository, space: MemoSpace?, uploadAttachments: Boolean): Boolean =
        syncMutex.withLock {
            if (!canAutoSync() || getRepository() !== repo) return@withLock false
            repo.syncInBackground(uploadAttachments) is ApiResult.Success &&
                (space == null || repo.syncSpace(space) is ApiResult.Success)
        }

    suspend fun sync(force: Boolean): ApiResult<SyncMode> {
        return syncMutex.withLock {
            val repo = getRepository()
            if (!force && repo is SyncingRepository && !canAutoSync()) {
                return@withLock repo.probeSync().mapSuccess { SyncMode.READ_ONLY }
            }
            val now = Clock.System.now().toEpochMilliseconds()
            if (!force && repo === lastSyncedRepository && (now - lastSyncTime) <= syncThreshold) {
                return@withLock ApiResult.Success(SyncMode.FULL)
            }

            val result = repo.sync()
            if (result is ApiResult.Success) {
                lastSyncedRepository = repo
                lastSyncTime = now
            }
            result.mapSuccess { SyncMode.FULL }
        }
    }
}
