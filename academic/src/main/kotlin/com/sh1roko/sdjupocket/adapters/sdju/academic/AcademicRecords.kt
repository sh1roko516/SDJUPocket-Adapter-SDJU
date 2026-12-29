package com.sh1roko.sdjupocket.adapters.sdju.academic

import com.sh1roko.sdjupocket.contracts.academic.AcademicError
import com.sh1roko.sdjupocket.contracts.academic.Exam
import com.sh1roko.sdjupocket.contracts.academic.ExamGroup
import com.sh1roko.sdjupocket.contracts.academic.Grade
import com.sh1roko.sdjupocket.contracts.academic.GradeTerm
import com.sh1roko.sdjupocket.contracts.academic.byExamStatus
import com.sh1roko.sdjupocket.core.common.boundedJsonObject
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

internal fun JSONObject.value(key: String): String =
    if (isNull(key)) "" else optString(key).trim().takeUnless { it == "null" }.orEmpty()

internal fun JSONObject.flag(key: String): Boolean? = when (value(key)) {
    "true", "1" -> true
    "false", "0" -> false
    else -> null
}

internal fun MutableMap<String, String>.field(label: String, value: String) {
    if (value.isNotBlank()) put(label, value)
}

internal fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

internal fun String.plainText(): String =
    if ('<' in this || '&' in this) Jsoup.parseBodyFragment(this).text() else this

// The host bounds HTTP bytes. Bound JSON nesting before the platform's recursive decoder runs.
internal fun academicJson(raw: String): JSONObject = try {
    boundedJsonObject(raw, maxDepth = 32)
} catch (_: IllegalArgumentException) {
    throw AcademicError("无法识别教务数据，请稍后刷新")
}

internal fun academicArray(raw: String): JSONArray {
    val wrapper = academicJson("""{"items":$raw}""")
    if (wrapper.length() != 1) throw AcademicError("无法识别教务列表")
    return wrapper.optJSONArray("items") ?: throw AcademicError("无法识别教务列表")
}

internal object AcademicRecords {
    private val noExam = Regex("暂无.*考试|没有.*考试|暂无数据|无考试|暂无安排")

    fun exams(doc: Document): List<ExamGroup> {
        val tables = doc.select("table.exam-table")
        if (tables.isEmpty()) {
            if (noExam.containsMatchIn(doc.body().text())) return emptyList()
            throw AcademicError("无法识别教务考试页面，请稍后刷新")
        }
        var recognized = false
        val groups = tables.map { table ->
            val finished = table.closest(".finished") != null
            val notes = mutableListOf<String>()
            val entries = mutableListOf<Exam>()
            var headers: List<String>? = null
            for (row in table.select("tr")) {
                val cells = row.children().map { it.text().trim() }
                if (cells.all(String::isBlank)) continue
                if (row.selectFirst(".precautions-cell") != null || row.selectFirst("[colspan]") != null) {
                    val note = row.selectFirst(".precautions-cell")?.wholeText()?.lines()
                        ?.map(String::trim)?.filter(String::isNotEmpty)?.joinToString("\n")
                        ?: cells.filter(String::isNotBlank).joinToString("  ")
                    if (note.isNotBlank() && !noExam.containsMatchIn(note)) notes.add(note)
                    continue
                }
                if ("考试时间" in cells && "课程名称" in cells) {
                    recognized = true
                    headers = cells
                    continue
                }
                val labels = headers ?: throw AcademicError("未找到考试表头")
                if (labels.size != cells.size) throw AcademicError("考试表格列数已变化")
                val fields = labels.zip(cells).toMap().toMutableMap()
                fields.remove("序号")
                val name = fields.remove("课程名称").orEmpty()
                if (name.isBlank() && noExam.containsMatchIn(cells.joinToString())) continue
                entries += Exam(
                    name.ifBlank { "考试名称未公布" }, fields.remove("考试类型").orEmpty(),
                    fields.remove("考试时间").orEmpty(), fields.remove("考试地点").orEmpty(),
                    fields.filterValues { it.isNotBlank() },
                )
            }
            ExamGroup(finished, entries, notes.distinct())
        }
        // A service error may use the same colspan layout as exam notes.
        if (!recognized && !noExam.containsMatchIn(doc.body().text())) {
            throw AcademicError("未找到考试表头，请稍后刷新")
        }
        return groups.byExamStatus()
    }

    class Sheet(val student: String, val semesters: Map<String, String>)

