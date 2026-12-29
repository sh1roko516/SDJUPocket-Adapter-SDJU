package com.sh1roko.sdjupocket.adapters.sdju.academic

import com.sh1roko.sdjupocket.contracts.academic.AcademicError
import com.sh1roko.sdjupocket.contracts.academic.AcademicReadGuard
import com.sh1roko.sdjupocket.contracts.academic.AcademicSource
import com.sh1roko.sdjupocket.contracts.academic.GradeTerm
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONException

/** One source per account activation. Cached reads never create a browser session or join this lock. */
class SdjuAcademicSource(openSession: () -> SdjuAcademicSession) : AcademicSource {
    private val web by lazy(openSession)
    private val root = SdjuAcademicSession.ORIGIN.toHttpUrl()
    private val lock = Mutex()
    private var menu: Map<String, String>? = null

    override suspend fun exams() = query("考试信息", "/for-std/exam-arrange") {
        AcademicRecords.exams(web.read(it).doc)
    }

    override suspend fun plan() = query("培养方案完成情况", "/for-std/program-completion-preview") {
        PlanParser.parse(web.read(it).doc)
    }

    override suspend fun grades() = query("我的成绩", "/for-std/grade/sheet") { path ->
        val sheet = AcademicRecords.sheet(web.read(path))
        if (sheet.semesters.isEmpty()) return@query emptyList<GradeTerm>()
        val base = path.substringBefore('?').trimEnd('/')
        val student = sheet.student
        currentCoroutineContext().ensureActive()
        AcademicReadGuard.check()
        val normal = try {
            AcademicRecords.normalGradeIds(web.read("$base/get-not-retake-grade/$student", path).body)
        } catch (expired: SdjuSessionExpired) {
            throw expired
        } catch (_: JSONException) {
            emptySet()
        } catch (_: IOException) {
            emptySet()
        }
        val terms = sheet.semesters.map { (id, label) ->
            currentCoroutineContext().ensureActive()
            AcademicReadGuard.check()
            try {
                val response = web.read("$base/info/$student?semester=$id", path)
                AcademicRecords.grades(response.body, id, label, normal)
            } catch (expired: SdjuSessionExpired) {
                throw expired
            } catch (_: IOException) {
                GradeTerm(label, emptyList(), id, "该学期成绩读取失败，请刷新重试")
            } catch (_: JSONException) {
                GradeTerm(label, emptyList(), id, "无法识别该学期成绩，请刷新重试")
            }
        }
        if (terms.all { it.problem != null }) {
            throw AcademicError("未能读取各学期成绩，请稍后刷新")
        }
        terms
    }

    private suspend fun <T> query(title: String, fallback: String, load: suspend (String) -> T): T =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val reuse = menu != null
                suspend fun read(): T = try {
                    currentCoroutineContext().ensureActive()
                    // Waiting for another column may outlive this window's authorization.
                    AcademicReadGuard.check()
                    val paths = menu ?: menuPaths(academicArray(web.login())).also {
                        currentCoroutineContext().ensureActive()
                        AcademicReadGuard.check()
                        menu = it
                    }
                    load(paths[title] ?: fallback).also {
                        currentCoroutineContext().ensureActive()
                        AcademicReadGuard.check()
                    }
                } catch (_: JSONException) {
                    // Platform parse errors may include response fields or student identifiers.
                    throw AcademicError("无法识别教务页面中的数据，请稍后刷新")
                }
                try {
                    read()
                } catch (expired: SdjuSessionExpired) {
                    menu = null
                    if (!reuse) throw expiredNotice()
                    // A fresh session that also expires must not be reused on the next refresh.
                    try {
                        read()
                    } catch (_: SdjuSessionExpired) {
                        menu = null
                        throw expiredNotice()
                    }
                }
            }
        }

    private fun expiredNotice() = AcademicError("教务登录已过期，请刷新或重新登录校园账号")

    private fun menuPaths(items: JSONArray): Map<String, String> = buildMap {
        fun visit(list: JSONArray) {
            for (i in 0 until list.length()) {
                val item = list.getJSONObject(i)
                val url = root.resolve(item.value("href"))
                if (url != null && url.host == root.host && url.isHttps &&
                    url.port == root.port && url.username.isEmpty() && url.password.isEmpty() &&
                    url.encodedPath.startsWith("/for-std/")) {
                    put(item.value("title"), url.encodedPath)
                }
                item.optJSONArray("children")?.let(::visit)
            }
        }
        visit(items)
    }
}
