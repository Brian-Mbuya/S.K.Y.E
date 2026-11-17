package com.jarvis.app.launcher

import android.content.pm.LauncherApps
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import com.jarvis.app.ui.safeTop
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.capture.CaptureViewModel
import com.jarvis.app.ui.EditSheet
import com.jarvis.app.ui.HomeFocus
import com.jarvis.app.ui.editActions
import com.jarvis.app.ui.editKind
import com.jarvis.app.ui.HomeScreen
import com.jarvis.app.ui.HomeViewModel
import com.jarvis.app.ui.missingSystems
import com.jarvis.app.ui.theme.JarvisColors
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Home pressed: how many times so far, and whether he was already home (then it goes back to HOME). */
data class HomePress(val count: Int = 0, val alreadyHome: Boolean = false)

// Four pages (Brian's spec, 2026-10-27): BODY ‹ HOME › TASKS (Today | Week) ›› MONEY. No tab strip (2026-10-28, Brian:
// "remove the nav tab up there, i know what goes where").
// Before: INBOX ‹‹ BODY ‹ HOME › TODAY ›› WEEK (2026-10-08).
// No INBOX page (2026-10-14, Brian: "ignore the inbox tab since its easier to just open tabs"): people waiting are
// cards in HOME's NEEDS YOU stack that open the chat.
private val PAGES = listOf(com.jarvis.app.ui.JarvisPage.BODY, null, com.jarvis.app.ui.JarvisPage.TASKS, com.jarvis.app.ui.JarvisPage.MONEY)
private const val HOME_PAGE = 1
private const val JARVIS_PAGE = 2
private val HOME_PAGES = PAGES.size

/** How far a finger travels to pull the drawer all the way open. */
private val PULL = 300.dp

/** A swipe down this far, or this fast, is a swipe down. */
private val SHADE_PULL = 48.dp
private const val FLICK_PX_PER_S = 1400f

/** Past this much of the way, letting go finishes opening the drawer. */
private const val OPEN_AT = 0.3f

/** Pulled down this far, letting go closes it. */
private const val CLOSE_BELOW = 0.72f

private val OPEN_SPRING = spring<Float>(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)
private val CLOSE_SPRING = spring<Float>(dampingRatio = 1f, stiffness = Spring.StiffnessMedium)

