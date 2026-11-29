package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.core.AppThemeMode
import com.example.core.ImageStorageHelper
import com.example.core.ThemePreferences
import com.example.core.VoiceManager
import com.example.core.configureAppCheck
import com.example.data.repository.FirestoreRepository
import com.example.data.repository.RadjaAiRepository
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.signOutUser
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.HomeAndChatScreen
import com.example.ui.screens.ImageStudioScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.theme.RadjaAITheme
import com.example.ui.viewmodel.RadjaViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.launch

private object RadjaRoutes {
    const val HOME = "home"
    const val STUDIO = "studio"
    const val HISTORY = "history"
    const val PROFILE = "profile"
}

private data class NavDestinationItem(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val RADJA_DESTINATIONS = listOf(
    NavDestinationItem(
        route = RadjaRoutes.HOME,
        label = "Accueil",
        selectedIcon = Icons.Rounded.AutoAwesome,
        unselectedIcon = Icons.Outlined.AutoAwesome
    ),
    NavDestinationItem(
        route = RadjaRoutes.STUDIO,
        label = "Images",
        selectedIcon = Icons.Rounded.Image,
        unselectedIcon = Icons.Outlined.Image
    ),
    NavDestinationItem(
        route = RadjaRoutes.HISTORY,
        label = "Historique",
        selectedIcon = Icons.Rounded.History,
        unselectedIcon = Icons.Outlined.History
    ),
    NavDestinationItem(
        route = RadjaRoutes.PROFILE,
        label = "Profil",
        selectedIcon = Icons.Rounded.Person,
        unselectedIcon = Icons.Outlined.Person
    )
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Mandatory App Check configuration before UI or ViewModels
        configureAppCheck(this, intent)

        // STEP 2: Enable Edge-to-Edge UI
        enableEdgeToEdge()

        setContent {
            val context = LocalContext.current
            val scope = rememberCoroutineScope()
            val themePreferences = remember(context) { ThemePreferences(context.applicationContext) }
            val themeMode by themePreferences.themeModeFlow.collectAsStateWithLifecycle(
                initialValue = AppThemeMode.DARK
            )

            RadjaAITheme(themeMode = themeMode) {
                RadjaRootContent(
                    themeMode = themeMode,
                    onChangeThemeMode = { newMode ->
                        scope.launch { themePreferences.setThemeMode(newMode) }
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        configureAppCheck(this, intent)
    }
}

@Composable
private fun RadjaRootContent(
    themeMode: AppThemeMode,
    onChangeThemeMode: (AppThemeMode) -> Unit
) {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
    if (user == null) {
        AuthScreen(
            onAuthSuccess = {
                currentUser = Firebase.auth.currentUser
            }
        )
    } else {
        val uid = user.uid
        key(uid) {
            RadjaAuthenticatedApp(
                currentUserId = uid,
                themeMode = themeMode,
                onChangeThemeMode = onChangeThemeMode
            )
        }
    }
}

@Composable
private fun RadjaAuthenticatedApp(
    currentUserId: String,
    themeMode: AppThemeMode,
    onChangeThemeMode: (AppThemeMode) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val radjaViewModel: RadjaViewModel = viewModel(
        key = currentUserId,
        factory = remember(currentUserId) {
            val appContext = context.applicationContext
            val dbId = appContext.getString(R.string.firestore_database_id)
            val db = FirebaseFirestore.getInstance(dbId)
            RadjaViewModel.provideFactory(
                firestoreRepository = FirestoreRepository(db),
                aiRepository = RadjaAiRepository(appContext),
                imageStorageHelper = ImageStorageHelper(appContext),
                voiceManager = VoiceManager(appContext),
                currentUserId = currentUserId
            )
        }
    )

    val snackbarHostState = remember { SnackbarHostState() }
    val snackbarMessage by radjaViewModel.snackbarMessage.collectAsStateWithLifecycle()

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            radjaViewModel.clearSnackbar()
        }
    }

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: RadjaRoutes.HOME

    fun navigateToTab(route: String) {
        navController.navigate(route) {
            popUpTo(RadjaRoutes.HOME) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        RADJA_DESTINATIONS.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTab(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) },
                                modifier = Modifier.testTag("nav_${dest.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        RADJA_DESTINATIONS.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTab(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) },
                                modifier = Modifier.testTag("rail_${dest.route}")
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = RadjaRoutes.HOME,
                    modifier = Modifier.weight(1f)
                ) {
                    composable(RadjaRoutes.HOME) {
                        HomeAndChatScreen(
                            viewModel = radjaViewModel,
                            onOpenImageStudio = { navigateToTab(RadjaRoutes.STUDIO) },
                            onOpenHistory = { navigateToTab(RadjaRoutes.HISTORY) }
                        )
                    }
                    composable(RadjaRoutes.STUDIO) {
                        ImageStudioScreen(viewModel = radjaViewModel)
                    }
                    composable(RadjaRoutes.HISTORY) {
                        HistoryScreen(
                            viewModel = radjaViewModel,
                            onOpenConversation = { conv ->
                                radjaViewModel.openConversation(conv)
                                navigateToTab(RadjaRoutes.HOME)
                            },
                            onNewChat = {
                                radjaViewModel.startNewConversation()
                                navigateToTab(RadjaRoutes.HOME)
                            }
                        )
                    }
                    composable(RadjaRoutes.PROFILE) {
                        ProfileScreen(
                            viewModel = radjaViewModel,
                            themeMode = themeMode,
                            onChangeThemeMode = onChangeThemeMode,
                            onSignOutClick = {
                                signOutUser(
                                    credentialManager = credentialManager,
                                    scope = scope,
                                    onBeforeFirebaseSignOut = {
                                        radjaViewModel.stopAllVoiceAndAudio()
                                    }
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}
