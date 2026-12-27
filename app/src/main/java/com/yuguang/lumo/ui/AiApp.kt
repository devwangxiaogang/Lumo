package com.yuguang.lumo.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.yuguang.lumo.ui.translate.TranslateTab
import com.yuguang.lumo.ui.quick.QuickNoteScreen
import com.yuguang.lumo.ui.review.StudyScreen
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.yuguang.lumo.ui.arena.ArenaScreen
import com.yuguang.lumo.ui.artifact.ArtifactStageScreen
import com.yuguang.lumo.ui.artifact.WorkshopScreen
import com.yuguang.lumo.ui.backdrop.BackdropHost
import com.yuguang.lumo.ui.chat.ChatScreen
import com.yuguang.lumo.ui.components.LumoNavSpec
import com.yuguang.lumo.ui.components.SkinSwitchVeil
import com.yuguang.lumo.ui.components.rememberNavSpec
import com.yuguang.lumo.ui.council.CouncilScreen
import com.yuguang.lumo.ui.list.ConversationListScreen
import com.yuguang.lumo.ui.mcp.McpScreen
import com.yuguang.lumo.ui.mindmap.MemoryMapScreen
import com.yuguang.lumo.ui.mindmap.MindMapScreen
import com.yuguang.lumo.ui.prefs.UiPreferences
import com.yuguang.lumo.ui.rag.KnowledgeScreen
import com.yuguang.lumo.ui.settings.AboutScreen
import com.yuguang.lumo.ui.settings.AppearanceScreen
import com.yuguang.lumo.ui.settings.DataSettingsScreen
import com.yuguang.lumo.ui.settings.MemoryScreen
import com.yuguang.lumo.ui.settings.ProviderSettingsScreen
import com.yuguang.lumo.ui.settings.SettingsHomeScreen
import com.yuguang.lumo.ui.settings.VoicePrefsScreen
import com.yuguang.lumo.ui.shell.AppBottomBar
import com.yuguang.lumo.ui.shell.AppSection
import com.yuguang.lumo.ui.stats.UsageStatsScreen
import com.yuguang.lumo.ui.theme.LocalSkin
import com.yuguang.lumo.ui.theme.LocalMotionEnabled
import com.yuguang.lumo.ui.theme.LumoMotion
import com.yuguang.lumo.ui.theme.Scene
import com.yuguang.lumo.ui.theme.SceneryCatalog
import com.yuguang.lumo.ui.translate.TranslateScreen
import com.yuguang.lumo.ui.voice.VoiceChatScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Calendar
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 会话列表、翻译、语音、某个会话，以及设置中心（含二级页）。 */
object Routes {
    const val Conversations = "conversations"
    const val Note = "quick-note"
    const val Review = "review"
    const val Translate = "translate"
    const val Voice = "voice"
    const val Chat = "chat/{id}?focus={focus}"

    const val Settings = "settings"
    const val Provider = "settings/provider/{provider}"
    const val VoicePrefs = "settings/voice"
    const val Account = "settings/account"
    const val Appearance = "settings/appearance"
    const val Data = "settings/data"
    const val Memory = "settings/memory"
    const val About = "settings/about"

    /** 多模型擂台：独立入口，不占底部导航。 */
    const val Arena = "arena"

    /** 诸神圆桌：多模型辩论与播客。 */
    const val Council = "council"

    /** 灵枢扩展：MCP 服务与本地知识库。 */
    const val Mcp = "settings/mcp"
    const val Knowledge = "settings/knowledge"

    /** 用量统计：从设置页进入。 */
    const val UsageStats = "settings/stats"

    /** 造物阁与活体画卷（离线微应用）。 */
    const val Workshop = "workshop"
    const val ArtifactLive = "artifact/live"
    const val Artifact = "artifact/{id}"

    /** 思绪画卷（2D 分支树）与记忆星图。 */
    const val MindMap = "mindmap/{id}"
    const val MemoryMap = "memory-map"

    fun chat(id: Long, focusMessageId: Long = 0L) =
        if (focusMessageId > 0L) "chat/$id?focus=$focusMessageId" else "chat/$id"
    fun provider(id: String) = "settings/provider/$id"
    fun artifact(id: Long) = "artifact/$id"
    fun mindMap(id: Long) = "mindmap/$id"
}

