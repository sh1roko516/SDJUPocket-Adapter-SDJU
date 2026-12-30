package com.sh1roko.sdjupocket.adapters.sdju.schedule

import com.sh1roko.sdjupocket.data.model.SchedulePayload
import com.sh1roko.sdjupocket.data.model.AcademicTerm
import com.sh1roko.sdjupocket.data.model.SchoolScheduleError
import java.time.YearMonth
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SdjuScheduleSourceTest {
    private val autumn = AcademicTerm(2026, 1)
    private val spring = AcademicTerm(2026, 2)
    @Test fun anotherSchoolsTermCannotStartASpringRequest() = runBlocking {
        val foreign = AcademicTerm(2026, 3)
        val source = SdjuScheduleSource { error("Unexpected campus request") }
        assertTrue(runCatching { source.fetch(foreign) }.exceptionOrNull() is SchoolScheduleError)
        val index = SdjuScheduleFormat.decode(autumn, sample)
        assertSame(SdjuScheduleFormat.calendar, index.calendar)
        assertEquals(5, index.calendar.slots.size)
        assertFalse(SdjuScheduleFormat.acceptsBackup(foreign, sample))
    }

    private val sample = """{"2026-09-07":[
        {"weekIndex":1,"context":"Aa","startTime":"8:10","endTime":"09:40:00"},
        {"weekIndex":1,"context":"坏数据","startTime":"24:00"},
        {"weekIndex":1,"context":"坏分钟","startTime":"08:76:00"},
        {"weekIndex":1,"context":"坏秒钟","startTime":"08:10:71"},
        {"weekIndex":1,"context":"空结束","startTime":"11:15:00.000","endTime":"-"}
    ]}"""

    @Test fun badTimesCannotEraseTheOfflineTermButCalendarOnlyIsValid() {
        val raw = """{"2026-09-07":[{"weekIndex":1,"type":0},
            {"weekIndex":1,"context":"课程","startTime":"25:20"}]}"""
        assertThrows(SchoolScheduleError::class.java) { SdjuScheduleFormat.decode(autumn, raw) }
        val calendar = """{"2026-09-07":[{"weekIndex":1,"type":0}]}"""
        assertEquals(0, SdjuScheduleFormat.decode(autumn, calendar).size)
    }

    @Test fun tieUsesValidCoursesAndDoesNotDependOnKeyOrder() {
        val empty = """"2026-09-07":[{"type":0,"weekIndex":1}]"""
        val actual = """"2026-09-14":[{"type":1,"weekIndex":1,"context":" A  ","startTime":"8:10"}]"""
        for (raw in listOf("{$empty,$actual}", "{$actual,$empty}")) {
            val index = SdjuScheduleFormat.decode(autumn, raw)
            assertEquals("2026-09-14", index.semester.firstMonday.toString())
            assertEquals(" A  ", index.entriesOn("2026-09-14").single().name)
            assertTrue(SdjuScheduleFormat.acceptsBackup(autumn, raw))
        }
    }

    @Test fun malformedOrAmbiguousLessonDataCannotOverwriteAUsableTerm() {
        val row = """[{"type":1,"weekIndex":1,"context":"A","startTime":"08:10"}]"""
        val deep = "[".repeat(40) + "0" + "]".repeat(40)
        for (payload in listOf(
            """{"2026-09-07":$row,"2026-09-14":$row}""",
            """{"2026-09-07":[{"weekIndex":1,"type":1,"startTime":"08:10"}]}""",
            """{"2026-09-07":[{"weekIndex":1,"type":1,"context":null}]}""",
            """{"2026-09-07":[{"weekIndex":1,"type":1,"context":"A","startTime":"08:10","type":0}]}""",
            """{"2026-09-07":[{"weekIndex":1,"type":0.5,"context":"A","startTime":"08:10"}]}""",
            """{"2026-09-07":[{"weekIndex":1,"type":"4294967296","context":"A","startTime":"08:10"}]}""",
            """{"2026-09-07":[{"weekIndex":1,"type":1,"context":true,"startTime":"11:10"}]}""",
            """{"2026-09-07":$row,"2026-09-08":[{"weekIndex":4294967297}]}""",
            """{"2026-09-07":$row,"extra":$deep}""",
            """{"2026-09-07":$row,"msg":"sensitive"}""",
            """{"2026-09-07":$row} {}""",
            "{bad",
        )) {
            val failure = assertThrows(SchoolScheduleError::class.java) { SdjuScheduleFormat.decode(autumn, payload) }
            assertFalse(failure.message.orEmpty().contains("sensitive"))
            assertFalse(SdjuScheduleFormat.acceptsBackup(autumn, payload))
        }
    }

    @Test fun oversizedLegacySnapshotsStayReadableButCannotBeNewDocuments() = runBlocking {
        val text = "测".repeat(SchedulePayload.MAX_BYTES / 3)
        val raw = """{"2026-09-07":[{"weekIndex":"1","context":"A","startTime":"08:10"}],"meta":"$text"}"""
        assertTrue(raw.length < SchedulePayload.MAX_BYTES)
        val before = SdjuScheduleFormat.decode(autumn, raw)
        val compact = requireNotNull(SdjuScheduleFormat.compactLegacy(autumn, raw))
        assertTrue(SchedulePayload.fits(compact))
        assertEquals(before.entriesOn("2026-09-07"), SdjuScheduleFormat.decode(autumn, compact).entriesOn("2026-09-07"))
        for (payload in listOf(raw, raw.dropLast(1))) {
            val failure = runCatching { SdjuScheduleSource { payload }.fetch(autumn) }.exceptionOrNull()
            assertTrue(failure is SchoolScheduleError)
            assertTrue(failure?.message.orEmpty().contains("1 MiB"))
        }
    }

    @Test fun extendedDatesCannotAbortImportOrContributeToTheSemester() {
        val extreme = """"-999999999-01-01":[{"weekIndex":2,"type":0}]"""
        assertFalse(SdjuScheduleFormat.acceptsBackup(autumn, "{$extreme}"))
        val mixed = """{$extreme,"2023-09-04":[{"weekIndex":99}],"2026-09-07":[{"weekIndex":1,"type":0}]}"""
        assertTrue(SdjuScheduleFormat.acceptsBackup(autumn, mixed))
        assertEquals(1, SdjuScheduleFormat.decode(autumn, mixed).totalWeeks)
        assertThrows(IllegalArgumentException::class.java) {
            SdjuScheduleFormat.acceptsBackup(null, """{"legacy":[{"weekIndex":61}]}""")
        }
    }

    @Test fun emptyFinalWeekAcrossNewYearSurvivesCompactionAndExcludesSpringCourses() {
        val raw = """{
            "2026-09-07":[{"weekIndex":1,"type":1,"context":"甲","startTime":"08:10"}],
            "2027-01-11":[{"weekIndex":19,"type":0}],
            "2027-01-18":[{"weekIndex":20,"type":0,"teachingWeek":false}],
            "2027-02-22":[{"weekIndex":1,"type":1,"context":"乙","startTime":"10:00"}]
        }"""
        val compact = requireNotNull(SdjuScheduleFormat.compactLegacy(autumn, raw))
        for (payload in listOf(raw, compact)) {
            val index = SdjuScheduleFormat.decode(autumn, payload)
            assertEquals(19, index.totalWeeks)
            assertEquals("2027-01-11", index.semester.mondayOf(19).toString())
            assertTrue(index.entriesOn("2027-01-11").isEmpty())
            assertEquals(listOf("甲"), index.courseNames())
        }
        assertEquals(listOf("乙"), SdjuScheduleFormat.decode(spring, raw).courseNames())
    }

    @Test fun decimalWeeksAreExactAndDuplicateDatesAreRejected() {
        for (week in listOf("1", "1.0", "\"1.0\"", "1e0")) {
            val lesson = """[{"weekIndex":$week,"context":"A: [ }","startTime":"08:10"}]"""
            val raw = """{"2026-09-14":$lesson}"""
            assertEquals(1, SdjuScheduleFormat.decode(autumn, raw).size)
            assertTrue(SdjuScheduleFormat.acceptsBackup(null, """{"courses":$lesson}"""))
        }
        val row = """[{"weekIndex":1,"type":0}]"""
        for (bad in listOf(
            """{"2026-09-14":$row,"2026-09-14":$row}""",
            """{"2026-09-14":$row,"2026-09-1\u0034":$row}""",
            """{"2026-09-14":[{"weekIndex":1.9,"type":0}]}""",
            """{"2026-09-14":[{"weekIndex":"1.1","type":0}]}""",
        )) assertFalse(SdjuScheduleFormat.acceptsBackup(autumn, bad))
    }

    @Test fun validatesTimesBeforeOverviewAndWidgetProjection() {
        val rows = SdjuScheduleFormat.decode(autumn, sample).entriesOn("2026-09-07")
        assertEquals(listOf("08:10", "11:15"), rows.map { it.startTime })
        assertEquals(listOf("09:40", "11:15"), rows.map { it.endTime })
        assertEquals(1, rows.first().slot)
    }

    @Test fun requestOnlyUsesTheRepresentativeMonthAndRetainsTheOriginalResponse() = runBlocking {
        val requests = mutableListOf<YearMonth>()
        val both = sample.trimEnd('}') + ""","2027-02-22":[{"weekIndex":1,"type":0}]}"""
        val source = SdjuScheduleSource { month -> requests.add(month); both }
        val first = source.fetch(autumn)
        val second = source.fetch(spring)
        assertEquals(listOf(YearMonth.of(2026, 11), YearMonth.of(2027, 5)), requests)
        assertEquals(autumn, first.term)
        assertEquals(spring, second.term)
        assertSame(both, first.payload)
        assertSame(both, second.payload)
        assertEquals(2, first.index.size)
        assertEquals(0, second.index.size)
        assertTrue(SdjuScheduleFormat.acceptsBackup(autumn, both))
        assertFalse(SdjuScheduleFormat.acceptsBackup(AcademicTerm(2027, 1), both))
    }
}
