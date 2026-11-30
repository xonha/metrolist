package com.metrolist.shared.settings

import com.metrolist.innertubex.InnerTube
import com.metrolist.shared.api.YouTubeRepository
import com.metrolist.shared.constants.DeviceConnectAccountKeyCacheKey
import com.metrolist.shared.deviceconnect.AccountIdentity
import com.metrolist.shared.deviceconnect.DeviceConnectAccountKey
import com.metrolist.shared.deviceconnect.toBase64
import com.metrolist.shared.utils.OsUtil
import com.russhwolf.settings.MapSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CredentialPersistenceTest {
    @Test
    fun failedAccountKeyWriteResumesOwnCreationAndOnlyResetOverwritesAnInvalidKey() =
        withAccountKeyPlaylistFixture(emptyMap()) { keys, fixture ->
            val identity = AccountIdentity.snapshot()
            fixture.failWrites = true
            assertFailsWith<IllegalStateException> { keys.resolve(identity) }
            assertEquals(listOf(""), fixture.descriptions.values.toList())
            assertEquals(listOf("Metrolist"), fixture.titles.values.toList())
            fixture.failWrites = false
            val recovered = keys.resolve(identity, forceRefresh = true)
            assertEquals(32, recovered.size)
            assertEquals(1, fixture.descriptions.size)
            keys.clearLocal()
            assertContentEquals(recovered, keys.resolve(identity, forceRefresh = true))
            val id = fixture.descriptions.keys.single()
            fixture.descriptions[id] = "metrolist-device-connect-account-v1/key/invalid"
            assertFailsWith<IllegalStateException> { keys.resolve(identity, forceRefresh = true) }
            assertEquals(1, fixture.descriptions.size)
            val reset = keys.reset(identity)
            assertContentEquals(reset, keys.resolve(identity, forceRefresh = true))
            assertFalse(recovered.contentEquals(reset))
        }

    @Test
    fun userPlaylistsNamedMetrolistAreNeverUsedAndTheKeyPlaylistTakesTheFallbackName() =
        withAccountKeyPlaylistFixture(mapOf("PLuser" to ("Metrolist" to ""), "PLuser2" to ("Metrolist" to "My songs"))) {
            keys,
            fixture,
            ->
            val identity = AccountIdentity.snapshot()
            val key = keys.resolve(identity, forceRefresh = true)
            assertEquals(32, key.size)
            assertEquals("", fixture.descriptions.getValue("PLuser"))
            assertEquals("My songs", fixture.descriptions.getValue("PLuser2"))
            val created =
                fixture.titles
                    .filterValues { it == "metrolist-device-connect" }
                    .keys
                    .single()
            assertTrue(fixture.descriptions.getValue(created).endsWith(key.toBase64()))
            keys.reset(identity)
            assertEquals("", fixture.descriptions.getValue("PLuser"))
            assertEquals("My songs", fixture.descriptions.getValue("PLuser2"))
        }

    @Test
    fun legacyKeyPlaylistIsRenamedAndResetRotatesEveryValidDuplicate() {
        val legacyKey = ByteArray(32) { 1 }.toBase64()
        val otherKey = ByteArray(32) { 2 }.toBase64()
        val prefix = "metrolist-device-connect-account-v1/key/"
        withAccountKeyPlaylistFixture(
            mapOf(
                "PLaaa" to ("metrolist-device-connect-account-v1" to "$prefix$legacyKey"),
                "PLzzz" to ("metrolist-device-connect" to "$prefix$otherKey"),
            ),
        ) { keys, fixture ->
            val identity = AccountIdentity.snapshot()
            assertEquals(legacyKey, keys.resolve(identity, forceRefresh = true).toBase64())
            assertEquals("Metrolist", fixture.titles.getValue("PLaaa"))
            // A valid duplicate must rotate too; otherwise deleting the canonical marker revives the old key.
            val rotated = keys.reset(identity).toBase64()
            assertEquals("$prefix$rotated", fixture.descriptions.getValue("PLaaa"))
            assertEquals("$prefix$rotated", fixture.descriptions.getValue("PLzzz"))
            fixture.privacy = "PUBLIC"
            assertFailsWith<IllegalStateException> { keys.reset(identity) }
            assertFailsWith<IllegalStateException> { keys.resolve(identity, forceRefresh = true) }
            assertEquals("$prefix$rotated", fixture.descriptions.getValue("PLaaa"))
        }
    }

    private class AccountKeyPlaylistFixture(
        initial: Map<String, Pair<String, String>>,
    ) {
        val titles = initial.mapValues { it.value.first }.toMutableMap()
        val descriptions = initial.mapValues { it.value.second }.toMutableMap()
        var failWrites = false
        var privacy = "PRIVATE"

        fun library(): String {
            val items =
                titles.entries.joinToString(",") { (id, title) ->
                    """
                    {"musicTwoRowItemRenderer":{
                      "title":{"runs":[{"text":${Json.encodeToString(title)}}]},
                      "navigationEndpoint":{"browseEndpoint":{"browseId":"VL$id"}}
                    }}
                    """
                }
            return """{"contents":{"sectionListRenderer":{"contents":[{"gridRenderer":{"items":[$items]}}]}}}"""
        }

        fun playlist(id: String): String {
            val description = Json.encodeToString(descriptions.getValue(id))
            val title = Json.encodeToString(titles.getValue(id))
            // Reduced owner/private edit-header fixture, matching PlaylistHeaderTest's upstream recording.
            return """
                {"header":{"musicEditablePlaylistDetailHeaderRenderer":{"editHeader":{"musicPlaylistEditHeaderRenderer":{
                  "privacy":"$privacy",
                  "playlistId":"$id",
                  "title":{"runs":[{"text":$title}]},
                  "description":{"runs":[{"text":$description}]}
                }}}}}
                """
        }
    }

    private fun withAccountKeyPlaylistFixture(
        initial: Map<String, Pair<String, String>>,
        block: suspend (DeviceConnectAccountKey, AccountKeyPlaylistFixture) -> Unit,
    ) = runBlocking {
        val fixture = AccountKeyPlaylistFixture(initial)
        val previous = Settings.sharedOverrideForTest()
        val settings =
            Settings(MapSettings()).apply {
                innerTubeCookie = "SAPISID=account-key-fixture"
                dataSyncId = "account-key-fixture-account"
            }
        val client =
            HttpClient(
                MockEngine { request ->
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    val response =
                        when (request.url.encodedPath.substringAfterLast('/')) {
                            "create" -> {
                                assertEquals("PRIVATE", body["privacyStatus"]?.jsonPrimitive?.content)
                                val id = "PLcreated${fixture.descriptions.size}"
                                fixture.titles[id] = checkNotNull(body["title"]).jsonPrimitive.content
                                fixture.descriptions[id] = ""
                                """{"playlistId":"$id"}"""
                            }

                            "edit_playlist" -> {
                                if (fixture.failWrites) {
                                    return@MockEngine respond(
                                        "{}",
                                        HttpStatusCode.ServiceUnavailable,
                                        headersOf(HttpHeaders.ContentType, "application/json"),
                                    )
                                }
                                val id = checkNotNull(body["playlistId"]).jsonPrimitive.content
                                val action = checkNotNull(body["actions"]).jsonArray.single().jsonObject
                                action["playlistDescription"]?.let { fixture.descriptions[id] = it.jsonPrimitive.content }
                                action["playlistName"]?.let { fixture.titles[id] = it.jsonPrimitive.content }
                                """{"status":"STATUS_SUCCEEDED"}"""
                            }

                            "browse" -> {
                                val id = checkNotNull(body["browseId"]).jsonPrimitive.content
                                if (id == "FEmusic_liked_playlists") fixture.library() else fixture.playlist(id.removePrefix("VL"))
                            }

                            else -> {
                                error("Unexpected playlist fixture endpoint")
                            }
                        }
                    respond(response, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                },
            ) { install(ContentNegotiation) { json() } }
        val tube =
            InnerTube(client, retryDelay = {}).apply {
                replaceSession(settings.innerTubeCookie, null, settings.dataSyncId, settings.innerTubeAuthUser, true)
            }
        Settings.replaceSharedForTest(settings)
        try {
            block(DeviceConnectAccountKey(YouTubeRepository(tube)), fixture)
        } finally {
            Settings.replaceSharedForTest(previous)
            tube.close()
            client.close()
        }
    }

    @Test
    fun accountLinkKeyStaysInSecretStorageAndOutOfBackupsAndClearsOnAccountChanges() {
        val directory = createTempDirectory("metrolist-account-link-key").toFile()
        try {
            val settingsFile = File(directory, "settings.properties")
            val secrets = UnavailableSecretStore(File(directory, "secrets.properties"), RuntimeException("test"))
            val backing = DesktopFileSettings(settingsFile, Properties(), secrets)
            val settings = Settings(backing)
            settings.deviceConnectAccountKeyCache = "account-key-sentinel"
            settings.flush()
            assertEquals("account-key-sentinel", secrets.get(DeviceConnectAccountKeyCacheKey))
            assertFalse(settingsFile.readText().contains("account-key-sentinel"))
            assertFalse(settings.exportBackupSettings().entries.any { it.key == DeviceConnectAccountKeyCacheKey })
            settings.innerTubeCookie = "SAPISID=changed"
            assertEquals("", settings.deviceConnectAccountKeyCache)
            settings.deviceConnectAccountKeyCache = "account-key-sentinel"
            settings.dataSyncId = "different-account"
            assertEquals("", settings.deviceConnectAccountKeyCache)
            settings.deviceConnectAccountKeyCache = "account-key-sentinel"
            settings.innerTubeAuthUser = "1"
            assertEquals("", settings.deviceConnectAccountKeyCache)
            settings.deviceConnectAccountKeyCache = "account-key-sentinel"
            settings.applyStringBatch(mapOf("innerTubeCookie" to "", "dataSyncId" to ""))
            assertEquals("", settings.deviceConnectAccountKeyCache)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun startupDeadlineKeepsTimedOutLinuxCredentialsPendingForRecovery() {
        val directory = Files.createTempDirectory("metrolist-startup-deadline").toFile()
        try {
            val store =
                withStartupCredentialDeadline(timeoutMs = 0L) {
                    LinuxSecretServiceStore(
                        File(directory, "secrets.properties"),
                        secretToolPath = "/bin/sh",
                        runCommand = { _, _ -> runCredentialCommand(listOf("/bin/sh", "-c", "printf 'innerTubeCookie=recovered\\n'")) },
                    )
                }
            assertTrue(store.isPending)
            assertTrue(store.recover())
            assertFalse(store.isPending)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun missingSecretToolKeepsOwnerOnlyFallbackAvailable() {
        val directory = createTempDirectory("metrolist-missing-secret-tool").toFile()
        try {
            val file = File(directory, "secrets.properties").apply { writeText("innerTubeCookie=fallback\n") }
            val store =
                runCatching {
                    LinuxSecretServiceStore(file, secretToolPath = null, findSecretTool = { null }, runCommand = {
                        _,
                        _,
                        ->
                        error("must not run")
                    })
                }.getOrElse { UnavailableSecretStore(file, it) }
            assertEquals("fallback", store.get("innerTubeCookie"))
            store.put("visitorData", "local")
            store.flush()
            assertEquals("local", UnavailableSecretStore(file, RuntimeException("test")).get("visitorData"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun failedLookupWithNoSecretServiceKeepsFallbackAvailable() {
        val directory = createTempDirectory("metrolist-no-secret-service").toFile()
        try {
            val file = File(directory, "secrets.properties").apply { writeText("innerTubeCookie=fallback\n") }
            val store =
                runCatching {
                    LinuxSecretServiceStore(
                        file,
                        secretToolPath = "secret-tool",
                        runCommand = { _, _ -> CredentialCommandResult(1, "", "D-Bus service unavailable") },
                    )
                }.getOrElse { UnavailableSecretStore(file, it) }
            assertEquals("fallback", store.get("innerTubeCookie"))
            store.put("visitorData", "local")
            store.flush()
            assertEquals("local", UnavailableSecretStore(file, RuntimeException("test")).get("visitorData"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun lockedLookupRecoversCachedSettingsAfterUnlock() {
        val directory = createTempDirectory("metrolist-locked-keyring").toFile()
        try {
            var lookupCount = 0
            var payload = "innerTubeCookie=recovered\n"
            val store =
                LinuxSecretServiceStore(
                    File(directory, "secrets.properties"),
                    secretToolPath = "secret-tool",
                    runCommand = { command, input ->
                        when (command[1]) {
                            "lookup" -> {
                                lookupCount++
                                if (lookupCount == 1) {
                                    CredentialCommandResult(1, "", "keyring locked")
                                } else {
                                    CredentialCommandResult(0, payload, "")
                                }
                            }

                            "store" -> {
                                payload = input
                                CredentialCommandResult(0, "", "")
                            }

                            else -> {
                                error("unexpected command")
                            }
                        }
                    },
                )
            val public =
                Properties().apply {
                    setProperty("desktopLegacySecretCleanupV2", "true")
                    setProperty("desktopLegacyPreferencesMigrated", "true")
                    setProperty("desktopAutoCacheDefaultDisabledV1", "true")
                    setProperty("lastfmSession", "legacy")
                }
            val backing = DesktopFileSettings(File(directory, "settings.properties"), public, store)
            val settings = Settings(backing)
            assertEquals("", settings.innerTubeCookie)
            assertEquals("", settings.lastFmSession)
            assertTrue(store.isPending)
            backing.putString("visitorData", "while-locked")
            assertTrue(File(directory, "secrets.properties").readText().contains("visitorData=while-locked"))
            assertEquals(true, backing.recoverSecrets(settings::finishPendingSecretMigrations))
            assertEquals("while-locked", backing.getStringOrNull("visitorData"))
            assertTrue(File(directory, "secrets.properties").exists())
            backing.putString("visitorData", "after-recovery")
            settings.refreshStoredValues()
            assertEquals("recovered", settings.innerTubeCookie)
            assertEquals("legacy", settings.lastFmSession)
            assertEquals("recovered", backing.getStringOrNull("innerTubeCookie"))
            assertNull(backing.recoverSecrets())
            assertFalse(File(directory, "secrets.properties").exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun fallbackMigrationWaitsForSuccessfulSecretServiceWrite() {
        val directory = createTempDirectory("metrolist-keyring-migration").toFile()
        try {
            val file = File(directory, "secrets.properties").apply { writeText("innerTubeCookie=fallback\n") }
            var lookupCount = 0
            var storeCount = 0
            var storedPayload = ""
            var keyringPayload = "innerTubeCookie=secure\naccountName=existing\n"
            val store =
                LinuxSecretServiceStore(
                    file,
                    secretToolPath = "secret-tool",
                    runCommand = { command, input ->
                        when (command[1]) {
                            "lookup" -> {
                                lookupCount++
                                if (lookupCount == 1) {
                                    CredentialCommandResult(1, "", "keyring locked")
                                } else {
                                    CredentialCommandResult(
                                        0,
                                        keyringPayload,
                                        "",
                                    )
                                }
                            }

                            "store" -> {
                                storeCount++
                                storedPayload = input
                                if (storeCount > 1) keyringPayload = input
                                CredentialCommandResult(if (storeCount == 1) 1 else 0, "", "")
                            }

                            else -> {
                                error("unexpected command")
                            }
                        }
                    },
                )
            val settings = DesktopFileSettings(File(directory, "settings.properties"), Properties(), store)
            settings.putString("innerTubeCookie", "replacement")
            assertTrue(file.readText().contains("innerTubeCookie=replacement"))
            assertFalse(store.recover())
            assertTrue(file.readText().contains("innerTubeCookie=replacement"))
            assertFalse(store.isPending)
            assertEquals("existing", store.get("accountName"))
            assertTrue(store.recover())
            assertFalse(file.exists())
            assertEquals("replacement", store.get("innerTubeCookie"))
            assertEquals("existing", store.get("accountName"))
            assertTrue(storedPayload.contains("innerTubeCookie=replacement"))
            assertTrue(storedPayload.contains("accountName=existing"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun credentialProcessesDrainBothStreamsWhileWritingInput() {
        assumeTrue(File("/bin/sh").canExecute())
        val input = "credential payload\n".repeat(20_000)
        val result = runCredentialCommand(listOf("/bin/sh", "-c", "head -c 262144 /dev/zero >&2; cat"), input, 5_000)
        assertEquals(0, result.exit)
        assertEquals(input, result.output)
        assertEquals(262144, result.error.length)
    }

    @Test
    fun credentialCancellationKillsTheProcessWithBlockedStdin() {
        assumeTrue(File("/bin/sh").canExecute())
        val directory = createTempDirectory("metrolist-credential-cancellation").toFile()
        val pidFile = File(directory, "pid")
        val command =
            FutureTask {
                assertFailsWith<IllegalStateException> {
                    runCredentialCommand(
                        listOf("/bin/sh", "-c", "echo $$ > \"$1.tmp\"; mv \"$1.tmp\" \"$1\"; while :; do :; done", "test", pidFile.path),
                        input = "x".repeat(1_000_000),
                    )
                }
            }
        val worker = Thread(command)
        try {
            directory.toPath().fileSystem.newWatchService().use { watcher ->
                directory.toPath().register(watcher, ENTRY_CREATE)
                worker.start()
                while (!pidFile.exists()) {
                    val key = assertNotNull(watcher.poll(30, TimeUnit.SECONDS), "Credential process did not start")
                    key.pollEvents()
                    key.reset()
                }
                worker.interrupt()
                command.get(30, TimeUnit.SECONDS)
            }
            val process = ProcessHandle.of(pidFile.readText().trim().toLong())
            if (process.isPresent) {
                process.get().onExit().get(30, TimeUnit.SECONDS)
                assertFalse(process.get().isAlive)
            }
        } finally {
            worker.interrupt()
            worker.join(30_000)
            directory.deleteRecursively()
        }
    }

    @Test
    fun settingsReadersRemainAvailableAndFailedSecretWritesRollBack() {
        val directory = createTempDirectory("metrolist-secret-lock").toFile()
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val backing = UnavailableSecretStore(File(directory, "secrets.properties"), RuntimeException("test"))
        backing.put("innerTubeCookie", "previous")
        val store =
            object : SecretStore by backing {
                override fun flush() {
                    writing.countDown()
                    check(release.await(60, TimeUnit.SECONDS))
                    error("test write failure")
                }
            }
        val settings = DesktopFileSettings(File(directory, "settings.properties"), Properties(), store)
        var reader: Thread? = null
        val writer =
            thread(isDaemon = true) {
                try {
                    settings.putString("innerTubeCookie", "replacement")
                } catch (error: Throwable) {
                    failure.set(error)
                }
            }
        try {
            assertTrue(writing.await(5, TimeUnit.SECONDS))
            val read = CountDownLatch(1)
            reader =
                thread(isDaemon = true) {
                    assertEquals("previous", settings.getStringOrNull("innerTubeCookie"))
                    settings.putString("theme", "dark")
                    read.countDown()
                }
            assertTrue(read.await(30, TimeUnit.SECONDS), "Settings monitor blocked behind credential IO")
            reader.join()
            release.countDown()
            writer.join(5_000)
            assertNotNull(failure.get())
            assertEquals("previous", settings.getStringOrNull("innerTubeCookie"))
            assertEquals("previous", backing.get("innerTubeCookie"))
            settings.flush()
        } finally {
            release.countDown()
            writer.join(5_000)
            reader?.join(30_000)
            directory.deleteRecursively()
        }
    }

    @Test
    fun unreadableWindowsStoreIsPreservedBeforeReplacementAndBackupsAreUnique() {
        val directory = createTempDirectory("metrolist-windows-secrets").toFile()
        try {
            val file = File(directory, "secrets.properties")
            val original = byteArrayOf(1, 2, 3, 4)
            repeat(2) {
                file.writeBytes(original)
                val store = WindowsEncryptedSecretStore(file, encrypt = { it }, decrypt = { error("DPAPI unavailable") })
                assertTrue(store.keys().isEmpty())
                store.put("innerTubeCookie", "new session")
                store.flush()
                assertTrue(file.readText().contains("new session"))
            }
            val backups = directory.listFiles()!!.filter { it.extension == "bak" }
            assertEquals(2, backups.size)
            backups.forEach { assertContentEquals(original, it.readBytes()) }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun windowsDpapiRoundTripsAllCredentialsAcrossRepeatedWrites() {
        assumeTrue(OsUtil.isWindows)
        val directory = createTempDirectory("metrolist-dpapi").toFile()
        try {
            val file = File(directory, "secrets.properties")
            val store = WindowsEncryptedSecretStore(file)
            store.put("innerTubeCookie", "retained")
            repeat(20) {
                store.put("visitorData", it.toString())
                store.flush()
                val restored = WindowsEncryptedSecretStore(file)
                assertEquals("retained", restored.get("innerTubeCookie"))
                assertEquals(it.toString(), restored.get("visitorData"))
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
