package com.animefire.km.ui

import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.compose.foundation.shape.RoundedCornerShape
import com.animefire.km.data.MediaCard
import com.animefire.km.presentation.AppViewModel
import kotlinx.coroutines.launch

private data class DrawerItem(val icon: ImageVector, val label: String, val route: String?)

private val DRAWER = listOf(
    DrawerItem(Icons.Rounded.Home, "الصفحة الرئيسية", "home"),
    DrawerItem(Icons.Rounded.GridView, "قائمة الأنمي", "catalog"),
    DrawerItem(Icons.Rounded.MenuBook, "قائمة المانجا", "manga"),
    DrawerItem(Icons.Rounded.Movie, "قائمة الأنيميشن", "list/recent/animation"),
    DrawerItem(Icons.Rounded.CalendarMonth, "المواسم", "list/season/anime"),
    DrawerItem(Icons.Rounded.BarChart, "الإحصائيات العالمية", "list/most_viewed/anime"),
    DrawerItem(Icons.Rounded.HourglassBottom, "قادم قريباً", "list/recent/upcoming"),
    DrawerItem(Icons.Rounded.Bookmark, "قائمتي", "favs"),
    DrawerItem(Icons.Rounded.Favorite, "المفضلة", "favs"),
    DrawerItem(Icons.Rounded.History, "آخر المشاهدات", "history"),
    DrawerItem(Icons.Rounded.Download, "تحميلاتي", "downloads"),
    DrawerItem(Icons.Rounded.Person, "الشخصيات", null),
    DrawerItem(Icons.Rounded.Schedule, "جدول الحلقات", "list/new/x"),
    DrawerItem(Icons.Rounded.Settings, "الإعدادات", "settings"),
)

