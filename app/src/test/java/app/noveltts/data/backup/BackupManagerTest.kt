package app.noveltts.data.backup

import app.noveltts.audio.ChapterSfxPreset
import app.noveltts.data.config.BookLibraryJson
import app.noveltts.data.config.BookRolesRepository
import app.noveltts.data.config.ReadingProfile
import app.noveltts.data.config.ReadingProfiles
import app.noveltts.data.config.RuleImportStrategy
import app.noveltts.data.config.RulesImport
import app.noveltts.data.settings.SettingsStore
import app.noveltts.domain.BookCharacter
import app.noveltts.domain.BookLibrary
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.BookVoiceMode
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.RuleSet
import app.noveltts.domain.UnattributedPolicy
import java.time.Instant
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupManagerTest {

    private val voiceA = "noveltts:p:f:a"
    private val voiceB = "noveltts:p:f:b"
    private val groups = listOf(RuleGroup.DEFAULT, RuleGroup(id = "g1", name = "主角", order = 200))

    private fun roleSet(): RuleSet<RoleRule> = RuleSet(
        groups = groups,
        items = listOf(RoleRule(id = "r1", name = "林越", pattern = "林越|阿越", voiceIds = listOf("v1"), groupId = "g1", sortIndex = 0)),
    )

    private fun replacementSet(): RuleSet<ReplacementRule> = RuleSet(
        groups = groups,
        items = listOf(ReplacementRule(id = "p1", name = "省略号", find = "...", replaceWith = "…", groupId = "g1")),
    )

    private fun settings(): Map<String, Any?> = mapOf(
        "punctuationFilter" to true,
        "maxRetryCount" to 3,
        "edgeEndpoint" to "wss://example.com/edge",
        "bgmUri" to "content://bgm/1",
        "forwardToken" to "should-not-leak",
        "unknownKey" to "忽略我",
    )

    private fun exportedJson(credentials: BackupCredentials? = null): String = BackupManager.exportJson(
        roleSet = roleSet(),
        replacementSet = replacementSet(),
        settings = settings(),
        credentials = credentials,
        exportedAt = Instant.parse("2026-11-15T12:00:00Z"),
    )

    private fun baseJson(): JSONObject = JSONObject(exportedJson())

    private fun book(id: String = "one", name: String = "同名书") = BookRoleProfile(
        id, name, listOf(voiceA, voiceB), listOf(BookCharacter("c", "易心", listOf("小易"), voiceA)),
    )

    private fun library() = BookLibrary(listOf(book()), "one")

    private fun exportBooks(books: BookLibrary? = library()) = BackupManager.exportJson(
        RuleSet(emptyList(), emptyList()), RuleSet(emptyList(), emptyList()), emptyMap(), bookLibrary = books,
    )

    private fun previewBooks(books: BookLibrary? = library()) = BackupManager.previewRestore(
        BackupManager.parse(exportBooks(books)), emptyList(), emptyList(), emptyList(), emptyList(), bookRevision = "expected",
    )

    @Test
    fun exportAndParseRoundTripCoreFieldsSettingsWhitelistAndCredentials() {
        val root = baseJson()
        assertEquals(BackupManager.SCHEMA, root.getInt("schema"))
        assertEquals("2026-11-15T12:00:00Z", root.getString("exportedAt"))
        assertEquals("1.0.0", root.getString("appVersion"))
        assertFalse(root.has("credentials"))
        assertFalse(JSONObject(exportedJson(BackupCredentials())).has("credentials"))

        val settingsJson = root.getJSONObject("settings")
        assertTrue(settingsJson.getBoolean("punctuationFilter"))
        assertEquals(3, settingsJson.getInt("maxRetryCount"))
        assertFalse(settingsJson.has("edgeEndpoint"))
        assertFalse(settingsJson.has("bgmUri"))
        assertFalse(settingsJson.has("forwardToken"))
        assertFalse(settingsJson.has("unknownKey"))

        val parsed = BackupManager.parse(root.toString())
        assertEquals("2026-11-15T12:00:00Z", parsed.exportedAt)
        assertEquals(1, JSONObject(parsed.rolesJson).getJSONArray("items").length())
        assertEquals(1, JSONObject(parsed.replacementsJson).getJSONArray("items").length())
        assertEquals(2, parsed.settingsCount)
        assertNull(parsed.credentials)

        val withCreds = BackupManager.parse(exportedJson(BackupCredentials(license = "lic-9", forwardToken = "tok-9")))
        assertEquals("lic-9", withCreds.credentials?.license)
        assertEquals("tok-9", withCreds.credentials?.forwardToken)
        assertEquals("noveltts-backup-20260105.json", BackupManager.exportFileName(LocalDate.of(2026, 1, 5)))
    }

    @Test
    fun parseValidatesSchemaBlankTextAndMissingArrays() {
        assertThrows(IllegalArgumentException::class.java) { BackupManager.parse("   ") }
        assertThrows(IllegalArgumentException::class.java) {
            BackupManager.parse(baseJson().put("schema", BackupManager.SCHEMA + 1).toString())
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackupManager.parse(baseJson().also { it.remove("schema") }.toString())
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackupManager.parse(baseJson().also { it.remove("roles") }.toString())
        }
        val oldError = assertThrows(IllegalArgumentException::class.java) {
            BackupManager.parse(JSONObject(exportBooks(null)).put("schema", 1).toString())
        }
        assertTrue(oldError.message!!.contains("不再支持旧版备份"))

        val emptyArrays = JSONObject()
            .put("schema", BackupManager.SCHEMA)
            .put("exportedAt", "1970-01-01T00:00:00Z")
            .put("appVersion", "1.0.0")
            .put("roles", JSONArray())
            .put("replacements", JSONArray())
        val parsedEmpty = BackupManager.parse(emptyArrays.toString())
        assertEquals(0, JSONObject(parsedEmpty.rolesJson).getJSONArray("items").length())
        assertEquals(0, JSONObject(parsedEmpty.replacementsJson).getJSONArray("items").length())
        assertTrue(parsedEmpty.settings.isEmpty())
    }

    @Test
    fun backupCannotRedirectSpeechOrEnableNetworkListenerAndCapsSingleRuleImport() {
        val root = JSONObject(BackupManager.exportJson(RuleSet(), RuleSet(), emptyMap()))
        root.getJSONObject("settings").put("edgeEndpoint", "ws://untrusted.invalid")
            .put("forwardEnabled", true).put("forwardBind", "0.0.0.0").put("forwardPort", 8888).put("keepAwake", true)
        assertEquals(mapOf("keepAwake" to true), BackupManager.parse(root.toString()).settings)

        val rules = (0 until 1500).map { ReplacementRule(id = "r$it", name = "r$it", find = "word$it", replaceWith = "new$it", sortIndex = it) }
        val backup = BackupManager.parse(BackupManager.exportJson(RuleSet(), RuleSet(items = rules), emptyMap()))
        val preview = BackupManager.previewRestore(backup, emptyList(), emptyList(), emptyList(), emptyList())
        assertEquals(1500, preview.replacements.entries.size)
        assertEquals(1500, RulesImport.previewReplacements(backup.replacementsJson, emptyList(), emptyList()).entries.size)

        val nullCreds = JSONObject(BackupManager.exportJson(RuleSet(), RuleSet(), emptyMap()))
            .put("credentials", JSONObject().put("license", JSONObject.NULL).put("forwardToken", JSONObject.NULL))
        assertTrue(BackupManager.parse(nullCreds.toString()).credentials?.isEmpty != false)
        val nullReplacement = RulesImport.previewReplacements("""{"schema":2,"items":[{"find":"a","replaceWith":null}]}""", emptyList(), emptyList())
        assertEquals("", nullReplacement.entries.single().rule.replaceWith)
    }

    @Test
    fun chapterSfxPresetsRoundTripByNameAndUnknownPresetsUsePageTurn() {
        for (preset in ChapterSfxPreset.entries) {
            val settings = mapOf("chapterSfxPreset" to preset.name)
            val backup = BackupManager.exportJson(RuleSet(), RuleSet(), settings)
            assertEquals(settings, BackupSettings.normalize(BackupManager.parse(backup).settings))
        }
        val unknown = BackupSettings.normalize(mapOf("chapterSfxPreset" to "future"))
        assertEquals("PAGE_TURN", unknown["chapterSfxPreset"])
    }

    @Test
    fun backupSettingsNormalizeBoundsMultipliersThemeAndPolicy() {
        val limits = mapOf(
            "maxRetryCount" to (0 to 5), "requestTimeoutSec" to (10 to 180),
            "maxSegmentChars" to (100 to 1000), "silenceBetweenSegmentsMs" to (0 to 2000),
            "cacheMaxMb" to (10 to 1024), "bgmVolume" to (0 to 100),
        )
        for ((key, bounds) in limits) {
            assertEquals(mapOf(key to bounds.first), BackupSettings.normalize(mapOf(key to -1)))
            assertEquals(mapOf(key to bounds.second), BackupSettings.normalize(mapOf(key to 999999)))
            assertEquals(mapOf(key to bounds.first), BackupSettings.normalize(mapOf(key to bounds.first.toDouble())))
        }
        for (prefix in listOf("narrator", "dialogue")) {
            for ((suffix, multLimits) in mapOf("Rate" to (0.25f to 4f), "Pitch" to (0.25f to 4f), "Volume" to (0f to 1f))) {
                val key = prefix + suffix
                assertEquals(multLimits.first, BackupSettings.normalize(mapOf(key to -1.0))[key])
                assertEquals(multLimits.second, BackupSettings.normalize(mapOf(key to 10))[key])
                for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
                    assertEquals(1f, BackupSettings.normalize(mapOf(key to invalid))[key])
                }
            }
        }
        assertTrue(BackupSettings.normalize(emptyMap()).isEmpty())
        assertEquals("DARK", BackupSettings.normalize(mapOf("themeMode" to "dark"))["themeMode"])
        assertEquals(SettingsStore.DEFAULT_THEME_MODE, BackupSettings.normalize(mapOf("themeMode" to "future"))["themeMode"])
        assertEquals(UnattributedPolicy.DEFAULT.name, BackupSettings.normalize(mapOf("unattributedDialogue" to "future"))["unattributedDialogue"])

        val saved = mapOf("themeMode" to "DARK", "themeColor" to "ROSE", "pureBlackDark" to true, "keepAwake" to true,
            "bgmStopWithForward" to false, "bgmRememberPosition" to true, "forwardFreezeGuard" to true,
            "bgmPlayMode" to "SHUFFLE", "chapterSfxVolume" to 180,
            "packSpeedMultiplier" to 1.25f, "onlineServiceSpeedMultiplier" to 0.85f)
        assertTrue(SettingsStore.DEFAULT_BGM_STOP_WITH_FORWARD)
        assertFalse(SettingsStore.DEFAULT_BGM_REMEMBER_POSITION)
        assertFalse(SettingsStore.DEFAULT_FORWARD_FREEZE_GUARD)
        assertFalse("bgmRememberPosition" in BackupSettings.normalize(mapOf("bgmEnabled" to true)))
        assertFalse("bgmStopWithForward" in BackupSettings.normalize(mapOf("bgmEnabled" to true)))
        assertFalse("forwardFreezeGuard" in BackupSettings.normalize(mapOf("bgmEnabled" to true)))
        val exportedSaved = BackupManager.exportJson(RuleSet(), RuleSet(), saved)
        assertEquals(saved, BackupSettings.normalize(BackupManager.parse(exportedSaved).settings))
        // Missing pureBlackDark in older backups must stay absent so local preference is not overwritten.
        val withoutPureBlack = JSONObject(exportedSaved).apply { getJSONObject("settings").remove("pureBlackDark") }
        assertFalse("pureBlackDark" in BackupManager.parse(withoutPureBlack.toString()).settings)
        // Legacy bgmLoop/bgmDuck in old backups must be safely ignored without failing parse.
        val withLegacyBgm = JSONObject(exportedSaved).apply {
            getJSONObject("settings").put("bgmLoop", true).put("bgmDuck", true)
        }
        val parsedLegacy = BackupManager.parse(withLegacyBgm.toString()).settings
        assertFalse("bgmLoop" in parsedLegacy)
        assertFalse("bgmDuck" in parsedLegacy)
        assertEquals("SEQUENTIAL", BackupSettings.normalize(mapOf("bgmPlayMode" to "unknown"))["bgmPlayMode"])
        // Explicit JSON null on optional backup sections must be rejected as IllegalArgumentException (never raw JSONException)
        for (section in listOf("bookLibrary", "onlineServices", "genderHints")) {
            val withNull = JSONObject(exportedSaved).put(section, JSONObject.NULL)
            assertTrue(runCatching { BackupManager.parse(withNull.toString()) }.exceptionOrNull() is IllegalArgumentException)
        }
        val unknownColor = BackupManager.parse(BackupManager.exportJson(RuleSet(), RuleSet(), mapOf("themeColor" to "future"))).settings
        assertEquals(mapOf("themeColor" to "TEAL"), BackupSettings.normalize(unknownColor))
    }

    @Test
    fun previewRestoreConflictsBooksProfilesAndVoiceRemap() {
        val parsed = BackupManager.parse(exportedJson())
        val conflictPreview = BackupManager.previewRestore(parsed, groups, roleSet().items, groups, emptyList())
        assertEquals(0, conflictPreview.roles.newCount)
        assertEquals(1, conflictPreview.roles.conflictCount)
        assertEquals(1, conflictPreview.replacements.newCount)

        val original = library()
        assertEquals(original, BackupManager.parse(exportBooks(original)).bookLibrary)
        assertNull(BackupManager.parse(exportBooks(null)).bookLibrary)
        assertEquals(BookLibrary(), BackupManager.parse(exportBooks(BookLibrary())).bookLibrary)

        val bookPreview = previewBooks()
        assertEquals(listOf(voiceA, voiceB), BackupManager.missingVoiceIds(bookPreview, emptySet()))
        val mappedBooks = BackupManager.remapVoices(bookPreview, mapOf(voiceA to voiceB))
        assertEquals("expected", mappedBooks.bookRevision)
        assertEquals(listOf(voiceB), mappedBooks.backup.bookLibrary!!.books.single().voicePool)
        assertEquals(voiceB, mappedBooks.backup.bookLibrary.books.single().characters.single().voiceId)

        val role = RoleRule(name = "role", pattern = "hello", voiceIds = listOf("old"))
        val profile = ReadingProfile(
            name = "profile", narratorVoice = "old", dialogueVoice = "", systemVoice = "",
            roleGroups = listOf("default"), replacementGroups = emptyList(),
        )
        assertEquals(listOf(profile), ReadingProfiles.decode(ReadingProfiles.encode(listOf(profile))))
        val profileBackup = BackupManager.parse(
            BackupManager.exportJson(RuleSet(items = listOf(role)), RuleSet(), mapOf("narratorVoice" to "old"), profiles = listOf(profile)),
        )
        val mappedAll = BackupManager.remapVoices(
            BackupManager.previewRestore(profileBackup, emptyList(), emptyList(), emptyList(), emptyList()),
            mapOf("old" to "new"),
        )
        assertEquals(listOf("new"), mappedAll.roles.entries.single().rule.voiceIds)
        assertEquals("new", mappedAll.backup.settings["narratorVoice"])
        assertEquals("new", mappedAll.backup.profiles.single().narratorVoice)

        val json = JSONObject(BackupManager.exportJson(RuleSet(), RuleSet(), emptyMap()))
        assertTrue(BackupManager.parse(json.toString()).includesProfiles)
        json.remove("profiles")
        assertFalse(BackupManager.parse(json.toString()).includesProfiles)
    }

    @Test
    fun bookMergeAndStrictValidationEnforceBoundaries() {
        val current = library()
        val updated = book(name = "恢复版本")
        val second = book("two")
        val incoming = BookLibrary(listOf(updated, second), "two")
        val skip = BookRolesRepository.merge(current, incoming, RuleImportStrategy.SKIP)
        assertEquals(current.books.first(), skip.books.first())
        assertEquals("one", skip.activeBookId)
        val overwrite = BookRolesRepository.merge(current, incoming, RuleImportStrategy.OVERWRITE)
        assertEquals(updated, overwrite.books.first())
        val replace = BookRolesRepository.merge(current, BookLibrary(listOf(second), "two"), RuleImportStrategy.REPLACE_ALL)
        assertEquals(listOf(second), replace.books)
        assertEquals("", replace.activeBookId)

        val invalidBooks = listOf(
            current.copy(activeBookId = "missing"),
            current.copy(books = List(101) { book("b$it") }),
            current.copy(books = listOf(book().copy(voicePool = listOf(voiceA, voiceA)))),
            current.copy(books = listOf(book().copy(characters = listOf(BookCharacter("c", "x", List(17) { "alias$it" }))))),
            current.copy(books = listOf(book().copy(characters = listOf(BookCharacter("c", "x", voiceMode = BookVoiceMode.FIXED))))),
            current.copy(books = listOf(book().copy(characters = List(501) { BookCharacter("c$it", "人$it") }))),
        )
        invalidBooks.forEach { invalid -> assertTrue(runCatching { BookLibraryJson.encode(invalid) }.isFailure) }
        assertNotNull(BackupManager.parse(exportBooks()).bookLibrary)
        var deep = JSONObject()
        repeat(8) { deep = JSONObject().put("nested", deep) }
        assertTrue(runCatching { BackupManager.parse(JSONObject(exportBooks()).put("unused", deep).toString()) }.isFailure)

        val badRoot = JSONObject(BookLibraryJson.encode(current))
        badRoot.getJSONArray("books").getJSONObject(0).put("name", 12)
        assertTrue(runCatching { BookLibraryJson.decode(badRoot.toString()) }.isFailure)
    }

    @Test
    fun onlineVoiceFavoritesRoundTripBackupsAndLegacyConfig() {
        val service = app.noveltts.data.online.OnlineService(id = "service-backup").copy(
            voices = listOf(app.noveltts.data.online.ServiceVoice("voice", "remote", "Voice", favorite = true)),
        )
        val backup = BackupManager.parse(BackupManager.exportJson(
            RuleSet(emptyList(), emptyList()), RuleSet(emptyList(), emptyList()), emptyMap(),
            onlineServices = listOf(service),
        ))
        assertEquals(service, backup.onlineServices?.single())
        val legacy = JSONObject(app.noveltts.data.online.OnlineServiceJson.encode(listOf(service)))
        legacy.getJSONArray("services").getJSONObject(0).getJSONArray("voices").getJSONObject(0).remove("favorite")
        assertFalse(app.noveltts.data.online.OnlineServiceJson.decode(legacy.toString()).single().voices.single().favorite)
    }}
