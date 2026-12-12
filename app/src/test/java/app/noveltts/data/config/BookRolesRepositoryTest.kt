package app.noveltts.data.config

import app.noveltts.data.backup.RestoreTransaction
import app.noveltts.domain.BookCharacter
import app.noveltts.domain.BookLibrary
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.BookVoiceMode
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookRolesRepositoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val a = "noveltts:p:fake:a"
    private val b = "noveltts:p:fake:b"
    private val usable get() = setOf(a, b)
    private fun repo() = BookRolesRepository(File(folder.root, "config"))
    private fun created(repository: BookRolesRepository = repo(), id: String = "first"): BookRoleProfile =
        repository.create(BookRoleProfile(id, "同名书", listOf(a, b))).books.last()
    private fun failure(action: () -> Unit) { assertTrue(runCatching(action).isFailure) }

    @Test
    fun bindingsSelectionOverridesMergeAndAliasesPersistAcrossReopen() {
        val r = repo()
        val book = created(r)
        val saved = r.saveCharacter(book, BookCharacter("c", "易心"), usable).books.single()
        val selected = r.select(book.id, r.load().revision, usable)
        assertEquals(a, repo().load().activeBook!!.characters.single().voiceId)
        val updated = r.update(saved, "改名", listOf(b), setOf(b)).activeBook!!
        assertEquals(a, updated.characters.single().voiceId)
        assertEquals(updated, repo().prepare(usable).activeBook)
        assertNotEquals(selected.revision, r.load().revision)

        val r2 = BookRolesRepository(Files.createTempDirectory("book-merge").toFile())
        var b2 = r2.create(BookRoleProfile("first", "书", listOf(a, b))).books.single()
        b2 = r2.saveCharacter(b2, BookCharacter("one", "易心", listOf("阿易"), a), usable).books.single()
        b2 = r2.saveCharacter(b2, BookCharacter("two", "许山", listOf("小山"), b), usable).books.single()
        val merged = r2.mergeCharacters(b2, "one", "two").books.single().characters.single()
        assertEquals("two", merged.id)
        assertEquals(b, merged.voiceId)
        assertEquals(listOf("小山", "易心", "阿易"), merged.aliases)

        failure { r2.saveCharacter(r2.load().books.single(), BookCharacter("three", "阿易"), usable) }
        val otherBook = r2.create(BookRoleProfile("second", "书2", listOf(a, b))).books.last()
        r2.saveCharacter(otherBook, BookCharacter("three", "阿易"), usable)
        r2.select("first", r2.load().revision, usable)
        val afterDelete = r2.delete(r2.load().books.first())
        assertEquals("", afterDelete.activeBookId)
        assertEquals(1, afterDelete.books.size)
    }

    @Test
    fun optimisticConcurrencyIdempotentPrepareRecoveryAndTransactionRollback() {
        val r = repo()
        val original = created(r)
        val revision = r.load().revision
        r.saveCharacter(original, BookCharacter("c", "易心"), usable)
        val before = r.load()
        failure { r.update(original, "过期", emptyList(), usable) }
        failure { r.delete(original) }
        failure { r.select(original.id, revision, usable) }
        failure { r.restore(BookLibrary(), revision) }
        assertEquals(before, r.load())

        val rConc = BookRolesRepository(Files.createTempDirectory("book-conc").toFile())
        val initial = rConc.create(BookRoleProfile("first", "书", listOf(a, b))).books.single()
        val pending = rConc.saveCharacter(initial, BookCharacter("c", "易心"), emptySet())
        rConc.select(initial.id, pending.revision, emptySet())
        val executor = Executors.newFixedThreadPool(4)
        try {
            val results = (1..16).map { executor.submit<BookLibrary> { rConc.prepare(usable) } }.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, results.map { it.revision }.distinct().size)
            assertTrue(results.all { it.activeBook!!.characters.single().voiceId == a })
        } finally {
            executor.shutdownNow()
        }

        val rRec = BookRolesRepository(Files.createTempDirectory("book-rec").toFile())
        val recBook = rRec.create(BookRoleProfile("first", "原名", listOf(a))).books.single()
        rRec.update(recBook, "改后", listOf(a), usable)
        val bytes = rRec.files().map { it.readBytes() }
        val txRoot = rRec.files().first().parentFile!!
        val transaction = RestoreTransaction(txRoot, File(txRoot, "journal"))
        failure { transaction.run(rRec.files()) { rRec.restore(BookLibrary(), rRec.load().revision); error("injected") } }
        rRec.files().forEachIndexed { index, file -> assertArrayEquals(bytes[index], file.readBytes()) }

        val staleFingerprint = rRec.recoveryFingerprint()
        rRec.update(rRec.load().books.single(), "再改", listOf(a), usable)
        rRec.files().first().writeText("broken")
        failure { rRec.load() }
        failure { rRec.recoverBackup(staleFingerprint) }
        val recovered = rRec.recoverBackup(rRec.recoveryFingerprint())
        assertEquals("改后", recovered.books.single().name)
        assertFalse(File(Files.createTempDirectory("book-atomic").toFile(), "book-roles.json.bak").also {
            BookRolesRepository(it.parentFile!!).create(BookRoleProfile("new", "新书"), select = true)
        }.exists())
    }

    @Test
    fun characterCandidatesDiscoveryIgnoreConfirmAndAutoAdopt() {
        val voice = "noveltts:pack:engine:one"
        val r = BookRolesRepository(Files.createTempDirectory("candidates").toFile())
        val book = r.create(BookRoleProfile(name = "book", voicePool = listOf(voice), discoverCharacters = true), true).activeBook!!

        val originalLib = BookLibrary(listOf(BookRoleProfile(name = "book")))
        val encoded = JSONObject(BookLibraryJson.encode(originalLib))
        encoded.getJSONArray("books").getJSONObject(0).apply {
            remove("discoverCharacters"); remove("candidates"); remove("ignoredNames")
        }
        assertEquals(originalLib, BookLibraryJson.decode(encoded.toString()))

        val first = r.recordCandidates(book, "张三说：“出发。”")!!.activeBook!!
        assertTrue(first.characters.isEmpty())
        assertEquals(first, r.recordCandidates(first, "张三说：“出发。”")!!.activeBook)
        assertNull(r.recordCandidates(book, "张三说：“过期。”"))

        val ignored = r.ignoreCandidate(first, "张三").activeBook!!
        assertTrue(r.recordCandidates(ignored, "张三说：“又来了。”")!!.activeBook!!.candidates.isEmpty())
        val reset = r.resetIgnored(ignored).activeBook!!
        assertEquals("张三", r.recordCandidates(reset, "张三说：“出发。”")!!.activeBook!!.candidates.single().name)

        val autoRepo = BookRolesRepository(Files.createTempDirectory("auto-adopt").toFile())
        val existing = listOf(BookCharacter(name = "沈砚", voiceId = voice), BookCharacter(name = "账房先生", voiceId = voice))
        autoRepo.create(BookRoleProfile(name = "fixture", voicePool = listOf(voice), discoverCharacters = true, autoAdoptCharacters = true), true)
        existing.forEach { autoRepo.saveCharacter(autoRepo.load().activeBook!!, it, setOf(voice)) }
        val text = requireNotNull(javaClass.getResource("/samples/mansion-discovery.txt")).readText()
        text.lineSequence().map(String::trim).filter(String::isNotEmpty).forEach { paragraph ->
            autoRepo.recordCompletedCandidates(autoRepo.load().activeBook, "　　$paragraph", setOf(voice))
        }
        val saved = autoRepo.load().activeBook!!
        assertEquals(listOf("沈砚", "账房先生", "叔父", "伯母", "陈嬷嬷"), saved.characters.map { it.name })
        assertTrue(saved.candidates.isEmpty())
        assertTrue(saved.characters.drop(2).all { it.voiceMode == BookVoiceMode.POOL && it.voiceId == voice })

        // Global active AUTO roles must not be auto-adopted into book pool to hijack their voice
        val globalRoles = app.noveltts.domain.RuleSet(items = listOf(
            app.noveltts.domain.RoleRule(
                id = "hero", name = "主角", pattern = "陆离|阿离", voiceIds = listOf(voice),
                matchScope = app.noveltts.domain.RoleMatchScope.AUTO, enabled = true,
            ),
            app.noveltts.domain.RoleRule(
                id = "disabled", name = "小智", pattern = "小智", voiceIds = listOf(voice),
                matchScope = app.noveltts.domain.RoleMatchScope.AUTO, enabled = false,
            ),
        ))
        val excluded = app.noveltts.domain.RoleAliases.activeGlobalNames(globalRoles)
        assertEquals(setOf("主角", "陆离", "阿离"), excluded)
        autoRepo.recordCompletedCandidates(
            autoRepo.load().activeBook,
            "陆离也说道：“出发。”\n小智惊讶地问道：“去哪？”",
            setOf(voice),
            excludedNames = excluded,
        )
        val afterGlobal = autoRepo.load().activeBook!!
        assertTrue(afterGlobal.characters.none { it.name == "陆离" || it.name == "陆离也" })
        assertTrue(afterGlobal.characters.any { it.name == "小智" })

        // Staged auto-adoption (Option A): Tier-S adopts on 1st hit; Tier-B (non-surname / occupation) adopts on 2nd distinct quote;
        // known characters anchor modifiers like 陆野硬气 so no duplicate character is created.
        val stagedRepo = BookRolesRepository(Files.createTempDirectory("staged-adopt").toFile())
        stagedRepo.create(BookRoleProfile(name = "staged", voicePool = listOf(voice), discoverCharacters = true, autoAdoptCharacters = true), true)
        stagedRepo.recordCompletedCandidates(stagedRepo.load().activeBook, "陆野道：“你好。”\n铁旋笑道：“欢迎！”\n教职工提醒道：“上课了。”", setOf(voice))
        val afterFirst = stagedRepo.load().activeBook!!
        assertEquals(listOf("陆野"), afterFirst.characters.map { it.name })
        assertEquals(setOf("铁旋", "教职工"), afterFirst.candidates.map { it.name }.toSet())

        // Second distinct quote promotes Tier-B; 陆野硬气 is anchored to known 陆野 and ignored.
        stagedRepo.recordCompletedCandidates(stagedRepo.load().activeBook, "陆野硬气道：“买！”\n铁旋答道：“来战吧！”\n教职工出声道：“明天比赛。”", setOf(voice))
        val afterSecond = stagedRepo.load().activeBook!!
        assertEquals(listOf("陆野", "铁旋", "教职工"), afterSecond.characters.map { it.name })
        assertTrue(afterSecond.candidates.isEmpty())
    }
}
