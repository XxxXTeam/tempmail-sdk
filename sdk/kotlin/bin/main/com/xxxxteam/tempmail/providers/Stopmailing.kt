package com.xxxxteam.tempmail.providers

import com.xxxxteam.tempmail.Email
import com.xxxxteam.tempmail.EmailInfo
import com.xxxxteam.tempmail.Normalize
import com.xxxxteam.tempmail.Provider
import kotlinx.serialization.json.JsonObject

/**
 * stopmailing 渠道（stopmailing.net）。
 *
 * 匿名 POST /emails 创建地址（默认 10 分钟 TTL）；GET /emails/{address}/messages
 * 列摘要（已带 text body），逐封 GET /emails/{address}/messages/{id} 取
 * body + body_html。地址本身即读取凭据，token 可为空。
 *
 * 服务端响应 JSON 的字符串值内存在未转义控制字符（裸换行），标准解析会失败，
 * 因此解析前先在字符串字面量内部做控制字符转义。
 *
 * @property channel 对外渠道标识
 */
class Stopmailing(private val channel: String) : Provider {

    private val acceptHeaders = mapOf("Accept" to "application/json")

    /** 仅在字符串字面量内部把裸 \n/\r/\t 转义，已转义序列原样保留。 */
    private fun sanitizeJson(raw: String): String {
        if (raw.isEmpty()) return raw
        val out = StringBuilder(raw.length + 16)
        var inString = false
        var escaped = false
        for (c in raw) {
            if (inString) {
                if (escaped) {
                    escaped = false
                    out.append(c)
                    continue
                }
                when (c) {
                    '\\' -> {
                        escaped = true
                        out.append(c)
                    }
                    '"' -> {
                        inString = false
                        out.append(c)
                    }
                    '\n' -> out.append("\\n")
                    '\r' -> out.append("\\r")
                    '\t' -> out.append("\\t")
                    else -> out.append(c)
                }
                continue
            }
            if (c == '"') inString = true
            out.append(c)
        }
        return out.toString()
    }

    /** GET 并解析净化后的 JSON，非 2xx 抛异常。 */
    private suspend fun getJson(path: String): JsonObject? {
        val resp = ProviderUtil.httpGet("$API_BASE$path", acceptHeaders)
        resp.ensureSuccess()
        return ProviderUtil.parseObject(sanitizeJson(resp.body))
    }

    /** 匿名创建邮箱：地址本身即读取凭据。 */
    override suspend fun generate(): EmailInfo {
        val resp = ProviderUtil.httpPost("$API_BASE/emails", headers = acceptHeaders)
        resp.ensureSuccess()
        val email = ProviderUtil.parseObject(sanitizeJson(resp.body))?.get("email") as? JsonObject
        val address = ProviderUtil.str(email, "address").trim()
        if (address.isEmpty()) {
            throw RuntimeException("stopmailing: 无效的创建响应")
        }
        return EmailInfo(email = address, channel = channel)
    }

    /** 获取邮件列表并逐封补全正文，单封详情失败时保留摘要。 */
    override suspend fun getEmails(info: EmailInfo): List<Email> {
        val address = info.email.trim()
        if (address.isEmpty()) {
            throw RuntimeException("stopmailing: 邮箱地址为空")
        }
        val root = getJson("/emails/$address/messages") ?: return emptyList()
        val rows = ProviderUtil.arr(root, "messages") ?: return emptyList()

        val result = mutableListOf<Email>()
        for (row in rows.filterIsInstance<JsonObject>()) {
            val messageId = ProviderUtil.str(row, "id").trim()
            var bodyText = ProviderUtil.str(row, "body")
            var bodyHtml = ""
            if (messageId.isNotEmpty()) {
                val detail = fetchDetail(address, messageId)
                if (detail != null) {
                    val detailText = ProviderUtil.str(detail, "body")
                    if (detailText.isNotBlank()) {
                        bodyText = detailText
                    }
                    bodyHtml = ProviderUtil.str(detail, "body_html")
                }
            }
            result.add(
                Normalize.fromMap(
                    mapOf(
                        "id" to messageId,
                        "from" to ProviderUtil.str(row, "from"),
                        "to" to ProviderUtil.str(row, "to"),
                        "subject" to ProviderUtil.str(row, "subject"),
                        "body" to ProviderUtil.firstNonEmpty(bodyText, bodyHtml),
                        "date" to ProviderUtil.firstNonEmpty(
                            ProviderUtil.str(row, "date"),
                            ProviderUtil.str(row, "received_at"),
                        ),
                    ),
                    address,
                ),
            )
        }
        return result
    }

    /** 拉取单封详情（text + html 双版本），失败返回 null。 */
    private suspend fun fetchDetail(address: String, messageId: String): JsonObject? {
        return try {
            getJson("/emails/$address/messages/$messageId")
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val API_BASE = "https://stopmailing.net/api"
    }
}
