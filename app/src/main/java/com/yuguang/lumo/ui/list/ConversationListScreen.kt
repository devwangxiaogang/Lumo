package com.yuguang.lumo.ui.list

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.yuguang.lumo.R
import com.yuguang.lumo.data.local.SearchHitRow
import com.yuguang.lumo.domain.ConversationShelf
import com.yuguang.lumo.domain.LibraryAction
import com.yuguang.lumo.domain.shelf
import com.yuguang.lumo.domain.model.Conversation
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.ui.backdrop.BackdropHost
import com.yuguang.lumo.ui.components.GlassCard
import com.yuguang.lumo.ui.components.GlassTone
import com.yuguang.lumo.ui.components.InkDivider
import com.yuguang.lumo.ui.components.InkRipple
import com.yuguang.lumo.ui.components.PoemLine
import com.yuguang.lumo.ui.components.PressScale
import com.yuguang.lumo.ui.components.SealedSectionTitle
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.localizedSummary
import com.yuguang.lumo.ui.model.ModelPickerDialog
import com.yuguang.lumo.ui.shell.AppSection
import com.yuguang.lumo.ui.theme.LocalSkin
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LumoIcons
import com.yuguang.lumo.ui.theme.LumoType
import com.yuguang.lumo.ui.theme.Scene
import com.yuguang.lumo.ui.theme.Skin
import com.yuguang.lumo.ui.theme.SceneryCatalog
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 首页题跋用的四句诗：一天换一句，同一个方向上的人读到同一句。 */
private val HOME_POEMS = intArrayOf(
    R.string.home_poem_1,
    R.string.home_poem_2,
    R.string.home_poem_3,
    R.string.home_poem_4,
)

/** 按「第几天」取诗，不用 java.time（minSdk 24 上不必引 desugar）。 */
/** 弧光学院的题词：与山水那四句同架构，一天换一句。 */
private val ARCANE_MOTTOS = intArrayOf(
    R.string.home_motto_arcane_1,
    R.string.home_motto_arcane_2,
    R.string.home_motto_arcane_3,
)

private fun dailyPoemRes(
    epochMillis: Long = System.currentTimeMillis(),
    skin: Skin = Skin.Lumos,
): Int {
    val pool = if (skin == Skin.Arcane) ARCANE_MOTTOS else HOME_POEMS
    val index = ((epochMillis / 86_400_000L) % pool.size).toInt().let { if (it < 0) 0 else it }
    return pool[index]
}

/** 会话缩略图取哪幅景：按 id 定，同一条会话永远是同一幅，不会跳。 */
@Composable
private fun sceneForConversation(id: Long): Scene =
    SceneryCatalog.forConversation(id, LocalSkin.current)