/**
 * Jarvis as the phone's home screen, v8 (2026-09-25: "borrow some inspiration
 * from the One UI launcher and Apple's … the launcher currently just feels like
 * an app plastered on the home screen … horizontal app drawer … make our
 * launcher top tier").
 *
 * Two pages over his wallpaper, the way every phone's home works:
 *  - HOME, where the Home button lands ([HomePage]): the time, the ring around
 *    the one thing, one line of what waits or what Jarvis noticed, FOR NOW;
 *  - JARVIS, one swipe right: the whole day — the HUD ([HomeScreen]) as it was.
 * Under both, the page dashes, the dock and the one field (search, or tell Jarvis).
 *
 * Gestures, not buttons. Up anywhere on HOME pulls the drawer with the finger,
 * down pulls the notification shade (or the search, if he prefers), a hold on an
 * app is its shortcuts, a hold on the wallpaper is the wallpaper and the layout.
 * The wallpaper slides with the pages; icons carry their notification counts;
 * an app opens out of its own icon; the phone's apps are re-read the moment one
 * is installed or removed. The first time, one card says all of this.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LauncherHome(capture: CaptureViewModel, onOpenSettings: () -> Unit, homePress: HomePress) {
    val context = LocalContext.current
    val app = context.applicationContext as JarvisApp
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val haptics = LocalHapticFeedback.current
    val travel = with(density) { PULL.toPx() }
    val shadePull = with(density) { SHADE_PULL.toPx() }
    val iconPx = with(density) { 56.dp.roundToPx() }
    val shortcutPx = with(density) { 36.dp.roundToPx() }

    // --- the phone's apps, and what he chose --------------------------------------------
    var reloads by remember { mutableIntStateOf(0) }
    var loadedAt by remember { mutableLongStateOf(0L) }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var dock by remember { mutableStateOf(AppCatalog.dock(context)) }
    var hidden by remember { mutableStateOf(AppCatalog.hidden(context)) }
    var order by remember { mutableStateOf(AppCatalog.order(context)) }
    var swipeDown by remember { mutableStateOf(AppCatalog.swipeDown(context)) }
    var forNow by remember { mutableStateOf(AppCatalog.forNow(context)) }
    var guide by remember { mutableStateOf(!AppCatalog.guideSeen(context)) }
    var editing by remember { mutableStateOf(false) }
    var suggestions by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    val badges by Badges.counts.collectAsState()
    val resumes = rememberResumes()
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(reloads) {
        apps = AppCatalog.load(context, iconPx)
        loadedAt = System.currentTimeMillis()
    }
    // Minutes of use move the drawer's order; a quarter of an hour is soon enough to re-read them.
    LaunchedEffect(resumes) { if (loadedAt > 0 && System.currentTimeMillis() - loadedAt > 15 * 60_000L) reloads++ }
    // An app installed, removed or updated shows at once, as on any launcher.
    WatchPackages { reloads++ }

    val dockApps = remember(apps, dock, hidden) { AppCatalog.dockApps(apps, dock, hidden) }
    val drawerApps = remember(apps, hidden, order) { AppCatalog.drawerApps(apps, hidden, order) }
    val hiddenApps = remember(apps, hidden) { apps.filter { it.key in hidden } }

    // FOR NOW: worked out again when the dock or what is hidden changes, and otherwise every ten
    // minutes (the hour moves on) — a return home sooner than that keeps the row it has.
    val suggested = remember { longArrayOf(0L, 0L) } // when, and for which inputs
    LaunchedEffect(apps, dockApps, hidden, forNow, resumes) {
        if (!forNow || apps.isEmpty()) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        val byPackage = apps.filter { it.key !in hidden }.associateBy { it.packageName }
        val exclude = dockApps.map { it.packageName }.toSet() + hiddenApps.map { it.packageName } + context.packageName
        val inputs = (exclude.hashCode() * 31L + byPackage.keys.hashCode())
        val age = System.currentTimeMillis() - suggested[0]
        if (inputs == suggested[1] && age < Suggestions.EVERY_MS) delay(Suggestions.EVERY_MS - age)
        // Only while home is on screen: the launcher lives for days, mostly behind other apps or dark.
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (System.currentTimeMillis() - suggested[0] >= Suggestions.EVERY_MS || inputs != suggested[1]) {
                    val row = runCatching { Suggestions.load(context, app.container.database, ZonedDateTime.now(), exclude) }.getOrDefault(emptyList())
                    suggestions = row.mapNotNull { byPackage[it.packageName] }
                    suggested[0] = System.currentTimeMillis()
                    suggested[1] = inputs
                }
                delay(Suggestions.EVERY_MS)
            }
        }
    }

    // --- Jarvis: the same view model the JARVIS page reads -------------------------------
    val homeVm: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(app.container) } })
    val home by homeVm.state.collectAsState()
    var systems by remember { mutableStateOf(missingSystems(context)) }
    LaunchedEffect(resumes) { systems = missingSystems(context) }
    // Setup items granted from HOME with Android's own prompt (2026-10-29: Fix only ever opened settings).
    val grant =
        androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) {
            systems = missingSystems(context)
            homeVm.load()
        }
    fun fixSetup(key: String) {
        when (key) {
            "calendar" -> grant.launch(arrayOf(android.Manifest.permission.READ_CALENDAR, android.Manifest.permission.WRITE_CALENDAR))
            "steps" -> if (android.os.Build.VERSION.SDK_INT >= 29) grant.launch(arrayOf(android.Manifest.permission.ACTIVITY_RECOGNITION))
            "location" -> grant.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
            "messages" -> runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            "battery" -> runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + context.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
    val focus = remember { HomeFocus() }
    val told by capture.state.collectAsState()
    // Whether anything is typed, as its own state: only a change between empty and not redraws what reads it.
    val typing by remember { derivedStateOf { capture.state.value.text.isNotEmpty() } }
    val savedLine by remember { derivedStateOf { capture.state.value.saved } }

    // The launcher drives the one view model all its pages read: on coming back, then every 30 s while seen.
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    LaunchedEffect(resumes) { homeVm.load() }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                // On the minute, so the clock on the pages turns with the status bar's (device audit D19: it trailed by up
                // to a minute), and once in between.
                val ms = System.currentTimeMillis()
                delay(30_000 - ms % 30_000 + 50)
                homeVm.tick(ZonedDateTime.now())
            }
        }
    }

    // --- the drawer: 0 closed, 1 open, anything between is a finger on the glass ----------
    val drawer = remember { Animatable(0f) }
    val drawerShown by remember { derivedStateOf { drawer.value > 0.001f } }
    // The drawer is composed ahead of time and kept (off-screen when closed): composing ~35
    // icons as the finger started the swipe was the stutter at the start of every pull.
    var drawerReady by remember { mutableStateOf(false) }
    LaunchedEffect(apps.isNotEmpty()) {
        if (apps.isNotEmpty() && !drawerReady) {
            delay(1200)
            drawerReady = true
        }
    }
    // Bumped on each close, so the drawer opens on its first page again.
    var closes by remember { mutableIntStateOf(0) }
    var showHidden by remember { mutableStateOf(false) }
    var wantSearch by remember { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }

    fun openDrawer(search: Boolean = false) {
        wantSearch = search
        scope.launch { drawer.animateTo(1f, OPEN_SPRING) }
    }

    /** Where a drag on the drawer comes to rest: open past [OPEN_AT] or on an upward flick, else closed. */
    suspend fun settleDrawer(velocity: Float) {
        if (drawer.value > OPEN_AT || velocity < -FLICK_PX_PER_S) drawer.animateTo(1f, OPEN_SPRING, initialVelocity = -velocity / travel)
        else drawer.animateTo(0f, CLOSE_SPRING, initialVelocity = -velocity / travel)
    }

    fun closeDrawer(animated: Boolean = true) {
        keyboard?.hide()
        focusManager.clearFocus()
        showHidden = false
        wantSearch = false
        if (told.saved == null) capture.onTextChange("")
        // An answer read and left: the drawer opens clean next time. One still being worked out stays.
        if (!told.thinking) capture.dismissAnswer()
        scope.launch {
            if (animated) drawer.animateTo(0f, CLOSE_SPRING) else drawer.snapTo(0f)
            closes++
        }
    }

    // Opened from the drawer, the app grows out of its icon; the drawer folds away behind it.
    fun launched() {
        scope.launch {
            delay(450)
            closeDrawer(animated = false)
        }
    }

    val pager = rememberPagerState(initialPage = HOME_PAGE) { HOME_PAGES }
    // The wallpaper slides with the pages, as it does behind any launcher.
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage + pager.currentPageOffsetFraction }.collect { HomeSystem.scrollWallpaper(context, view.windowToken, it, HOME_PAGES) }
    }

    // Home pressed: close whatever is open; pressed while already home, back to HOME.
    LaunchedEffect(homePress) {
        if (homePress.count == 0) return@LaunchedEffect
        editing = false
        if (drawer.value > 0f) closeDrawer()
        if (homePress.alreadyHome) pager.animateScrollToPage(HOME_PAGE)
    }

    // Told Jarvis something from the search: the line says what it did, then the drawer goes.
    LaunchedEffect(savedLine) {
        if (savedLine != null) {
            delay(1600)
            if (drawer.value > 0f) closeDrawer()
            capture.onTextChange("")
        }
    }

    BackHandler(enabled = editing || drawerShown || pager.currentPage != HOME_PAGE) {
        when {
            editing -> editing = false
            showHidden -> showHidden = false
            drawerShown && told.text.isNotEmpty() -> capture.onTextChange("")
            drawerShown -> closeDrawer()
            else -> scope.launch { pager.animateScrollToPage(HOME_PAGE) }
        }
    }

    // One set of actions for the life of the screen — each lambda reads the current state — so an
    // icon is not recomposed every time anything on the home screen changes.
    val dockNow by rememberUpdatedState(dockApps)
    val actions = remember {
        AppActions(
            open = { entry, from ->
                AppCatalog.launch(context, entry, from, view)
                if (drawer.value > 0f) launched()
            },
            pin = { entry, pin ->
                val current = AppCatalog.dockApps(apps, dock, hidden).map { it.key }
                dock = if (pin) (current + entry.key).distinct().takeLast(AppCatalog.DOCK_SIZE) else current - entry.key
                AppCatalog.setDock(context, dock)
            },
            hide = { entry, hide ->
                hidden = if (hide) hidden + entry.key else hidden - entry.key
                AppCatalog.setHidden(context, hidden)
            },
            pinned = { entry -> dockNow.any { it.key == entry.key } },
            hidden = { entry -> entry.key in hidden },
            badge = { entry -> badges[entry.packageName] ?: 0 },
            shortcuts = { entry -> AppCatalog.shortcuts(context, entry, shortcutPx) },
            startShortcut = { s ->
                AppCatalog.startShortcut(context, s)
                if (drawer.value > 0f) launched()
            },
            info = { entry -> AppCatalog.details(context, entry) },
            uninstall = { entry -> AppCatalog.uninstall(context, entry) },
        )
    }

    // Up pulls the drawer with the finger; down is the shade (or the search). HOME and the dock only:
    // on the JARVIS page a vertical swipe scrolls the day.
    var pull by remember { mutableFloatStateOf(0f) }
    val homeDrag =
        Modifier.draggable(
            orientation = Orientation.Vertical,
            state =
                rememberDraggableState { delta ->
                    pull += delta
                    if (pull < 0f) scope.launch { drawer.snapTo((-pull / travel).coerceIn(0f, 1f)) }
                },
            onDragStarted = { pull = 0f },
            onDragStopped = { velocity ->
                val down = pull > 0f
                val far = pull > shadePull
                pull = 0f
                if (down) {
                    drawer.snapTo(0f)
                    if (far || velocity > FLICK_PX_PER_S) {
                        when (swipeDown) {
                            AppCatalog.SwipeDown.SHADE -> if (!HomeSystem.expandShade(context)) openDrawer(search = true)
                            AppCatalog.SwipeDown.SEARCH -> openDrawer(search = true)
                        }
                    }
                } else {
                    settleDrawer(velocity)
                }
            },
        )
    // The drawer from every page (redesign v2): a side page scrolls first; an upward drag it could not use (at its end,
    // or it does not scroll) pulls the drawer, and a downward one closes a drawer part-open. One rule with homeDrag.
    val drawerScroll =
        remember(travel) {
            object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                    if (drawer.value <= 0f || available.y <= 0f) return androidx.compose.ui.geometry.Offset.Zero
                    scope.launch { drawer.snapTo((drawer.value - available.y / travel).coerceIn(0f, 1f)) }
                    return androidx.compose.ui.geometry.Offset(0f, available.y)
                }

                override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                    if (source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput || available.y >= 0f) return androidx.compose.ui.geometry.Offset.Zero
                    scope.launch { drawer.snapTo((drawer.value - available.y / travel).coerceIn(0f, 1f)) }
                    return androidx.compose.ui.geometry.Offset(0f, available.y)
                }

                override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                    if (drawer.value <= 0f || drawer.value >= 1f) return androidx.compose.ui.unit.Velocity.Zero
                    settleDrawer(available.y)
                    return available
                }

                override suspend fun onPostFling(consumed: androidx.compose.ui.unit.Velocity, available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                    if (drawer.value <= 0f || drawer.value >= 1f) return androidx.compose.ui.unit.Velocity.Zero
                    settleDrawer(available.y)
                    return available
                }
            }
        }
    // Down on the drawer puts it away, with the finger — unless he is typing a search.
    val drawerDrag =
        Modifier.draggable(
            orientation = Orientation.Vertical,
            enabled = !typing && !showHidden,
            state = rememberDraggableState { delta -> scope.launch { drawer.snapTo((drawer.value - delta / travel).coerceIn(0f, 1f)) } },
            onDragStopped = { velocity -> if (drawer.value < CLOSE_BELOW || velocity > FLICK_PX_PER_S) closeDrawer() else drawer.animateTo(1f, OPEN_SPRING) },
        )

    // His frame (redesign v2, 2026-10-14): drawn once behind the pager, still while the pages slide inside it.
    val frame = androidx.compose.ui.res.painterResource(com.jarvis.app.R.drawable.skye_frame)
    Box(Modifier.fillMaxSize().background(com.jarvis.app.ui.Hud.Ground)) {
        androidx.compose.foundation.Image(frame, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.FillBounds)
        // A 30% black over the frame (roadmap M2): its orange dims so a live signal is always the brightest thing.
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = com.jarvis.app.ui.SafeArea.FRAME_DIM)))
        Column(
            Modifier.fillMaxSize().graphicsLayer {
                // As the drawer comes up, home steps back: it fades and shrinks a touch.
                val p = drawer.value.coerceIn(0f, 1f)
                alpha = (1f - p * 1.5f).coerceIn(0f, 1f)
                scaleX = 1f - 0.05f * p
                scaleY = 1f - 0.05f * p
            },
        ) {
            HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth(), beyondViewportPageCount = 1) { page ->
                val side = PAGES[page]
                if (side != null) {
                    Box(Modifier.fillMaxSize().safeTop(own = 18.dp).nestedScroll(drawerScroll)) {
                        HomeScreen(
                            page = side,
                            drives = false,
                            onOpenSettings = onOpenSettings,
                            // A message worth a deadline: its words go into the search, read as a line for Jarvis.
                            onCapture = { text ->
                                capture.onTextChange(text)
                                openDrawer(search = true)
                            },
                            translucent = true,
                            focus = focus,
                        )
                    }
                } else {
                    HomePage(
                        state = home,
                        systems = systems,
                        suggestions = if (forNow) suggestions else emptyList(),
                        actions = actions,
                        onAnswer = { homeVm.answerClass(it) },
                        // NEEDS YOU is HOME's own stack; the day is on TODAY.
                        onJarvis = { needs -> if (!needs) scope.launch { pager.animateScrollToPage(JARVIS_PAGE) } },
                        onTake = { homeVm.takeSuggestion(it) },
                        onSkip = { homeVm.declineSuggestion(it) },
                        onAnswerQuestion = { id, values -> homeVm.answerQuestion(id, values) },
                        onLaterQuestion = { homeVm.laterQuestion(it) },
                        onEditRow = { focus.editing = it },
                        onOpenPerson = { homeVm.openChat(it) },
                        onPersonDone = { homeVm.inboxDone(it) },
                        onKeepTask = { homeVm.keepTask(it) },
                        onNotTask = { homeVm.notATask(it) },
                        onRecAct = { r, a -> homeVm.recAct(r, a) },
                        onRecHide = { r, notUseful -> homeVm.recHide(r, notUseful) },
                        onFix = { item ->
                            when {
                                item.key == "where:save" -> homeVm.saveHere()
                                item.key == "where:later" -> homeVm.laterWhere()
                                item.key == "where:notsure" -> homeVm.notSureWhere()
                                item.key == "health:SYNC" || item.key == "health:TAILSCALE" -> homeVm.fixDell()
                                item.key.startsWith("health:") -> homeVm.heal()
                                else -> fixSetup(item.key)
                            }
                        },
                        onUndo = { id, title -> homeVm.undoChange(id, title) },
                        onNotSure = { homeVm.notSureWhere() },
                        onBrief = { id, read -> if (read) homeVm.briefRead(id) else homeVm.briefPopped(id) },
                        onCoachAlarm = { homeVm.setCoachAlarm() },
                        onUndoAct = { homeVm.undoAct(it) },
                        onOpenSettings = onOpenSettings,
                        onSpeak = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            com.jarvis.app.speech.Voice.sayStatus(context)
                        },
                        onAlert = { alert, action -> homeVm.answer(alert, action) },
                        onDismissAlert = { homeVm.dismiss(it) },
                        modifier =
                            Modifier.fillMaxSize()
                                .safeTop(own = 18.dp)
                                .then(homeDrag)
                                .pointerInput(Unit) {
                                    detectTapGestures(onLongPress = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        editing = true
                                    })
                                },
                    )
                }
            }
            HomeBottom(
                dockApps, actions, onSearch = { openDrawer(search = true) }, modifier = homeDrag,
                // The menu opens without the keyboard over it; a pick puts the cursor in the field.
                onCommands = {
                    capture.onTextChange("/")
                    openDrawer()
                },
            )
        }

        if (drawerReady || drawerShown) OwnScope {
            val matched by androidx.compose.runtime.produceState(false, told.text, drawerApps) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { found(drawerApps, told.text).isNotEmpty() }
            }
            // What Enter will do, read off the main thread and only when the line changes (2026-10-12: read in every
            // recomposition on the main thread, the readers held a keystroke past the 5 s input limit on the emulator).
            val tell by androidx.compose.runtime.produceState<TellLine?>(null, told.text, told.parse, matched) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { TellLine.of(told.text, told.parse, matched) }.getOrNull() }
            }
            AppDrawer(
                apps = drawerApps,
                hiddenApps = hiddenApps,
                order = order,
                actions = actions,
                // The live text, never the collected copy a frame behind: that copy reset the field and lost
                // letters typed quickly (2026-10-12, found by driving it on the emulator).
                query = capture.state.value.text,
                onQuery = { capture.onTextChange(it) },
                tell = tell,
                saved = told.saved,
                onTell = {
                    keyboard?.hide()
                    capture.commit(context)
                },
                onOrder = {
                    order = it
                    AppCatalog.setOrder(context, it)
                },
                onHomeOptions = {
                    closeDrawer()
                    editing = true
                },
                focus = searchFocus,
                onFocused = {},
                showHidden = showHidden,
                onShowHidden = { showHidden = it },
                resetKey = closes,
                brain = told.takeIf { it.asked != null },
                onBrainYes = { capture.confirm() },
                onBrainClose = { capture.dismissAnswer() },
                // "move" alone: today's and tomorrow's movable things; a tap opens the edit sheet (2026-10-09).
                upcoming = remember(home.today, home.tomorrow) { (home.today + home.tomorrow).filter { r -> r.editKind() != null && r.at?.isAfter(ZonedDateTime.now().minusMinutes(30)) != false } },
                onEditRow = { row ->
                    capture.onTextChange("")
                    closeDrawer()
                    focus.editing = row
                },
                modifier =
                    Modifier.fillMaxSize()
                        // The drawer stands in the frame too (redesign v2): the dark first, the frame over it.
                        .drawBehind {
                            val p = drawer.value.coerceIn(0f, 1f)
                            drawRect(com.jarvis.app.ui.Hud.Ground.copy(alpha = 0.94f * p))
                            with(frame) { draw(size, alpha = p) }
                        }
                        .graphicsLayer {
                            val p = drawer.value.coerceIn(0f, 1f)
                            alpha = p
                            // Closed, it waits below the screen — composed, drawn nowhere, touched by nothing.
                            translationY = if (p <= 0.001f) size.height else (1f - p) * travel * 0.35f
                        }
                        // A tap on the drawer's empty space stays in the drawer — it only puts the keyboard
                        // away — and never reaches the home screen under it, even while the swipe is off.
                        .pointerInput(Unit) {
                            detectTapGestures(onTap = {
                                keyboard?.hide()
                                focusManager.clearFocus()
                            })
                        }
                        .then(drawerDrag),
            )
            // Opened from the search: the cursor goes in the field, and only then the keyboard.
            LaunchedEffect(wantSearch) {
                if (wantSearch) {
                    delay(60)
                    runCatching { searchFocus.requestFocus() }
                    keyboard?.show()
                    wantSearch = false
                }
            }
        }

        // One toast for the whole launcher (redesign v2): one line, just above the dock, over the page — never in its
        // layout; gone after 3 s or on a tap.
        home.toast?.let { message ->
            val undo = home.undoDrop
            LaunchedEffect(message) {
                // Long enough to reach Undo when there is one.
                delay(if (undo != null) 6000 else 3000)
                homeVm.clearToast()
            }
            Box(Modifier.fillMaxSize().navigationBarsPadding().padding(bottom = 146.dp), contentAlignment = Alignment.BottomCenter) {
                androidx.compose.foundation.layout.Row(
                    Modifier.padding(horizontal = 24.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(com.jarvis.app.ui.Hud.Card)
                        .border(1.dp, com.jarvis.app.ui.Hud.Orange.copy(alpha = 0.5f), RoundedCornerShape(18.dp)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        message,
                        style = com.jarvis.app.ui.Hud.words(13.sp, com.jarvis.app.ui.Hud.Text),
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).clickable { homeVm.clearToast() }.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                    if (undo != null) {
                        Text(
                            "UNDO",
                            style = com.jarvis.app.ui.Hud.mono(12.sp, com.jarvis.app.ui.Hud.Orange, 1.5.sp),
                            modifier = Modifier.clickable { homeVm.undoDrop() }.padding(horizontal = 14.dp, vertical = 14.dp),
                        )
                    }
                }
            }
        }

        // One thing on his day, opened from any page or from "move" in the search (2026-10-09).
        focus.editing?.let { row -> row.editKind()?.let { kind -> EditSheet(row, kind, editActions(homeVm)) { focus.editing = null } } }

        if (editing) {
            HomeOptions(
                order = order,
                onOrder = {
                    order = it
                    AppCatalog.setOrder(context, it)
                },
                swipeDown = swipeDown,
                onSwipeDown = {
                    swipeDown = it
                    AppCatalog.setSwipeDown(context, it)
                },
                forNow = forNow,
                onForNow = {
                    forNow = it
                    AppCatalog.setForNow(context, it)
                },
                onWallpaper = {
                    editing = false
                    HomeSystem.pickWallpaper(context)
                },
                onJarvisSettings = {
                    editing = false
                    onOpenSettings()
                },
                onHomeApp = {
                    editing = false
                    HomeSystem.chooseHomeApp(context)
                },
                onDismiss = { editing = false },
            )
        }

        if (guide && !drawerShown) {
            Guide(onDone = {
                guide = false
                AppCatalog.markGuideSeen(context)
            })
        }
    }
}