    private val studentId = Regex("""\bstudentId\s*=\s*(['"]?)([0-9]{1,20})\1(?=[ \t]*(?:[,;}\r\n]|$))""")
    private val placeholderValues = setOf("", "0", "-1", "all")
    private val placeholders = setOf("", "全部", "全部学期", "所有学期", "请选择", "请选择学期", "选择学期", "不限")

    fun sheet(page: SdjuAcademicPage): Sheet {
        val doc = page.doc
        val script by lazy { doc.scripts() }
        var candidate = page.lastSegment.takeIf { it.isId() }
        for (match in script.codeMatches(studentId)) {
            val id = match.groupValues[2]
            if (candidate != null && candidate != id) throw AcademicError("教务成绩单学生标识不一致，请重新登录")
            candidate = id
        }
        val student = candidate ?: throw AcademicError("教务成绩单缺少学生标识")
        val semesters = linkedMapOf<String, String>()
        // Publishing a shortened index would hide semesters already stored on this device.
        fun add(id: String, label: String) {
            if (!id.isId() || (id in semesters && semesters[id] != label)) {
                throw AcademicError("成绩单学期信息异常，请稍后刷新")
            }
            semesters[id] = label
            if (semesters.size > 128) throw AcademicError("成绩单学期数量异常")
        }
        val menus = doc.select("select#semester")
        menus.select("option").forEach { option ->
            val id = option.attr("value").trim()
            val label = option.text().trim()
            if (label in placeholders && id in placeholderValues) return@forEach
            add(id, label)
        }
        if (semesters.isEmpty()) {
            when (val items = script.jsValue("semesters")) {
                null -> if (menus.isEmpty()) throw AcademicError("未找到成绩单的学期列表")
                is JSONArray -> items.objects().forEach { add(it.value("id"), it.value("nameZh")) }
                else -> throw AcademicError("无法识别成绩单的学期列表")
            }
        }
        return Sheet(student, semesters)
    }

    private fun String.isId() = isNotEmpty() && length <= 20 && all { it in '0'..'9' }

    /** Android and the JVM JSON library do not coerce numeric array elements in the same way.
     * If any identifier is unusable, skip the optional retake label for the whole response. */
    fun normalGradeIds(raw: String): Set<String> {
        val ids = academicJson(raw).getJSONArray("notRetakeGradeIds")
        return buildSet {
            for (i in 0 until ids.length()) {
                val id = when (val item = ids.get(i)) {
                    is String -> item.trim()
                    is Int, is Long -> item.toString()
                    else -> return emptySet()
                }
                if (id.isBlank() || id == "null") return emptySet()
                add(id)
            }
        }
    }

    fun grades(raw: String, semester: String, label: String, normalIds: Set<String>): GradeTerm {
        val json = academicJson(raw)
        val groups = json.getJSONObject("semesterId2studentGrades")
        // An empty map says nothing about the requested term. An explicit [] is authoritative.
        if (!groups.has(semester)) throw AcademicError("成绩单学期不匹配")
        val rows = groups.getJSONArray(semester).objects()
        val visible = rows.filter { it.flag("published") == true }
        val name = visible.firstOrNull()?.value("semesterName").orEmpty()
            .ifBlank { json.optJSONObject("id2semesters")?.optJSONObject(semester)?.value("nameZh").orEmpty() }
            .ifBlank { label.ifBlank { "学期 $semester" } }
        return GradeTerm(name, visible.map { row ->
            val title = row.value("courseName").ifBlank { row.value("lessonName") }.ifBlank { "未命名课程" }
            val fields = buildMap {
                field("课程代码", row.value("courseCode"))
                field("英文名称", row.value("courseNameEn"))
                field("教学班", row.value("lessonName"))
                field("课程序号", row.value("lessonCode"))
                field("课程类别", row.value("courseType"))
                field("课程性质", row.value("courseProperty"))
                row.flag("compulsory")?.let { put("修读要求", if (it) "必修" else "选修") }
                if (normalIds.isNotEmpty() && row.value("id").isNotBlank() && row.value("id") !in normalIds) {
                    put("修读方式", "重修")
                }
                field("成绩说明", row.value("fillAGrace").plainText())
                field("成绩明细", row.value("gradeDetail").plainText())
                field("辅修课程", row.value("minorCourseName"))
                field("辅修代码", row.value("minorCourseCode"))
                field("辅修英文名", row.value("minorCourseNameEn"))
            }
            Grade(title, row.value("gaGrade"), row.flag("passed"), row.value("credits"), row.value("gp"), fields)
        }, semester)
    }
}