private val TOP = listOf("home", "catalog", "manga", "favs", "history", "downloads")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(vm: AppViewModel, pendingRoute: String?, onRouteConsumed: () -> Unit) {
    val user by vm.user.collectAsState()
    val st by vm.settings.collectAsState()
    AnimeFireTheme(user.theme, "classic", st.accent) {
        val af = LocalAf.current
        val view = androidx.compose.ui.platform.LocalView.current
        SideEffect {
            val w = (view.context as? android.app.Activity)?.window
            if (w != null) {
                val c = androidx.core.view.WindowCompat.getInsetsController(w, view)
                c.isAppearanceLightStatusBars = !af.dark; c.isAppearanceLightNavigationBars = !af.dark
            }
        }
        Surface(Modifier.fillMaxSize(), color = af.bg) {
            if (st.maint) MaintenanceScreen(st.maintMsg) else Shell(vm, pendingRoute, onRouteConsumed)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Shell(vm: AppViewModel, pendingRoute: String?, onRouteConsumed: () -> Unit) {
    val af = LocalAf.current
    val ctx = LocalContext.current
    val user by vm.user.collectAsState()
    val st by vm.settings.collectAsState()
    val feed by vm.feed.collectAsState()
    val fs by vm.fullscreen.collectAsState()
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: "home"
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var dyn by remember { mutableStateOf("") }
    var epCard by remember { mutableStateOf<MediaCard?>(null) }
    var showNotes by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    val watching = route.startsWith("watch/") || route.startsWith("read/")
    val net = rememberNetState()
    // downloads, and playback opened from them, stay usable without a connection
    val offlineOk = route == "downloads" || (route.startsWith("watch/") && nav.previousBackStackEntry?.destination?.route == "downloads")
    val blocked = net.value != NetState.OK && !offlineOk
    var epoch by remember { mutableIntStateOf(0) }   // reloads the screens once the connection is back
    var wasBlocked by remember { mutableStateOf(false) }
    val isTop = route in TOP

    val go: (String) -> Unit = { r -> nav.navigate(r) { launchSingleTop = true } }
    val replace: (String) -> Unit = { r -> nav.navigate(r) { popUpTo("watch/{type}/{id}/{eid}") { inclusive = true }; launchSingleTop = true } }
    val goTop: (String) -> Unit = { r ->
        nav.navigate(r) { popUpTo("home") { saveState = true }; launchSingleTop = true; restoreState = true }
    }

    LaunchedEffect(pendingRoute) { pendingRoute?.let { go(it); onRouteConsumed() } }

    val title = when {
        route == "home" -> "الصفحة الرئيسية"; route == "catalog" -> "قائمة الأنمي"; route == "manga" -> "قائمة المانجا"; route == "favs" -> "المفضلة"
        route == "history" -> "آخر المشاهدات"; route == "downloads" -> "تحميلاتي"
        route.startsWith("list/") && dyn.isEmpty() -> listTitle(entry?.arguments?.getString("kind") ?: "", entry?.arguments?.getString("filter") ?: "")
        else -> dyn
    }
    LaunchedEffect(route) { dyn = "" }
    LaunchedEffect(blocked) {
        if (blocked) {
            wasBlocked = true
            if (watching) nav.popBackStack()   // stop the player / reader behind the error screen
        } else if (wasBlocked && net.value == NetState.OK) {
            wasBlocked = false
            vm.repo.invalidate()
            if (!watching) epoch++
            vm.refreshSettings(true)
            vm.refreshFeed()
        }
    }

CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
    ModalNavigationDrawer(
        drawerState = drawer, gesturesEnabled = !fs && !watching,
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = af.nav) {
CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                    AppLogo(Modifier.fillMaxWidth().height(90.dp))
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = af.line)
                    DRAWER.forEach { it ->
                        NavigationDrawerItem(
                            label = { Text(it.label) }, icon = { Icon(it.icon, null) },
                            selected = it.route != null && it.route != "settings" && route == it.route, onClick = {
                                scope.launch { drawer.close() }
                                val r = it.route
                                when (r) {
                                    null -> toast(ctx, "قريباً")
                                    "settings" -> showSettings = true
                                    else -> if (r in TOP) goTop(r) else go(r)
                                }
                            },
                            colors = NavigationDrawerItemDefaults.colors(selectedContainerColor = af.s2, unselectedContainerColor = androidx.compose.ui.graphics.Color.Transparent),
                        )
                    }
                    NavigationDrawerItem(
                        label = { Text(if (user.theme == "light") "الوضع الداكن" else "الوضع الفاتح") },
                        icon = { Icon(if (user.theme == "light") Icons.Rounded.DarkMode else Icons.Rounded.LightMode, null) },
                        selected = false, onClick = { vm.setTheme(if (user.theme == "light") "dark" else "light") },
                    )
                }
}
            }
        },
    ) {
CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl) {
        Scaffold(
            containerColor = af.bg,
            topBar = {
                if (!fs && route != "home") TopAppBar(
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 19.sp) },
                    navigationIcon = {
                        if (isTop) IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Rounded.Menu, "القائمة") }
                        else IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "رجوع") }
                    },
                    actions = {
                        IconButton(onClick = { showNotes = true }) {
                            BadgedBox(badge = { val n = vm.unseenCount(user, feed); if (n > 0) Badge { Text(if (n > 9) "9+" else "$n") } }) { Icon(Icons.Rounded.Notifications, "الإشعارات") }
                        }
                        IconButton(onClick = { go("list/recent/anime?focus=true") }) { Icon(Icons.Rounded.Search, "بحث") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = af.bg, titleContentColor = af.fg, navigationIconContentColor = af.fg, actionIconContentColor = af.fg),
                )
            },
            bottomBar = {
                if (!fs && !watching) NavigationBar(containerColor = af.nav) {
                    listOf(
                        Triple("home", Icons.Rounded.Home, "الرئيسية"), Triple("catalog", Icons.Rounded.GridView, "الأنمي"), Triple("manga", Icons.Rounded.MenuBook, "المانجا"),
                        Triple("favs", Icons.Rounded.Favorite, "المفضلة"), Triple("history", Icons.Rounded.History, "السجل"),
                        Triple("downloads", Icons.Rounded.Download, "التحميلات"),
                    ).forEach { (r, ic, l) ->
                        NavigationBarItem(
                            selected = route == r, onClick = { goTop(r) }, icon = { Icon(ic, l) }, label = { Text(l, maxLines = 1) },
                            colors = NavigationBarItemDefaults.colors(selectedIconColor = af.bg, selectedTextColor = af.ac, indicatorColor = af.ac, unselectedIconColor = af.mu, unselectedTextColor = af.mu),
                        )
                    }
                }
            },
        ) { pad ->
            key(epoch) {
            NavHost(nav, startDestination = "home", modifier = Modifier.padding(if (fs) PaddingValues(0.dp) else if (route == "home") PaddingValues(bottom = pad.calculateBottomPadding()) else pad)) {
                composable("home") {
                    HomeScreen(vm, go, header = { solid ->
                        val tint = if (solid) af.fg else Color.White
                        CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
                            Row(Modifier.fillMaxWidth().background(if (solid) af.bg else Color.Transparent).statusBarsPadding().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Rounded.Menu, "القائمة", tint = tint) }
                                Text(buildAnnotatedString {
                                    append("Anime ")
                                    withStyle(SpanStyle(color = af.ac)) { append("Fire") }
                                }, color = tint, fontSize = 22.sp, fontFamily = AfFont, fontWeight = FontWeight.Bold,
                                    fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, modifier = Modifier.weight(1f))
                                IconButton(onClick = { go("list/recent/anime?focus=true") }) { Icon(Icons.Rounded.Search, "بحث", tint = tint) }
                                IconButton(onClick = { showNotes = true }) {
                                    BadgedBox(badge = { if (vm.unseenCount(user, feed) > 0) Badge(containerColor = Color(0xFFFF3B5C)) }) { Icon(Icons.Rounded.Notifications, "الإشعارات", tint = tint) }
                                }
                            }
                        }
                    }) { epCard = it }
                }
                composable("catalog") { CatalogScreen(vm, go) }
                composable(
                    "list/{kind}/{filter}?focus={focus}",
                    arguments = listOf(navArgument("focus") { type = NavType.BoolType; defaultValue = false }),
                ) { e ->
                    ListScreen(vm, e.arguments?.getString("kind") ?: "recent", e.arguments?.getString("filter") ?: "anime",
                        e.arguments?.getBoolean("focus") ?: false, { dyn = it }, go) { epCard = it }
                }
                composable("al/{id}") { e ->
                    AniLookupScreen(vm, e.arguments?.getString("id") ?: "",
                        open = { r -> nav.navigate(r) { popUpTo("al/{id}") { inclusive = true } } }, go = go)
                }
                composable("detail/{type}/{id}") { e ->
                    DetailScreen(vm, e.arguments?.getString("type") ?: "anime", e.arguments?.getString("id") ?: "", go) { dyn = it }
                }
                composable("eps/{id}?s={s}", arguments = listOf(navArgument("s") { type = NavType.IntType; defaultValue = 0 })) { e ->
                    EpisodesScreen(vm, e.arguments?.getString("id") ?: "", e.arguments?.getInt("s") ?: 0, false, go) { dyn = it }
                }
                composable("mv/{id}") { e -> EpisodesScreen(vm, e.arguments?.getString("id") ?: "", 0, true, go) { dyn = it } }
                composable("watch/{type}/{id}/{eid}") { e ->
                    AdGate(st, "episode", "${e.arguments?.getString("id")}/${e.arguments?.getString("eid")}") {
                        WatchScreen(vm, e.arguments?.getString("type") ?: "anime", e.arguments?.getString("id") ?: "", e.arguments?.getString("eid") ?: "", go, replace) { dyn = it }
                    }
                }
                composable("manga") { MangaScreen(vm, go) }
                composable("manga/{slug}") { e -> MangaDetailScreen(vm, e.arguments?.getString("slug") ?: "", go) { dyn = it } }
                composable("read/{slug}/{ch}") { e ->
                    AdGate(st, "chapter", "${e.arguments?.getString("slug")}/${e.arguments?.getString("ch")}") {
                    MangaReaderScreen(vm, e.arguments?.getString("slug") ?: "", e.arguments?.getString("ch") ?: "",
                        { r -> nav.navigate(r) { popUpTo("read/{slug}/{ch}") { inclusive = true } } }) { dyn = it }
                    }
                }
                composable("favs") { SavedScreen(vm, "fav", go) }
                composable("history") { SavedScreen(vm, "hist", go) }
                composable("downloads") { DownloadsScreen(vm, go) }
            }
            }
        }
}
    }
}

    if (blocked) {
        val act = ctx as? android.app.Activity
        androidx.activity.compose.BackHandler { act?.finish() }
        NetworkErrorScreen(onRetry = {
            net.value = netNow(ctx)
            if (net.value != NetState.OK) toast(ctx, "لا يزال الاتصال غير متاح")
        }, onDownloads = { goTop("downloads") })
    }

    epCard?.let { c -> EpisodeSheet(vm, c, go) { epCard = null } }
    if (showNotes) NotificationsSheet(vm, feed, user.nSeen, go) { showNotes = false }
    if (showSettings) SettingsDialog(vm, user) { showSettings = false }
    MessagesHost(vm, st, user, watching)
}
