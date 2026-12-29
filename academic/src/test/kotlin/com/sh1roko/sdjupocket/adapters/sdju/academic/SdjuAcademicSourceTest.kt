package com.sh1roko.sdjupocket.adapters.sdju.academic

import com.sh1roko.sdjupocket.contracts.academic.AcademicError
import com.sh1roko.sdjupocket.contracts.academic.AcademicReadGuard
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class SdjuAcademicSourceTest {
    private class Session(
        var menu: String = "[]",
        val answer: suspend (String) -> String,
    ) : SdjuAcademicSession {
        var logins = 0
        val paths = mutableListOf<String>()
        val referers = mutableListOf<String?>()
        override suspend fun login(): String {
            logins++
            return menu
        }

        override suspend fun read(path: String, referer: String?): SdjuAcademicPage {
            paths.add(path)
            referers.add(referer)
            return SdjuAcademicPage(path, answer(path))
        }
    }

    @Test fun oneLazySessionUsesSchoolMenuEntriesAndDropsQueryStrings() = runBlocking {
        val fixture = Session(
            """[{"children":[
                {"title":"考试信息","href":"https://jwgl.sdju.edu.cn/for-std/tests?ignored=1"},
                {"title":"培养方案完成情况","href":"/for-std/plan?other=2"}
            ]}]""",
        ) { path ->
            when (path) {
                "/for-std/tests" -> "暂无考试安排"
                "/for-std/plan" -> """<script>var model = {"moduleList":[]};</script>"""
                else -> error(path)
            }
        }
        var opens = 0
        val source = SdjuAcademicSource { opens++; fixture }
        assertEquals(0, opens)
        assertTrue(source.exams().isEmpty())
        assertTrue(source.plan().modules.isEmpty())
        assertEquals(1, opens)
        assertEquals(1, fixture.logins)
        assertEquals(listOf("/for-std/tests", "/for-std/plan"), fixture.paths)
        assertTrue(fixture.referers.all { it == null })
    }

    @Test fun absentAndUnusableMenuItemsUseTheKnownLocalRoute() = runBlocking {
        for (href in listOf(
            "", "https://example.invalid/for-std/exams", "http://jwgl.sdju.edu.cn/for-std/tests",
            "https://jwgl.sdju.edu.cn:8080/for-std/tests", "/home/menu", "/for-std/../login",
        )) {
            val fixture = Session("""[{"title":"考试信息","href":"$href"}]""") { "暂无考试安排" }
            SdjuAcademicSource { fixture }.exams()
            assertEquals("/for-std/exam-arrange", fixture.paths.single())
        }
    }

    @Test fun aCachedSessionCanRenewOnlyOnceAndTheNewMenuWins() = runBlocking {
        var expired = false
        val fixture = Session { if (expired && it.endsWith("exam-arrange")) throw SdjuSessionExpired() else "暂无考试" }
        val source = SdjuAcademicSource { fixture }
        source.exams()
        expired = true
        fixture.menu = """[{"title":"考试信息","href":"/for-std/reopened"}]"""
        assertTrue(source.exams().isEmpty())
        assertEquals(2, fixture.logins)
        assertEquals(listOf("/for-std/exam-arrange", "/for-std/exam-arrange", "/for-std/reopened"), fixture.paths)
    }

    @Test fun aSecondExpiryDropsTheMenuAndNeverLoops() = runBlocking {
        var expired = false
        val fixture = Session { if (expired) throw SdjuSessionExpired() else "暂无考试" }
        val source = SdjuAcademicSource { fixture }
        source.exams()
        expired = true
        assertTrue(runCatching { source.exams() }.exceptionOrNull() is AcademicError)
        assertEquals(2, fixture.logins)
        assertEquals(3, fixture.paths.size)
        assertTrue(runCatching { source.exams() }.exceptionOrNull() is AcademicError)
        assertEquals(3, fixture.logins)
        assertEquals(4, fixture.paths.size)
        expired = false
        source.exams()
        assertEquals(4, fixture.logins)
    }

    @Test fun revokedWhileWaitingForAnotherColumnNeverDispatchesAnExamRead() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val fixture = Session { path ->
            if (path.endsWith("exam-arrange")) "暂无考试安排" else {
                entered.complete(Unit)
                release.await()
                """<script>var model = {"moduleList":[]};</script>"""
            }
        }
        val source = SdjuAcademicSource { fixture }
        val plan = async { source.plan() }
        withTimeout(5_000) { entered.await() }
        val allowed = java.util.concurrent.atomic.AtomicBoolean(true)
        val guard = AcademicReadGuard { if (!allowed.get()) throw kotlinx.coroutines.CancellationException() }
        val pending = async(guard, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { source.exams() }
        allowed.set(false)
        release.complete(Unit)
        assertTrue(withTimeout(5_000) { plan.await() }.modules.isEmpty())
        assertTrue(runCatching { pending.await() }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertTrue(fixture.paths.none { it.endsWith("exam-arrange") })
        source.exams()
        assertEquals(1, fixture.paths.count { it.endsWith("exam-arrange") })
        assertEquals(1, fixture.logins)
    }

    @Test fun overlappingSectionsReuseLoginAndReleaseTheSessionOnCancellation() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val fixture = Session { path ->
            if (path.endsWith("exam-arrange")) {
                entered.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            """<script>var model = {"moduleList":[]};</script>"""
        }
        val source = SdjuAcademicSource { fixture }
        val cancelled = async { source.exams() }
        withTimeout(5_000) { entered.await() }
        val next = async { source.plan() }
        cancelled.cancelAndJoin()
        assertTrue(withTimeout(5_000) { next.await() }.modules.isEmpty())
        assertEquals(1, fixture.logins)
    }

    private val sheet = """<script>var studentId = 42;</script>
        <select id="semester"><option value="5">春</option><option value="4">秋</option></select>"""

    @Test fun ambiguousTranscriptIdentityStopsBeforeRequestsForGrades() = runBlocking {
        val fixture = Session("""[{"title":"我的成绩","href":"/for-std/grade/sheet/43"}]""") { sheet }
        assertTrue(runCatching { SdjuAcademicSource { fixture }.grades() }.exceptionOrNull() is AcademicError)
        assertEquals(listOf("/for-std/grade/sheet/43"), fixture.paths)
    }

    @Test fun emptyTranscriptDoesNotFetchRetakeMetadata() = runBlocking {
        val fixture = Session { """<script>var studentId = 42; var semesters = [];</script>""" }
        assertTrue(SdjuAcademicSource { fixture }.grades().isEmpty())
        assertEquals(listOf("/for-std/grade/sheet"), fixture.paths)
    }

    @Test fun ambiguousMissingGradesAreNotAnExplicitEmptySemester() = runBlocking {
        val fixture = Session { path ->
            when {
                path.endsWith("sheet") -> sheet
                path.contains("get-not-retake-grade") -> """{"notRetakeGradeIds":[]}"""
                path.endsWith("semester=5") -> """{"semesterId2studentGrades":{}}"""
                else -> """{"semesterId2studentGrades":{"4":[]}}"""
            }
        }
        val terms = SdjuAcademicSource { fixture }.grades()
        assertNotNull(terms.first().problem)
        assertNull(terms.last().problem)
        assertTrue(terms.last().entries.isEmpty())
    }

    @Test fun revokedDuringTheLastReadDoesNotPublishTheResult() = runBlocking {
        val allowed = java.util.concurrent.atomic.AtomicBoolean(true)
        val guard = AcademicReadGuard { if (!allowed.get()) throw kotlinx.coroutines.CancellationException() }
        val fixture = Session {
            allowed.set(false)
            "暂无考试安排"
        }
        val failure = runCatching {
            kotlinx.coroutines.withContext(guard) { SdjuAcademicSource { fixture }.exams() }
        }.exceptionOrNull()
        assertTrue(failure is kotlinx.coroutines.CancellationException)
        assertEquals(1, fixture.logins)
    }

    @Test fun malformedPlanDoesNotExposeTheResponseInExceptions() = runBlocking {
        val fixture = Session { """<script>var model = {"moduleList":["private"]};</script>""" }
        val failure = runCatching { SdjuAcademicSource { fixture }.plan() }.exceptionOrNull()
        assertTrue(failure is AcademicError)
        assertNull(failure?.cause)
        assertFalse((failure as AcademicError).notice.contains("private"))
    }

    @Test fun deeplyNestedMenuIsRejectedBeforeThePageRead() = runBlocking {
        val fixture = Session("[".repeat(1_000) + "]".repeat(1_000)) { "暂无考试安排" }
        assertTrue(runCatching { SdjuAcademicSource { fixture }.exams() }.exceptionOrNull() is AcademicError)
        assertTrue(fixture.paths.isEmpty())
    }

    @Test fun oneUnavailableSemesterDoesNotDiscardOtherPublishedGrades() = runBlocking {
        val fixture = Session { path ->
            when {
                path.endsWith("sheet") -> sheet
                path.contains("get-not-retake-grade") -> throw IOException()
                path.endsWith("semester=5") -> """{"semesterId2studentGrades":{"5":[
                    {"published":true,"gaGrade":85},{"published":false,"gaGrade":95}
                ]}}"""
                else -> """{"semesterId2studentGrades":{"7":[]}}"""
            }
        }
        val terms = SdjuAcademicSource { fixture }.grades()
        assertEquals(listOf("5", "4"), terms.map { it.semester })
        assertEquals("85", terms.first().entries.single().score)
        assertNull(terms.first().problem)
        assertNotNull(terms.last().problem)
        assertEquals("/for-std/grade/sheet/info/42?semester=4", fixture.paths.last())
        assertNull(fixture.referers.first())
        assertEquals(List(3) { "/for-std/grade/sheet" }, fixture.referers.drop(1))
    }

    @Test fun numericAndStringGradeIdsHaveTheSameRetakeSemantics() = runBlocking {
        suspend fun labels(ids: String): List<String?> {
            val fixture = Session { path ->
                when {
                    path.endsWith("sheet") -> sheet
                    path.contains("get-not-retake-grade") -> """{"notRetakeGradeIds":$ids}"""
                    path.endsWith("semester=5") -> """{"semesterId2studentGrades":{"5":[
                        {"id":1,"published":true},{"id":"2","published":true},{"id":3,"published":true}
                    ]}}"""
                    else -> """{"semesterId2studentGrades":{"4":[]}}"""
                }
            }
            return SdjuAcademicSource { fixture }.grades().first().entries.map { it.fields["修读方式"] }
        }
        val expected = listOf(null, null, "重修")
        assertEquals(expected, labels("[1,2]"))
        assertEquals(expected, labels("""["1","2"]"""))
        assertEquals(expected, labels("""[1,"2"]"""))
        for (invalid in listOf("[1,{}]", "[1,null]", "[1,false]", "[1,2.5]", """[1," null "]""", "[]")) {
            assertEquals(listOf(null, null, null), labels(invalid))
        }
    }

    @Test fun aCompletelyUnavailableTranscriptIsAnError() = runBlocking {
        val fixture = Session { path ->
            if (path.endsWith("sheet")) sheet else "invalid"
        }
        val source = SdjuAcademicSource { fixture }
        assertTrue(runCatching { source.grades() }.exceptionOrNull() is AcademicError)
        assertEquals(1, fixture.logins)
    }
}
