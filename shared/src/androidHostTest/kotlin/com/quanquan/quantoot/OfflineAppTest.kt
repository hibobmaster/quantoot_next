package com.quanquan.quantoot

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.quanquan.quantoot.auth.AccountStore
import com.quanquan.quantoot.auth.FakePlatform
import com.quanquan.quantoot.auth.Session
import com.quanquan.quantoot.model.Account
import com.quanquan.quantoot.model.AccountSource
import com.quanquan.quantoot.model.Poll
import com.quanquan.quantoot.model.PollOption
import com.quanquan.quantoot.model.Status
import com.quanquan.quantoot.ui.AdaptiveWindow
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w900dp-h700dp-mdpi")
class OfflineAppTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun draftSurvivesFoldingAndCanBeDiscarded() {
        openApp(OfflineMastodon(), initialWidth = 900)
        newPost()
        val text = "A draft written before folding"
        compose.onNode(hasSetTextAction()).performTextInput(text)
        compose.runOnIdle { width.intValue = 390 }
        compose.onNode(hasSetTextAction()).assertTextContains(text)
        compose.runOnIdle { width.intValue = 900 }
        compose.onNode(hasSetTextAction()).assertTextContains(text)
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Discard draft?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNode(hasSetTextAction()).assertTextContains(text)
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Discard").performClick()
        newPost()
        compose.onNodeWithText("Publish").assertIsNotEnabled()
        compose.onNodeWithText(text).assertDoesNotExist()
    }

    @Test
    fun privatePostAppearsOnTheSignedInProfile() {
        val server = OfflineMastodon()
        openApp(server)
        newPost()
        val text = "A private post from offline QA"
        compose.onNode(hasSetTextAction()).performTextInput(text)
        compose.onNodeWithContentDescription("Visibility, Public").performClick()
        compose.onNodeWithText("Private mention").performClick()
        compose.onNodeWithText("Publish").performClick()
        waitFor(hasText("Profile") and hasClickAction())
        selectTab("Profile")
        waitFor(hasText(text))
        compose.onNodeWithText(text).assertIsDisplayed()
        assertEquals("direct", server.posts.value.single().visibility)
    }

    @Test
    fun profileEditIsSavedAndReadBackWhenReopened() {
        val server = OfflineMastodon()
        openApp(server)
        selectTab("Profile")
        compose.onNode(waitFor(hasText("Edit profile") and hasClickAction())).performClick()
        val updatedName = "Updated offline name"
        compose.onNode(hasSetTextAction() and hasText(server.account.value.displayName))
            .performTextReplacement(updatedName)
        compose.onNodeWithText("Save").performClick()
        val editProfile = waitFor(hasText("Edit profile") and hasClickAction())
        assertEquals(updatedName, server.account.value.displayName)
        compose.onNode(editProfile).performClick()
        compose.onNode(hasSetTextAction() and hasText(updatedName)).assertIsDisplayed()
    }

    @Test
    fun postingDefaultsLanguageIsSelectedFromTheComposerListAndSaved() {
        val server = OfflineMastodon()
        openApp(server)
        compose.onNodeWithContentDescription("Settings").performClick()
        val postingDefaults = hasText("Posting defaults") and hasClickAction()
        compose.onNode(waitFor(postingDefaults)).performClick()

        val language = hasText("Posting language") and hasClickAction()
        compose.onNode(waitFor(language)).assertTextContains("Default").performClick()
        compose.onNode(hasScrollToKeyAction()).performScrollToKey("zh-TW")
        compose.onNodeWithText("繁體中文").performClick()
        compose.onNode(language).assertTextContains("繁體中文")
        assertEquals(null, server.account.value.source?.language)
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) { server.account.value.source?.language == "zh-TW" }

        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNode(waitFor(postingDefaults)).performClick()
        compose.onNode(waitFor(language)).assertTextContains("繁體中文")
        repeat(2) { compose.onNodeWithContentDescription("Close").performClick() }
        newPost()
        compose.onNode(waitFor(hasContentDescription("Post language, 繁體中文"))).assertIsDisplayed()
    }

    @Test
    fun offlineHomeKeepsPostsAndShowsOneRetryWhenTheUnreadCheckAlsoFails() {
        val server = OfflineMastodon()
        val text = "Post loaded before going offline"
        server.posts.value = listOf(Status(id = "42", account = server.account.value, content = text))
        openApp(server)
        compose.onNode(waitFor(hasText(text))).assertIsDisplayed()

        server.platform.foreground.value = false
        compose.waitForIdle()
        server.connectionFailure = CompletableDeferred()
        server.platform.foreground.value = true

        val error = "Unable to contact the server"
        waitFor(hasText(error))
        compose.waitUntil(5_000) { server.connectionFailure?.isCompleted == true }
        compose.onAllNodesWithText(error).assertCountEquals(1)
        compose.onAllNodesWithText("Retry").assertCountEquals(1)
        compose.onNodeWithText(text).assertIsDisplayed()

        server.connectionFailure = null
        server.posts.value = listOf(server.posts.value.single().copy(content = "Post refreshed after retry"))
        compose.onNodeWithText("Retry").performClick()
        compose.onNode(waitFor(hasText("Post refreshed after retry"))).assertIsDisplayed()
        compose.onNodeWithText(error).assertDoesNotExist()
    }

    @Test
    fun disablingTimelineAutoRefreshKeepsTheCurrentBatchUntilPullToRefresh() {
        val server = OfflineMastodon()
        val initial = Status(id = "42", account = server.account.value, content = "Initially loaded post")
        val latest = initial.copy(id = "43", content = "Posted during this reading session")
        server.posts.value = listOf(initial)
        openApp(server)
        compose.onNode(waitFor(hasText(initial.content))).assertIsDisplayed()

        compose.onNodeWithContentDescription("Settings").performClick()
        val toggle = compose.onNode(hasText("Auto-refresh timelines") and isToggleable())
        toggle.assertIsOn().performClick().assertIsOff()
        server.posts.value = listOf(latest, initial)
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNode(waitFor(hasText(initial.content))).assertIsDisplayed()

        server.platform.foreground.value = false
        compose.waitForIdle()
        server.platform.foreground.value = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(21_000)
        compose.onNodeWithText(latest.content).assertDoesNotExist()
        assertEquals(1, server.homeRefreshes.get())

        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown() }
        compose.onNode(waitFor(hasText(latest.content))).assertIsDisplayed()
        assertEquals(2, server.homeRefreshes.get())

        val reopened = server.store(signedIn = true)
        runBlocking { reopened.restore() }
        assertEquals(false, reopened.state.value.autoRefreshTimelines)
    }

    @Test
    fun restoredManualModeLoadsOnFirstViewAndCanReturnToAutomaticRefresh() {
        val server = OfflineMastodon()
        runBlocking { server.store(signedIn = true).setAutoRefreshTimelines(false) }
        val initial = Status(id = "42", account = server.account.value, content = "Loaded on first view")
        val latest = initial.copy(id = "43", content = "Loaded after re-enabling automatic refresh")
        server.posts.value = listOf(initial)
        openApp(server)
        compose.onNode(waitFor(hasText(initial.content))).assertIsDisplayed()
        assertEquals(1, server.homeRefreshes.get())

        compose.onNodeWithContentDescription("Settings").performClick()
        server.posts.value = listOf(latest, initial)
        compose.onNode(hasText("Auto-refresh timelines") and isToggleable())
            .assertIsOff().performClick().assertIsOn()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNode(waitFor(hasText(latest.content))).assertIsDisplayed()
    }

    @Test
    fun switchingBackToAnAccountLoadsItsTimelineAgainWithAutoRefreshOff() {
        val other = Account(id = "2", username = "other", acct = "other", displayName = "Other account")
        val otherSession = Session(INSTANCE, "other-test-token", other)
        val server = OfflineMastodon(additionalSessions = listOf(otherSession))
        runBlocking { server.store(signedIn = true).setAutoRefreshTimelines(false) }
        val first = Status(id = "42", account = server.account.value, content = "Initial post for the first account")
        server.posts.value = listOf(first)
        val store = openApp(server)
        compose.onNode(waitFor(hasText(first.content))).assertIsDisplayed()
        val firstAccount = checkNotNull(store.state.value.activeKey)

        val second = Status(id = "45", account = other, content = "Post for the second account")
        server.posts.value = listOf(second)
        runBlocking { store.switchAccount(otherSession.key) }
        compose.onNode(waitFor(hasText(second.content))).assertIsDisplayed()

        val latest = first.copy(id = "43", content = "First account refreshed after switching back")
        server.posts.value = listOf(latest)
        runBlocking { store.switchAccount(firstAccount) }
        compose.onNode(waitFor(hasText(latest.content))).assertIsDisplayed()
        assertEquals(3, server.homeRefreshes.get())
    }

    @Test
    fun visibleConnectionErrorFollowsChangesToTheAppLanguage() {
        val server = OfflineMastodon()
        server.connectionFailure = CompletableDeferred()
        val store = openApp(server)

        val english = "Unable to contact the server"
        val simplified = "无法连接到服务器"
        val traditional = "無法連線至伺服器"
        compose.onNode(waitFor(hasText(english))).assertIsDisplayed()

        runBlocking { store.setLocale("zh") }
        compose.onNode(waitFor(hasText(simplified))).assertIsDisplayed()
        compose.onNodeWithText(english).assertDoesNotExist()

        runBlocking { store.setLocale("zh-TW") }
        compose.onNode(waitFor(hasText(traditional))).assertIsDisplayed()
        compose.onNodeWithText(simplified).assertDoesNotExist()
    }

    @Test
    fun guestCanChangeTabsWhileCapabilitiesAreLoading() {
        val metadata = CompletableDeferred<String>()
        val server = OfflineMastodon(metadata)
        openApp(server, signedIn = false)
        compose.onNode(hasText("Explore") and isSelected()).assertExists()
        selectTab("Notifications")
        metadata.complete(PUBLIC_TIMELINES)
        compose.waitUntil(5_000) {
            server.platform.preferences.values[CAPABILITIES_KEY] == "10"
        }
        compose.onNode(hasText("Notifications") and isSelected()).assertExists()
        selectTab("Home")
        compose.onNodeWithText("Local").assertIsDisplayed()
        compose.onNodeWithText("Federated").assertDoesNotExist()
    }

    @Test
    fun guestUsesCachedTimelineCapabilitiesWhileMetadataIsUnavailable() {
        val server = OfflineMastodon(CompletableDeferred())
        server.platform.preferences.values[CAPABILITIES_KEY] = "10"
        openApp(server, signedIn = false)
        selectTab("Home")
        compose.onNodeWithText("Local").assertIsDisplayed()
        compose.onNodeWithText("Federated").assertDoesNotExist()
    }

    @Test
    fun repliesHeadingWaitsForTheParentPost() {
        val response = CompletableDeferred<Status>()
        val server = OfflineMastodon(parentPost = response)
        val account = server.account.value
        server.posts.value = listOf(
            Status(id = "43", account = account, inReplyToId = "42", content = "A reply"),
        )
        openApp(server)
        val parentLink = hasText("View parent post") and hasClickAction()
        compose.onNode(waitFor(parentLink)).performClick()

        val loading = SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate,
        )
        compose.onNode(waitFor(loading)).assertIsDisplayed()
        compose.onNodeWithText("Replies").assertDoesNotExist()
        compose.onNodeWithText("Reply").assertIsNotEnabled()

        response.complete(Status(id = "42", account = account, content = "The parent post"))
        compose.onNode(waitFor(hasText("The parent post"))).assertIsDisplayed()
        compose.onNode(waitFor(hasText("Replies"))).assertIsDisplayed()
        compose.onNodeWithText("Reply").assertIsEnabled()
    }

    @Test
    fun singleChoicePollCanBeClearedBeforeVotingAndShowsLocalDeadline() {
        val server = OfflineMastodon()
        val deadline = "2099-11-27T23:30:45.000Z"
        val poll = Poll(
            id = "9", expiresAt = deadline,
            options = listOf(PollOption("Open source"), PollOption("Microsoft 365")),
        )
        server.posts.value = listOf(
            Status(id = "42", account = server.account.value, content = "Which tool would you use?", poll = poll),
        )
        val previousTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
        try {
            openApp(server)
            compose.onNode(waitFor(hasContentDescription("View replies, 0 replies"))).performClick()
            compose.onNode(waitFor(hasText("Conversation"))).assertIsDisplayed()
            compose.onNode(hasText("Ends Nov 28, 2099", substring = true) and hasText("7:30", substring = true))
                .assertIsDisplayed()
            compose.onNodeWithText(deadline, substring = true).assertDoesNotExist()

            val first = compose.onNode(hasText("Open source") and isToggleable())
            val second = compose.onNode(hasText("Microsoft 365") and isToggleable())
            val vote = compose.onNodeWithText("Vote")
            vote.assertIsNotEnabled()
            first.performTouchInput { click(center) }.assertIsOn()
            vote.assertIsEnabled()
            first.performTouchInput { click(center) }.assertIsOff()
            vote.assertIsNotEnabled()
            assertEquals(emptyList<Int>(), server.posts.value.single().poll?.ownVotes)

            first.performClick().assertIsOn()
            second.performClick().assertIsOn()
            first.assertIsOff()
            vote.performClick()
            compose.waitUntil(5_000) { server.posts.value.single().poll?.voted == true }
            assertEquals(listOf(1), server.posts.value.single().poll?.ownVotes)
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Vote").fetchSemanticsNodes().isEmpty() }
        } finally {
            TimeZone.setDefault(previousTimeZone)
        }
    }

    private val width = mutableIntStateOf(390)

    private fun openApp(server: OfflineMastodon, initialWidth: Int = 390, signedIn: Boolean = true): AccountStore {
        width.intValue = initialWidth
        val store = server.store(signedIn)
        compose.setContent {
            Box(Modifier.width(width.intValue.dp).fillMaxHeight()) { QuanTootApp(store, AdaptiveWindow()) }
        }
        waitFor(hasText(if (signedIn) "Home" else "Explore") and isSelected())
        return store
    }

    private fun waitFor(matcher: SemanticsMatcher): SemanticsMatcher {
        compose.waitUntil(5_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return matcher
    }

    private fun newPost() = compose.onNodeWithContentDescription("New post").performClick()

    private fun selectTab(name: String) = compose.onNode(hasText(name) and hasClickAction() and isSelectable()).performClick()
}

