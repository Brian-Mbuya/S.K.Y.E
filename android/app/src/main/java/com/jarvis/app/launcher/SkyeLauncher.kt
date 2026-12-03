package com.jarvis.app.launcher

import android.app.Activity
import android.content.pm.LauncherApps
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.capture.CaptureViewModel
import com.jarvis.app.sensors.HealthConnect
import com.jarvis.app.ui.HomeFocus
import com.jarvis.app.ui.HomeViewModel
import com.jarvis.app.ui.NeedEntry
import com.jarvis.app.ui.SystemItem
import com.jarvis.app.ui.collisionEntry
import com.jarvis.app.ui.editActions
import com.jarvis.app.ui.editKind
import com.jarvis.app.ui.missingSystems
import com.jarvis.app.ui.needEntries
import com.jarvis.app.ui.needs
import com.jarvis.app.ui.recEntries
import com.jarvis.app.ui.skye.DrawerActions
import com.jarvis.app.ui.skye.MoneyView
import com.jarvis.app.ui.skye.PageInsets
import com.jarvis.app.ui.skye.SkyeBody
import com.jarvis.app.ui.skye.SkyeDrawer
import com.jarvis.app.ui.skye.SkyeFrame
import com.jarvis.app.ui.skye.SkyeHome
import com.jarvis.app.ui.skye.SkyeMoney
import com.jarvis.app.ui.skye.SkyePrefs
import com.jarvis.app.ui.skye.SkyeSettings
import com.jarvis.app.ui.skye.SkyeTasks
import com.jarvis.app.ui.skye.SkyeTell
import com.jarvis.app.ui.skye.SkyeTheme
import com.jarvis.app.ui.skye.SkyeWelcome
import com.jarvis.app.ui.skye.T
import com.jarvis.app.ui.skye.cut
import com.jarvis.app.ui.skye.mono
import com.jarvis.app.ui.skye.words
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Home pressed: how many times so far, and whether he was already home (then it goes back to HOME). */
data class HomePress(val count: Int = 0, val alreadyHome: Boolean = false)

/** The four pages, left to right (Brian's order since 2026-10-27, kept by the final design). */
private const val BODY = 0
private const val HOME = 1
private const val TASKS = 2
private const val MONEY = 3
private val NAMES = listOf("BODY", "HOME", "TASKS", "MONEY")

private enum class Overlay { NONE, DRAWER, TELL, SETTINGS, MONEY_SETUP }

/**
 * Skye, the final design (2026-11-21, Brian's canvas "Skye Final Prototype"): BODY ‹ HOME › TASKS ›› MONEY inside the
 * one frame, apps on a swipe up, Tell Skye and Settings over them, the welcome on the first open. The same screen is the
 * phone's home ([launcher] true) and the app opened from its icon.
 */