/**
 * 外壳需要的两个「外观偏好」：手选场景与每日换景。
 * 只读 UiPreferences 已有的 StateFlow，不复制任何业务状态。
 */
@HiltViewModel
class ShellViewModel @Inject constructor(
    prefs: UiPreferences,
    private val settings: com.yuguang.lumo.domain.SettingsRepository,
    private val chatRepository: com.yuguang.lumo.domain.ChatRepository,
    private val speechGateway: com.yuguang.lumo.data.remote.GatewaySpeechClient,
) : ViewModel() {
    private var launching = false
    fun createNewChat(onCreated: (Long) -> Unit) {
        if (launching) return
        launching = true
        viewModelScope.launch {
            try {
                val (provider, model) = settings.startingModel()
                onCreated(chatRepository.openBlank(provider, model))
            } finally {
                launching = false
            }
        }
    }
    val scene: StateFlow<String?> = prefs.scene
    val dailyScene: StateFlow<Boolean> = prefs.dailyScene
    val gateway = settings.observeGateway()
    val checkingSpeech = speechGateway.checking
    val failedSpeechRevision = speechGateway.failedRevision
    val speechCapabilities = speechGateway.capabilities
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    fun speechCapabilityFor(config: com.yuguang.lumo.domain.model.GatewayConfig) = speechGateway.currentStatus(config)
    fun warmSpeech(config: com.yuguang.lumo.domain.model.GatewayConfig) {
        if (!config.speechReady) return
        viewModelScope.launch { warm(config) }
    }

    private suspend fun warm(config: com.yuguang.lumo.domain.model.GatewayConfig) {
        try {
            speechGateway.recentStatus(config, 30_000_000_000L, backgroundWarm = true)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // No paid fallback. A later foreground action can check again.
        }
    }
    init {
        viewModelScope.launch {
            gateway.collectLatest { config ->
                if (config.speechReady) {
                    warm(config)
                }
            }
        }
    }
}

