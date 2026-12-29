package com.sh1roko.sdjupocket.adapters.sdju.academic

import com.sh1roko.sdjupocket.contracts.academic.AcademicError
import com.sh1roko.sdjupocket.contracts.academic.Credits
import com.sh1roko.sdjupocket.contracts.academic.Grade
import com.sh1roko.sdjupocket.contracts.academic.GradeTerm
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AcademicRecordsTest {
    @Test fun repeatedExamTablesShareOneSection() {
        fun table(course: String) = """
            <table class="exam-table">
            <tr><td>课程名称</td><td>考试时间</td></tr>
            <tr><td>$course</td><td>周三</td></tr>
            <tr><td colspan=2>携带证件</td></tr></table>
        """
        val first = table("数学")
        val second = table("英语")
        val online = AcademicRecords.exams(Jsoup.parse(first + second)).single()
        assertEquals(listOf("数学", "英语"), online.entries.map { it.title })
        assertEquals(listOf("携带证件"), online.notes)
    }

    @Test fun planAcceptsMixedTermRepresentationsAndRejectsNonFiniteCreditRatios() {
        val doc = Jsoup.parse("""<script>var model = {'moduleList':[{'courseList':[
            {'terms':['TERM_2',{'@name':'TERM_4'}]}, {'terms':[null,{}],'termsContent':'TERM_3'}
        ]}]};</script>""".replace("@name", "\$name"))
        assertEquals(listOf("第 2、4 学期", "第 3 学期"), PlanParser.parse(doc).modules.single().courses.map { it.terms })
        assertNull(Credits("20", "NaN", "", "", emptyMap()).fraction)
        assertNull(Credits("Infinity", "10", "", "", emptyMap()).fraction)
    }

    @Test fun readsBothExamGroupsAndRetainsAdditionalColumnsAndNotes() {
        val head = "<tr><td>序号</td><td>考试类型</td><td>课程名称</td><td>考试时间</td>" +
            "<td>考试地点</td><td>座位号</td><td>备注</td><td>形式</td></tr>"
        val doc = Jsoup.parse(
            """
            <div class="finished hide"><table class="exam-table">$head
              <tr><td>1</td><td>补考</td><td>示例课程</td><td>周三</td><td>B101</td><td>13</td><td></td><td>开卷</td></tr>
            </table></div>
            <div class="notBegin"><table class="exam-table">$head
              <tr><td>1</td><td>期末</td><td>示例课程</td><td>周五 14:00</td><td>A201</td><td>09</td><td>带尺</td><td>闭卷</td></tr>
              <tr><td>考试须知</td><td class="precautions-cell" colspan=7>第一条<br>第二条</td></tr>
            </table></div>
            """,
        )
        val groups = AcademicRecords.exams(doc)
        assertEquals(listOf(false, true), groups.map { it.finished })
        val exam = groups.first().entries.single()
        assertEquals("周五 14:00", exam.time)
        assertEquals("A201", exam.place)
        assertEquals("期末", exam.type)
        assertEquals("09", exam.fields["座位号"])
        assertEquals("带尺", exam.fields["备注"])
        assertEquals("闭卷", exam.fields["形式"])
        assertEquals("第一条\n第二条", groups.first().notes.single())
        assertEquals("补考", groups.last().entries.single().type)
    }

    @Test fun explicitEmptyPageIsDifferentFromChangedMarkup() {
        assertTrue(AcademicRecords.exams(Jsoup.parse("暂无考试安排")).isEmpty())
        assertThrows(AcademicError::class.java) { AcademicRecords.exams(Jsoup.parse("系统繁忙")) }
        assertThrows(AcademicError::class.java) {
            AcademicRecords.exams(Jsoup.parse("<table class=exam-table><tr><td>未知字段</td></tr></table>"))
        }
    }

    @Test fun errorPanelIsNotAnEmptyExamSchedule() {
        fun table(message: String) =
            Jsoup.parse("<table class=exam-table><tr><td colspan=4>$message</td></tr></table>")
        assertThrows(AcademicError::class.java) { AcademicRecords.exams(table("教务服务繁忙，请稍后重试")) }
        assertTrue(AcademicRecords.exams(table("暂无考试安排")).single().entries.isEmpty())
    }

    @Test fun ignoreExampleAssignmentsInCommentsAndStrings() {
        val page = SdjuAcademicPage("/for-std/grade/sheet/42", """<script>
            // var studentId = 99;
            /* var semesters = []; */
            const text = "var studentId = 77; let semesters = [];";
            const sample = `const semesters = [];`;
            const studentId = '42';
            var semesters = [{"id":1,"nameZh":"春季"}];
        </script>""")
        assertEquals(mapOf("1" to "春季"), AcademicRecords.sheet(page).semesters)
    }

    @Test fun sheetUsesInternalIdAndSkipsPlaceholderOptions() {
        val page = SdjuAcademicPage(
            "/for-std/grade/sheet/semester-index/42",
            """<select id="semester"><option value="">全部</option><option value="11">秋</option>
                <option value="12">春</option></select>""",
        )
        val sheet = AcademicRecords.sheet(page)
        assertEquals("42", sheet.student)
        assertEquals(mapOf("11" to "秋", "12" to "春"), sheet.semesters)
    }

    @Test fun sheetDecodesOnlyTheFinalPathSegment() {
        val page = SdjuAcademicPage("/for-std/sheet/%34%32", """<select id="semester"></select>""")
        assertEquals("42", AcademicRecords.sheet(page).student)
        val invalid = SdjuAcademicPage("/for-std/sheet/2%2F42", page.body)
        assertThrows(AcademicError::class.java) { AcademicRecords.sheet(invalid) }
    }

    @Test fun scriptStudentIdRequiresAnEntireDecimalValue() {
        fun sheet(value: String) = AcademicRecords.sheet(
            SdjuAcademicPage("/for-std/sheet", """<select id="semester"></select><script>let studentId = $value;</script>"""),
        )
        assertEquals("42", sheet("'42'").student)
        assertEquals("42", sheet("42").student)
        for (invalid in listOf("'42bad'", "42.5", "42 + 1", "'123456789012345678901'", "'42")) {
            assertThrows(AcademicError::class.java) { sheet(invalid) }
        }
    }

    @Test fun malformedSemesterMenusAreNotTreatedAsAnEmptyOrPartialTranscript() {
        fun sheet(options: String, extra: String = "") = AcademicRecords.sheet(
            SdjuAcademicPage("/for-std/sheet/42", """<select id="semester">$options</select>$extra"""),
        )
        val all = """<option value="">全部</option>"""
        val valid = """<option value="1">秋季</option>"""
        val broken = """<option value="bad">春季</option>"""
        assertTrue(sheet(all).semesters.isEmpty())
        assertTrue(sheet("").semesters.isEmpty())
        assertEquals(mapOf("1" to "秋季"), sheet(all + valid + valid).semesters)
        for (options in listOf(
            broken, valid + broken, valid + """<option value="1">春季</option>""",
            """<option value="">秋季</option>""", "<option>春季</option>",
        )) {
            assertThrows(AcademicError::class.java) { sheet(options) }
        }
        for (value in listOf("""[{"id":1},{"id":"bad"}]""", "{}", """[{"nameZh":"春季"}]""")) {
            assertThrows(AcademicError::class.java) { sheet(all, "<script>var semesters = $value;</script>") }
        }
    }

    @Test fun duplicateMenusCannotHideEarlierOrLaterTerms() {
        fun menus(a: String, b: String) = AcademicRecords.sheet(
            SdjuAcademicPage("/for-std/sheet/42", """<select id="semester">$a</select><select id="semester">$b</select>"""),
        ).semesters
        val autumn = """<option value="1">秋</option>"""
        val spring = """<option value="2">春</option>"""
        assertEquals(mapOf("1" to "秋"), menus("", autumn))
        assertEquals(mapOf("1" to "秋", "2" to "春"), menus(autumn, autumn + spring))
        assertThrows(AcademicError::class.java) { menus(autumn, """<option value="1">春</option>""") }
    }

    @Test fun aNewDeclarationOnTheNextLineTerminatesAnAssignment() {
        for (declaration in listOf("var", "let", "const")) {
            val source = "var model = {\"moduleList\":[]}\r\n  $declaration other = {}"
            assertNotNull(PlanParser.parse(Jsoup.parse("<script>$source</script>")))
            val script = "const semesters = JSON.parse('[]')\n$declaration obj = 1"
            val page = SdjuAcademicPage("/for-std/sheet/42", "<script>$script</script>")
            assertTrue(AcademicRecords.sheet(page).semesters.isEmpty())
        }
    }

    @Test fun onlyCompleteSemesterLiteralsCanRepresentAnEmptyTranscript() {
        fun items(value: String) = AcademicRecords.sheet(
            SdjuAcademicPage("/for-std/sheet/42", """<script>var semesters = $value</script><script>other()</script>"""),
        ).semesters
        assertTrue(items("[]").isEmpty())
        assertTrue(items("JSON.parse('[]');").isEmpty())
        for (value in listOf(
            """[].concat([{"id":1}]);""", "JSON.parse('[]').concat(more)", "JSON.parse('[]'", "JSON.parse('[] !');",
            """[{"id":1}] + other;""", "[]\n.concat(more)", "[] const other = 0",
        )) {
            assertThrows(AcademicError::class.java) { items(value) }
        }
    }

    @Test fun scriptFallbackParsesOnlyData() {
        val page = SdjuAcademicPage(
            "/for-std/grade/sheet",
            """<script>var studentId = 45; var semesters = JSON.parse('[{"id":5,"nameZh":"秋季"}]');</script>""",
        )
        val sheet = AcademicRecords.sheet(page)
        assertEquals("45", sheet.student)
        assertEquals("秋季", sheet.semesters["5"])
    }

    @Test fun unpublishedAndUnknownPublicationAreExcludedEvenWhenScoreExists() {
        val json = """{"semesterId2studentGrades":{"1":[
            {"published":false,"gaGrade":90},{"gaGrade":92},{"published":null,"gaGrade":96},
            {"published":true,"id":8,"courseName":"演示课","gaGrade":0,"gp":0,"passed":false,
             "gradeDetail":"平时<br>考试","credits":2.5,"compulsory":false},
            {"published":true,"id":9,"courseName":"演示课","gaGrade":"优秀","gp":null},
            {"published":true,"id":10,"gaGrade":null,"gp":null}
        ],"2":[{"published":true}]}}"""
        val term = AcademicRecords.grades(json, "1", "第一学期", setOf("8", "10"))
        assertEquals(3, term.entries.size)
        val first = term.entries.first()
        assertEquals("0", first.score)
        assertEquals("0", first.points)
        assertEquals(false, first.passed)
        assertEquals("2.5", first.credits)
        assertEquals("选修", first.fields["修读要求"])
        assertTrue(first.fields.getValue("成绩明细").contains("考试"))
        assertNull(first.fields["修读方式"])
        assertEquals("优秀", term.entries[1].score)
        assertEquals("重修", term.entries[1].fields["修读方式"])
        assertEquals("", term.entries[2].score)
        assertNull(term.entries[2].passed)
    }

    @Test fun weightsPublishedCoursesByCreditsAndKeepsZeroPointsInTheDenominator() {
        val json = """{"semesterId2studentGrades":{"1":[
            {"published":true,"gaGrade":90,"gp":4.2,"credits":2.5},
            {"published":true,"gaGrade":"B","credits":1},
            {"published":true,"gaGrade":0,"gp":0,"credits":0.5,"passed":false},
            {"published":false,"gaGrade":98,"gp":4.5,"credits":3},
            {"published":true,"gaGrade":null,"gp":0,"credits":3}
        ],"2":[{"published":true,"gaGrade":97,"credits":4}]}}"""
        val gpa = AcademicRecords.grades(json, "1", "第一学期", emptySet()).gpa
        assertEquals("3.40", gpa.average?.toPlainString())
        assertEquals("4.0", gpa.credits.toPlainString())
        assertEquals(3, gpa.count)
        assertNull(gpa.convertedPoints(0))
        assertEquals("3.1", gpa.convertedPoints(1)?.toPlainString())
        assertTrue(gpa.includes(2))
        assertFalse(gpa.includes(3))
        assertEquals("4.50", AcademicRecords.grades(json, "2", "第二学期", emptySet()).gpa.average?.toPlainString())
    }

    @Test fun missingSemesterIsNotReportedAsAnEmptySuccess() {
        val raw = """{"semesterId2studentGrades":{"2":[]}}"""
        assertThrows(AcademicError::class.java) { AcademicRecords.grades(raw, "3", "秋", emptySet()) }
        assertTrue(AcademicRecords.grades(raw, "2", "秋", emptySet()).entries.isEmpty())
    }

    @Test fun boundedPlanLiteralsKeepQuotedDelimitersAndRejectInvalidCollections() {
        fun parse(value: String) = PlanParser.parse(Jsoup.parse("<script>var model = $value;</script>"))
        val model = """{'moduleList':[{'nameZh':'Bob\'s [ ] }; 计划','children':null}]}"""
        assertEquals("Bob's [ ] }; 计划", parse(model).modules.single().title)
        val wrapped = """JSON.parse('{"moduleList":[{"nameZh":"嵌套 []"}]}')"""
        assertEquals("嵌套 []", parse(wrapped).modules.single().title)
        val nested = "[".repeat(1_000) + "]".repeat(1_000)
        for (invalid in listOf(
            """{'moduleList':[{'children':{}}]}""", """{'moduleList':[{'courseList':false}]}""",
            """{'moduleList':[], 'outerCourseList':'unknown'}""", """{'moduleList':[], 'moduleList':[]}""",
            """{"moduleList":$nested}""",
            """JSON.parse($nested)""",
        )) {
            assertThrows(AcademicError::class.java) { parse(invalid) }
        }
    }

    @Test fun planUsesOriginalHierarchyWithoutDuplicatingAggregatedLists() {
        val html = """
            <script>var model = {
              'program':{'nameZh':'演示专业'},'requireInfo':{'credits':150},
              'completionSummary':{'passedCredits':24.5,'takingCredits':10,'failedCredits':125.5},
              'moduleList':[{'nameZh':'通识教育','requireInfo':{'credits':5,'subModuleNum':2},
                'completionSummary':{'passedCredits':6,'passedSubModuleNum':1},
                'allCourseList':[{'nameZh':'不能重复计入'}],
                'children':[{'nameZh':'外语','courseList':[
                  {'nameZh':'英语','code':'A1','credits':2,'gradeStr':'合格','gp':0,
                   'terms':[{'@name':'TERM_1'},{'@name':'TERM_3'}],
                   'resultType':{'@name':'FAILED'},'finalResultType':{'@name':'PASSED'},
                   'substituteCourses':[{'nameZh':'替代课程','credits':2}]}]}]}],
              'outerCourseList':[{'nameZh':'计划外示例','termsContent':'TERM_2,'}],
              'outerCompletionSummary':{'passedCredits':2}
            };var other = {};</script>
        """.replace("@name", "\$name")
        val plan = PlanParser.parse(Jsoup.parse(html))
        assertEquals("演示专业", plan.title)
        assertEquals("24.5", plan.totals.passed)
        assertEquals(2, plan.modules.size)
        val module = plan.modules.first()
        assertEquals("6", module.credits.passed)
        assertEquals(1f, module.credits.fraction)
        assertEquals("2", module.credits.details["子模块要求"])
        assertTrue(module.courses.isEmpty())
        val course = module.children.single().courses.single()
        assertEquals("通过", course.status)
        assertEquals("第 1、3 学期", course.terms)
        assertEquals("未通过", course.details["系统检查"])
        assertEquals("0", course.details["绩点"])
        assertTrue(course.details["替代与认定"].orEmpty().contains("替代课程"))
        assertEquals("第 2 学期", plan.modules.last().courses.single().terms)
        assertNull(plan.modules.last().credits.fraction)
    }

    @Test fun partialRefreshOnlyRetainsTheSameSemester() {
        val grade = Grade("示例课", "合格", true, "1", "", emptyMap())
        val previous = GradeTerm("秋", listOf(grade), "5")
        val failed = GradeTerm("秋", emptyList(), "5", "失败")
        assertSame(previous.gpa, failed.keepingPrevious(previous).gpa)
        assertEquals(grade, failed.keepingPrevious(previous).entries.single())
        assertTrue(GradeTerm("春", emptyList(), "6", "失败").keepingPrevious(previous).entries.isEmpty())
        assertTrue(GradeTerm("秋", emptyList(), "5").keepingPrevious(previous).entries.isEmpty())
    }

    @Test fun missingPlanIsNotAZeroCreditPlan() {
        assertThrows(AcademicError::class.java) { PlanParser.parse(Jsoup.parse("服务不可用")) }
        val plan = PlanParser.parse(Jsoup.parse("<script>var model = {'moduleList':[]};</script>"))
        assertNull(plan.totals.fraction)
        assertFalse(plan.totals.passed == "0")
    }
}
