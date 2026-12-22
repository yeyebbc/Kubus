package io.github.slopcommunistcooperative.meowmos

import io.github.slopcommunistcooperative.meowmos.data.local.KubusDatabase
import io.github.slopcommunistcooperative.meowmos.data.local.createKubusDatabase
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.SyncStatus
import io.github.slopcommunistcooperative.meowmos.data.platform.AppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.IosAppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.IosFileStorage
import io.github.slopcommunistcooperative.meowmos.data.platform.IosHttpClientFactory
import io.github.slopcommunistcooperative.meowmos.data.platform.IosKubusLogger
import io.github.slopcommunistcooperative.meowmos.data.platform.IosTokenStorage
import io.github.slopcommunistcooperative.meowmos.util.createSettingsDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath

/**
 * Swift-friendly cancellation handle for observing Kotlin Flows from SwiftUI @Observable stores.
 */
class KubusFlowHandle(
    private val job: Job,
) {
    fun cancel() {
        job.cancel()
    }
}

/**
 * Convenience entry point for instantiating [KubusSharedGraph] on iOS without DI boilerplate.
 */
object IosSharedGraphFactory {
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun create(strings: AppStrings = IosAppStrings): KubusSharedGraph {
        val baseDir = IosFileStorage.defaultAppSupportDirectory()
        val database = createKubusDatabase("$baseDir/${KubusDatabase.DATABASE_NAME}.db")
        val settingsDataStore = createSettingsDataStore { "$baseDir/settings_v3.json".toPath() }
        val fileStorage = IosFileStorage(baseDir)
        val tokenStorage = IosTokenStorage()
        val httpClientFactory = IosHttpClientFactory()
        val logger = IosKubusLogger()
        return KubusSharedGraph(
            database = database,
            settingsDataStore = settingsDataStore,
            fileStorage = fileStorage,
            tokenStorage = tokenStorage,
            httpClientFactory = httpClientFactory,
            strings = strings,
            logger = logger,
        )
    }

    fun watchAccounts(
        graph: KubusSharedGraph,
        onEach: (List<Account>) -> Unit,
    ): KubusFlowHandle = watch(graph.accountService.accounts, onEach)

    fun watchCurrentAccount(
        graph: KubusSharedGraph,
        onEach: (Account?) -> Unit,
    ): KubusFlowHandle = watch(graph.accountService.currentAccount, onEach)

    fun watchMemos(
        graph: KubusSharedGraph,
        onEach: (List<MemoEntity>) -> Unit,
    ): KubusFlowHandle = watch(graph.memoService.memos, onEach)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun watchSpaceMemos(
        graph: KubusSharedGraph,
        onEach: (List<SpaceMemoEntity>) -> Unit,
    ): KubusFlowHandle = watch(
        graph.accountService.currentAccount
            .map { (it as? Account.MemosV1)?.accountKey() }
            .distinctUntilChanged()
            .flatMapLatest { key ->
                if (key == null) flowOf(emptyList()) else graph.database.spaceMemoDao().observeActiveSpaceMemos(key)
            },
        onEach,
    )

    fun watchSyncStatus(
        graph: KubusSharedGraph,
        onEach: (SyncStatus) -> Unit,
    ): KubusFlowHandle = watch(graph.memoService.syncStatus, onEach)

    private fun <T> watch(flow: Flow<T>, onEach: (T) -> Unit): KubusFlowHandle {
        val job = mainScope.launch {
            flow.collect { value -> onEach(value) }
        }
        return KubusFlowHandle(job)
    }
}
