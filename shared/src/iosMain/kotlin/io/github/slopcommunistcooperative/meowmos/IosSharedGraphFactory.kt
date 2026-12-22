package io.github.slopcommunistcooperative.meowmos

import io.github.slopcommunistcooperative.meowmos.data.local.KubusDatabase
import io.github.slopcommunistcooperative.meowmos.data.local.createKubusDatabase
import io.github.slopcommunistcooperative.meowmos.data.platform.AppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.IosAppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.IosFileStorage
import io.github.slopcommunistcooperative.meowmos.data.platform.IosHttpClientFactory
import io.github.slopcommunistcooperative.meowmos.data.platform.IosKubusLogger
import io.github.slopcommunistcooperative.meowmos.data.platform.IosTokenStorage
import io.github.slopcommunistcooperative.meowmos.util.createSettingsDataStore
import kotlinx.coroutines.Job
import okio.Path.Companion.toPath

/**
 * Swift-friendly cancellation handle for observing Kotlin Flows from SwiftUI @Observable stores.
 */
class KubusFlowHandle internal constructor(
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
}
