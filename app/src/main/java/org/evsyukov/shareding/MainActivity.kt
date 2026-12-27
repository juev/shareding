package org.evsyukov.shareding

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.icu.text.RelativeDateTimeFormatter
import android.os.Bundle
import android.text.format.DateUtils
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkInfo
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.evsyukov.shareding.data.Bookmark
import org.evsyukov.shareding.data.Settings
import org.evsyukov.shareding.network.TagNames
import org.evsyukov.shareding.network.BookmarkTitles
import org.evsyukov.shareding.network.Urls
import org.evsyukov.shareding.sync.SyncProblem

class MainActivity : ComponentActivity() {
    private val container get() = (application as ShareDingApplication).container
    private var stopWatchingNetworks: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AppContent(this) { ShareDingScreen(container) }
        }
    }

    override fun onStart() {
        super.onStart()
        stopWatchingNetworks = container.networkTracker.subscribe {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    container.recoverQueuedSync()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    Log.e("ShareDing", "Could not schedule sync for new network", error)
                }
            }
        }
    }

    override fun onStop() {
        stopWatchingNetworks?.invoke()
        stopWatchingNetworks = null
        super.onStop()
    }

}

/** Applies the app theme and matching system bar icon colors. */
@Composable
private fun AppContent(activity: ComponentActivity, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    SideEffect {
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    ShareDingTheme(content = content)
}

/** Fills the width up to a readable limit, so content does not stretch across tablets. */
private fun Modifier.contentWidth(): Modifier = widthIn(max = 640.dp).fillMaxWidth()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareDingScreen(container: AppContainer) {
    // Null until Room answers, so the clipboard offer cannot mistake a loading queue for an empty one.
    val queue by container.db.bookmarks().observeAll()
        .collectAsState<List<Bookmark>, List<Bookmark>?>(initial = null)
    val bookmarks = queue.orEmpty()
    val settings by container.settings.state.collectAsState()
    val workInfos by container.scheduler.workInfos.collectAsState(initial = emptyList())
    val syncRunning = workInfos.any { it.state == WorkInfo.State.RUNNING }
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    var showAdd by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Bookmark?>(null) }
    var serverTags by remember { mutableStateOf<List<String>>(emptyList()) }
    var tagLoadError by remember { mutableStateOf(false) }
    var tagRefresh by remember { mutableIntStateOf(0) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val context = LocalContext.current
    var scheduling by remember { mutableStateOf(false) }
    val runQueueAction: (suspend () -> Unit) -> Unit = { action ->
        scope.launch {
            scheduling = true
            try {
                action()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Toast.makeText(context, error.message ?: "Cannot update queue", Toast.LENGTH_LONG).show()
            } finally {
                scheduling = false
            }
        }
    }

    // Ask once, on first launch: a sync error in the background cannot show the dialog itself.
    var askingPermission by remember { mutableStateOf(container.notifier.shouldRequestPermission()) }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()) { askingPermission = false }
    LaunchedEffect(Unit) {
        if (askingPermission) {
            container.notifier.markPermissionRequested()
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Offer a copied link once per visit to Queue. Android 10+ hides the clipboard from an app
    // without input focus, so the read waits for window focus rather than for onStart.
    var offeredUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var clipboardChecked by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { clipboardChecked = false }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused, clipboardChecked, askingPermission, selectedTab, showAdd, queue != null) {
        val queued = queue
        if (!windowFocused || clipboardChecked || askingPermission || selectedTab != 0 || showAdd ||
            queued == null) return@LaunchedEffect
        clipboardChecked = true
        val url = clipboardUrl(context) ?: return@LaunchedEffect
        if (container.clipboardOffers.isNew(url) && queued.none { it.url == url }) offeredUrl = url
    }

    LaunchedEffect(settings.serverUrl, settings.hasToken, selectedTab, showAdd, tagRefresh) {
        serverTags = emptyList()
        tagLoadError = false
        if ((!showAdd && selectedTab != 1) || !settings.configured) {
            return@LaunchedEffect
        }
        try {
            val token = withContext(Dispatchers.IO) { container.settings.token().orEmpty() }
            serverTags = container.networkSelector.listTags(settings.serverUrl, token)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            tagLoadError = true
        }
    }

    if (showAdd) {
        AddBookmarkScreen(container, serverTags, tagLoadError,
            canRefreshTags = settings.configured,
            onRefreshTags = { tagRefresh++ }, onDismiss = { showAdd = false })
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(if (selectedTab == 0) "Queue" else "Settings") }, actions = {
                if (selectedTab == 0) IconButton(onClick = {
                    runQueueAction { container.resumeSync() }
                }, enabled = !scheduling) {
                    Icon(Icons.Default.Refresh, contentDescription = "Sync now")
                }
            })
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = selectedTab == 0, onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.AutoMirrored.Filled.List, null) }, label = { Text("Queue") })
                NavigationBarItem(selected = selectedTab == 1, onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Settings, null) }, label = { Text("Settings") })
            }
        },
        floatingActionButton = {
            if (selectedTab == 0) FloatingActionButton(onClick = { showAdd = true }) {
                Icon(Icons.Default.Add, contentDescription = "Add bookmark")
            }
        },
    ) { padding ->
        if (selectedTab == 0) Column(Modifier.fillMaxSize().padding(padding)) {
            QueueSyncStatus(settings, syncRunning, workInfos.any { !it.state.isFinished }, bookmarks.size)
            QueueScreen(bookmarks, PaddingValues(0.dp), syncRunning,
            onAdd = { showAdd = true },
            onRetry = { bookmark ->
                runQueueAction {
                    withContext(Dispatchers.IO) { container.db.bookmarks().markPending(bookmark.id) }
                    container.resumeSync()
                }
            },
            onDelete = { deleteTarget = it })
        }
        else SettingsScreen(settings, padding, serverTags, tagLoadError,
            onSave = { server, token, tags, unread, archived ->
                if (server.isNotBlank()) Urls.server(server)
                // Default tags now reach linkding without passing through the Add Bookmark check.
                TagNames.requireValid(tags)
                withContext(Dispatchers.IO) {
                    container.settings.save(server.trim(), token, tags.trim(), unread, archived)
                }
                // The worker reports again if the saved connection still does not work.
                container.notifier.resolved()
                container.updateRecovery()
                container.scheduler.restartSync()
            },
            onTest = { server, token ->
                val actualToken = token.ifBlank { container.settings.token().orEmpty() }
                container.networkSelector.checkAndSelect(server, actualToken)
            },
            onRefreshTags = { tagRefresh++ })
    }
    deleteTarget?.let { target ->
        AlertDialog(onDismissRequest = { deleteTarget = null }, title = { Text("Delete bookmark?") },
            text = { Text(target.url) }, confirmButton = {
                TextButton(onClick = {
                    runQueueAction { container.deleteQueuedBookmark(target.id) }
                    deleteTarget = null
                }) { Text("Delete") }
            }, dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } })
    }
    offeredUrl?.let { url ->
        val dismiss = {
            container.clipboardOffers.handled(url)
            offeredUrl = null
        }
        AlertDialog(onDismissRequest = dismiss, title = { Text("Send copied link?") },
            text = { Text(url) }, confirmButton = {
                TextButton(onClick = {
                    dismiss()
                    scope.launch {
                        val message = try {
                            container.queueLink(Bookmark(url = url))
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (error: Exception) {
                            "Cannot save: ${error.message ?: "unknown error"}"
                        }
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Send") }
            }, dismissButton = { TextButton(onClick = dismiss) { Text("Not now") } })
    }
}

@Composable
private fun QueueSyncStatus(settings: Settings, syncRunning: Boolean, syncScheduled: Boolean, queueCount: Int) {
    val blocked = SyncProblem.blocking(settings)
    val status = when {
        syncRunning -> "Syncing…"
        blocked == SyncProblem.NOT_CONFIGURED && queueCount > 0 -> "Set up linkding in Settings to sync"
        blocked != null && blocked != SyncProblem.NOT_CONFIGURED -> "Sync stopped · ${blocked.title}"
        queueCount > 0 && syncScheduled -> "Waiting for network or retry"
        else -> "Ready to sync"
    }
    Surface(tonalElevation = 1.dp) { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(Modifier.contentWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(status, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            val lastAttempt = if (settings.lastSyncAttempt == 0L) "Last sync: Never" else {
                val result = if (settings.lastError.isBlank()) "Successful" else "Failed"
                "Last sync: $result · ${DateFormat.getDateTimeInstance().format(Date(settings.lastSyncAttempt))}"
            }
            Text(lastAttempt, style = MaterialTheme.typography.bodySmall,
                color = if (settings.lastError.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.error)
        }
    } }
}

@Composable
private fun QueueScreen(bookmarks: List<Bookmark>, padding: PaddingValues, syncRunning: Boolean,
                        onAdd: () -> Unit, onRetry: (Bookmark) -> Unit, onDelete: (Bookmark) -> Unit) {
    if (bookmarks.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(padding).padding(24.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.BookmarkBorder, contentDescription = null,
                modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            Text("Queue is empty", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text("Share a link from another app or add one here.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            Button(onClick = onAdd) { Text("Add bookmark") }
        }
        return
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val relativeDays = remember { RelativeDateTimeFormatter.getInstance() }
    val calendarDate = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { now = System.currentTimeMillis() }
    LaunchedEffect(Unit) {
        while (true) {
            delay(DateUtils.MINUTE_IN_MILLIS)
            now = System.currentTimeMillis()
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        items(bookmarks, key = { it.id }) { bookmark ->
            var expanded by rememberSaveable(bookmark.id) { mutableStateOf(false) }
            Card(onClick = { expanded = !expanded }, shape = RoundedCornerShape(16.dp),
                modifier = Modifier.contentWidth().animateContentSize().semantics {
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            val details: @Composable () -> Unit = {
                                Text(bookmark.title.ifBlank { "Untitled bookmark" },
                                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                                Spacer(Modifier.height(4.dp))
                                Text(bookmark.url, maxLines = if (expanded) Int.MAX_VALUE else 1,
                                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (expanded) SelectionContainer { Column { details() } } else details()
                            Spacer(Modifier.height(4.dp))
                            val elapsed = now - bookmark.createdAt
                            val age = when {
                                elapsed in -DateUtils.MINUTE_IN_MILLIS until DateUtils.MINUTE_IN_MILLIS -> "Just now"
                                elapsed >= 14 * DateUtils.DAY_IN_MILLIS ->
                                    calendarDate.format(Date(bookmark.createdAt))
                                elapsed >= DateUtils.DAY_IN_MILLIS -> relativeDays.formatNumeric(
                                    -(elapsed / DateUtils.DAY_IN_MILLIS).toDouble(),
                                    RelativeDateTimeFormatter.RelativeDateTimeUnit.DAY)
                                else -> DateUtils.getRelativeTimeSpanString(
                                    bookmark.createdAt, now, DateUtils.MINUTE_IN_MILLIS)
                            }
                            Text(age.toString(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { expanded = !expanded }) {
                            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = "${if (expanded) "Hide" else "Show"} details for ${bookmark.url}")
                        }
                        IconButton(onClick = { onDelete(bookmark) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete ${bookmark.url}")
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    val failed = bookmark.status == "failed"
                    // Room can retain "syncing" while WorkManager waits to retry an interrupted run.
                    val sending = bookmark.status == "syncing" && syncRunning
                    val statusText = when {
                        failed -> "Failed"
                        sending -> "Sending"
                        else -> "Waiting to sync"
                    }
                    val statusBackground = when {
                        failed -> MaterialTheme.colorScheme.errorContainer
                        sending -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                    val statusForeground = when {
                        failed -> MaterialTheme.colorScheme.onErrorContainer
                        sending -> MaterialTheme.colorScheme.onPrimaryContainer
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(shape = RoundedCornerShape(50), color = statusBackground) {
                            Text(statusText, color = statusForeground,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                        }
                        if (failed) {
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { onRetry(bookmark) }) { Text("Retry") }
                        }
                    }
                    if (failed) {
                        bookmark.lastError?.let {
                            if (expanded) {
                                Spacer(Modifier.height(8.dp))
                                Surface(color = MaterialTheme.colorScheme.errorContainer,
                                    shape = RoundedCornerShape(8.dp)) {
                                    SelectionContainer {
                                        Text(it, color = MaterialTheme.colorScheme.onErrorContainer,
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.fillMaxWidth().padding(12.dp))
                                    }
                                }
                            } else Text(it, color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                        }
                        if (bookmark.attempts > 0) Text("Tried ${bookmark.attempts} times",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

/** Reads the clipboard only when called; returns its first HTTP(S) link. */
private fun clipboardUrl(context: Context): String? {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return null
    // The description is readable without Android 12's clipboard-access notice; a non-text clip holds no link.
    if (clipboard.primaryClipDescription?.hasMimeType("text/*") != true) return null
    val clip = clipboard.primaryClip ?: return null
    return (0 until clip.itemCount).firstNotNullOfOrNull { index ->
        Urls.sharedText(clip.getItemAt(index).coerceToText(context).toString())
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddBookmarkScreen(container: AppContainer, availableTags: List<String>,
                              tagLoadError: Boolean, canRefreshTags: Boolean,
                              onRefreshTags: () -> Unit,
                              onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var url by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var tags by rememberSaveable { mutableStateOf("") }
    var metadataStatus by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val requestDismiss: () -> Unit = {
        val changed = url.isNotEmpty() || title.isNotEmpty() || description.isNotEmpty() ||
            tags.isNotEmpty()
        if (!saving) {
            if (changed) confirmDiscard = true else onDismiss()
        }
    }
    BackHandler { requestDismiss() }
    if (confirmDiscard) AlertDialog(onDismissRequest = { confirmDiscard = false },
        title = { Text("Discard bookmark?") }, text = { Text("The link will not be added to the queue.") },
        confirmButton = {
            TextButton(onClick = { confirmDiscard = false; onDismiss() }) { Text("Discard") }
        }, dismissButton = {
            TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") }
        })
    val save: () -> Unit = {
        scope.launch {
            if (saving) return@launch
            saving = true
            try {
                val validUrl = Urls.bookmark(url)
                val ownTags = TagNames.parse(tags).joinToString(", ")
                TagNames.requireValid(ownTags)
                val id = withContext(Dispatchers.IO) {
                    container.db.bookmarks().insert(Bookmark(url = validUrl,
                        title = BookmarkTitles.normalize(title), sendTitle = title.isNotBlank(),
                        description = description.trim(), tags = ownTags,
                        metadataFetched = title.isNotBlank()))
                }
                val blocked = if (id != -1L) container.linkSaved() else null
                withContext(Dispatchers.Main.immediate) {
                    Toast.makeText(context, SyncProblem.savedMessage(id != -1L, blocked),
                        Toast.LENGTH_SHORT).show()
                    onDismiss()
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                withContext(Dispatchers.Main.immediate) {
                    Toast.makeText(context, error.message ?: "Cannot save bookmark", Toast.LENGTH_LONG).show()
                }
            } finally {
                saving = false
            }
        }
    }
    Scaffold(
        topBar = { TopAppBar(title = { Text("Add Bookmark") }, navigationIcon = {
            IconButton(onClick = requestDismiss, enabled = !saving) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to queue")
            }
        }) },
        bottomBar = {
            // Scaffold leaves bottomBar insets to the bar itself; without the navigation bar
            // padding the button sits under the three-button bar on Android 15+.
            Box(Modifier.fillMaxWidth().navigationBarsPadding().imePadding(),
                contentAlignment = Alignment.Center) {
                Button(onClick = save, enabled = !saving && !busy,
                    modifier = Modifier.contentWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("Save bookmark")
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.contentWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Save a link now; ShareDing will send it when linkding is available.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(url, { url = it; metadataStatus = null }, modifier = Modifier.fillMaxWidth(),
                label = { Text("URL") }, singleLine = true,
                trailingIcon = {
                    IconButton(onClick = {
                        val pasted = clipboardUrl(context)
                        if (pasted == null) {
                            Toast.makeText(context, "No link in clipboard", Toast.LENGTH_SHORT).show()
                        } else {
                            url = pasted
                            metadataStatus = null
                        }
                    }) { Icon(Icons.Default.ContentPaste, contentDescription = "Paste link") }
                })
            OutlinedTextField(title, { title = BookmarkTitles.limit(it.replace(Regex("[\r\n]+"), " ")) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Title") }, singleLine = true,
                supportingText = { Text("Optional · up to 512 characters. Leave empty for linkding to fetch it.") })
            OutlinedTextField(description, { description = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Description") })
            TagInput(tags, { tags = it }, "Tags", availableTags,
                "Comma-separated: reading, work notes. Defaults are added automatically.",
                tagLoadError, canRefresh = canRefreshTags, onRefreshTags = onRefreshTags)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = {
                    scope.launch {
                        busy = true
                        metadataStatus = null
                        val requestedUrl = url
                        try {
                            val found = container.networkSelector.fetchPageMetadata(requestedUrl)
                            if (url != requestedUrl) metadataStatus = "URL changed; fetch details again"
                            else if (found == null) metadataStatus = "No page details found"
                            else {
                                val filled = found.fillEmpty(title, description)
                                title = filled.title
                                description = filled.description
                                metadataStatus = if (found.title.isBlank() && found.description.isBlank())
                                    "No page details found" else "Page details loaded"
                            }
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (error: Exception) {
                            metadataStatus = "Could not fetch page details: ${error.message ?: "Unknown error"}"
                        } finally {
                            busy = false
                        }
                    }
                }, enabled = !busy) { Text("Fetch page details") }
                if (busy) CircularProgressIndicator(Modifier.size(20.dp).padding(start = 8.dp))
            }
            metadataStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        }
    }
}

@Composable
internal fun TagInput(value: String, onValueChange: (String) -> Unit, label: String,
                     availableTags: List<String>, hint: String, tagLoadError: Boolean,
                     canRefresh: Boolean, onRefreshTags: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(value, onValueChange, modifier = Modifier.fillMaxWidth(),
            label = { Text(label) }, placeholder = { Text("reading, work notes") },
            singleLine = true, supportingText = { Text(hint) })
        val suggestions = TagNames.suggestions(value, availableTags)
        if (suggestions.isNotEmpty()) {
            val bringSuggestionsIntoView = remember { BringIntoViewRequester() }
            LaunchedEffect(suggestions) { bringSuggestionsIntoView.bringIntoView() }
            Text("Existing tags", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth().bringIntoViewRequester(bringSuggestionsIntoView)
                .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                suggestions.forEach { name ->
                    SuggestionChip(onClick = { onValueChange(TagNames.complete(value, name)) },
                        label = { Text(name) })
                }
            }
        }
        if (canRefresh && tagLoadError) {
            Text("Tag suggestions unavailable. You can still type tags.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (canRefresh) {
            TextButton(onClick = onRefreshTags) { Text("Refresh tags") }
        }
    }
}

private const val CONNECTION_OK = "Connection successful"

@Composable
private fun SettingsScreen(settings: Settings, padding: PaddingValues,
                           availableTags: List<String>, tagLoadError: Boolean,
                           onSave: suspend (String, String?, String, Boolean, Boolean) -> Unit,
                           onTest: suspend (String, String) -> Unit,
                           onRefreshTags: () -> Unit) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val uriHandler = LocalUriHandler.current
    val version = remember(context) { appVersion(context) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var server by rememberSaveable(settings.serverUrl) { mutableStateOf(settings.serverUrl) }
    var token by rememberSaveable { mutableStateOf("") }
    var tags by rememberSaveable(settings.defaultTags) { mutableStateOf(settings.defaultTags) }
    var unread by rememberSaveable(settings.unread) { mutableStateOf(settings.unread) }
    var archived by rememberSaveable(settings.archived) { mutableStateOf(settings.archived) }
    var testStatus by rememberSaveable { mutableStateOf<String?>(null) }
    var testFailed by rememberSaveable { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testVersion by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var saveStatus by rememberSaveable { mutableStateOf<String?>(null) }
    var saveFailed by rememberSaveable { mutableStateOf(false) }
    val savedConnectionIsCurrent = server.trim() == settings.serverUrl && token.isBlank()
    Column(Modifier.fillMaxSize().padding(padding)) {
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        item {
            SettingsGroup("Linkding") {
                OutlinedTextField(server, {
                    server = it
                    saveStatus = null
                    testVersion++
                    testStatus = null
                    testing = false
                }, modifier = Modifier.fillMaxWidth(), label = { Text("Server URL") },
                    placeholder = { Text("https://linkding.example") }, singleLine = true)
                if (server.trim().startsWith("http://", ignoreCase = true)) {
                    Text("Linkding requires HTTPS. Update this URL to sync queued bookmarks.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(token, {
                    token = it
                    saveStatus = null
                    testVersion++
                    testStatus = null
                    testing = false
                }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (settings.hasToken) "API token (leave empty to keep current)" else "API token") },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val version = ++testVersion
                        testStatus = "Checking connection…"
                        testFailed = false
                        testing = true
                        scope.launch {
                            val result = try {
                                onTest(server, token)
                                Result.success(Unit)
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (error: Exception) {
                                Result.failure(error)
                            }
                            if (testVersion == version) {
                                testFailed = result.isFailure
                                testStatus = if (result.isSuccess) CONNECTION_OK
                                    else "Connection failed: ${result.exceptionOrNull()?.message ?: "Unknown error"}"
                                testing = false
                            }
                        }
                    }, enabled = !testing) { Text("Test Connection") }
                }
                testStatus?.let {
                    Text(it, color = if (testFailed) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodyMedium)
                }
                // The test used the values typed here; sync keeps using the saved ones until Save.
                if (testStatus == CONNECTION_OK && !savedConnectionIsCurrent) {
                    Text("Save settings to sync with this connection.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item {
            SettingsGroup("Bookmark defaults") {
                TagInput(tags, { tags = it; saveStatus = null }, "Default tags",
                    if (savedConnectionIsCurrent) availableTags else emptyList(),
                    "Comma-separated: reading, work notes. Added when a link is sent.",
                    tagLoadError && savedConnectionIsCurrent,
                    canRefresh = settings.configured && savedConnectionIsCurrent, onRefreshTags = onRefreshTags)
                SwitchRow("Mark unread", unread) { unread = it; saveStatus = null }
                SwitchRow("Archive", archived) { archived = it; saveStatus = null }
            }
        }
        item {
            SettingsGroup("About") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Image(painterResource(R.mipmap.ic_launcher), contentDescription = "ShareDing icon",
                        modifier = Modifier.size(64.dp))
                    Column {
                        Text("ShareDing", style = MaterialTheme.typography.titleLarge)
                        Text("linkding bookmark queue", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Column {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Version")
                        Text(version, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable { uriHandler.openUri("https://denis.evsyukov.org") },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Developer")
                        Text("Denis Evsyukov", color = MaterialTheme.colorScheme.primary)
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable { uriHandler.openUri("https://github.com/juev/shareding") },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Source code")
                        Text("GitHub", color = MaterialTheme.colorScheme.primary)
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable { uriHandler.openUri("https://github.com/juev/shareding/blob/main/docs/privacy.md") },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Privacy policy")
                        Text("Read", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
    Surface(tonalElevation = 2.dp) { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(Modifier.contentWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Button(onClick = {
                scope.launch {
                    if (saving) return@launch
                    saving = true
                    try {
                        onSave(server, token.takeIf { it.isNotBlank() }, tags, unread, archived)
                        token = ""
                        focusManager.clearFocus()
                        keyboard?.hide()
                        saveFailed = false
                        saveStatus = "Settings saved"
                        onRefreshTags()
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        saveFailed = true
                        saveStatus = error.message ?: "Cannot save settings"
                    } finally {
                        saving = false
                    }
                }
            }, enabled = !saving, modifier = Modifier.fillMaxWidth()) {
                Text(if (saving) "Saving…" else "Save settings")
            }
            saveStatus?.let { status ->
                Text(status, style = MaterialTheme.typography.bodySmall,
                    color = if (saveFailed) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary)
            }
        }
    } }
    }
}

@Suppress("DEPRECATION")
private fun appVersion(context: Context): String {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    return "${info.versionName} (${info.longVersionCode})"
}

/** One toggleable row, so a screen reader announces the label together with the switch state. */
@Composable
private fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label)
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Column(Modifier.contentWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary)
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
        }
    }
}