@Composable
fun AiApp(
    shareViewModel: ShareViewModel = hiltViewModel(),
    shellViewModel: ShellViewModel = hiltViewModel(),
) {
    val nav = rememberNavController()
    var requestedTab by rememberSaveable { mutableStateOf<TranslateTab?>(null) }
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    // 持续消费分享与桌面快捷方式意图（冷启动 + 热启动 onNewIntent 均有效）。
    val pendingShare by shareViewModel.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pendingShare) {
        if (pendingShare == null) return@LaunchedEffect
        shareViewModel.handlePending { target ->
            when (target) {
                is ShareTarget.Translate -> nav.navigate(Routes.Translate)
                ShareTarget.Voice -> nav.openSection(AppSection.VoiceChat)
                is ShareTarget.Chat -> nav.navigate(Routes.chat(target.conversationId))
                ShareTarget.QuickNote -> nav.navigate(Routes.Note) { launchSingleTop = true }
                ShareTarget.Review -> nav.navigate(Routes.Review) { launchSingleTop = true }
                ShareTarget.Live -> {
                    requestedTab = TranslateTab.Live
                    nav.navigate(Routes.Translate) { launchSingleTop = true }
                }
                is ShareTarget.Artifact -> {
                    val current = nav.currentBackStackEntry
                    if (current?.destination?.route != Routes.Artifact ||
                        current.arguments?.getLong("id") != target.artifactId
                    ) nav.navigate(Routes.artifact(target.artifactId))
                }
            }
        }
    }
    val section = when (route) {
        Routes.Translate -> AppSection.Translate
        Routes.Voice -> AppSection.VoiceChat
        else -> AppSection.Chat
    }
    val showBottomBar = route == Routes.Conversations || route == Routes.Translate || route == Routes.Voice

    // 场景优先级：手选 > 首页每日换景 > 按页面。
    val pickedScene by shellViewModel.scene.collectAsStateWithLifecycle()
    val dailyScene by shellViewModel.dailyScene.collectAsStateWithLifecycle()
    val today = remember(dailyScene, route) { localEpochDay() }
    // 皮肤只影响「取哪一组景」：手选的一幅必须属于当前皮肤，否则当作没选。
    val skin = LocalSkin.current
    val scene: Scene = SceneryCatalog.byId(pickedScene, skin)
        ?: if (dailyScene && route == Routes.Conversations) {
            SceneryCatalog.daily(today, skin)
        } else {
            SceneryCatalog.heroFor(route.orEmpty(), skin)
        }

    val gateway by shellViewModel.gateway.collectAsStateWithLifecycle()
    LaunchedEffect(route, gateway) {
        if (route == Routes.Translate || route == Routes.Voice) shellViewModel.warmSpeech(gateway)
    }
    val checkingSpeech by shellViewModel.checkingSpeech.collectAsStateWithLifecycle()
    val failedSpeechRevision by shellViewModel.failedSpeechRevision.collectAsStateWithLifecycle()
    val observedSpeech by shellViewModel.speechCapabilities.collectAsStateWithLifecycle()
    val speechCapabilities = observedSpeech?.takeIf { shellViewModel.speechCapabilityFor(gateway) == it }
    CompositionLocalProvider(
        com.yuguang.lumo.ui.model.LocalGatewayMode provides gateway.enabled,
        com.yuguang.lumo.ui.model.LocalSpeechCheck provides if (gateway.speechReady && speechCapabilities == null)
            com.yuguang.lumo.ui.model.SpeechCheck(checkingSpeech || failedSpeechRevision != gateway.revision) { shellViewModel.warmSpeech(gateway) }
        else null,
        com.yuguang.lumo.ui.model.LocalGatewayRevision provides gateway.revision,
        com.yuguang.lumo.ui.model.LocalManagedSpeech provides (gateway.speechReady && speechCapabilities?.asr == true),
        com.yuguang.lumo.ui.model.LocalManagedAst provides (gateway.speechReady && speechCapabilities?.ast == true),
        com.yuguang.lumo.ui.model.LocalManagedRealtime provides (gateway.speechReady && speechCapabilities?.realtime == true),
    ) {
    BackdropHost(scene = scene) {
        // 换皮肤时盖一层星尘（600ms）：让色板与文字颜色的瞬间跳变看起来像一次施法。
        Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            // 透明容器：整页山水由 BackdropHost 铺在下面，Scaffold 只负责排布与避让。
            containerColor = Color.Transparent,
            // 状态栏交给各页面自己的 GlassTopBar / safeDrawingPadding，这里只留底部导航
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (showBottomBar) {
                    AppBottomBar(
                        selected = section,
                        dark = false,
                        onSelect = { nav.openSection(it) },
                        onNewNote = if (section == AppSection.Chat) {
                            { nav.navigate(Routes.Note) { launchSingleTop = true } }
                        } else null,
                        onNewChat = {
                            shellViewModel.createNewChat { id ->
                                nav.navigate(Routes.chat(id)) { launchSingleTop = true }
                            }
                        },
                    )
                }
            },
        ) { inner ->
            val spec = rememberScaleNavSpec()
            NavHost(
                navController = nav,
                startDestination = Routes.Conversations,
                modifier = Modifier
                    .padding(inner)
                    .consumeWindowInsets(inner),
                enterTransition = { spec.enter },
                exitTransition = { spec.exit },
                popEnterTransition = { spec.popEnter },
                popExitTransition = { spec.popExit },
            ) {
                composable(Routes.Conversations) {
                    ConversationListScreen(
                        onOpenChat = { id -> nav.navigate(Routes.chat(id)) { launchSingleTop = true } },
                        onOpenSavedArtifact = { nav.navigate(Routes.artifact(it)) { launchSingleTop = true } },
                        onAppearance = { nav.navigate(Routes.Appearance) { launchSingleTop = true } },
                        onOpenStats = { nav.navigate(Routes.UsageStats) { launchSingleTop = true } },
                        onOpenNote = { nav.navigate(Routes.Note) { launchSingleTop = true } },
                        onReviewCards = { nav.navigate(Routes.Review) { launchSingleTop = true } },
                        onOpenTab = {
                            requestedTab = it
                            nav.navigate(Routes.Translate) { launchSingleTop = true }
                        },
                        onOpenSearchHit = { conversationId, messageId ->
                            nav.navigate(Routes.chat(conversationId, messageId)) { launchSingleTop = true }
                        },
                        onNavigate = { section -> nav.openSection(section) },
                        onOpenBackup = { nav.navigate(Routes.Data) { launchSingleTop = true } },
                        onOpenAccount = { nav.navigate(Routes.Account) { launchSingleTop = true } },
                        onOpenArena = { nav.navigate(Routes.Arena) { launchSingleTop = true } },
                        onOpenWorkshop = { nav.navigate(Routes.Workshop) { launchSingleTop = true } },
                        onOpenMemoryMap = { nav.navigate(Routes.MemoryMap) { launchSingleTop = true } },
                        onOpenCouncil = { nav.navigate(Routes.Council) { launchSingleTop = true } },
                        onOpenKnowledge = { nav.navigate(Routes.Knowledge) { launchSingleTop = true } },
                        onOpenMcp = { nav.navigate(Routes.Mcp) { launchSingleTop = true } },
                    )
                }
                composable(Routes.Note) { QuickNoteScreen(back = { nav.popBackStack() }) }
                composable(Routes.Review) {
                    StudyScreen(back = { nav.popBackStack() }, translate = {
                        requestedTab = TranslateTab.Text
                        nav.navigate(Routes.Translate) { launchSingleTop = true }
                    })
                }
                composable(Routes.Translate) {
                    TranslateScreen(
                        onNavigate = { section -> nav.openSection(section) },
                        initialTab = requestedTab,
                        onInitialTabConsumed = { requestedTab = null },
                    )
                }
                composable(
                    route = Routes.Chat,
                    arguments = listOf(
                        navArgument("id") { type = NavType.LongType },
                        navArgument("focus") { type = NavType.LongType; defaultValue = 0L },
                    ),
                ) {
                    ChatScreen(
                        onBack = { nav.popBackStack() },
                        onOpenSettings = { nav.navigate(Routes.Settings) },
                        onOpenSection = { section -> nav.openSection(section) },
                        onOpenConversation = { id -> nav.navigate(Routes.chat(id)) },
                        onSeedTranslate = { text ->
                            shareViewModel.seedTranslate(text)
                            nav.navigate(Routes.Translate)
                        },
                        onOpenWorkshop = { nav.navigate(Routes.Workshop) },
                        onOpenArtifactLive = { nav.navigate(Routes.ArtifactLive) },
                        onOpenMindMap = { id -> nav.navigate(Routes.mindMap(id)) },
                        onOpenCouncil = { nav.navigate(Routes.Council) },
                    )
                }
                composable(Routes.Voice) {
                    VoiceChatScreen(
                        onBack = { nav.popBackStack() },
                        onOpenChat = { id -> nav.navigate(Routes.chat(id)) },
                    )
                }
                composable(Routes.Account) {
                    com.yuguang.lumo.ui.settings.AccountScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.Settings) {
                    SettingsHomeScreen(
                        onBack = { nav.popBackStack() },
                        onOpenProvider = { id -> nav.navigate(Routes.provider(id.name)) },
                        onOpenVoicePrefs = { nav.navigate(Routes.VoicePrefs) },
                        onOpenAccount = { nav.navigate(Routes.Account) { launchSingleTop = true } },
                        onOpenAppearance = { nav.navigate(Routes.Appearance) },
                        onOpenData = { nav.navigate(Routes.Data) },
                        onOpenMemory = { nav.navigate(Routes.Memory) },
                        onOpenAbout = { nav.navigate(Routes.About) },
                        onOpenUsageStats = { nav.navigate(Routes.UsageStats) },
                        onOpenMcp = { nav.navigate(Routes.Mcp) },
                        onOpenKnowledge = { nav.navigate(Routes.Knowledge) },
                    )
                }
                composable(Routes.Arena) {
                    ArenaScreen(
                        onBack = { nav.popBackStack() },
                        onOpenCouncil = { nav.navigate(Routes.Council) },
                    )
                }
                composable(Routes.Council) {
                    CouncilScreen(
                        onBack = { nav.popBackStack() },
                        onOpenArtifactLive = { nav.navigate(Routes.ArtifactLive) },
                    )
                }
                composable(Routes.Mcp) {
                    McpScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.Knowledge) {
                    KnowledgeScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.UsageStats) {
                    UsageStatsScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.Workshop) {
                    WorkshopScreen(
                        onBack = { nav.popBackStack() },
                        onOpenArtifact = { id -> nav.navigate(Routes.artifact(id)) },
                        onOpenChat = { id -> nav.navigate(Routes.chat(id)) },
                    )
                }
                composable(Routes.ArtifactLive) {
                    ArtifactStageScreen(
                        onBack = { nav.popBackStack() },
                        onOpenChat = { id -> nav.navigate(Routes.chat(id)) { launchSingleTop = true } },
                    )
                }
                composable(
                    route = Routes.Artifact,
                    arguments = listOf(navArgument("id") { type = NavType.LongType }),
                ) {
                    ArtifactStageScreen(
                        onBack = { nav.popBackStack() },
                        onOpenChat = { id -> nav.navigate(Routes.chat(id)) { launchSingleTop = true } },
                    )
                }
                composable(
                    route = Routes.MindMap,
                    arguments = listOf(navArgument("id") { type = NavType.LongType }),
                ) {
                    MindMapScreen(
                        onBack = { nav.popBackStack() },
                        onOpenArtifactLive = { nav.navigate(Routes.ArtifactLive) },
                    )
                }
                composable(Routes.MemoryMap) {
                    MemoryMapScreen(
                        onBack = { nav.popBackStack() },
                        onOpenChat = { id -> nav.navigate(Routes.chat(id)) },
                        onOpenMindMap = { id -> nav.navigate(Routes.mindMap(id)) },
                        onOpenMemorySettings = { nav.navigate(Routes.Memory) },
                    )
                }
                composable(
                    route = Routes.Provider,
                    arguments = listOf(navArgument("provider") { type = NavType.StringType }),
                ) { entry ->
                    val id = entry.arguments?.getString("provider").orEmpty()
                    ProviderSettingsScreen(
                        providerId = id,
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.VoicePrefs) {
                    VoicePrefsScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.Appearance) {
                    AppearanceScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.Data) {
                    DataSettingsScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.Memory) {
                    MemoryScreen(
                        onBack = { nav.popBackStack() },
                        onOpenMemoryMap = { nav.navigate(Routes.MemoryMap) },
                    )
                }
                composable(Routes.About) {
                    AboutScreen(onBack = { nav.popBackStack() })
                }
            }
        }
            SkinSwitchVeil()
        }
    }
    }
}

