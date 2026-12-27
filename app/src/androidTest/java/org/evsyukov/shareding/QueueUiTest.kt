package org.evsyukov.shareding

import android.content.ClipData
import android.content.ClipboardManager
import android.icu.text.RelativeDateTimeFormatter
import android.text.format.DateUtils
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.expectValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.work.WorkManager
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import org.evsyukov.shareding.sync.SyncWorker
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.evsyukov.shareding.data.Bookmark
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QueueUiTest {
    @get:Rule(order = 0) val notificationPermission = NotificationPermissionRule()
    @get:Rule(order = 1) val emptyClipboard = EmptyClipboardRule()
    @get:Rule(order = 2) val compose = createAndroidComposeRule<MainActivity>()

    @Before fun startWithoutServer() {
        val store = (compose.activity.application as ShareDingApplication).container.settings
        WorkManager.getInstance(compose.activity).cancelUniqueWork("linkding-sync").result.get()
        store.save("", null, store.state.value.defaultTags,
            store.state.value.unread, store.state.value.archived)
    }

    @After fun restoreSettings() {
        val store = (compose.activity.application as ShareDingApplication).container.settings
        store.save(store.state.value.serverUrl, null, store.state.value.defaultTags,
            store.state.value.unread, store.state.value.archived)
    }

    @Test fun deletingBookmarkRequiresConfirmation() {
        val app = compose.activity.application as ShareDingApplication
        val url = "https://example.com/delete-${System.nanoTime()}"
        // Deletion restarts sync only while a server is set up; this one refuses connections.
        app.container.settings.save("https://127.0.0.1:1/", "test-token", "", true, false)
        runBlocking {
            withContext(Dispatchers.IO) {
                app.container.db.clearAllTables()
                app.container.db.bookmarks().insert(Bookmark(url = url))
            }
        }
        val manager = WorkManager.getInstance(compose.activity)
        val waiting = OneTimeWorkRequestBuilder<SyncWorker>().setInitialDelay(1, TimeUnit.DAYS).build()
        manager.enqueueUniqueWork("linkding-sync", ExistingWorkPolicy.REPLACE, waiting).result.get()
        compose.onNodeWithContentDescription("Delete $url").performClick()
        compose.onNodeWithText("Delete bookmark?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        runBlocking { assertNotNull(app.container.db.bookmarks().findByUrl(url)) }
        assertEquals(WorkInfo.State.ENQUEUED, manager.getWorkInfoById(waiting.id).get()?.state)
        compose.onNodeWithContentDescription("Delete $url").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.waitUntil(5_000) {
            runBlocking { app.container.db.bookmarks().findByUrl(url) == null }
        }
        runBlocking { assertNull(app.container.db.bookmarks().findByUrl(url)) }
        compose.waitUntil(5_000) {
            val old = manager.getWorkInfoById(waiting.id).get()
            old == null || old.state == WorkInfo.State.CANCELLED
        }
        assertTrue(manager.getWorkInfosForUniqueWork("linkding-sync").get().any { it.id != waiting.id })
    }

    @Test fun cardExpandsFullSelectableTitleUrlAndErrorThenCollapses() {
        val app = compose.activity.application as ShareDingApplication
        val title = "Detailed bookmark title ".repeat(8)
        val url = "https://example.com/" + "long-path-segment/".repeat(14)
        val error = "linkding returned HTTP 400\n" + "The title exceeds the server limit. ".repeat(8)
        runBlocking {
            withContext(Dispatchers.IO) { app.container.db.clearAllTables() }
            app.container.db.bookmarks().insert(Bookmark(url = url, title = title,
                status = "failed", lastError = error))
        }
        fun exceeded(text: String): Boolean {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            return layouts.single().multiParagraph.didExceedMaxLines
        }
        assertTrue(exceeded(title))
        assertTrue(exceeded(url))
        assertTrue(exceeded(error))
        compose.onNodeWithText(title).performClick()
        compose.waitForIdle()
        assertEquals(false, exceeded(title))
        assertEquals(false, exceeded(url))
        assertEquals(false, exceeded(error))
        val titleBounds = compose.onNodeWithText(title, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val urlBounds = compose.onNodeWithText(url, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue("Expanded title and URL must not overlap", titleBounds.bottom <= urlBounds.top)
        // Queued bookmarks can be inspected, retried and deleted, but not edited.
        compose.onNodeWithText("Edit bookmark").assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete $url").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertIsDisplayed()
        compose.onNodeWithContentDescription("Hide details for $url").performClick()
        assertTrue(exceeded(title))
    }

    @Test fun queueSyncReplacesDelayedWorkAndShowsLastAttemptWithEmptyQueue() {
        val tls = AndroidTestTls(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context)
        MockWebServer().apply { tls.start(this) }.use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(
                    if (request.method == "POST") 201 else 200).setBody("{}")
            }
            val app = compose.activity.application as ShareDingApplication
            runBlocking {
                withContext(Dispatchers.IO) { app.container.db.clearAllTables() }
                app.container.db.bookmarks().insert(Bookmark(url = "https://example.com/manual-sync"))
            }
            app.container.settings.save(tls.url(server), "secret", "", true, false)
            val manager = WorkManager.getInstance(compose.activity)
            val waiting = OneTimeWorkRequestBuilder<SyncWorker>().setInitialDelay(1, TimeUnit.DAYS).build()
            manager.enqueueUniqueWork("linkding-sync", ExistingWorkPolicy.REPLACE, waiting).result.get()
            compose.onNodeWithContentDescription("Sync now").performClick()
            compose.waitUntil(10_000) { runBlocking { app.container.db.bookmarks().count() == 0 } }
            val old = manager.getWorkInfoById(waiting.id).get()
            assertTrue(old == null || old.state == WorkInfo.State.CANCELLED)
            compose.waitUntil(5_000) { app.container.settings.state.value.lastError.isBlank() &&
                app.container.settings.state.value.lastSyncAttempt > 0 }
            compose.onNodeWithText("Last sync: Successful", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Queue is empty").assertIsDisplayed()
            assertEquals(2, server.requestCount)
            compose.onNodeWithText("Settings").performClick()
            compose.onNodeWithText("Sync Now").assertDoesNotExist()
        }
    }

    @Test fun syncNowResumesSyncStoppedByRejectedToken() {
        val tls = AndroidTestTls(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context)
        MockWebServer().apply { tls.start(this) }.use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(
                    if (request.method == "POST") 201 else 200).setBody("{}")
            }
            val app = compose.activity.application as ShareDingApplication
            runBlocking {
                withContext(Dispatchers.IO) { app.container.db.clearAllTables() }
                app.container.db.bookmarks().insert(Bookmark(url = "https://example.com/resumed"))
            }
            app.container.settings.save(tls.url(server), "secret", "", true, false)
            app.container.settings.stopSync("AUTH", "linkding returned HTTP 401")
            runBlocking { app.container.scheduler.requestSync() }
            assertTrue(WorkManager.getInstance(compose.activity)
                .getWorkInfosForUniqueWork("linkding-sync").get().none { !it.state.isFinished })

            compose.onNodeWithContentDescription("Sync now").performClick()
            compose.waitUntil(10_000) { runBlocking { app.container.db.bookmarks().count() == 0 } }
            assertEquals("", app.container.settings.state.value.syncStopped)
        }
    }

    @Test fun queueStatusNamesTheProblemThatStoppedSync() {
        val app = compose.activity.application as ShareDingApplication
        app.container.settings.save("https://127.0.0.1:1/", "revoked", "", true, false)
        app.container.settings.stopSync("AUTH", "linkding returned HTTP 401")
        compose.onNodeWithText("Sync stopped · linkding rejected the API token").assertIsDisplayed()
    }

    @Test fun httpServerShowsHttpsRequirement() {
        val app = compose.activity.application as ShareDingApplication
        app.container.settings.save("http://example.com", null, "", true, false)
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Linkding requires HTTPS. Update this URL to sync queued bookmarks.")
            .assertIsDisplayed()
    }

    @Test fun emptyQueueOpensFullScreenAddForm() {
        val app = compose.activity.application as ShareDingApplication
        runBlocking { withContext(Dispatchers.IO) { app.container.db.clearAllTables() } }
        compose.onNodeWithText("Queue is empty").assertIsDisplayed()
        compose.onNodeWithText("Add bookmark").performClick()
        compose.onNodeWithText("Add Bookmark").assertIsDisplayed()
        compose.onNodeWithText("Queue").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back to queue").performClick()
        compose.onNodeWithText("Queue is empty").assertIsDisplayed()
    }

    private fun setClipboard(text: String) {
        compose.runOnUiThread {
            compose.activity.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("test", text))
        }
    }

    @Test fun addFormAsksBeforeDiscardingTypedLink() {
        clearQueue()
        compose.onNodeWithText("Add bookmark").performClick()
        compose.onNodeWithText("URL").performTextInput("https://example.com/typed")
        compose.onNodeWithContentDescription("Back to queue").performClick()
        compose.onNodeWithText("Discard bookmark?").assertIsDisplayed()
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithText("Add Bookmark").assertDoesNotExist()
    }

    @Test fun saveButtonStaysAboveNavigationBar() {
        clearQueue()
        compose.onNodeWithText("Add bookmark").performClick()
        compose.waitForIdle()
        val decor = compose.activity.window.decorView
        val navigationBar = ViewCompat.getRootWindowInsets(decor)
            ?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        // Before Android 15 the system keeps the app out of the bar, so there is nothing to overlap.
        assumeTrue("App window is not drawn under the navigation bar", navigationBar > 0)
        val button = compose.onNodeWithText("Save bookmark").fetchSemanticsNode().boundsInWindow
        assertTrue("Save bookmark ends at ${button.bottom}px, the navigation bar starts at " +
            "${decor.height - navigationBar}px", button.bottom <= decor.height - navigationBar)
    }

    private fun clearQueue() {
        val app = compose.activity.application as ShareDingApplication
        runBlocking { withContext(Dispatchers.IO) { app.container.db.clearAllTables() } }
        compose.waitForIdle()
    }

    @Test fun pasteButtonFillsUrlFromClipboard() {
        clearQueue()
        compose.onNodeWithText("Add bookmark").performClick()
        // Copied after the form opens: a link copied while Queue is in front is offered (R34).
        setClipboard("see https://example.com/pasted?utm_source=x&id=7 thanks")
        compose.onNodeWithContentDescription("Paste link").performClick()
        compose.onNode(hasText("https://example.com/pasted?id=7")).assertIsDisplayed()
    }

    @Test fun pasteWithoutLinkKeepsUrlField() {
        clearQueue()
        setClipboard("no link here")
        compose.onNodeWithText("Add bookmark").performClick()
        compose.onNodeWithText("URL").performTextInput("https://example.com/typed")
        compose.onNodeWithContentDescription("Paste link").performClick()
        compose.onNode(hasText("https://example.com/typed")).assertIsDisplayed()
    }

    /** Sends the app to the background and back, as when the user returns from another app. */
    private fun reopen() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    /** Waits until the main screen has had window focus long enough to check the clipboard. */
    private fun awaitClipboardCheck() {
        compose.waitUntil(5_000) { compose.activity.hasWindowFocus() }
        compose.waitForIdle()
    }

    private fun awaitOffer(url: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("Send copied link?")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(url).assertIsDisplayed()
    }

    private fun queuedUrls(): List<String> {
        val app = compose.activity.application as ShareDingApplication
        return runBlocking { app.container.db.bookmarks().batch(100).map { it.url } }
    }

    @Test fun clipboardLinkIsOfferedAndQueuedWithoutAddForm() {
        clearQueue()
        setClipboard("see https://example.com/b?utm_source=x&id=7 thanks")
        reopen()
        awaitOffer("https://example.com/b?id=7")
        compose.onNodeWithText("Send").performClick()
        compose.waitUntil(5_000) { queuedUrls().isNotEmpty() }
        assertEquals(listOf("https://example.com/b?id=7"), queuedUrls())
        compose.onNodeWithText("Send copied link?").assertDoesNotExist()
        compose.onNodeWithText("Add Bookmark").assertDoesNotExist()
        // A sent link is not offered again, even after it leaves the queue.
        clearQueue()
        reopen()
        awaitClipboardCheck()
        compose.onNodeWithText("Send copied link?").assertDoesNotExist()
    }

    @Test fun dismissedClipboardLinkIsNotOfferedAgainButANewOneIs() {
        clearQueue()
        setClipboard("https://example.com/a")
        reopen()
        awaitOffer("https://example.com/a")
        compose.onNodeWithText("Not now").performClick()
        compose.onNodeWithText("Send copied link?").assertDoesNotExist()
        assertEquals(emptyList<String>(), queuedUrls())
        reopen()
        awaitClipboardCheck()
        compose.onNodeWithText("Send copied link?").assertDoesNotExist()
        setClipboard("https://example.com/other")
        reopen()
        awaitOffer("https://example.com/other")
    }

    @Test fun queuedClipboardLinkIsNotOffered() {
        val app = compose.activity.application as ShareDingApplication
        val url = "https://example.com/queued"
        clearQueue()
        runBlocking { app.container.db.bookmarks().insert(Bookmark(url = url)) }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(url)).fetchSemanticsNodes().isNotEmpty() }
        setClipboard(url)
        reopen()
        awaitClipboardCheck()
        compose.onNodeWithText("Send copied link?").assertDoesNotExist()
        assertEquals(listOf(url), queuedUrls())
    }

    @Test fun clipboardWithoutHttpLinkIsNotOffered() {
        clearQueue()
        for (text in listOf("no link here", "ftp://example.com/a")) {
            setClipboard(text)
            reopen()
            awaitClipboardCheck()
            compose.onNodeWithText("Send copied link?").assertDoesNotExist()
        }
    }

    @Test fun clipboardIsCheckedOnlyWhileQueueIsShown() {
        clearQueue()
        compose.onNodeWithText("Settings").performClick()
        setClipboard("https://example.com/later")
        reopen()
        awaitClipboardCheck()
        compose.onNodeWithText("Send copied link?").assertDoesNotExist()
        compose.onNodeWithText("Queue").performClick()
        awaitOffer("https://example.com/later")
    }

    @Test fun failedBookmarkShowsRetryAndPendingBookmarkDoesNot() {
        val app = compose.activity.application as ShareDingApplication
        runBlocking {
            withContext(Dispatchers.IO) {
                app.container.db.clearAllTables()
                app.container.db.bookmarks().insert(Bookmark(url = "https://pending.example/article", title = "Pending article"))
                app.container.db.bookmarks().insert(Bookmark(url = "https://failed.example/article", title = "Failed article",
                    status = "failed", attempts = 2, lastError = "HTTP 503"))
            }
        }
        compose.onNodeWithText("pending.example", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Waiting to sync").assertIsDisplayed()
        compose.onNodeWithText("Failed").assertIsDisplayed()
        compose.onNodeWithText("HTTP 503").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertIsDisplayed()
        compose.onNodeWithText("attempts: 0", substring = true).assertDoesNotExist()
    }

    @Test fun ageLabelsStayWithTheirRowsAfterReopenAndScroll() {
        clearQueue()
        val dao = (compose.activity.application as ShareDingApplication).container.db.bookmarks()
        val now = System.currentTimeMillis()
        val relative = RelativeDateTimeFormatter.getInstance()
        val dates = DateFormat.getDateInstance(DateFormat.MEDIUM)
        val ages = listOf(21L, 14L, 13L, 7L, 2L, 1L, 0L, -2L)
        val labels = ages.map { days ->
            val createdAt = now - days * DateUtils.DAY_IN_MILLIS - 5_000
            val url = "https://example.com/age/$days"
            runBlocking { dao.insert(Bookmark(url = url, createdAt = createdAt)) }
            val expected = when (days) {
                21L, 14L -> dates.format(Date(createdAt))
                13L, 7L, 2L, 1L -> relative.formatNumeric(
                    -days.toDouble(), RelativeDateTimeFormatter.RelativeDateTimeUnit.DAY)
                0L -> "Just now"
                else -> DateUtils.getRelativeTimeSpanString(createdAt, now, DateUtils.MINUTE_IN_MILLIS).toString()
            }
            url to expected
        }
        try {
            compose.activityRule.scenario.recreate()
            compose.onNode(hasScrollAction()).assertIsDisplayed()
            for ((url, label) in labels + labels.first()) {
                compose.onNode(hasScrollAction()).performScrollToNode(hasText(url))
                compose.onNode(hasText(url) and hasText(label)).assertIsDisplayed()
            }
        } finally {
            clearQueue()
        }
    }

    @Test fun interruptedBookmarkShowsWaitingUntilSyncNowRetriesIt() {
        val app = compose.activity.application as ShareDingApplication
        val manager = WorkManager.getInstance(compose.activity)
        val url = "https://example.com/interrupted"
        val postStarted = CountDownLatch(1)
        val allowResponse = CountDownLatch(1)
        val tls = AndroidTestTls(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context)
        MockWebServer().apply { tls.start(this) }.use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.method != "POST") return MockResponse().setBody("{}")
                    postStarted.countDown()
                    return MockResponse().setResponseCode(
                        if (allowResponse.await(15, TimeUnit.SECONDS)) 201 else 503)
                }
            }
            clearQueue()
            app.container.settings.save(tls.url(server), "test-token", "", true, false)
            val delayed = OneTimeWorkRequestBuilder<SyncWorker>().setInitialDelay(1, TimeUnit.DAYS).build()
            manager.enqueueUniqueWork("linkding-sync", ExistingWorkPolicy.REPLACE, delayed).result.get()
            try {
                runBlocking {
                    app.container.db.bookmarks().insert(Bookmark(url = url, status = "syncing", attempts = 1))
                }
                compose.waitUntil(5_000) {
                    compose.onNodeWithText(url).isDisplayed()
                }
                compose.onNodeWithText("Waiting to sync").assertIsDisplayed()
                compose.onNodeWithText("Sending").assertDoesNotExist()
                compose.onNodeWithContentDescription("Sync now").performClick()
                compose.waitUntil(10_000) {
                    postStarted.count == 0L && compose.onNodeWithText("Sending").isDisplayed()
                }
                allowResponse.countDown()
                compose.waitUntil(10_000) { runBlocking { app.container.db.bookmarks().count() == 0 } }
                val requests = List(server.requestCount) { server.takeRequest(1, TimeUnit.SECONDS) }
                assertTrue(requests.any { it?.method == "POST" && it.body.readUtf8().contains(url) })
            } finally {
                allowResponse.countDown()
                manager.cancelUniqueWork("linkding-sync").result.get()
                app.container.settings.save("", null, "", true, false)
                clearQueue()
            }
        }
    }

    @Test fun fullScreenFormSavesBookmarkLocally() {
        val app = compose.activity.application as ShareDingApplication
        val url = "https://example.com/manual-${System.nanoTime()}"
        // Default tags join the link when it is sent; the queue keeps only what was typed here.
        app.container.settings.save("", null, "reading", true, false)
        runBlocking { withContext(Dispatchers.IO) { app.container.db.clearAllTables() } }
        compose.onNodeWithText("Add bookmark").performClick()
        compose.onNodeWithText("URL").performTextInput(url)
        compose.onNodeWithText("Title").performTextInput("Manual ")
        compose.onNodeWithText("Title").performTextInput("title")
        compose.onNodeWithText("Tags").performTextInput("local, work notes")
        compose.onNodeWithText("Save bookmark").performClick()
        compose.waitUntil(5_000) {
            runBlocking { app.container.db.bookmarks().findByUrl(url) != null }
        }
        assertEquals("local, work notes", runBlocking { app.container.db.bookmarks().findByUrl(url)?.tags })
        assertEquals("Manual title", runBlocking { app.container.db.bookmarks().findByUrl(url)?.title })
        assertEquals(true, runBlocking { app.container.db.bookmarks().findByUrl(url)?.sendTitle })
        app.container.settings.save("", null, "", true, false)
    }

    @Test fun fetchPageDetailsFillsTitleAndDescriptionButNotTags() {
        MockWebServer().use { page ->
            page.enqueue(MockResponse().addHeader("Content-Type", "text/html")
                .setBody("<title>Fetched title</title><meta name='description' content='Fetched summary'>" +
                    "<meta name='keywords' content='reading, research'>"))
            val app = compose.activity.application as ShareDingApplication
            val url = page.url("/article").toString()
            app.container.settings.save("", null, "", true, false)
            runBlocking { withContext(Dispatchers.IO) { app.container.db.clearAllTables() } }
            compose.onNodeWithText("Add bookmark").performClick()
            compose.onNodeWithText("URL").performTextInput(url)
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("Fetch page details"))
            // The keyboard animation moves the form, so a tap by position can miss the button.
            compose.onNodeWithText("Fetch page details").performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText("Fetched title")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Fetched summary").assertIsDisplayed()
            compose.onNodeWithText("Save bookmark").performClick()
            compose.waitUntil(5_000) {
                runBlocking { app.container.db.bookmarks().findByUrl(url) != null }
            }
            val saved = runBlocking { app.container.db.bookmarks().findByUrl(url) }
            assertEquals("Fetched title", saved?.title)
            assertEquals("Fetched summary", saved?.description)
            assertEquals("", saved?.tags)
            assertEquals(1, page.requestCount)
        }
    }

    @Test fun settingsHaveNoProxyOptions() {
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Server URL").assertIsDisplayed()
        assertTrue(compose.onAllNodes(hasText("proxy", substring = true, ignoreCase = true))
            .fetchSemanticsNodes().isEmpty())
    }

    @Test fun bookmarkDefaultSwitchesAreLabelledAndToggleFromTheirRow() {
        val app = compose.activity.application as ShareDingApplication
        app.container.settings.save("", null, "", true, false)
        compose.onNodeWithText("Settings").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Archive"))
        // A screen reader announces the label together with the switch state.
        compose.onNodeWithText("Mark unread").assert(expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsOn()
        compose.onNodeWithText("Archive").assert(expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("Save settings").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { app.container.settings.state.value.archived }
        assertTrue(app.container.settings.state.value.unread)
    }

    @Test fun settingsHaveNoNotificationRow() {
        compose.onNodeWithText("Settings").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Privacy policy"))
        compose.onNodeWithText("Notifications").assertDoesNotExist()
        compose.onNodeWithText("Sync problem alerts").assertDoesNotExist()
    }

    @Test fun testedButUnsavedTokenAsksToSaveSettings() {
        val tls = AndroidTestTls(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context)
        MockWebServer().apply { tls.start(this) }.use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) =
                    if (request.getHeader("Authorization") == "Token restored") MockResponse().setBody("{}")
                    else MockResponse().setResponseCode(401).setBody("""{"detail":"Invalid token."}""")
            }
            val app = compose.activity.application as ShareDingApplication
            app.container.settings.save(tls.url(server), "revoked", "", true, false)
            val reminder = "Save settings to sync with this connection."
            compose.onNodeWithText("Settings").performClick()
            compose.onNodeWithText("Test Connection").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Connection failed: linkding rejected the API token (HTTP 401)\nInvalid token."))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(reminder).assertDoesNotExist()

            // Test Connection checks the typed token; sync would still use the saved one.
            compose.onNodeWithText("API token (leave empty to keep current)").performTextInput("restored")
            compose.onNodeWithText("Test Connection").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Connection successful")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(reminder).assertIsDisplayed()
            assertEquals("revoked", app.container.settings.token())

            compose.onNodeWithText("Save settings").performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(5_000) { app.container.settings.token() == "restored" }
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(reminder)).fetchSemanticsNodes().isEmpty()
            }
        }
    }

    @Test fun connectionFailureRemainsVisibleInSettings() {
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Server URL").performTextClearance()
        compose.onNodeWithText("Test Connection").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("Connection failed", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Connection failed", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Server URL").performTextInput("https://linkding.example")
        compose.onNodeWithText("Connection failed", substring = true).assertDoesNotExist()
    }

    @Test fun settingsSavePersistsDefaultTagsWithoutServerAndClearsFocus() {
        val app = compose.activity.application as ShareDingApplication
        app.container.settings.save("", null, "", true, false)
        compose.onNodeWithText("Settings").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Default tags"))
        compose.onNodeWithText("Default tags").performTextInput("reading, work notes")
        compose.onNodeWithText("Save settings").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { app.container.settings.state.value.defaultTags == "reading, work notes" }
        compose.onNodeWithText("Default tags").assertIsNotFocused()
        compose.onNodeWithText("Settings saved").assertIsDisplayed()
        assertEquals("reading, work notes", app.container.settings.state.value.defaultTags)
    }

    @Test fun invalidServerKeepsSettingsDraftForCorrection() {
        val app = compose.activity.application as ShareDingApplication
        app.container.settings.save("", null, "", true, false)
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Server URL").performTextInput("not-a-url")
        compose.onNodeWithText("Save settings").performClick()
        compose.onNodeWithText("Use an HTTP or HTTPS URL").assertIsDisplayed()
        compose.onNodeWithText("Settings saved").assertDoesNotExist()
        compose.onNodeWithText("Server URL").assertIsDisplayed()
        assertEquals("", app.container.settings.state.value.serverUrl)
    }

    @Test fun unavailableTagSuggestionsDoNotPreventSavingManualTags() {
        val tls = AndroidTestTls(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context)
        MockWebServer().apply { tls.start(this) }.use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse().setResponseCode(503)
            }
            val app = compose.activity.application as ShareDingApplication
            app.container.settings.save(tls.url(server), "secret", "", true, false)
            compose.onNodeWithText("Settings").performClick()
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("Default tags"))
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText("Tag suggestions unavailable.", substring = true))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Default tags").performTextInput("local, work notes")
            compose.onNodeWithText("Save settings").performClick()
            compose.waitUntil(5_000) {
                app.container.settings.state.value.defaultTags == "local, work notes"
            }
            compose.onNodeWithText("Settings saved").assertIsDisplayed()
        }
    }

    @Test fun serverTagSuggestionsWorkInSettingsAndAddBookmark() {
        val tls = AndroidTestTls(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context)
        MockWebServer().apply { tls.start(this) }.use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.method == "POST") MockResponse().setResponseCode(503)
                    else MockResponse().setBody("""{"count":2,"next":null,"results":[{"name":"reading"},{"name":"research"}]}""")
            }
            val app = compose.activity.application as ShareDingApplication
            runBlocking { withContext(Dispatchers.IO) { app.container.db.clearAllTables() } }
            app.container.settings.save(tls.url(server), "secret", "", true, false)
            compose.onNodeWithText("Settings").performClick()
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("Default tags"))
            compose.onNodeWithText("Default tags").performTextInput("rea")
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText("reading")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("reading").assertIsDisplayed().performClick()
            compose.onNodeWithText("Save settings").performClick()
            compose.waitUntil(5_000) { app.container.settings.state.value.defaultTags.isNotEmpty() }
            assertEquals("reading,", app.container.settings.state.value.defaultTags)

            compose.onNodeWithText("Queue").performClick()
            compose.onNodeWithText("Add bookmark").performClick()
            val url = "https://example.com/suggest-${System.nanoTime()}"
            compose.onNodeWithText("URL").performTextInput(url)
            compose.onNodeWithText("Tags").performTextInput("rese")
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText("research")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("research").performClick()
            compose.onNodeWithText("Save bookmark").performClick()
            compose.waitUntil(5_000) {
                runBlocking { app.container.db.bookmarks().findByUrl(url) != null }
            }
            // The default tag "reading" is added when the link is sent, not stored with it.
            assertEquals("research", runBlocking {
                app.container.db.bookmarks().findByUrl(url)?.tags
            })
        }
    }

    @Suppress("DEPRECATION")
    @Test fun aboutShowsVersionAndDeveloperLinks() {
        compose.onNodeWithText("Settings").performClick()
        val activity = compose.activity
        val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
        compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription("ShareDing icon"))
        compose.onNodeWithContentDescription("ShareDing icon").assertIsDisplayed()
        compose.onNode(hasScrollAction()).performScrollToNode(
            hasText("${info.versionName} (${info.longVersionCode})"))
        compose.onNodeWithText("${info.versionName} (${info.longVersionCode})").assertIsDisplayed()
        compose.onNodeWithText("Denis Evsyukov").assertHasClickAction()
        compose.onNodeWithText("GitHub").assertHasClickAction()
        val developerY = compose.onNodeWithText("Denis Evsyukov")
            .fetchSemanticsNode().boundsInRoot.center.y
        val sourceY = compose.onNodeWithText("GitHub")
            .fetchSemanticsNode().boundsInRoot.center.y
        assertTrue("About rows should have even spacing",
            sourceY - developerY <= 56f * activity.resources.displayMetrics.density)
    }
}
