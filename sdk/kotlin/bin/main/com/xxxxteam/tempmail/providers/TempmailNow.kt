package com.xxxxteam.tempmail.providers

import com.xxxxteam.tempmail.Email
import com.xxxxteam.tempmail.EmailInfo
import com.xxxxteam.tempmail.Normalize
import com.xxxxteam.tempmail.Provider
import kotlinx.serialization.json.JsonObject

/**
 * tempmail.now 渠道（tempmail.now）。
 *
 * 站点无正式 API：GET /api/temp_email 创建会话并下发 Cookie，
 * 后续 GET /fetch_emails 凭 Cookie 读取整个收件箱（正文为 HTML，列表直接返回）。
 * Cookie 值即读取凭据，token 保存完整 Cookie 请求头。
 *
 * 会话隔离：本端 HTTP 客户端未启用 Cookie 容器，Cookie 以显式请求头传递，
 * 不会与其他渠道共享会话。
 *
 * @property channel 对外渠道标识
 */
class TempmailNow(private val channel: String) : Provider {

    private val acceptHeaders = mapOf("Accept" to "application/json")

    /** 创建 30 分钟会话并保存 Cookie。 */
    override suspend fun generate(): EmailInfo {
        val resp = ProviderUtil.httpGet("$API_BASE/api/temp_email?duration=30", acceptHeaders)
        resp.ensureSuccess()
        val email = ProviderUtil.str(ProviderUtil.parseObject(resp.body), "email").trim()
        val cookie = ProviderUtil.extractAllCookies(resp.setCookies)
        if (email.isEmpty() || cookie.isEmpty()) {
            throw RuntimeException("tempmail.now: 无效的创建响应")
        }
        return EmailInfo(email = email, channel = channel, token = cookie)
    }

    /** 凭 Cookie 读取收件箱。 */
    override suspend fun getEmails(info: EmailInfo): List<Email> {
        val cookie = info.token.trim()
        if (cookie.isEmpty()) throw RuntimeException("tempmail.now: 空会话 Cookie")
        val resp = ProviderUtil.httpGet(
            "$API_BASE/fetch_emails",
            acceptHeaders + ("Cookie" to cookie),
        )
        resp.ensureSuccess()
        val rows = ProviderUtil.arr(ProviderUtil.parseObject(resp.body), "emails")
            ?: return emptyList()

        return rows.filterIsInstance<JsonObject>().map { item ->
            Normalize.fromMap(
                mapOf(
                    "id" to ProviderUtil.str(item, "id"),
                    "from" to ProviderUtil.str(item, "from_address"),
                    "subject" to ProviderUtil.str(item, "subject"),
                    "body" to ProviderUtil.str(item, "body"),
                    "received_at" to ProviderUtil.str(item, "received_at"),
                ),
                info.email,
            )
        }
    }

    private companion object {
        const val API_BASE = "https://tempmail.now"
    }
}
