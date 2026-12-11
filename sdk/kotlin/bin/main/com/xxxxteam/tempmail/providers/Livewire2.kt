package com.xxxxteam.tempmail.providers

import com.xxxxteam.tempmail.Email
import com.xxxxteam.tempmail.EmailInfo
import com.xxxxteam.tempmail.Normalize
import com.xxxxteam.tempmail.Provider
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.random.Random

/**
 * Livewire2 引擎（txen.de 与 burnermailbox.com 共用）。
 *
 * 建箱流程（严格按序）：
 * 1. GET base → 组件1（x-data 含 "in_app: true"）的 wire:initial-data 提供
 *    fingerprint + serverMemo（含 domains）+ CSRF（hidden input）。
 * 2. POST actions：syncInput user + callMethod setDomain。
 * 3. POST actions：callMethod create 建箱（失败经 effects.dispatches 报告）。
 * 4. GET mailbox → 组件2（x-data 含 "id: 0"）的 wire:initial-data
 *    （必须在建箱之后请求：建箱前页面不含该组件）。
 * 5. POST actions：fireEvent syncEmail [email]。
 * 6. POST app：fireEvent syncEmail + fetchMessages → 初始 messages，
 *    合并响应 serverMemo 后作为收信会话凭据。
 *
 * 收信：POST app fireEvent fetchMessages → serverMemo.data.messages，
 * 每项 `{id,date,subject,sender_email,content}`，content 即完整 HTML 正文，
 * 无需单独详情请求；响应中的 serverMemo 无需回存，使用初始保存的 memo 可重复轮询。
 *
 * 协议坑：wire:initial-data 是 HTML 属性内的 JSON，属性值中的引号转义为
 * `&quot;`，必须先 HTML 反转义再解析；每次 POST 必须带 x-csrf-token 与
 * x-livewire: true 头；组件1 的 memo 在步骤 2/3 间需用响应的 data/checksum
 * 滚动合并；全程使用浏览器 UA。Laravel 每次响应都会滚动下发 session cookie，
 * 必须显式收集并在后续请求携带（SDK HttpClient 无 Cookie 容器）。
 * 会话凭据（fingerprint/serverMemo/csrf/cookies）序列化为 JSON 存入 token 字段
 * （Kotlin String 无长度截断）。
 *
 * @property channel 对外渠道标识
 * @property base 站点根 URL
 */
