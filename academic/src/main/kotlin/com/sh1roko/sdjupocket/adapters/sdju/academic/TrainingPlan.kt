package com.sh1roko.sdjupocket.adapters.sdju.academic

import com.sh1roko.sdjupocket.contracts.academic.AcademicError
import com.sh1roko.sdjupocket.contracts.academic.Credits
import com.sh1roko.sdjupocket.contracts.academic.PlanCourse
import com.sh1roko.sdjupocket.contracts.academic.PlanModule
import com.sh1roko.sdjupocket.contracts.academic.TrainingPlan
import org.json.JSONObject
import org.jsoup.nodes.Document

internal object PlanParser {
    private val termCode = Regex("TERM_[0-9]+")
    private val results = mapOf(
        "PASSED" to "通过", "FAILED" to "未通过", "TAKING" to "在读", "SKIP" to "跳过",
        "PASSED_RETAKE" to "及格重修在读", "UNREPAIRED" to "未修",
    )
    private val creditLabels = mapOf(
        "requiredCompulsoryCredits" to "必修要求", "passedCompulsoryCredits" to "必修已完成",
        "failedCompulsoryCredits" to "必修未完成", "repairedCompulsoryCredits" to "必修已修",
        "repairedCredits" to "已修学分", "skipCredits" to "跳过学分",
        "logicCredits" to "替代或认定", "recognizedCredits" to "认定学分", "inCredits" to "转入学分",
    )

    fun parse(doc: Document): TrainingPlan {
        val script = doc.scripts()
        val model = script.jsValue("model") as? JSONObject ?: throw AcademicError("未找到培养方案完成情况")
        val terms = Regex("""['"]?([A-Z][A-Z_0-9]{0,63})['"]?\s*:\s*['"]([^'"]{1,15}学期|春季?|夏季?|秋季?|冬季?)['"]""")
            .findAll(script).associate { it.groupValues[1] to it.groupValues[2] }
        val modules = model.getJSONArray("moduleList").objects().map { module(it, terms) }.toMutableList()
        val other = model.items("outerCourseList")
        if (other.isNotEmpty()) {
            modules += PlanModule(
                "计划外课程", "", credits(model, outer = true),
                other.map { course(it, terms) }, emptyList(),
            )
        }
        val title = model.optJSONObject("program")?.value("nameZh").orEmpty().ifBlank { "培养方案完成情况" }
        return TrainingPlan(title, credits(model), modules)
    }

    private fun JSONObject.items(key: String): List<JSONObject> {
        if (isNull(key)) return emptyList()
        val array = optJSONArray(key) ?: throw AcademicError("培养方案列表格式异常，请稍后刷新")
        return array.objects()
    }

    private fun JSONObject.enumName(key: String): String =
        optJSONObject(key)?.value("\$name") ?: value(key)

    private fun JSONObject.status(key: String): String =
        enumName(key).let { results[it] ?: it }

    private fun credits(node: JSONObject, outer: Boolean = false): Credits {
        val summary = node.optJSONObject(if (outer) "outerCompletionSummary" else "completionSummary") ?: JSONObject()
        val requirements = if (outer) null else node.optJSONObject("requireInfo")
        val details = buildMap {
            if (!outer) {
                for ((key, label) in creditLabels) {
                    val amount = summary.value(key).ifBlank { node.value(key) }
                    if (amount.toDoubleOrNull() != 0.0) field(label, amount)
                }
                field("转出学分", node.value("outCredits").takeUnless { it.toDoubleOrNull() == 0.0 }.orEmpty())
                field("超出学分", node.value("overflowCredits").takeUnless { it.toDoubleOrNull() == 0.0 }.orEmpty())
                val count = requirements?.value("subModuleNum").orEmpty()
                if ((count.toIntOrNull() ?: 0) > 0) {
                    put("子模块要求", count)
                    field("已完成子模块", summary.value("passedSubModuleNum"))
                    field("未完成子模块", summary.value("failedSubModuleNum"))
                    field("跳过子模块", summary.value("skipSubModuleNum"))
                }
                field("转入明细", node.value("creditInListContent").plainText())
                field("转出明细", node.value("creditOutListContent").plainText())
                field("替代与认定", node.related())
            }
        }
        return Credits(
            requirements?.value("credits").orEmpty(), summary.value("passedCredits"),
            summary.value("failedCredits"), summary.value("takingCredits"), details,
        )
    }

    private fun module(node: JSONObject, terms: Map<String, String>): PlanModule {
        val courses = node.items("courseList").map { course(it, terms) } +
            node.items("outerCreditRecognizedCourses").map { course(it, terms, recognized = true) }
        return PlanModule(
            node.value("nameZh").ifBlank { node.value("nameEn").ifBlank { "课程模块" } },
            node.status("finalResultType").ifBlank { node.status("resultType") }, credits(node),
            courses, node.items("children").map { module(it, terms) },
        )
    }

    private fun JSONObject.related(): String =
        (items("substituteCourses") + items("recognizedInfos") + items("recognizedSubstituteInfos"))
            .map { record ->
                listOf(
                    record.value("nameZh").ifBlank { record.value("noCreditName") }.ifBlank { record.value("name") },
                    record.value("code"), record.value("credits").let { if (it.isBlank()) "" else "$it 学分" },
                ).filter(String::isNotBlank).joinToString(" · ")
            }.filter(String::isNotBlank).joinToString("\n")

    private fun course(node: JSONObject, terms: Map<String, String>, recognized: Boolean = false): PlanCourse {
        val system = node.status("resultType").ifBlank { node.status("systemResultType") }
        val status = node.status("finalResultType").ifBlank { system }
        val kind = when (node.flag("compulsory")) {
            true -> "必修"
            false -> "选修"
            null -> ""
        }
        val termsArray = node.optJSONArray("terms")
        val codes = List(termsArray?.length() ?: 0) { index ->
            when (val term = termsArray?.opt(index)) {
                is JSONObject -> term.value("\$name")
                is String -> term.trim()
                else -> ""
            }
        }.filter(String::isNotBlank).ifEmpty {
            node.value("termsContent").split(',', '、').map { it.trim() }
                .filter(String::isNotBlank)
        }
        val term = if (codes.isNotEmpty() && codes.all(termCode::matches)) {
            "第 " + codes.joinToString("、") { it.removePrefix("TERM_") } + " 学期"
        } else codes.joinToString("、") { terms[it] ?: it }
        val details = buildMap {
            field("英文名称", node.value("nameEn"))
            field("成绩", node.value("gradeStr"))
            field("绩点", node.value("gp"))
            field("系统检查", system)
            field("最终结果", status)
            if (recognized) put("学分来源", "计划外课程认定")
            if (node.flag("outerCourseToCourseModule") == true) put("课程来源", "计划外课程转入")
            field("转入模块", node.value("outerCourseTransferModuleName"))
            field("替代与认定", node.related())
            field("备注", node.value("remark").plainText())
        }
        return PlanCourse(
            node.value("nameZh").ifBlank { node.value("nameEn") }.ifBlank { "未命名课程" },
            node.value("code"), status, node.value("credits"), kind, term, details,
        )
    }
}