private const val INSTANCE = "offline.example"
private const val CAPABILITIES_KEY = "guest_timeline_access_v1_offline.example"
private const val PUBLIC_TIMELINES =
    """{"configuration":{"timelines_access":{"live_feeds":{"local":"public","remote":"disabled"}}}}"""

private class OfflineMastodon(
    private val metadata: CompletableDeferred<String>? = null,
    private val parentPost: CompletableDeferred<Status>? = null,
    private val additionalSessions: List<Session> = emptyList(),
) {
    val platform = FakePlatform()
    val account = MutableStateFlow(Account(id = "1", username = "qa", acct = "qa", displayName = "Offline QA"))
    val posts = MutableStateFlow(emptyList<Status>())
    val homeRefreshes = AtomicInteger()
    @Volatile var connectionFailure: CompletableDeferred<Unit>? = null

    fun store(signedIn: Boolean): AccountStore {
        platform.preferences.values["app_locale"] = "en"
        platform.preferences.values["mastodon_instance_host_v1"] = INSTANCE
        if (signedIn) {
            val session = Session(INSTANCE, "offline-test-token", account.value)
            platform.secureStorage.values["mastodon_auth_state_v3"] = buildJsonObject {
                put("active_session_key", session.key)
                put("sessions", Json.encodeToJsonElement(listOf(session) + additionalSessions))
            }.toString()
        }
        return AccountStore(platform, httpClientFactory = ::client)
    }

    private fun client() = HttpClient(MockEngine { request ->
        check(request.url.host == INSTANCE)
        val path = request.url.encodedPath
        connectionFailure?.let { failure ->
            if (path == "/api/v2/notifications/unread_count") failure.complete(Unit)
            if (path == "/api/v2/notifications/unread_count" || path == "/api/v1/timelines/home")
                throw IllegalStateException("Offline")
        }
        val body = when (path) {
            "/api/v2/instance" -> metadata?.await() ?: PUBLIC_TIMELINES
            "/api/v1/accounts/1", "/api/v1/accounts/verify_credentials" -> Json.encodeToString(account.value)
            "/api/v1/timelines/home" -> {
                val firstPage = request.url.parameters["max_id"] == null
                if (firstPage) homeRefreshes.incrementAndGet()
                Json.encodeToString(posts.value.takeIf { firstPage }.orEmpty())
            }
            "/api/v1/statuses/42" -> Json.encodeToString(parentPost?.await() ?: posts.value.single())
            "/api/v1/statuses/42/context" -> "{}"
            "/api/v1/polls/9/votes" -> {
                check(request.method == HttpMethod.Post)
                val choices = parseQueryString(request.body.toByteArray().decodeToString())
                    .getAll("choices[]").orEmpty().map(String::toInt)
                val post = posts.value.single()
                val poll = checkNotNull(post.poll).copy(voted = true, ownVotes = choices)
                posts.value = listOf(post.copy(poll = poll))
                Json.encodeToString(poll)
            }
            "/api/v1/accounts/1/statuses" -> Json.encodeToString(
                posts.value.takeUnless { request.url.parameters["pinned"] == "true" ||
                    request.url.parameters["max_id"] != null }.orEmpty()
            )
            "/api/v1/statuses" -> {
                check(request.method == HttpMethod.Post)
                check(request.headers[HttpHeaders.Authorization] == "Bearer offline-test-token")
                val values = parseQueryString(request.body.toByteArray().decodeToString())
                val post = Status(
                    id = "42",
                    account = account.value,
                    content = values["status"]!!,
                    visibility = values["visibility"]!!,
                )
                posts.value = listOf(post)
                Json.encodeToString(post)
            }
            "/api/v1/accounts/update_credentials" -> {
                check(request.method == HttpMethod.Patch)
                check(request.headers[HttpHeaders.Authorization] == "Bearer offline-test-token")
                val payload = request.body.toByteArray().decodeToString()
                if (request.body.contentType == ContentType.Application.Json) {
                    val source = Json.parseToJsonElement(payload).jsonObject.getValue("source").jsonObject
                    val language = source.getValue("language").jsonPrimitive.content
                    account.value = account.value.copy(source = AccountSource(language = language))
                } else {
                    val displayNameHeader = Regex("name=\"?display_name\"?").find(payload)!!
                    val value = payload.substring(displayNameHeader.range.last + 1)
                        .substringAfter("\r\n\r\n").substringBefore("\r\n")
                    check(value.isNotBlank())
                    account.value = account.value.copy(displayName = value)
                }
                Json.encodeToString(account.value)
            }
            "/api/v2/notifications/unread_count" -> """{"count":0}"""
            "/api/v1/preferences" -> buildJsonObject {
                put("posting:default:language", account.value.source?.language)
            }.toString()
            "/api/v1/markers" -> "{}"
            "/api/v1/streaming" -> return@MockEngine respond("{}", HttpStatusCode.ServiceUnavailable)
            else -> "[]"
        }
        respond(body, headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
    })
}
