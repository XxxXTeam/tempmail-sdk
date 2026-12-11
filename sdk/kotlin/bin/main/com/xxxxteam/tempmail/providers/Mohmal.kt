package com.xxxxteam.tempmail.providers

import com.xxxxteam.tempmail.Email
import com.xxxxteam.tempmail.EmailInfo
import com.xxxxteam.tempmail.Normalize
import com.xxxxteam.tempmail.Provider

/**
 * mohmal 渠道（mohmal.com）。
 *
 * 会话型（connect.sid Cookie）：GET /en 建立初始会话 → POST /en/create/random
 * 不跟随 302 并收集 connect.sid → GET /en/inbox 解析
 * `<div class="email" data-email="xxx@yyy">`。收信复用同一 Cookie 拉取
 * /en/inbox 的 `<tr data-msg-id="N">` 摘要，逐封 GET /en/message/{id}
 * 取完整 HTML 正文。
 *
 * 会话隔离：本端 HTTP 客户端未启用 Cookie 容器，token 保存完整 Cookie 请求头
 * （"connect.sid=..."），读取时以请求级 Cookie 显式携带，不会与其他渠道共享会话。
 *
 * @property channel 对外渠道标识
 */
class Mohmal(private val channel: String) : Provider {

    private companion object {
        const val BASE_URL = "https://www.mohmal.com"
        const val DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36 Edg/146.0.0.0"

        val ADDRESS_RE = Regex("data-email=\"([^\"]+@[^\"]+)\"")
        val ITEM_RE = Regex("(?is)<tr data-msg-id=\"(\\d+)\"[^>]*>(.*?)</tr>")
        val SUBJECT_RE = Regex("(?is)<td class=\"subject\">(.*?)</td>")
        val TIME_RE = Regex("(?is)<td class=\"time\">(.*?)</td>")
        val SENDER_RE = Regex("(?is)<td class=\"sender\">(.*?)</td>")
        val TAG_RE = Regex("<[^>]*>")
    }

    /** 构造 mohmal 页面请求通用头。 */
    private fun pageHeaders(referer: String, cookie: String?): Map<String, String> {
        val headers = linkedMapOf(
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.9",
            "User-Agent" to DEFAULT_UA,
        )
        if (referer.isNotEmpty()) headers["Referer"] = referer
        if (!cookie.isNullOrEmpty()) headers["Cookie"] = cookie
        return headers
    }

    /** 去除 HTML 标签与常见实体，用于列表摘要字段。 */
    private fun stripTags(raw: String): String = TAG_RE.replace(raw, "")
        .replace("&amp;", "&")
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#039;", "'")
        .trim()

    /** 带会话拉取 /en/inbox 原始 HTML。 */
    private suspend fun fetchInbox(cookie: String): String {
        val resp = ProviderUtil.httpGet("$BASE_URL/en/inbox", pageHeaders("$BASE_URL/en", cookie))
        resp.ensureSuccess()
        return resp.body
    }

    /** 匿名创建 mohmal 邮箱：首页建会话 → create/random 分配地址。 */
    override suspend fun generate(): EmailInfo {
        val home = ProviderUtil.httpGet("$BASE_URL/en", pageHeaders("", null))
        home.ensureSuccess()
        var cookie = ProviderUtil.extractAllCookies(home)

        // 不跟随 302，从响应头收集 connect.sid
        val create = ProviderUtil.httpPost(
            "$BASE_URL/en/create/random",
            headers = pageHeaders("$BASE_URL/en", cookie),
            followRedirects = false,
        )
        cookie = ProviderUtil.mergeCookieStrings(cookie, ProviderUtil.extractAllCookies(create))
        if (cookie.isEmpty()) {
            throw RuntimeException("mohmal: 未获取到会话 Cookie")
        }

        val address = ADDRESS_RE.find(fetchInbox(cookie))?.groupValues?.get(1) ?: ""
        if (address.isEmpty()) {
            throw RuntimeException("mohmal: 收件箱页未返回邮箱地址")
        }
        return EmailInfo(email = address, channel = channel, token = cookie)
    }

    /** 获取邮件列表并逐封拉取正文，单封详情失败时保留摘要。 */
    override suspend fun getEmails(info: EmailInfo): List<Email> {
        val cookie = info.token.trim()
        if (cookie.isEmpty()) {
            throw RuntimeException("mohmal: token 为空（缺少会话）")
        }
        val page = fetchInbox(cookie)

        val result = mutableListOf<Email>()
        for (rowMatch in ITEM_RE.findAll(page)) {
            val messageId = rowMatch.groupValues[1]
            val row = rowMatch.groupValues[2]
            val subject = SUBJECT_RE.find(row)?.let { stripTags(it.groupValues[1]) } ?: ""
            val date = TIME_RE.find(row)?.let { stripTags(it.groupValues[1]) } ?: ""
            val from = SENDER_RE.find(row)?.let { stripTags(it.groupValues[1]) } ?: ""
            result.add(
                Normalize.fromMap(
                    mapOf(
                        "id" to messageId,
                        "from" to from,
                        "to" to info.email,
                        "subject" to subject,
                        "body" to fetchMessage(cookie, messageId),
                        "date" to date,
                    ),
                    info.email,
                ),
            )
        }
        return result
    }

    /** 拉取单封正文（完整 HTML 邮件体），失败返回空串。 */
    private suspend fun fetchMessage(cookie: String, messageId: String): String {
        return try {
            val resp = ProviderUtil.httpGet(
                "$BASE_URL/en/message/$messageId",
                pageHeaders("$BASE_URL/en/inbox", cookie),
            )
            if (resp.isOk) resp.body else ""
        } catch (_: Exception) {
            ""
        }
    }
}