/**
 * W2 的转场规格（淡入 + 1/16 宽横移，220/180ms）之外，再叠一层 .985→1 的极轻缩放。
 *
 * 不自己重写时长/缓动：位移与时长仍由 [rememberNavSpec] 决定，
 * 这样「行云流水」关闭时两者同时归零，不会出现缩放在放、页面已经到位的错位。
 */
@Composable
private fun rememberScaleNavSpec(): LumoNavSpec {
    val base = rememberNavSpec()
    val motion = LocalMotionEnabled.current
    return remember(base, motion) {
        val inMillis = LumoMotion.duration(LumoMotion.navEnterMillis, motion)
        val outMillis = LumoMotion.duration(LumoMotion.navExitMillis, motion)
        val enterScale = scaleIn(
            animationSpec = tween(durationMillis = inMillis, easing = LumoMotion.ease),
            initialScale = 0.985f,
        )
        val exitScale = scaleOut(
            animationSpec = tween(durationMillis = outMillis, easing = LumoMotion.ease),
            targetScale = 0.985f,
        )
        LumoNavSpec(
            enter = base.enter + enterScale,
            exit = base.exit + exitScale,
            popEnter = base.popEnter + enterScale,
            popExit = base.popExit + exitScale,
        )
    }
}

/**
 * 本地日序号（与 `LocalDate.toEpochDay()` 同一套编号）。
 *
 * minSdk 24 没有 java.time（见 `data/UsageStats.kt` 里同样的取舍），
 * 所以用 Calendar + 时区偏移折算，跨时区/夏令时都按「本地自然日」翻页。
 */
private fun localEpochDay(): Long {
    val cal = Calendar.getInstance()
    val millis = cal.timeInMillis + cal.timeZone.getOffset(cal.timeInMillis)
    return Math.floorDiv(millis, 86_400_000L)
}

private fun androidx.navigation.NavHostController.openSection(section: AppSection) {
    val route = when (section) {
        AppSection.Chat -> Routes.Conversations
        AppSection.Translate -> Routes.Translate
        AppSection.VoiceChat -> Routes.Voice
        AppSection.Settings -> Routes.Settings
    }
    if (section == AppSection.Settings) {
        navigate(route)
        return
    }
    navigate(route) {
        popUpTo(Routes.Conversations) { inclusive = false }
        launchSingleTop = true
    }
}
