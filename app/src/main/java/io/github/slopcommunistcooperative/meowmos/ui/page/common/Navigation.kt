package io.github.slopcommunistcooperative.meowmos.ui.page.common

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.stringResource
import io.github.slopcommunistcooperative.meowmos.R
import io.github.slopcommunistcooperative.meowmos.ui.component.KubusAlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import androidx.navigation.compose.rememberNavController
import io.github.slopcommunistcooperative.meowmos.MainActivity
import io.github.slopcommunistcooperative.meowmos.data.model.ShareContent
import io.github.slopcommunistcooperative.meowmos.ext.navigateToMemoEditor
import io.github.slopcommunistcooperative.meowmos.ext.string
import io.github.slopcommunistcooperative.meowmos.ui.page.account.AccountPage
import io.github.slopcommunistcooperative.meowmos.ui.page.account.AddAccountPage
import io.github.slopcommunistcooperative.meowmos.ui.page.login.LoginPage
import io.github.slopcommunistcooperative.meowmos.ui.component.LocalPreparedMemoDetail
import io.github.slopcommunistcooperative.meowmos.ui.component.PreparedMemoDetail
import io.github.slopcommunistcooperative.meowmos.ui.page.memoinput.MemoInputPage
import io.github.slopcommunistcooperative.meowmos.ui.page.memos.MemoDetailPage
import io.github.slopcommunistcooperative.meowmos.ui.page.memos.MemosPage
import io.github.slopcommunistcooperative.meowmos.ui.page.memos.SearchPage
import io.github.slopcommunistcooperative.meowmos.ui.page.memos.ArchivedMemoPage
import io.github.slopcommunistcooperative.meowmos.ui.page.memos.TagMemoPage
import io.github.slopcommunistcooperative.meowmos.ui.page.resource.ResourceListPage
import io.github.slopcommunistcooperative.meowmos.ui.page.resource.ResourceSearchPage
import io.github.slopcommunistcooperative.meowmos.ui.page.settings.SettingsPage
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusTheme
import io.github.slopcommunistcooperative.meowmos.ui.util.ContainerTransformNavHost
import io.github.slopcommunistcooperative.meowmos.ui.util.ProvideContainerTransform
import io.github.slopcommunistcooperative.meowmos.ui.util.pageScrim
import io.github.slopcommunistcooperative.meowmos.ui.util.rememberLocalNetworkPermissionRequest
import io.github.slopcommunistcooperative.meowmos.util.usesLocalNetwork
import io.github.slopcommunistcooperative.meowmos.ui.page.common.LocalMemos
import io.github.slopcommunistcooperative.meowmos.ui.page.common.LocalUserState

private const val MemoInputDestination = "${RouteName.INPUT}?fromFab={fromFab}"

internal const val AccountDestination = "${RouteName.ACCOUNT}?accountKey={accountKey}"
private val mePages = setOf(RouteName.SETTINGS, RouteName.ARCHIVED, RouteName.ADD_ACCOUNT, AccountDestination)

internal fun isMePageTransition(from: String?, to: String?): Boolean =
    (from == RouteName.MEMOS && to in mePages) || (to == RouteName.MEMOS && from in mePages)

@Composable
internal fun AnimatedVisibilityScope.mePageScrim(): Modifier {
    val navigation = transition.parentTransition
    val from = navigation?.currentState as? NavBackStackEntry
    val to = navigation?.targetState as? NavBackStackEntry
    return if (isMePageTransition(from?.destination?.route, to?.destination?.route)) pageScrim() else Modifier
}

private fun NavBackStackEntry.isInputFromFab() =
    destination.route == MemoInputDestination && arguments?.getBoolean("fromFab") == true

private const val MemoEditDestination = "${RouteName.EDIT}?memoId={id}&fromCard={fromCard}&fromMosaic={fromMosaic}"

private fun NavBackStackEntry.isEditFromCard() =
    destination.route == MemoEditDestination && arguments?.getBoolean("fromCard") == true

private const val MemoDetailDestination = "${RouteName.MEMO_DETAIL}?memoId={memoId}&fromCard={fromCard}&fromMosaic={fromMosaic}"

private fun NavBackStackEntry.isMemoOpenedFromCard() =
    destination.route == MemoDetailDestination && arguments?.getBoolean("fromCard") == true

@Composable
fun Navigation(dynamicColor: Boolean) {
    KubusTheme(dynamicColor = dynamicColor) { KubusNavigation() }
}

