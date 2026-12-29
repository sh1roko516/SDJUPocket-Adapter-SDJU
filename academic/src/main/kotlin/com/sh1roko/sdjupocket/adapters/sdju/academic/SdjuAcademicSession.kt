package com.sh1roko.sdjupocket.adapters.sdju.academic

import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup

/** Only the host handles identity, tickets, redirects and cookies. All inputs are school-relative paths. */
interface SdjuAcademicSession {
    /** Start a fresh authenticated session and return its menu document. */
    suspend fun login(): String

    /** Return the final path after redirects. Never follow another origin or an unauthorised route. */
    suspend fun read(path: String, referer: String? = null): SdjuAcademicPage

    companion object {
        const val ORIGIN = "https://jwgl.sdju.edu.cn"
    }
}

/** Do not retain request URLs or query strings on a response. */
class SdjuAcademicPage(val path: String, val body: String) {
    private val url get() = SdjuAcademicSession.ORIGIN + path
    internal val lastSegment get() = url.toHttpUrl().pathSegments.last()
    internal val doc by lazy { Jsoup.parse(body, url) }
}

/** Only an expired, previously authenticated session may be renewed once. */
class SdjuSessionExpired : IOException()