open class Livewire2(
    private val channel: String,
    private val base: String,
) : Provider {

    private val actions = "$base/livewire/message/frontend.actions"
    private val app = "$base/livewire/message/frontend.app"
    private val mailbox = "$base/mailbox/"

    /**
     * 单次会话的可变上下文：CSRF 与滚动 Cookie。
     *
     * Laravel 每次响应都会更新 session cookie；SDK HttpClient 无 Cookie 容器，
     * 因此必须把每个响应（含 POST）的 Set-Cookie 合并回来，否则建箱后的页面
     * 会按未建箱状态渲染。
     */
    private class Ctx {
        var csrf: String = ""
        var cookies: String = ""
    }

    /** GET 页面并滚动合并响应 Cookie。 */
    private suspend fun get(ctx: Ctx, url: String, referer: String): HttpResp {
        val resp = ProviderUtil.httpGet(url, pageHeaders(referer, ctx.cookies))
        ctx.cookies = ProviderUtil.mergeCookieStrings(ctx.cookies, ProviderUtil.extractAllCookies(resp))
        if (!resp.isOk) {
            throw RuntimeException(
                "livewire2($channel): GET $url 失败 http ${resp.statusCode}: ${resp.body.trim()}",
            )
        }
        return resp
    }

    /** 通用建箱流程，域名取组件域名列表第一个。 */
    override suspend fun generate(): EmailInfo {
        // 站点/CDN 会间歇性下发缺字段（无 user/domain 等）的旧渲染变体，其 checksum 与
        // 完整 memo 不匹配会导致后续 POST 500，故检测到残缺 memo 时重取首页。
        val ctx = Ctx()
        var comp1: JsonObject? = null
        for (attempt in 0 until 3) {
            val page = get(ctx, base, "").body
            ctx.csrf = findCsrf(page)
            val candidate = ProviderUtil.parseObject(findComponent(page, "in_app: true"))
            val data = (candidate?.get("serverMemo") as? JsonObject)?.get("data") as? JsonObject
            if (candidate != null && data != null &&
                data.containsKey("user") && data.containsKey("domain")
            ) {
                comp1 = candidate
                break
            }
        }
        val comp = comp1 ?: throw RuntimeException(
            "livewire2($channel): 首页组件 memo 残缺（缺少 user/domain 字段），多次重取未恢复",
        )
        val fingerprint1 = comp["fingerprint"]
            ?: throw RuntimeException("livewire2($channel): 组件1缺少 fingerprint")
        var memo1 = comp["serverMemo"] as? JsonObject
            ?: throw RuntimeException("livewire2($channel): 组件1缺少 serverMemo")

        val domains = ((memo1["data"] as? JsonObject)?.get("domains")) as? JsonArray
        val domain = ((domains?.firstOrNull()) as? JsonPrimitive)?.content ?: ""
        if (domain.isEmpty()) {
            throw RuntimeException("livewire2($channel): 无可用域名")
        }

        val local = randomLocal()
        var updates = buildJsonArray {
            add(syncInput(local))
            add(callMethod("setDomain", domain))
        }
        memo1 = mergeMemo(memo1, post(ctx, actions, payload(fingerprint1, memo1, updates)))

        updates = buildJsonArray { add(createUpdate()) }
        val resp2 = post(ctx, actions, payload(fingerprint1, memo1, updates))

        // 站点每日限额等错误通过 effects.dispatches 报告
        val dispatchData = ((resp2["effects"] as? JsonObject)?.get("dispatches") as? JsonArray)
            ?.firstOrNull()?.let { ((it as? JsonObject)?.get("data")) as? JsonObject }
        if (dispatchData != null && ProviderUtil.str(dispatchData, "type") == "error") {
            throw RuntimeException(
                "livewire2($channel): 创建失败: ${ProviderUtil.str(dispatchData, "message")}",
            )
        }
        memo1 = mergeMemo(memo1, resp2)

        val email = "$local@$domain"

        // 步骤4：mailbox 页组件2。必须在建箱之后请求：建箱前页面不含 frontend.app
        // （x-data 含 "id: 0"），只有未建箱变体。
        val mailboxPage = get(ctx, mailbox, base).body
        val comp2 = ProviderUtil.parseObject(findComponent(mailboxPage, "id: 0"))
            ?: throw RuntimeException("livewire2($channel): 组件2解析失败")
        val fingerprint2 = comp2["fingerprint"]
            ?: throw RuntimeException("livewire2($channel): 组件2缺少 fingerprint")
        var memo2 = comp2["serverMemo"] as? JsonObject
            ?: throw RuntimeException("livewire2($channel): 组件2缺少 serverMemo")

        // 步骤5：响应 memo 不合并（与 Go 参考一致）
        post(
            ctx,
            actions,
            payload(fingerprint2, memo2, buildJsonArray { add(fireEvent("syncEmail", email)) }),
        )
        val resp5 = post(
            ctx,
            app,
            payload(
                fingerprint2,
                memo2,
                buildJsonArray {
                    add(fireEvent("syncEmail", email))
                    add(fireEvent("fetchMessages"))
                },
            ),
        )
        val resp5Data = ((resp5["serverMemo"] as? JsonObject)?.get("data")) as? JsonObject
        if (resp5Data != null && resp5Data.containsKey("error")) {
            throw RuntimeException(
                "livewire2($channel): 同步失败: ${ProviderUtil.str(resp5Data, "error")}",
            )
        }
        memo2 = mergeMemo(memo2, resp5)

        val session = buildJsonObject {
            put("fingerprint", fingerprint2)
            put("serverMemo", memo2)
            put("csrf", ctx.csrf)
            put("cookies", ctx.cookies)
            put("actionsUrl", actions)
            put("appUrl", app)
        }
        return EmailInfo(email = email, channel = channel, token = session.toString())
    }

    /** 通用收信（fetchMessages 轮询，content 即 HTML 正文）。 */
    override suspend fun getEmails(info: EmailInfo): List<Email> {
        val address = info.email.trim()
        if (address.isEmpty()) {
            throw RuntimeException("livewire2: 邮箱地址为空")
        }
        if (info.token.isBlank()) {
            throw RuntimeException("livewire2: token 缺失")
        }
        val session = ProviderUtil.parseObject(info.token)
            ?: throw RuntimeException("livewire2: token 解析失败")
        val appUrl = ProviderUtil.str(session, "appUrl")
        val ctx = Ctx()
        ctx.csrf = ProviderUtil.str(session, "csrf")
        ctx.cookies = ProviderUtil.str(session, "cookies")
        val memo = session["serverMemo"] as? JsonObject
            ?: throw RuntimeException("livewire2: token 缺少 serverMemo")
        val resp = post(
            ctx,
            appUrl,
            payload(session["fingerprint"], memo, buildJsonArray { add(fireEvent("fetchMessages")) }),
        )
        val respMemo = resp["serverMemo"] as? JsonObject
            ?: throw RuntimeException("livewire2: 收信响应缺少 serverMemo")
        // Livewire 只回传变化的数据：无新邮件时 serverMemo 不含 data 键，视为空列表
        val data = respMemo["data"] as? JsonObject ?: return emptyList()
        val result = mutableListOf<Email>()
        if (data.containsKey("error")) {
            return result
        }
        val rows = data["messages"] as? JsonArray ?: return result
        for (row in rows.filterIsInstance<JsonObject>()) {
            result.add(
                Normalize.fromMap(
                    mapOf(
                        "id" to ProviderUtil.str(row, "id"),
                        "from" to ProviderUtil.str(row, "sender_email"),
                        "to" to address,
                        "subject" to ProviderUtil.str(row, "subject"),
                        "body" to ProviderUtil.str(row, "content"),
                        "date" to ProviderUtil.str(row, "date"),
                    ),
                    address,
                ),
            )
        }
        return result
    }

    /** 构造页面 GET 请求通用头。 */
    private fun pageHeaders(referer: String, cookie: String): Map<String, String> {
        val headers = linkedMapOf(
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "User-Agent" to UA,
        )
        if (referer.isNotEmpty()) headers["Referer"] = referer
        if (cookie.isNotEmpty()) headers["Cookie"] = cookie
        return headers
    }

    /** 构造 Livewire update 端点 POST 通用头。 */
    private fun postHeaders(csrf: String, cookie: String): Map<String, String> {
        val headers = linkedMapOf(
            "Accept" to "text/html, application/json",
            "User-Agent" to UA,
            "X-CSRF-TOKEN" to csrf,
            "X-Livewire" to "true",
        )
        if (cookie.isNotEmpty()) headers["Cookie"] = cookie
        return headers
    }

    /** 调用 Livewire update 端点并返回解析后的响应。 */
    private suspend fun post(ctx: Ctx, url: String, payload: JsonObject): JsonObject {
        val resp = ProviderUtil.httpPost(
            url,
            body = payload.toString(),
            contentType = "application/json",
            headers = postHeaders(ctx.csrf, ctx.cookies),
        )
        // Laravel 每次响应都会滚动下发 session cookie，必须合并回上下文供后续请求携带
        ctx.cookies = ProviderUtil.mergeCookieStrings(ctx.cookies, ProviderUtil.extractAllCookies(resp))
        if (!resp.isOk) {
            throw RuntimeException(
                "livewire2($channel): HTTP ${resp.statusCode}: ${resp.body.trim()}",
            )
        }
        return ProviderUtil.parseObject(resp.body)
            ?: throw RuntimeException("livewire2($channel): 响应解析失败")
    }

    /** 组装 fingerprint + serverMemo + updates 请求体。 */
    private fun payload(
        fingerprint: JsonElement?,
        memo: JsonObject,
        updates: JsonArray,
    ): JsonObject = buildJsonObject {
        if (fingerprint != null) put("fingerprint", fingerprint)
        put("serverMemo", memo)
        put("updates", updates)
    }

    /** 用响应 serverMemo 滚动合并 data/htmlHash/checksum，返回新 memo。 */
    private fun mergeMemo(memo: JsonObject, resp: JsonObject): JsonObject {
        val respMemo = resp["serverMemo"] as? JsonObject ?: return memo
        val merged = memo.toMutableMap()
        (respMemo["data"] as? JsonObject)?.let { respData ->
            val data = (memo["data"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            data.putAll(respData)
            merged["data"] = JsonObject(data)
        }
        respMemo["checksum"]?.let { merged["checksum"] = it }
        respMemo["htmlHash"]?.let { merged["htmlHash"] = it }
        return JsonObject(merged)
    }

    /** 构造单个 update。 */
    private fun update(type: String, payloadJson: JsonObject): JsonObject = buildJsonObject {
        put("id", randomId())
        put("type", type)
        put("payload", payloadJson)
    }

    /** 构造 fireEvent update。 */
    private fun fireEvent(event: String, vararg params: String): JsonObject =
        update(
            "fireEvent",
            buildJsonObject {
                put("id", randomId())
                put("event", event)
                put("params", buildJsonArray { params.forEach { add(it) } })
            },
        )

    /** 构造 callMethod update。 */
    private fun callMethod(method: String, vararg params: String): JsonObject =
        update(
            "callMethod",
            buildJsonObject {
                put("id", randomId())
                put("method", method)
                put("params", buildJsonArray { params.forEach { add(it) } })
            },
        )

    /** 构造 create 建箱 update（id 固定 "fhdk"，与站点前端行为一致）。 */
    private fun createUpdate(): JsonObject = update(
        "callMethod",
        buildJsonObject {
            put("id", "fhdk")
            put("method", "create")
            put("params", buildJsonArray { })
        },
    )

    /** 构造 syncInput update。 */
    private fun syncInput(value: String): JsonObject = update(
        "syncInput",
        buildJsonObject {
            put("id", randomId())
            put("name", "user")
            put("value", value)
        },
    )

    /** HTML 属性值反转义（wire:initial-data 内的 JSON 需先反转义再解析）。 */
    private fun unescapeHtml(raw: String): String = raw
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#039;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")

    /** 提取首个 hidden input 的 value（CSRF token）。 */
    private fun findCsrf(page: String): String {
        for (tag in HIDDEN_INPUT_RE.findAll(page)) {
            val value = VALUE_RE.find(tag.value)
            if (value != null) {
                return unescapeHtml(value.groupValues[1])
            }
        }
        throw RuntimeException("livewire2: 页面缺少 CSRF token")
    }

    /** 按 x-data 标记提取组件 wire:initial-data（div 或 main 开标签）。 */
    private fun findComponent(page: String, marker: String): String {
        for (match in INITIAL_DATA_RE.findAll(page)) {
            val group = match.groups[1] ?: continue
            val attrStart = group.range.first
            val cut = maxOf(page.lastIndexOf("<div", attrStart), page.lastIndexOf("<main", attrStart))
            if (cut < 0 || page.substring(cut, attrStart).contains(">")) {
                continue
            }
            // 开标签结束：从属性值结束向后扫到未在双引号内的 '>'（属性值内引号均为 &quot;）
            val openEnd = attrEndWithinOpenTag(page, match.range.last + 1)
            val openTag = page.substring(cut, openEnd)
            if (openTag.contains("x-data") && openTag.contains(marker)) {
                return unescapeHtml(group.value)
            }
        }
        throw RuntimeException("livewire2($channel): 页面缺少 x-data 含 $marker 的组件")
    }

    /** 求包含指定属性值结束位置的开标签结束索引（含 '>'）。 */
    private fun attrEndWithinOpenTag(page: String, fromAttrEnd: Int): Int {
        var inQuote = false
        for (i in fromAttrEnd until page.length) {
            val c = page[i]
            when {
                c == '"' -> inQuote = !inQuote
                c == '>' && !inQuote -> return i + 1
            }
        }
        return page.length
    }

    /** 生成 4 位随机小写字母数字 id（Livewire updates payload）。 */
    private fun randomId(): String = randomString(4)

    /** 生成 6-15 位随机本地名。 */
    private fun randomLocal(): String = randomString(6 + Random.nextInt(10))

    /** 生成指定长度的随机小写字母数字串。 */
    private fun randomString(len: Int): String {
        val sb = StringBuilder(len)
        repeat(len) { sb.append(CHARS[Random.nextInt(CHARS.length)]) }
        return sb.toString()
    }

    private companion object {
        /** 全程必须为浏览器 UA。 */
        const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"

        const val CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"

        /** wire:initial-data 属性值。 */
        val INITIAL_DATA_RE = Regex("wire:initial-data=\"([^\"]*)\"")

        /** hidden input 标签（CSRF）。 */
        val HIDDEN_INPUT_RE = Regex("(?i)<input[^>]*type=[\"']hidden[\"'][^>]*>")

        val VALUE_RE = Regex("value=\"([^\"]*)\"")
    }
}