@Composable
private fun KubusNavigation() {
    val navController = rememberNavController()
    val userStateViewModel = LocalUserState.current
    val cleanupPending by userStateViewModel.cleanupPending.collectAsStateWithLifecycle()
    if (cleanupPending) {
        KubusAlertDialog(
            onDismissRequest = userStateViewModel::dismissCleanupNotice,
            title = { Text(stringResource(R.string.account_cleanup_pending)) },
            text = { Text(stringResource(R.string.account_cleanup_retry_message)) },
            confirmButton = {
                TextButton(onClick = userStateViewModel::retryCleanup) { Text(stringResource(R.string.retry)) }
            },
            dismissButton = {
                TextButton(onClick = userStateViewModel::dismissCleanupNotice) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    val memosViewModel = LocalMemos.current
    val context = LocalContext.current
    val discussion = remember(context) {
        io.github.slopcommunistcooperative.meowmos.ui.component.KubusDiscussionActivity(
            context.getSharedPreferences("kubus_discussion_ui", android.content.Context.MODE_PRIVATE),
        )
    }
    val requestLocalNetworkPermission = rememberLocalNetworkPermissionRequest()

    val currentHost by userStateViewModel.host.collectAsStateWithLifecycle()
    LaunchedEffect(currentHost) {
        if (Build.VERSION.SDK_INT >= 37 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) !=
                PackageManager.PERMISSION_GRANTED &&
            currentHost.isNotBlank() &&
            usesLocalNetwork(currentHost) &&
            requestLocalNetworkPermission(currentHost) &&
            currentHost == userStateViewModel.host.value
        ) {
            userStateViewModel.loadCurrentUser()
            memosViewModel.loadMemos()
        }
    }
    var shareContent by remember { mutableStateOf<ShareContent?>(null) }
    val memoPreparation = remember { mutableStateOf<PreparedMemoDetail?>(null) }

    CompositionLocalProvider(
        LocalRootNavController provides navController,
        LocalPreparedMemoDetail provides memoPreparation,
        io.github.slopcommunistcooperative.meowmos.ui.component.LocalKubusDiscussionActivity provides discussion,
    ) {
        ContainerTransformNavHost(
            navController = navController,
            startDestination = RouteName.MEMOS,
            modifier = Modifier.fillMaxSize().clipToBounds()
                .background(MaterialTheme.colorScheme.surface),
            crossfadeBetween = {
                val from = initialState.destination.route
                val to = targetState.destination.route
                (from == RouteName.MEMOS && targetState.isInputFromFab()) ||
                    (initialState.isInputFromFab() && to == RouteName.MEMOS) ||
                    (from == RouteName.MEMOS && targetState.isEditFromCard()) ||
                    (initialState.isEditFromCard() && to == RouteName.MEMOS) ||
                    (from == RouteName.MEMOS && targetState.isMemoOpenedFromCard()) ||
                    (initialState.isMemoOpenedFromCard() && to == RouteName.MEMOS) ||
                    (from == RouteName.MEMOS && to == RouteName.SEARCH) ||
                    (from == RouteName.SEARCH && to == RouteName.MEMOS) ||
                    ((from == RouteName.MEMOS || from == RouteName.RESOURCE) && to == RouteName.RESOURCE_SEARCH) ||
                    (from == RouteName.RESOURCE_SEARCH && (to == RouteName.MEMOS || to == RouteName.RESOURCE))
            },
            crossfadeOnBack = {
                initialState.destination.route == MemoDetailDestination &&
                    !(initialState.isMemoOpenedFromCard() && targetState.destination.route == RouteName.MEMOS)
            },
            slideBetween = { isMePageTransition(initialState.destination.route, targetState.destination.route) },
        ) { shared ->
            composable(RouteName.MEMOS) {
                ProvideContainerTransform(shared, this) {
                    Box(Modifier.fillMaxSize().then(mePageScrim())) {
                        MemosPage()
                    }
                }
            }

            composable(RouteName.SETTINGS) {
                SettingsPage(navController = navController)
            }

            composable(RouteName.ADD_ACCOUNT) {
                AddAccountPage(navController = navController)
            }

            composable(RouteName.LOGIN) {
                LoginPage(navController = navController)
            }

            composable(
                MemoInputDestination,
                arguments = listOf(navArgument("fromFab") { type = NavType.BoolType; defaultValue = false }),
            ) { entry ->
                ProvideContainerTransform(shared, this, enabled = entry.isInputFromFab()) {
                    MemoInputPage()
                }
            }

            composable(RouteName.SHARE) {
                MemoInputPage(shareContent = shareContent)
            }

            composable(
                MemoEditDestination,
                arguments = listOf(
                    navArgument("fromCard") { type = NavType.BoolType; defaultValue = false },
                    navArgument("fromMosaic") { type = NavType.BoolType; defaultValue = false },
                ),
            ) { entry ->
                ProvideContainerTransform(shared, this, enabled = entry.isEditFromCard()) {
                    MemoInputPage(
                        memoIdentifier = entry.arguments?.getString("id")?.let(Uri::decode),
                        fromMosaic = entry.arguments?.getBoolean("fromMosaic") == true,
                    )
                }
            }

            composable(RouteName.RESOURCE) {
                ProvideContainerTransform(shared, this) {
                    ResourceListPage(navController = navController)
                }
            }

            composable(RouteName.RESOURCE_SEARCH) {
                ProvideContainerTransform(shared, this) {
                    ResourceSearchPage(navController = navController)
                }
            }

            composable(RouteName.ARCHIVED) {
                ArchivedMemoPage(navController = navController)
            }

            composable(AccountDestination) { entry ->
                AccountPage(
                    navController = navController,
                    selectedAccountKey = entry.arguments?.getString("accountKey") ?: ""
                )
            }

            composable(RouteName.SEARCH) {
                ProvideContainerTransform(shared, this) {
                    SearchPage(navController = navController)
                }
            }

            composable("${RouteName.TAG}/{tag}") { entry ->
                val tag = entry.arguments?.getString("tag")?.let(Uri::decode) ?: ""
                TagMemoPage(tag = tag, navController = navController)
            }

            composable(
                MemoDetailDestination,
                arguments = listOf(
                    navArgument("fromCard") { type = NavType.BoolType; defaultValue = false },
                    navArgument("fromMosaic") { type = NavType.BoolType; defaultValue = false },
                ),
            ) { entry ->
                val memoId = entry.arguments?.getString("memoId")
                if (memoId != null) {
                    ProvideContainerTransform(shared, this, enabled = entry.isMemoOpenedFromCard()) {
                        MemoDetailPage(navController, Uri.decode(memoId), entry.arguments?.getBoolean("fromMosaic") == true)
                    }
                }
            }
        }
    }


    LaunchedEffect(Unit) {
        if (!userStateViewModel.hasAnyAccount()) {
            if (navController.currentDestination?.route != RouteName.ADD_ACCOUNT) {
                navController.navigate(RouteName.ADD_ACCOUNT) {
                    popUpTo(navController.graph.id) {
                        inclusive = true
                    }
                    launchSingleTop = true
                }
            }
            return@LaunchedEffect
        }
        userStateViewModel.loadCurrentUser()
    }

    suspend fun handleIntent(intent: Intent) {
        when(intent.action) {
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                shareContent = ShareContent.parseIntent(intent)
                navController.navigate(RouteName.SHARE)
            }
            Intent.ACTION_VIEW -> {
                when (intent.getStringExtra("action")) {
                    "compose" -> navController.navigate(RouteName.INPUT)
                    "search" -> navController.navigate(RouteName.SEARCH)
                }
            }
            MainActivity.ACTION_NEW_MEMO -> {
                navController.navigate(RouteName.INPUT)
            }
            MainActivity.ACTION_EDIT_MEMO -> {
                val memoId = intent.getStringExtra(MainActivity.EXTRA_MEMO_ID)
                if (memoId != null) {
                    memosViewModel.awaitInitialLoad()
                    if (memosViewModel.memos.value.none { it.identifier == memoId }) {
                        navController.navigate("${RouteName.MEMO_DETAIL}?memoId=${Uri.encode(memoId)}")
                    } else {
                        navController.navigateToMemoEditor(memoId)
                    }
                }
            }
            MainActivity.ACTION_VIEW_MEMO -> {
                val memoId = intent.getStringExtra(MainActivity.EXTRA_MEMO_ID)
                if (memoId != null) {
                    memosViewModel.awaitInitialLoad()
                    navController.navigate("${RouteName.MEMO_DETAIL}?memoId=${Uri.encode(memoId)}")
                }
            }
        }
    }

    val activity = context as? MainActivity
    val pendingIntent = activity?.pendingIntent
    LaunchedEffect(pendingIntent) {
        if (pendingIntent == null) return@LaunchedEffect
        handleIntent(pendingIntent)
        activity.pendingIntent = null
    }
}

val LocalRootNavController =
    compositionLocalOf<NavHostController> { error(io.github.slopcommunistcooperative.meowmos.R.string.nav_host_controller_not_found.string) }