/** 深色主题下换夜景底图：跟 GlassTopBar 用同一个判据，不额外引依赖。 */
@Composable
private fun isNight(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** 对话首页：题跋、艺术卡入口、置顶/今天/更早分组，长按管理会话。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationListScreen(
    onOpenChat: (Long) -> Unit,
    onNavigate: (AppSection) -> Unit,
    onOpenBackup: () -> Unit,
    onOpenAccount: () -> Unit = {},
    onOpenArena: () -> Unit = {},
    onOpenWorkshop: () -> Unit = {},
    onOpenMemoryMap: () -> Unit = {},
    onOpenCouncil: () -> Unit = {},
    onOpenKnowledge: () -> Unit = {},
    onOpenMcp: () -> Unit = {},
    onOpenSearchHit: (Long, Long) -> Unit = { id, _ -> onOpenChat(id) },
    onOpenSavedArtifact: (Long) -> Unit = {},
    onAppearance: () -> Unit = {},
    onOpenStats: () -> Unit = {},
    onOpenNote: () -> Unit = {},
    onReviewCards: () -> Unit = {},
    onOpenTab: (com.yuguang.lumo.ui.translate.TranslateTab) -> Unit = {},
    viewModel: ConversationListViewModel = hiltViewModel(),
) {
    val library by viewModel.library.collectAsStateWithLifecycle()
    val conversations = remember(library) { library.filter { it.shelf == ConversationShelf.INBOX } }
    val densityChoice by viewModel.denseList.collectAsStateWithLifecycle()
    val dense = densityChoice ?: (conversations.size >= 24)
    val catalogs by viewModel.catalogs.collectAsStateWithLifecycle()
    var showCreate by remember { mutableStateOf(false) }
    var showModels by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<Conversation?>(null) }
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }
    var menuFor by remember { mutableStateOf<Long?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var toolsExpanded by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var openedTranslation by remember { mutableStateOf<Long?>(null) }
    val listState = rememberLazyListState()
    val focus = LocalFocusManager.current
    val focusSearch = remember { FocusRequester() }
    val pull = rememberSearchGesture(!searchOpen && viewModel.manager == null) {
        if (!listState.canScrollBackward) searchOpen = true
    }
    fun closeSearch() {
        focus.clearFocus()
        searchOpen = false
        query = ""
        viewModel.searchMessages("")
    }
    BackHandler(enabled = searchOpen && viewModel.manager == null && openedTranslation == null) { closeSearch() }
    LaunchedEffect(searchOpen) {
        if (searchOpen) {
            listState.scrollToItem(0)
            withFrameNanos { }
            runCatching { focusSearch.requestFocus() }
        }
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        withFrameNanos { }
        viewModel.loadCatalogAfterFirstFrame()
    }
    LaunchedEffect(Unit) {
        viewModel.refreshStarting()
        viewModel.searchMessages(if (searchOpen) query else "")
    }

    val skin = LocalSkin.current
    val poemRes = remember(skin) { dailyPoemRes(skin = skin) }

    val label = rememberModelLabel()
    val filtered = remember(conversations, query, label) {
        val needle = query.trim()
        if (needle.isEmpty()) conversations else conversations.filter { conversation ->
            conversation.title.contains(needle, ignoreCase = true) ||
                conversation.preview?.contains(needle, ignoreCase = true) == true ||
                conversation.model.contains(needle, ignoreCase = true) ||
                label(conversation).contains(needle, ignoreCase = true)
        }
    }
    val (pinned, unpinned) = remember(filtered) { filtered.partition { it.pinned } }
    val (today, earlier) = remember(unpinned) {
        val midnight = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        unpinned.partition { it.updatedAt >= midnight }
    }

    val open: (Conversation) -> Unit = { onOpenChat(it.id) }
    val togglePin: (Conversation) -> Unit = {
        viewModel.setPinned(it.id, !it.pinned)
        menuFor = null
    }
    val askRename: (Conversation) -> Unit = {
        renameTarget = it
        menuFor = null
    }
    val askDelete: (Conversation) -> Unit = {
        pendingDelete = it
        menuFor = null
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { padding ->
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .nestedScroll(pull)
                    .fillMaxSize()
                    .padding(padding)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(if (dense) 6.dp else 10.dp),
            ) {
                item(key = "home-header", contentType = "header") {
                    HomeHeader(
                        poemRes = poemRes,
                        searchOpen = searchOpen,
                        onToggleSearch = { if (searchOpen) closeSearch() else searchOpen = true },
                        onOpenSettings = { onNavigate(AppSection.Settings) },
                        onOpenAccount = onOpenAccount,
                        onOpenBackup = onOpenBackup,
                        onOpenWorkshop = onOpenWorkshop,
                        onOpenMemoryMap = onOpenMemoryMap,
                    )
                }

                if (searchOpen) {
                    item(key = "search-field", contentType = "search") {
                        SearchField(
                            query = query,
                            onQuery = {
                                query = it.take(240)
                                viewModel.searchMessages(query)
                            },
                            requester = focusSearch,
                            onManage = { viewModel.manager = LibraryEntry(query = query) },
                            onClose = ::closeSearch,
                        )
                    }
                }

                if (!searchOpen) {
                    item(key = "art-strip", contentType = "quick-actions") {
                        ArtStrip(
                            onNewChat = { showCreate = true },
                            compact = dense,
                            onTranslate = { onNavigate(AppSection.Translate) },
                            onVoice = { onNavigate(AppSection.VoiceChat) },
                            onArena = onOpenArena,
                        )
                    }
                    item(key = "tool-hub", contentType = "hub") {
                        FeatureHub(
                            expanded = toolsExpanded,
                            onToggle = { toolsExpanded = !toolsExpanded },
                            onOpenWorkshop = onOpenWorkshop,
                            onOpenCouncil = onOpenCouncil,
                            onOpenMemoryMap = onOpenMemoryMap,
                            onOpenKnowledge = onOpenKnowledge,
                            onOpenMcp = onOpenMcp,
                            onOpenNote = onOpenNote,
                            onReview = onReviewCards,
                        )
                    }
                }

                if (searchOpen) {
                    item(key = "search-shortcuts", contentType = "search-actions") {
                        ActionShelf(
                            listOf(
                                SpotlightAction(R.string.sp_note, LumoIcons.Mic, "灵感 记事 录音 随手记 语音笔记 capture thought memo", onOpenNote),
                                SpotlightAction(R.string.sp_recall, LumoIcons.TextLines, "记忆 复习 双语 学习 打卡 单词 练习 practice flashcards", onReviewCards),
                                SpotlightAction(R.string.nav_translate, LumoIcons.Translate, "翻译 文字 双语 translate") { onOpenTab(com.yuguang.lumo.ui.translate.TranslateTab.Text) },
                                SpotlightAction(R.string.tab_live, LumoIcons.Realtime, "同传 实时字幕 会议 live meeting") { onOpenTab(com.yuguang.lumo.ui.translate.TranslateTab.Live) },
                                SpotlightAction(R.string.tab_face, LumoIcons.Face, "对面 双面 face") { onOpenTab(com.yuguang.lumo.ui.translate.TranslateTab.Face) },
                                SpotlightAction(R.string.tab_photo, LumoIcons.Camera, "拍照 菜单 图片 camera photo") { onOpenTab(com.yuguang.lumo.ui.translate.TranslateTab.Photo) },
                                SpotlightAction(R.string.nav_voice, LumoIcons.Voice, "通话 实时 麦克风 打电话 voice call") { onNavigate(AppSection.VoiceChat) },
                                SpotlightAction(R.string.workshop_title, LumoIcons.Craft, "作品 工具 画卷 html app artifact", onOpenWorkshop),
                                SpotlightAction(R.string.settings_section_appearance, LumoIcons.Brush, "外观 主题 皮肤 深色 黑暗 壁纸 theme dark appearance", onAppearance),
                                SpotlightAction(R.string.sp_pin, LumoIcons.Archive, "历史 删除 恢复 归档 清理 空白 回收站 置顶 trash restore archive") {
                                    viewModel.manager = LibraryEntry()
                                },
                                SpotlightAction(R.string.member_menu, LumoIcons.Person, "登录 会员 订阅 购买 注册 收费 账户 account plan", onOpenAccount),
                                SpotlightAction(R.string.rag_title, LumoIcons.Knowledge, "资料 文件 知识库 rag knowledge", onOpenKnowledge),
                                SpotlightAction(R.string.memory_map_title, LumoIcons.MindMap, "记忆 星图 memory", onOpenMemoryMap),
                                SpotlightAction(R.string.stats_title, LumoIcons.Chart, "费用 成本 token usage", onOpenStats),
                                SpotlightAction(R.string.arena_title, LumoIcons.Trophy, "模型 对比 arena", onOpenArena),
                                SpotlightAction(R.string.council_title, LumoIcons.Council, "讨论 辩论 圆桌 council", onOpenCouncil),
                                SpotlightAction(R.string.mcp_title, LumoIcons.Mcp, "mcp 工具", onOpenMcp),
                                SpotlightAction(R.string.backup_title, LumoIcons.Archive, "导出 导入 备份 backup export", onOpenBackup),
                                SpotlightAction(R.string.nav_new_chat, LumoIcons.Chat, "提问 聊天 新建 chat") { showCreate = true },
                            ), query,
                        )
                    }
                    if (query.isNotBlank() && viewModel.libraryHits.isNotEmpty()) {
                        item(key = "library-hits", contentType = "group-header") {
                            GroupSeal(stringResource(R.string.sp_hits), "本")
                        }
                        items(viewModel.libraryHits, key = { "source-" + it.area + "-" + it.id },
                            contentType = { "library-hit" }) { hit ->
                            LocalResult(hit) {
                                when (hit.area) {
                                    "translation" -> openedTranslation = hit.id
                                    "artifact" -> onOpenSavedArtifact(hit.id)
                                    "memory" -> onOpenMemoryMap()
                                    "knowledge" -> onOpenKnowledge()
                                }
                            }
                        }
                    }
                }

                if (library.isNotEmpty() && !searchOpen) {
                    item(key = "manage", contentType = "library-actions") {
                        LibraryLauncher(library, query, dense, viewModel::setDenseList) { viewModel.manager = it }
                    }
                }

                // 消息正文检索结果：标题命中的会话照常显示，正文命中的另起一组。
                if (query.isNotBlank()) {
                    val hits = viewModel.hits
                    if (hits.isNotEmpty() || viewModel.searchFailed || viewModel.searching) item(key = "hit-header", contentType = "group-header") {
                        GroupSeal(stringResource(R.string.search_in_messages), "文")
                    }
                    if (viewModel.searching || viewModel.searchFailed) {
                        item(key = "hit-status", contentType = "status") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    stringResource(
                                        when {
                                            viewModel.searching -> R.string.home_searching
                                            viewModel.searchFailed -> R.string.home_search_failed
                                            else -> R.string.search_no_result
                                        },
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f).padding(start = 4.dp, bottom = 4.dp),
                                )
                                if (viewModel.searchFailed) {
                                    TextButton(onClick = { viewModel.searchMessages(query) }) {
                                        Text(stringResource(R.string.retry))
                                    }
                                }
                            }
                        }
                    }
                    items(hits, key = { "hit-${it.messageId}" }, contentType = { "hit" }) { hit ->
                        SearchHitCard(hit = hit, onOpen = { onOpenSearchHit(hit.conversationId, hit.messageId) })
                    }
                }

                if (conversations.isEmpty() && !searchOpen) {
                    item(key = "empty-state", contentType = "empty") {
                        EmptyState(
                            onStartChat = { showCreate = true },
                            onOpenSettings = { onNavigate(AppSection.Settings) },
                        )
                    }
                } else if (query.isNotBlank() && filtered.isEmpty() && viewModel.hits.isEmpty() &&
                    viewModel.libraryHits.isEmpty() && !viewModel.searching && !viewModel.searchFailed) {
                    item(key = "search-empty", contentType = "status") {
                        Text(
                            stringResource(R.string.sp_query_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp),
                        )
                    }
                }

                if (conversations.isNotEmpty()) {
                    fun androidx.compose.foundation.lazy.LazyListScope.group(
                        key: String,
                        label: Int,
                        mark: String,
                        rows: List<Conversation>,
                    ) {
                        if (rows.isEmpty()) return
                        item(key = "hdr-$key", contentType = "group-header") {
                            GroupSeal(stringResource(label), mark)
                        }
                        items(rows, key = { it.id }, contentType = { "conversation" }) { conversation ->
                            ConversationRow(
                                conversation = conversation,
                                menuOpen = menuFor == conversation.id,
                                onOpen = { open(conversation) },
                                onLongPress = { menuFor = conversation.id },
                                onDismissMenu = { menuFor = null },
                                onTogglePin = { togglePin(conversation) },
                                onRename = { askRename(conversation) },
                                onSelect = {
                                    menuFor = null
                                    viewModel.manager = LibraryEntry(query = query, selected = conversation.id)
                                },
                                onArchive = {
                                    menuFor = null
                                    viewModel.organize(LibraryAction.ARCHIVE, listOf(conversation))
                                },
                                onDelete = { askDelete(conversation) },
                                compact = dense,
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                    group("pinned", R.string.conversation_group_pinned, "顶", pinned)
                    group("today", R.string.conversation_group_today, "今", today)
                    group("earlier", R.string.conversation_group_earlier, "旧", earlier)
                }
            }
        }
        if (viewModel.manager == null) {
            LibraryNotice(viewModel)
        }
    }

    openedTranslation?.let { id -> TranslationLookup(id, viewModel) { openedTranslation = null } }
    viewModel.manager?.let { entry ->
        ConversationManager(
            entry, library, viewModel, onOpenChat,
            onClose = { viewModel.manager = null },
        )
    }

    if (showCreate) {
        AlertDialog(
            onDismissRequest = { showCreate = false },
            title = { Text(stringResource(R.string.new_chat)) },
            text = { Text(stringResource(R.string.use_model, viewModel.starting.provider.localizedSummary(viewModel.starting.model))) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCreate = false
                        scope.launch {
                            val id = viewModel.create(viewModel.starting.provider, viewModel.starting.model)
                            onOpenChat(id)
                        }
                    },
                ) { Text(stringResource(R.string.start)) }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            showCreate = false
                            showModels = true
                        },
                    ) { Text(stringResource(R.string.change_model)) }
                    TextButton(onClick = { showCreate = false }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }

    if (showModels) {
        ModelPickerDialog(
            title = stringResource(R.string.choose_model),
            providers = ProviderId.entries,
            selectedProvider = viewModel.starting.provider,
            selectedId = viewModel.starting.model,
            catalogByProvider = catalogs,
            onSelect = { provider, model ->
                showModels = false
                scope.launch {
                    val id = viewModel.create(provider, model)
                    onOpenChat(id)
                }
            },
            onDismiss = { showModels = false },
        )
    }

    pendingDelete?.let { conversation ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.delete_conversation)) },
            text = {
                val title = conversation.title.ifBlank { stringResource(R.string.new_chat) }
                Text(stringResource(R.string.lib_single_trash, title))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.organize(LibraryAction.TRASH, listOf(conversation))
                        pendingDelete = null
                    },
                ) { Text(stringResource(R.string.lib_move_trash)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    renameTarget?.let { conversation ->
        RenameDialog(
            initial = conversation.title,
            onConfirm = { title ->
                viewModel.rename(conversation.id, title)
                renameTarget = null
            },
            onDismiss = { renameTarget = null },
        )
    }
}

/**
 * 页首：左侧「語光」方印 + 每日一句题跋，右侧「我」玻璃圆点。
 *
 * 备份入口从原来的等宽小方块挪到「我」里：首页只留四个真正想做的事，
 * 备份/设置这类低频动作收进一枚圆点，`onOpenBackup` 能力照旧保留。
 */
@Composable
private fun HomeHeader(
    poemRes: Int,
    searchOpen: Boolean,
    onToggleSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAccount: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenWorkshop: () -> Unit,
    onOpenMemoryMap: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val apple = LocalSkin.current == Skin.Apple
    // Apple 皮肤走 iOS Large Title 极简布局；山水/弧光保持两行印+诗。
    Column(modifier = Modifier.fillMaxWidth().padding(top = if (apple) 10.dp else 4.dp)) {
        if (apple) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                            letterSpacing = (-0.6).sp,
                        ),
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = formatDay(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .glass(shape = CircleShape, tone = GlassTone.Paper, level = 1f),
                    contentAlignment = Alignment.Center,
                ) {
                    IconButton(onClick = onOpenWorkshop, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = LumoIcons.Craft,
                            contentDescription = stringResource(R.string.workshop_title),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                SearchGlassButton(onOpen = onToggleSearch, size = 36.dp, active = searchOpen)
                Spacer(Modifier.width(8.dp))
                Box {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .glass(shape = CircleShape, tone = GlassTone.Paper, level = 1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        InkRipple(onClick = { menuOpen = true }, modifier = Modifier.fillMaxSize()) {
                            Text(
                                text = stringResource(R.string.section_profile),
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                ),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.align(Alignment.Center),
                            )
                        }
                    }
                    if (menuOpen) {
                        val density = LocalDensity.current
                        Popup(
                            alignment = Alignment.TopEnd,
                            offset = IntOffset(0, with(density) { 42.dp.roundToPx() }),
                            onDismissRequest = { menuOpen = false },
                            properties = PopupProperties(focusable = true),
                        ) {
                            Column(
                                modifier = Modifier
                                    .width(184.dp)
                                    .glass(shape = RoundedCornerShape(18.dp), tone = GlassTone.Paper, level = 1f)
                                    .padding(vertical = 6.dp),
                            ) {
                                ProfileMenuRow(LumoIcons.Translate, stringResource(R.string.member_menu)) {
                                    menuOpen = false
                                    onOpenAccount()
                                }
                                InkDivider(Modifier.padding(horizontal = 14.dp))
                                ProfileMenuRow(LumoIcons.Craft, stringResource(R.string.workshop_title)) {
                                    menuOpen = false; onOpenWorkshop()
                                }
                                InkDivider(Modifier.padding(horizontal = 14.dp))
                                ProfileMenuRow(LumoIcons.Sparkles, stringResource(R.string.memory_map_title)) {
                                    menuOpen = false; onOpenMemoryMap()
                                }
                                InkDivider(Modifier.padding(horizontal = 14.dp))
                                ProfileMenuRow(LumoIcons.Settings, stringResource(R.string.section_settings)) {
                                    menuOpen = false; onOpenSettings()
                                }
                                InkDivider(Modifier.padding(horizontal = 14.dp))
                                ProfileMenuRow(LumoIcons.Archive, stringResource(R.string.quick_backup)) {
                                    menuOpen = false; onOpenBackup()
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            return@Column
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            WordmarkSeal()
            Spacer(Modifier.width(12.dp))
            PoemLine(
                textRes = poemRes,
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.80f),
                horizontalAlignment = Alignment.Start,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 日期是次级文字，直接落在背景上对比度不够：用主色降 alpha 0.75。
            Text(
                text = formatDay(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .glass(shape = CircleShape, tone = GlassTone.Paper, level = 0.7f),
                contentAlignment = Alignment.Center,
            ) {
                IconButton(onClick = onOpenWorkshop, modifier = Modifier.fillMaxSize()) {
                    Icon(
                        imageVector = LumoIcons.Craft,
                        contentDescription = stringResource(R.string.workshop_title),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            SearchGlassButton(onOpen = onToggleSearch, size = 34.dp, active = searchOpen)
            Spacer(Modifier.width(8.dp))
            Box {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .glass(shape = CircleShape, tone = GlassTone.Paper, level = 0.55f),
                    contentAlignment = Alignment.Center,
                ) {
                    InkRipple(onClick = { menuOpen = true }, modifier = Modifier.fillMaxSize()) {
                        Text(
                            text = stringResource(R.string.section_profile),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
                if (menuOpen) {
                    val density = LocalDensity.current
                    // 默认 DropdownMenu 是白底直角，压在宣纸上很突兀：换成玻璃卡 + 18dp 圆角 + 细线分隔。
                    Popup(
                        alignment = Alignment.TopEnd,
                        offset = IntOffset(0, with(density) { 40.dp.roundToPx() }),
                        onDismissRequest = { menuOpen = false },
                        properties = PopupProperties(focusable = true),
                    ) {
                        Column(
                            modifier = Modifier
                                .width(176.dp)
                                .glass(shape = RoundedCornerShape(18.dp), tone = GlassTone.Paper, level = 1f)
                                .padding(vertical = 6.dp),
                        ) {
                            ProfileMenuRow(LumoIcons.Translate, stringResource(R.string.member_menu)) {
                                menuOpen = false
                                onOpenAccount()
                            }
                            InkDivider(Modifier.padding(horizontal = 14.dp))
                            ProfileMenuRow(
                                icon = LumoIcons.Craft,
                                label = stringResource(R.string.workshop_title),
                            ) {
                                menuOpen = false
                                onOpenWorkshop()
                            }
                            InkDivider(Modifier.padding(horizontal = 14.dp))
                            ProfileMenuRow(
                                icon = LumoIcons.Sparkles,
                                label = stringResource(R.string.memory_map_title),
                            ) {
                                menuOpen = false
                                onOpenMemoryMap()
                            }
                            InkDivider(Modifier.padding(horizontal = 14.dp))
                            ProfileMenuRow(
                                icon = LumoIcons.Settings,
                                label = stringResource(R.string.section_settings),
                            ) {
                                menuOpen = false
                                onOpenSettings()
                            }
                            InkDivider(Modifier.padding(horizontal = 14.dp))
                            ProfileMenuRow(
                                icon = LumoIcons.Archive,
                                label = stringResource(R.string.quick_backup),
                            ) {
                                menuOpen = false
                                onOpenBackup()
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 「我」菜单里的一行：墨线图标 + 标签，点完整行都算。 */
@Composable
private fun ProfileMenuRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** 「語光」二字竖排方印：6dp 圆角、朱砂底、白文。 */
@Composable
private fun WordmarkSeal(modifier: Modifier = Modifier) {
    val palette = LocalLumoPalette.current
    // 弧光院：与桌面图标同构的午夜蓝牌 + 金线边 + 金字；山水仍是朱砂方印。
    val arcane = LocalSkin.current == Skin.Arcane
    val plateColor = if (arcane) Color(0xFF1B2242) else palette.cinnabar
    val inkColor = if (arcane) Color(0xFFF0D793) else palette.sealInk
    Box(
        modifier = modifier
            .width(28.dp)
            .height(46.dp)
            .clip(RoundedCornerShape(if (arcane) 8.dp else 6.dp))
            .background(plateColor)
            .then(
                if (arcane) {
                    Modifier.border(1.dp, Color(0xFFD6AE5C).copy(alpha = 0.85f), RoundedCornerShape(8.dp))
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "語\n光",
            style = LumoType.seal.copy(fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.sp),
            color = inkColor,
            textAlign = TextAlign.Center,
        )
    }
}

/** 收起的搜索：一枚玻璃放大镜，挤进日期那一行，不再独占一条。 */
@Composable
private fun SearchGlassButton(
    onOpen: () -> Unit,
    size: Dp = 40.dp,
    active: Boolean = false,
) {
    val palette = LocalLumoPalette.current
    Box(
        modifier = Modifier
            .size(size)
            .glass(shape = CircleShape, tone = GlassTone.Paper, level = 0.7f),
        contentAlignment = Alignment.Center,
    ) {
        IconButton(onClick = onOpen, modifier = Modifier.fillMaxSize()) {
            Icon(
                imageVector = LumoIcons.Search,
                contentDescription = stringResource(R.string.search_hint),
                tint = if (active) palette.cinnabar else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

/** 展开后的搜索：玻璃胶囊 + 无边框输入，回车语义与原来一致（边输边搜）。 */
@Composable
private fun SearchField(
    query: String,
    requester: FocusRequester,
    onQuery: (String) -> Unit,
    onManage: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(percent = 50)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .glass(shape = shape, tone = GlassTone.Paper, level = 0.9f)
            .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = LumoIcons.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(17.dp),
        )
        Spacer(Modifier.width(8.dp))
        BasicTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.weight(1f).focusRequester(requester),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            decorationBox = { inner ->
                Box {
                    if (query.isEmpty()) {
                        Text(
                            text = stringResource(R.string.sp_search),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    inner()
                }
            },
        )
        if (query.isNotBlank()) {
            TextButton(onClick = onManage) {
                Text(stringResource(R.string.lib_manage_short))
            }
        }
        IconButton(onClick = onClose, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = LumoIcons.Close,
                contentDescription = stringResource(R.string.close),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/** 新功能集中入口。保留现有四个艺术卡和旧入口，工具区可收起且搜索时不抢列表空间。 */
@Composable
private fun FeatureHub(
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpenWorkshop: () -> Unit,
    onOpenCouncil: () -> Unit,
    onOpenMemoryMap: () -> Unit,
    onOpenKnowledge: () -> Unit,
    onOpenMcp: () -> Unit,
    onOpenNote: () -> Unit,
    onReview: () -> Unit,
) {
    val title = stringResource(R.string.home_feature_hub)
    val expandedLabel = stringResource(if (expanded) R.string.home_tools_expanded else R.string.home_tools_collapsed)
    val tools = listOf(
        HomeFeature(LumoIcons.Mic, stringResource(R.string.sp_note), onOpenNote),
        HomeFeature(LumoIcons.TextLines, stringResource(R.string.sp_recall), onReview),
        HomeFeature(LumoIcons.Craft, stringResource(R.string.workshop_title), onOpenWorkshop),
        HomeFeature(LumoIcons.Council, stringResource(R.string.council_title), onOpenCouncil),
        HomeFeature(LumoIcons.Sparkles, stringResource(R.string.memory_map_title), onOpenMemoryMap),
        HomeFeature(LumoIcons.Knowledge, stringResource(R.string.rag_title), onOpenKnowledge),
        HomeFeature(LumoIcons.Mcp, stringResource(R.string.mcp_title), onOpenMcp),
    )
    val shape = RoundedCornerShape(18.dp)
    Column(modifier = Modifier.fillMaxWidth().glass(shape, GlassTone.Paper, level = 0.85f)) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .semantics { stateDescription = expandedLabel }
                .clickable(role = Role.Button, onClick = onToggle)
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(LumoIcons.Sparkles, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                if (!expanded) {
                    Text(stringResource(R.string.home_feature_hub_summary), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Icon(
                if (expanded) LumoIcons.ChevronDown else LumoIcons.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        if (expanded) {
            val fontScale = LocalDensity.current.fontScale
            BoxWithConstraints(modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 10.dp)) {
                val columns = featureHubColumns(maxWidth.value, fontScale)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    tools.chunked(columns).forEach { row ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { feature ->
                                Row(
                                    modifier = Modifier.weight(1f)
                                        .glass(RoundedCornerShape(12.dp), GlassTone.Paper, level = 0.8f)
                                        .clickable(role = Role.Button, onClick = feature.open)
                                        .heightIn(min = 48.dp)
                                        .padding(horizontal = 8.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(feature.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        feature.label, style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

private data class HomeFeature(val icon: ImageVector, val label: String, val open: () -> Unit)

private val ART_CARD_HEIGHT = 120.dp

/**
 * 四张艺术卡：新对话 / 翻译 / 语音 / 擂台。
 *
 * 替代原来五个等宽小方块 —— 方块只说明「有个按钮」，卡片说明「这是一扇门」。
 * 四张按可用宽度等分，一屏放得下：早先做成横滑 + 条尾 peek，第四张（擂台）永远
 * 只露 24dp，看起来像没画完，所以改回整排。
 */
@Composable
private fun ArtStrip(
    onNewChat: () -> Unit,
    compact: Boolean,
    onTranslate: () -> Unit,
    onVoice: () -> Unit,
    onArena: () -> Unit,
) {
    val skin = LocalSkin.current
    if (skin == Skin.Apple) {
        // 移除 BoxWithConstraints 子组合开销，改用等权 Row + SF 风格圆角彩色图标块
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AppleQuickTile(
                compact = compact,
                icon = LumoIcons.Chat,
                label = stringResource(R.string.new_chat),
                tint = Color(0xFF007AFF),
                onClick = onNewChat,
                modifier = Modifier.weight(1f),
            )
            AppleQuickTile(
                compact = compact,
                icon = LumoIcons.Translate,
                label = stringResource(R.string.nav_translate),
                tint = Color(0xFF34C759),
                onClick = onTranslate,
                modifier = Modifier.weight(1f),
            )
            AppleQuickTile(
                compact = compact,
                icon = LumoIcons.Voice,
                label = stringResource(R.string.nav_voice),
                tint = Color(0xFF5856D6),
                onClick = onVoice,
                modifier = Modifier.weight(1f),
            )
            AppleQuickTile(
                compact = compact,
                icon = LumoIcons.Trophy,
                label = stringResource(R.string.arena_entry),
                tint = Color(0xFFFF9500),
                onClick = onArena,
                modifier = Modifier.weight(1f),
            )
        }
        return
    }
    // 弧光皮肤换一组底图，山水皮肤维持原来的三幅 + 擂台。
    val stripScenes = SceneryCatalog.primary(skin)
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val gap = 10.dp
        // 392dp 屏：可用 360dp → 每张 82.5dp，字号 12sp 的标签仍放得下。
        val cardWidth = (maxWidth - gap * 3) / 4f
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            ArtCard(
                icon = LumoIcons.Chat,
                label = stringResource(R.string.new_chat),
                scene = stripScenes[0],
                primary = true,
                width = cardWidth,
                onClick = onNewChat,
            )
            ArtCard(
                icon = LumoIcons.Translate,
                label = stringResource(R.string.nav_translate),
                scene = stripScenes[1],
                width = cardWidth,
                onClick = onTranslate,
            )
            ArtCard(
                icon = LumoIcons.Voice,
                label = stringResource(R.string.nav_voice),
                scene = stripScenes[2],
                width = cardWidth,
                onClick = onVoice,
            )
            ArtCard(
                icon = LumoIcons.Trophy,
                label = stringResource(R.string.arena_entry),
                scene = stripScenes[3],
                width = cardWidth,
                onClick = onArena,
            )
        }
    }
}

@Composable
private fun AppleQuickTile(
    compact: Boolean,
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PressScale(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = if (compact) 62.dp else 92.dp)
                .glass(shape = RoundedCornerShape(20.dp), tone = GlassTone.Paper, level = 1f)
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = if (compact) 7.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 12.dp, Alignment.CenterVertically),
            horizontalAlignment = if (compact) Alignment.CenterHorizontally else Alignment.Start,
        ) {
            Box(
                modifier = Modifier
                    .size(if (compact) 27.dp else 34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(19.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ArtCard(
    icon: ImageVector,
    label: String,
    scene: Scene,
    onClick: () -> Unit,
    primary: Boolean = false,
    width: Dp = 96.dp,
) {
    val palette = LocalLumoPalette.current
    val night = isNight()
    val shape = RoundedCornerShape(20.dp)
    val iconTint = if (primary) palette.cinnabar else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.82f)

    PressScale {
        InkRipple(
            onClick = onClick,
            modifier = Modifier
                .size(width = width, height = ART_CARD_HEIGHT)
                .clip(shape),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                AsyncImage(
                    model = if (night) scene.nightRes else scene.dayRes,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = 0.44f },
                    contentScale = ContentScale.Crop,
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    palette.paper.copy(alpha = 0.10f),
                                    palette.paper.copy(alpha = 0.34f),
                                    palette.paper.copy(alpha = 0.90f),
                                ),
                            ),
                        ),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .border(
                            width = 1.dp,
                            color = if (primary) {
                                palette.cinnabar.copy(alpha = 0.45f)
                            } else {
                                palette.glassBorder.copy(alpha = 0.55f)
                            },
                            shape = shape,
                        ),
                )
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = label,
                        style = LumoType.seal.copy(fontSize = 12.sp, letterSpacing = 1.sp),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** 一条正文命中：会话名 + 高亮片段，点击进入该会话。 */
@Composable
private fun SearchHitCard(hit: SearchHitRow, onOpen: () -> Unit) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        tone = GlassTone.Paper,
        level = 0.85f,
        onClick = onOpen,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(
            hit.title.ifBlank { stringResource(R.string.new_chat) },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            hit.snippet.lines().joinToString(" ").trim(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}

/** 分组标题：一枚小印 + 一道渐隐细线。 */
@Composable
private fun GroupSeal(title: String, seal: String) {
    Column(modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)) {
        SealedSectionTitle(text = title, sealText = seal)
        Spacer(Modifier.height(6.dp))
        InkDivider()
    }
}

/**
 * 会话行：玻璃卡 + 40dp 场景缩略 + 衬线标题 + 一行预览 + 时间。
 *
 * 置顶不再用实心星，改成标题前一枚朱砂小点 —— 星是「收藏」，点是「钉住」。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(
    conversation: Conversation,
    menuOpen: Boolean,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onDismissMenu: () -> Unit,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    compact: Boolean,
    onSelect: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalLumoPalette.current
    val pinnedLabel = stringResource(R.string.conversation_group_pinned)
    val shape = RoundedCornerShape(20.dp)

    // 行内不再用逐条淡入：LazyColumn 每滚出一条新行都要重放 0–400ms 延迟 + 220ms 淡入，
    // 看起来就像「滑一下有几条不见了」。改用列表自己的 animateItem（插入/排序动画），
    // 滚动时内容始终是终态。
    Box(modifier = modifier) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .glass(shape = shape, tone = GlassTone.Paper, level = 0.85f)
                    .combinedClickable(onClick = onOpen, onLongClick = onLongPress)
                    .padding(horizontal = 12.dp, vertical = if (compact) 9.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val apple = LocalSkin.current == Skin.Apple
                if (compact) {
                    if (conversation.pinned) {
                        Icon(LumoIcons.Pin, pinnedLabel, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.primary)
                    } else {
                        Icon(if (conversation.hasAttachments) LumoIcons.Picture else LumoIcons.Chat,
                            contentDescription = null, modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else if (apple) {
                    val accent = if (conversation.pinned) Color(0xFFFF9500) else MaterialTheme.colorScheme.primary
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(accent.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (conversation.pinned) LumoIcons.Pin else LumoIcons.Chat,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                } else {
                    SceneThumb(scene = sceneForConversation(conversation.id))
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (conversation.pinned && !apple && !compact) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(palette.cinnabar)
                                    .semantics { contentDescription = pinnedLabel },
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            text = conversation.title.ifBlank { stringResource(R.string.new_chat) },
                            style = if (apple) {
                                MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = FontFamily.SansSerif,
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                )
                            } else {
                                MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif)
                            },
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = formatTime(conversation.updatedAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val preview = remember(conversation.preview) { conversation.preview?.let(::plainPreview).orEmpty() }
                    if (preview.isNotEmpty()) {
                        Text(
                            text = preview,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                    if (!compact) Text(
                        text = conversation.provider.localizedSummary(conversation.model),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.cinnabar.copy(alpha = 0.10f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = onDismissMenu) {
            DropdownMenuItem(
                text = {
                    Text(stringResource(if (conversation.pinned) R.string.unpin else R.string.pin))
                },
                onClick = onTogglePin,
            )
            DropdownMenuItem(text = { Text(stringResource(R.string.lib_batch)) }, onClick = onSelect)
            DropdownMenuItem(text = { Text(stringResource(R.string.lib_archive)) }, onClick = onArchive)
            DropdownMenuItem(text = { Text(stringResource(R.string.rename)) }, onClick = onRename)
            DropdownMenuItem(
                text = { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                onClick = onDelete,
            )
        }
    }
}

/** 会话缩略图：一小幅山水，圆角 12dp，压一点点纸色让它退到字后面。 */
@Composable
private fun SceneThumb(scene: Scene, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    val palette = LocalLumoPalette.current
    val night = isNight()
    val shape = RoundedCornerShape(12.dp)
    Box(modifier = modifier.size(size).clip(shape)) {
        AsyncImage(
            model = if (night) scene.nightRes else scene.dayRes,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
        Box(modifier = Modifier.fillMaxSize().background(palette.paper.copy(alpha = 0.22f)))
        Box(modifier = Modifier.fillMaxSize().border(1.dp, palette.glassBorder.copy(alpha = 0.55f), shape))
    }
}

@Composable
private fun EmptyState(onStartChat: () -> Unit, onOpenSettings: () -> Unit) {
    com.yuguang.lumo.ui.components.EmptyState(
        icon = LumoIcons.Chat,
        title = stringResource(R.string.empty_title),
        body = stringResource(R.string.empty_body),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            SealButton(text = stringResource(R.string.onboarding_enter), onClick = onStartChat)
            TextButton(onClick = onOpenSettings) {
                Text(
                    text = stringResource(R.string.keys_in_settings),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                )
            }
        }
    }
}

/** 朱砂印章按钮：用作「启程」这类一次性大动作。 */
@Composable
private fun SealButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalLumoPalette.current
    val shape = RoundedCornerShape(10.dp)
    PressScale(modifier = modifier) {
        InkRipple(
            onClick = onClick,
            modifier = Modifier
                .clip(shape)
                .background(palette.cinnabar),
        ) {
            Text(
                text = text,
                style = LumoType.seal.copy(fontSize = 13.sp, letterSpacing = 3.sp),
                color = palette.sealInk,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 11.dp),
            )
        }
    }
}

@Composable
private fun RenameDialog(
    initial: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (text.isNotBlank()) onConfirm(text) },
                enabled = text.isNotBlank(),
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private fun isToday(epoch: Long): Boolean {
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = epoch }
    return now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
        now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
}

/** 页首日期：不用 java.time（minSdk 24），SimpleDateFormat 足够。 */
private fun formatDay(epoch: Long = System.currentTimeMillis()): String =
    SimpleDateFormat("M 月 d 日 · EEEE", Locale.CHINA).format(Date(epoch))

@Composable
internal fun formatTime(epoch: Long): String {
    // 同上：从 Compose 的 Configuration 取 locale，系统语言切换后能跟着刷新。
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val pattern = if (isToday(epoch)) "HH:mm" else "MM-dd"
    return remember(epoch, pattern, locale) { SimpleDateFormat(pattern, locale).format(Date(epoch)) }
}

/**
 * 预览行的展示层清洗：会话首条常是模型原文（「### 要点清单」「> 引用」「- 列表」），
 * 直接摊在会话卡上很像漏渲染。这里逐层剥掉行首记号与行内 `**`/`__`/反引号，
 * 只影响列表展示，不动数据库里的正文。
 */
internal fun plainPreview(raw: String): String {
    // 跳过空行与代码围栏行（``` 或 ```kotlin）：围栏本身没有信息，预览要落在正文上。
    var line = raw.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() && !it.startsWith("```") }
        .orEmpty()
    // 行首记号可能叠着（"> - 引用里的列表项"），剥到剥不动为止。
    while (true) {
        val stripped = line
            .removePrefix("```")
            .trimStart('#', '>', '-', '*', '+', '·', ' ', '\t')
        if (stripped == line) break
        line = stripped
    }
    // 有序列表：「1. 正文」→「正文」
    val digits = line.takeWhile { it.isDigit() }
    if (digits.isNotEmpty()) {
        val marker = line.getOrNull(digits.length)
        if (marker == '.' || marker == '、' || marker == ')') {
            line = line.substring(digits.length + 1)
        }
    }
    // 行内强调、行内代码，以及正文中间冒出来的小标题井号。
    return line
        .replace("**", "")
        .replace("__", "")
        .replace("`", "")
        .replace("####", " · ")
        .replace("###", " · ")
        .replace("##", " · ")
        .replace("  ", " ")
        .trim()
        .trim(' ', '·')
}