@Composable
fun SkyeLauncher(capture: CaptureViewModel, onAllSettings: () -> Unit, homePress: HomePress, launcher: Boolean) {
    val context = LocalContext.current
    val app = context.applicationContext as JarvisApp
    SkyePrefs.load(context)
    SkyeTheme {
        val t = T
        val view = LocalView.current
        // The bars' icons: dark on the light look, light on the dark one.
        SideEffect {
            (view.context as? Activity)?.window?.let { w ->
                WindowCompat.getInsetsController(w, view).apply {
                    isAppearanceLightStatusBars = !t.dark
                    isAppearanceLightNavigationBars = !t.dark
                }
            }
        }
        val scope = rememberCoroutineScope()
        val keyboard = LocalSoftwareKeyboardController.current
        val homeVm: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(app.container) } })
        val home by homeVm.state.collectAsState()
        val resumes = rememberResumes()
        val owner = LocalLifecycleOwner.current
        var now by remember { mutableStateOf(ZonedDateTime.now()) }
        LaunchedEffect(resumes) {
            homeVm.load()
            now = ZonedDateTime.now()
        }
        LaunchedEffect(owner) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val ms = System.currentTimeMillis()
                    delay(30_000 - ms % 30_000 + 50)
                    now = ZonedDateTime.now()
                    homeVm.tick(now)
                }
            }
        }
        // money, from the ledger on the phone, read again whenever the state moves on
        // Bumped when MoneySetup closes, so the plan he just chose is read at once.
        var moneyEpoch by remember { mutableIntStateOf(0) }
        val money by produceState<MoneyView?>(null, home.clock, resumes, moneyEpoch) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching {
                        val n = ZonedDateTime.now()
                        val from = n.toLocalDate().withDayOfMonth(1).minusDays(35).atStartOfDay(n.zone).toInstant().toEpochMilli()
                        val rows = app.container.database.ledgerDao().since(from)
                        val budgets = app.container.sensors.budgets.first()
                        MoneyView.of(rows, budgets, n, plan = com.jarvis.app.sensors.MoneyPlan.load(context), saving = { start -> com.jarvis.app.sensors.MoneySavings.amount(context, start) })
                    }.getOrNull()
                }
        }
        val moneyAccess by app.container.sensors.enabled(com.jarvis.app.sensors.Sensor.MPESA).collectAsState(initial = true)
        var systems by remember { mutableStateOf(missingSystems(context)) }
        LaunchedEffect(resumes) { systems = missingSystems(context) }
        val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            systems = missingSystems(context)
            homeVm.load()
            // In the welcome, the battery exemption comes right after the other permissions, as one step, not as a popup
            // over the first screen (2026-12-01, fresh-phone run).
            if (!SkyePrefs.welcomed) {
                val pm = context.getSystemService(android.os.PowerManager::class.java)
                if (pm?.isIgnoringBatteryOptimizations(context.packageName) == false) {
                    runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + context.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
        }
        val health = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { homeVm.load() }
        fun connectHealth() {
            if (HealthConnect.status(context) == HealthConnect.Status.AVAILABLE) runCatching { health.launch(HealthConnect.PERMISSIONS) }
            else runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=" + HealthConnect.PROVIDER_PACKAGE)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        fun fixSetup(key: String) {
            when (key) {
                "calendar" -> grant.launch(arrayOf(android.Manifest.permission.READ_CALENDAR, android.Manifest.permission.WRITE_CALENDAR))
                "steps" -> if (android.os.Build.VERSION.SDK_INT >= 29) grant.launch(arrayOf(android.Manifest.permission.ACTIVITY_RECOGNITION))
                // "All the time" is its own ask once the foreground grant is there (Android 10+); asked with the other two it
                // is never offered, so this card never cleared from HOME (2026-12-02, test phone).
                "location" ->
                    if (android.os.Build.VERSION.SDK_INT >= 29 && androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        grant.launch(arrayOf(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION))
                    } else {
                        grant.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
                    }
                "accuracy" -> runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                "messages" -> runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                "battery" -> runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + context.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                else -> onAllSettings()
            }
        }
        val focus = remember { HomeFocus() }
        var noted by remember { mutableStateOf(setOf<String>()) }
        var hidden by remember { mutableStateOf(setOf<String>()) }
        val entries: List<NeedEntry> =
            remember(home, systems, noted, hidden, money, moneyEpoch) {
                val waiting = needs(home, systems)
                (
                    recEntries(home, { r, a -> homeVm.recAct(r, a) }, { r, n -> homeVm.recHide(r, n) }) +
                        collisionEntry(home, noted, { id -> com.jarvis.app.brain.CollisionsNoted.note(context, id); noted = noted + id; homeVm.load() }, context) +
                        com.jarvis.app.ui.moneyHeadsUp(money, now, context) { moneyEpoch++ } +
                        com.jarvis.app.ui.saveAsk(money, context) { moneyEpoch++ } +
                        com.jarvis.app.ui.awareEntries(home) +
                        needEntries(
                            home, waiting, context,
                            onAlert = { a, act -> homeVm.answer(a, act) },
                            onDismissAlert = { homeVm.dismiss(it) },
                            onTake = { homeVm.takeSuggestion(it) },
                            onSkip = { homeVm.declineSuggestion(it) },
                            onAnswerQuestion = { id, v -> homeVm.answerQuestion(id, v) },
                            onLaterQuestion = { homeVm.laterQuestion(it) },
                            onOpenSettings = onAllSettings,
                            onJarvis = {},
                            onOpenPerson = { homeVm.openChat(it) },
                            onPersonDone = { homeVm.inboxDone(it) },
                            onKeepTask = { homeVm.keepTask(it) },
                            onNotTask = { homeVm.notATask(it) },
                            onFix = { item: SystemItem ->
                                when {
                                    item.key == "where:save" -> homeVm.saveHere()
                                    item.key == "where:later" -> homeVm.laterWhere()
                                    item.key == "where:notsure" -> homeVm.notSureWhere()
                                    item.key == "health:SYNC" || item.key == "health:TAILSCALE" -> homeVm.fixDell()
                                    item.key.startsWith("health:") -> homeVm.heal()
                                    else -> fixSetup(item.key)
                                }
                            },
                        )
                    ).filter { it.item.id !in hidden }.let { all -> if (all.any { it.item.id.startsWith("money:runout") }) all.filterNot { it.item.id.contains("runway") } else all }.sortedByDescending { it.item.priority }
            }
        val learningDay =
            remember { com.jarvis.app.ui.skye.FirstWeek.day(context) }

        // --- the apps, for the drawer -----------------------------------------------------------------------
        val iconPx = with(LocalDensity.current) { 44.dp.roundToPx() }
        var reloads by remember { mutableIntStateOf(0) }
        var hiddenApps by remember { mutableStateOf(AppCatalog.hidden(context)) }
        val apps by produceState(emptyList<AppEntry>(), reloads) { value = AppCatalog.load(context, iconPx) }
        WatchPackages { reloads++ }
        val drawerApps = remember(apps, hiddenApps) { apps.filter { it.key !in hiddenApps && it.packageName != context.packageName } }
        var query by remember { mutableStateOf("") }
        val search = remember { FocusRequester() }

        var overlay by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(Overlay.NONE) }
        var dockKeys by remember { mutableStateOf(AppCatalog.dock(context)) }
        val dockApps = remember(apps, dockKeys, hiddenApps) { AppCatalog.dockApps(apps, dockKeys, hiddenApps) }
        val pager = rememberPagerState(initialPage = HOME) { 4 }
        LaunchedEffect(homePress) {
            if (homePress.count == 0) return@LaunchedEffect
            overlay = Overlay.NONE
            focus.editing = null
            if (homePress.alreadyHome) pager.animateScrollToPage(HOME)
        }
        BackHandler(enabled = overlay != Overlay.NONE || pager.currentPage != HOME || focus.editing != null) {
            when {
                focus.editing != null -> focus.editing = null
                overlay != Overlay.NONE -> { overlay = Overlay.NONE; keyboard?.hide() }
                else -> scope.launch { pager.animateScrollToPage(HOME) }
            }
        }
        fun go(page: Int) = scope.launch { pager.animateScrollToPage(page) }
        fun openDrawer() { query = ""; overlay = Overlay.DRAWER }

        BoxWithConstraints(Modifier.fillMaxSize().background(t.bg)) {
            val sy = maxHeight.value / 844f
            val bars = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val insets = PageInsets(top = maxOf(bars + 6.dp, (42f * sy).dp), bottom = maxOf(nav + 30.dp, (58f * sy).dp), side = (maxWidth.value * 40f / 390f).dp)
            val page = pager.currentPage
            // The frame stays still; the pages slide inside it.
            SkyeFrame(
                left = if (overlay == Overlay.NONE) NAMES.getOrNull(page - 1) else null,
                right = if (overlay == Overlay.NONE) NAMES.getOrNull(page + 1) else null,
                page = if (overlay == Overlay.NONE) page else -1,
                onLeft = { go(page - 1) },
                onRight = { go(page + 1) },
            )
            // A swipe up anywhere on the pages pulls the apps; a swipe down on HOME pulls the notification shade.
            var pull by remember { mutableFloatStateOf(0f) }
            val density = LocalDensity.current
            val swipe =
                Modifier.draggable(
                    orientation = Orientation.Vertical,
                    state = rememberDraggableState { pull += it },
                    onDragStarted = { pull = 0f },
                    onDragStopped = { v ->
                        val far = with(density) { 60.dp.toPx() }
                        if (pull < -far) openDrawer()
                        else if (pull > far * 1.5f && pager.currentPage == HOME) HomeSystem.expandShade(context)
                        pull = 0f
                    },
                )
            HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { p ->
                // HOME and BODY never scroll, so a vertical swipe there is a gesture; TASKS and MONEY keep it for their lists.
                Box(Modifier.fillMaxSize().then(if (p == HOME || p == BODY) swipe else Modifier)) {
                    when (p) {
                        BODY -> SkyeBody(home, insets, onConnect = { connectHealth() }, onGymMark = { i, d -> homeVm.gymMark(i, d) }, onSettings = { overlay = Overlay.SETTINGS }, onMoveGym = { r, t -> homeVm.moveBlock(r, t) }, onTake = { homeVm.takeSuggestion(it) }, onUndoTake = { homeVm.undoTake(it) }, onCoachAlarm = { homeVm.setCoachAlarm() })
                        HOME ->
                            SkyeHome(
                                home, money,
                                // The first week watches: no questions about himself, no suggestions (2026-12-01, fresh-phone run:
                                // day 1 asked "When do you usually game?" and offered a gym "no gym on record yet" under "Watching quietly").
                                if (learningDay == null) entries else entries.filterNot { it.item.id.startsWith("q:") || it.item.id.startsWith("suggest:") },
                                learningDay, now,
                                onSettings = { overlay = Overlay.SETTINGS },
                                onTell = { overlay = Overlay.TELL },
                                onBody = { go(BODY) },
                                onTasks = { go(TASKS) },
                                onMoney = { go(MONEY) },
                                onHide = { e -> hidden = hidden + e.item.id },
                                insets = insets,
                                dock =
                                    com.jarvis.app.ui.skye.DockActions(
                                        apps = dockApps,
                                        open = { a -> AppCatalog.launch(context, a, null, view) },
                                        unpin = { a ->
                                            dockKeys = dockApps.map { it.key } - a.key
                                            AppCatalog.setDock(context, dockKeys)
                                        },
                                        info = { a -> AppCatalog.details(context, a) },
                                    ),
                            )
                        TASKS ->
                            SkyeTasks(
                                home, now, insets,
                                onRow = { r -> if (r.editKind() != null) focus.editing = r },
                                onBody = { go(BODY) },
                                onNoted = { id -> com.jarvis.app.brain.CollisionsNoted.note(context, id); noted = noted + id },
                                notedClash = noted,
                                onRecAct = { r, a -> homeVm.recAct(r, a) },
                                onRecHide = { r, n -> homeVm.recHide(r, n) },
                                onTick = { r -> homeVm.completeTask(r.taskId ?: r.id) },
                                // "+ Add task": the same reader as Tell Skye ("print notes by Fri" gets its day).
                                onAdd = { text -> capture.onTextChange(text); capture.commit(context) },
                                onNotGoing = { homeVm.notGoing(it) },
                                onGoing = { homeVm.decideMaybe(it, add = true) },
                                onTake = { homeVm.takeSuggestion(it) },
                                onSkip = { homeVm.declineSuggestion(it) },
                                onUndoTake = { homeVm.undoTake(it) },
                                onAddDetailed = { title, day, time, notes -> homeVm.addTask(title, day, time, notes) },
                                onTell = { text -> capture.onTextChange(text); overlay = Overlay.TELL },
                            )
                        else ->
                            SkyeMoney(
                                home, money, moneyAccess, now, insets,
                                onTurnOn = { scope.launch { app.container.sensors.setEnabled(com.jarvis.app.sensors.Sensor.MPESA, true) }; fixSetup("messages") },
                                onTell = { overlay = Overlay.TELL },
                                onRecAct = { r, a -> homeVm.recAct(r, a) },
                                onRecHide = { r, n -> homeVm.recHide(r, n) },
                                onSetup = { overlay = Overlay.MONEY_SETUP },
                                onMoneyChanged = { moneyEpoch++ },
                            )
                    }
                }
            }
            // The side names and the chevron at the bottom are doors, above the pages.
            if (overlay == Overlay.NONE) com.jarvis.app.ui.skye.SkyeDoors(NAMES.getOrNull(page - 1), NAMES.getOrNull(page + 1), { go(page - 1) }, { go(page + 1) })
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = nav).fillMaxWidth(0.3f).height(36.dp).clickable { openDrawer() })

            AnimatedVisibility(overlay == Overlay.DRAWER, enter = fadeIn() + slideInVertically { it / 6 }, exit = fadeOut() + slideOutVertically { it / 6 }) {
                // Full screen, no frame (v3 D1): the drawer draws its own background.
                Box(Modifier.fillMaxSize().blockTouches()) {
                    val close = { overlay = Overlay.NONE; keyboard?.hide(); query = "" }
                    Box(
                        Modifier.fillMaxSize().draggable(
                            orientation = Orientation.Vertical,
                            state = rememberDraggableState { pull += it },
                            onDragStarted = { pull = 0f },
                            onDragStopped = { v -> if (pull > with(density) { 80.dp.toPx() } || v > 1400f) close(); pull = 0f },
                        ),
                    ) {
                        SkyeDrawer(
                            drawerApps, query, { query = it },
                            DrawerActions(
                                open = { a -> AppCatalog.launch(context, a, null, view); scope.launch { delay(400); close() } },
                                info = { a -> AppCatalog.details(context, a) },
                                uninstall = { a -> AppCatalog.uninstall(context, a) },
                                hide = { a -> hiddenApps = hiddenApps + a.key; AppCatalog.setHidden(context, hiddenApps) },
                                pin = { a ->
                                    dockKeys = (dockApps.map { it.key } - a.key + a.key).takeLast(AppCatalog.DOCK_SIZE)
                                    AppCatalog.setDock(context, dockKeys)
                                },
                            ),
                            onClose = close,
                            onTell = { text -> capture.onTextChange(text); overlay = Overlay.TELL },
                            focus = search,
                            insets = insets,
                        )
                    }
                }
            }
            AnimatedVisibility(overlay == Overlay.TELL, enter = fadeIn() + slideInVertically { it / 8 }, exit = fadeOut()) {
                Box(Modifier.fillMaxSize().blockTouches()) {
                    SkyeFrame()
                    SkyeTell(home, capture, onClose = { overlay = Overlay.NONE; keyboard?.hide(); capture.onTextChange("") }, insets = insets.copy(bottom = maxOf(insets.bottom, WindowInsets.ime.asPaddingValues().calculateBottomPadding() + 12.dp)))
                }
            }
            AnimatedVisibility(overlay == Overlay.MONEY_SETUP, enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.fillMaxSize().blockTouches()) {
                    SkyeFrame()
                    com.jarvis.app.ui.skye.SkyeMoneySetup(insets, onClose = { overlay = Overlay.NONE; moneyEpoch++ })
                }
            }
            AnimatedVisibility(overlay == Overlay.SETTINGS, enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.fillMaxSize().blockTouches()) {
                    SkyeFrame()
                    SkyeSettings(
                        insets,
                        onClose = { overlay = Overlay.NONE },
                        onAll = onAllSettings,
                        onHealth = { connectHealth() },
                        onHomeApp = { HomeSystem.chooseHomeApp(context) },
                        watchLine = if (home.body.watchLinked) "Linked" + (home.body.watchBattery?.let { " · $it%" } ?: "") else "Steps, sleep and heart from Health Connect",
                    )
                }
            }
            if (!SkyePrefs.welcomed) {
                Box(Modifier.fillMaxSize().blockTouches()) {
                    SkyeFrame()
                    SkyeWelcome(
                        insets,
                        onGrant = { helps ->
                            // What he picked is what Skye reads (2026-12-01, fresh-phone run: the choices were dropped and MONEY
                            // said "Money is off" though he had picked it and allowed notification access).
                            scope.launch {
                                val s = app.container.sensors
                                s.signalsOnByDefault()
                                s.setEnabled(com.jarvis.app.sensors.Sensor.MPESA, "money" in helps)
                                s.setEnabled(com.jarvis.app.sensors.Sensor.MESSAGES, "tasks" in helps)
                            }
                            grant.launch(
                                buildList {
                                    add(android.Manifest.permission.READ_CALENDAR); add(android.Manifest.permission.WRITE_CALENDAR)
                                    add(android.Manifest.permission.ACCESS_FINE_LOCATION); add(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                                    if (android.os.Build.VERSION.SDK_INT >= 29) add(android.Manifest.permission.ACTIVITY_RECOGNITION)
                                    if (android.os.Build.VERSION.SDK_INT >= 33) add(android.Manifest.permission.POST_NOTIFICATIONS)
                                }.toTypedArray(),
                            )
                        },
                        onHomeApp = { if (!launcher) HomeSystem.chooseHomeApp(context) },
                        onWidget = { pinWidget(context) },
                        onDone = {
                            SkyePrefs.setWelcomed(context); go(HOME)
                            // Notification access is what reads M-Pesa and the class groups: asked as the welcome ends, not left
                            // as card 6 of 7 on HOME (2026-12-01, fresh-phone run).
                            val listening = androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
                            if (!listening) runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        },
                    )
                }
            }
            // one line at a time, above the bottom of the frame: what was just done, with Undo when it can be taken back
            home.toast?.let { message ->
                val undo = home.undoDrop
                LaunchedEffect(message) {
                    delay(if (undo != null) 6000 else 3000)
                    homeVm.clearToast()
                }
                Row(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = insets.bottom + 64.dp, start = insets.side, end = insets.side).clip(cut(10.dp)).background(t.text).clickable { homeVm.clearToast() }.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(message, style = words(14f, t.bg), maxLines = 2, modifier = Modifier.weight(1f, fill = false))
                    if (undo != null) Text("  UNDO", style = mono(12f, t.skye, 0.1f, FontWeight.Bold), modifier = Modifier.clickable { homeVm.undoDrop() })
                }
            }
            focus.editing?.let { row -> row.editKind()?.let { kind -> com.jarvis.app.ui.EditSheet(row, kind, editActions(homeVm)) { focus.editing = null } } }
        }
    }
}