/**
 * The dark over his wallpaper (v8). On HOME only where words sit — the top and
 * the dock — so the picture is the home screen; as the JARVIS page comes in
 * ([jarvis] toward 1) the wallpaper steps back, because that page is for reading.
 */
fun DrawScope.homeScrim(jarvis: Float) {
    val bg = JarvisColors.Background
    drawRect(Brush.verticalGradient(0f to bg.copy(alpha = 0.52f), 0.3f to bg.copy(alpha = 0.12f), 0.6f to bg.copy(alpha = 0.12f), 1f to bg.copy(alpha = 0.7f)))
    if (jarvis > 0f) drawRect(bg.copy(alpha = 0.82f * jarvis))
}

/** The bottom of home, the same on both pages: which page, his five apps, the one field. */
@Composable
fun HomeBottom(
    dock: List<AppEntry>,
    actions: AppActions,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    onCommands: (() -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth().then(modifier).navigationBarsPadding().padding(bottom = 10.dp)) {
        // No page names and no drawer tile (redesign v2): a handle is the only hint that up opens every app.
        Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp, bottom = 8.dp).size(36.dp, 3.dp).clip(RoundedCornerShape(2.dp)).background(com.jarvis.app.ui.Hud.Handle))
        Dock(dock, actions)
        SearchPill(onClick = onSearch, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp), onCommands = onCommands)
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

/** Tells [onChange] the moment an app is installed, removed, updated, or its storage comes and goes. */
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

/**
 * Its own recomposition scope (2026-10-27, device audit D3): the drawer reads the bar's text, and read in the launcher's
 * body each letter typed redrew every page under it. Inside this, a letter redraws only the drawer.
 */
@Composable
private fun OwnScope(content: @Composable () -> Unit) {
    content()
}
