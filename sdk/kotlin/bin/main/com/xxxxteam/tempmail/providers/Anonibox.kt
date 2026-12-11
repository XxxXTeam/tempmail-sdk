package com.xxxxteam.tempmail.providers

import com.xxxxteam.tempmail.Email
import com.xxxxteam.tempmail.EmailInfo
import com.xxxxteam.tempmail.Normalize
import com.xxxxteam.tempmail.Provider
import kotlinx.serialization.json.JsonObject

/**
 * anonibox 渠道（anonibox.com）。
 *
 * 纯 REST，免 key，Bearer token 认证，24h TTL：POST /inbox（空 JSON body）
 * 创建地址并返回 Bearer token；GET /inbox/{address}/messages 列摘要（含 otp）；
 * GET /inbox/{address}/messages/{id} 详情，提供净化后的完整 text + html。
 * 读取凭据为创建时返回的 token。
 *
 * 坑：anonibox.com 对所有请求 307 重定向到 www.anonibox.com，跟随跨子域重定向
 * 会丢弃 Authorization 头导致 401，因此直接请求 www 主机；地址进入路径段必须
 * URL 编码（@ → %40）。
 *
 * @property channel 对外渠道标识
 */
class Anonibox(private val channel: String) : Provider {

    private val jsonHeaders = mapOf(
        "Accept" to "application/json",
        "Content-Type" to "application/json",
    )

    /**
     * 匿名创建 anonibox 邮箱（24h TTL）。
     *
     * @return 邮箱信息（token 为创建时返回的 Bearer token）
     */
    override suspend fun generate(): EmailInfo {
        val resp = ProviderUtil.httpPost(
            "$API_BASE/inbox",
            body = "{}",
            contentType = "application/json",
            headers = jsonHeaders,
        )
        if (!resp.isOk) {
            throw RuntimeException("anonibox: HTTP ${resp.statusCode}: ${resp.body.trim()}")
        }
        val root = ProviderUtil.parseObject(resp.body)
        val address = ProviderUtil.str(root, "address").trim()
        val token = ProviderUtil.str(root, "token").trim()
        if (address.isEmpty() || token.isEmpty()) {
            throw RuntimeException("anonibox: 创建响应缺少 address 或 token")
        }
        return EmailInfo(email = address, channel = channel, token = token)
    }

    /**
     * 获取邮件列表并逐封拉取完整正文（text + html），单封详情失败时保留摘要。
     *
     * @param info 创建时保存的邮箱信息（token 为 Bearer token）
     * @return 邮件列表
     */
    override suspend fun getEmails(info: EmailInfo): List<Email> {
        val address = info.email.trim()
        if (address.isEmpty()) {
            throw RuntimeException("anonibox: 邮箱地址为空")
        }
        if (info.token.isBlank()) {
            throw RuntimeException("anonibox: token 缺失")
        }
        val enc = ProviderUtil.urlEncode(address)
        val listResp = ProviderUtil.httpGet("$API_BASE/inbox/$enc/messages", authHeaders(info.token))
        if (!listResp.isOk) {
            throw RuntimeException("anonibox: HTTP ${listResp.statusCode}: ${listResp.body.trim()}")
        }
        val rows = ProviderUtil.arr(ProviderUtil.parseObject(listResp.body), "messages")
            ?: return emptyList()

        val result = mutableListOf<Email>()
        for (item in rows.filterIsInstance<JsonObject>()) {
            val messageId = ProviderUtil.str(item, "id").trim()
            var textBody = ""
            var htmlBody = ""
            if (messageId.isNotEmpty()) {
                val detail = fetchDetail(enc, messageId, info.token)
                if (detail != null) {
                    textBody = ProviderUtil.str(detail, "text")
                    htmlBody = ProviderUtil.str(detail, "html")
                }
            }
            result.add(
                Normalize.fromMap(
                    mapOf(
                        "id" to messageId,
                        "from" to ProviderUtil.str(item, "from"),
                        "to" to address,
                        "subject" to ProviderUtil.str(item, "subject"),
                        "body" to ProviderUtil.firstNonEmpty(textBody, htmlBody),
                        "date" to ProviderUtil.str(item, "receivedAt"),
                    ),
                    address,
                ),
            )
        }
        return result
    }

    /** 拉取单封详情（净化后的 text + html），失败返回 null。 */
    private suspend fun fetchDetail(enc: String, messageId: String, token: String): JsonObject? {
        return try {
            val resp = ProviderUtil.httpGet("$API_BASE/inbox/$enc/messages/$messageId", authHeaders(token))
            if (resp.isOk) ProviderUtil.parseObject(resp.body) else null
        } catch (_: Exception) {
            null
        }
    }

    /** 构造带 Bearer token 的请求头。 */
    private fun authHeaders(token: String): Map<String, String> =
        jsonHeaders + ("Authorization" to "Bearer $token")

    private companion object {
        const val API_BASE = "https://www.anonibox.com/api"
    }
}