/** Ask the launcher to put Skye's widget on his own home screen (Android shows its own confirmation). */
private fun pinWidget(context: android.content.Context) {
    runCatching {
        val m = android.appwidget.AppWidgetManager.getInstance(context)
        if (m.isRequestPinAppWidgetSupported) m.requestPinAppWidget(android.content.ComponentName(context, com.jarvis.app.surfaces.NowWidget::class.java), null, null)
    }
}

/** Counts the times this screen came back to the front — home again after an app. */
@Composable
private fun rememberResumes(): Int {
    val owner = LocalLifecycleOwner.current
    var resumes by remember { mutableIntStateOf(0) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) resumes++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return resumes
}

/** Tells [onChange] the moment an app is installed, removed or updated. */
@Composable
private fun WatchPackages(onChange: () -> Unit) {
    val context = LocalContext.current
    val latest by rememberUpdatedState(onChange)
    DisposableEffect(Unit) {
        val launcher = context.getSystemService(LauncherApps::class.java)
        val callback =
            object : LauncherApps.Callback() {
                override fun onPackageRemoved(packageName: String?, user: UserHandle?) = latest()
                override fun onPackageAdded(packageName: String?, user: UserHandle?) = latest()
                override fun onPackageChanged(packageName: String?, user: UserHandle?) = latest()
                override fun onPackagesAvailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = latest()
                override fun onPackagesUnavailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = latest()
            }
        runCatching { launcher?.registerCallback(callback, Handler(Looper.getMainLooper())) }
        onDispose { runCatching { launcher?.unregisterCallback(callback) } }
    }
}

/** What is over the pages takes every touch: nothing reaches the page under it. */
@Composable
private fun Modifier.blockTouches(): Modifier =
    this.clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {}
