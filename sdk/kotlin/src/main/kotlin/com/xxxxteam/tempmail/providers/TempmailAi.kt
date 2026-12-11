package com.xxxxteam.tempmail.providers

import com.xxxxteam.tempmail.Email
import com.xxxxteam.tempmail.EmailInfo
import com.xxxxteam.tempmail.Normalize
import com.xxxxteam.tempmail.Provider
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * tempmail.ai 渠道（tempmail.ai）。
 *
 * 匿名 POST /accounts 创建邮箱与密码，POST /token 换取 Bearer 令牌；
 * GET /messages 列摘要，GET /messages/{id} 取正文（含 text/html）。
 *
 * @property channel 对外渠道标识
 */
class TempmailAi(private val channel: String) : Provider {

    private val acceptHeaders = mapOf("Accept" to "application/json")

    /** 创建邮箱并换取读取令牌。 */
    override suspend fun generate(): EmailInfo {
        val createResp = ProviderUtil.httpPost(
            "$API_BASE/accounts",
            body = "{}",
            contentType = "application/json",
            headers = acceptHeaders,
        )
        createResp.ensureSuccess()
        val account = ProviderUtil.parseObject(createResp.body)
        val address = ProviderUtil.str(account, "address").trim()
        val password = ProviderUtil.str(account, "password").trim()
        if (address.isEmpty() || password.isEmpty()) {
            throw RuntimeException("tempmail.ai: 无效的创建响应")
        }

        val payload = buildJsonObject {
            put("address", address)
            put("password", password)
        }
        val tokenResp = ProviderUtil.httpPost(
            "$API_BASE/token",
            body = payload.toString(),
            contentType = "application/json",
            headers = acceptHeaders,
        )
        tokenResp.ensureSuccess()
        val token = ProviderUtil.str(ProviderUtil.parseObject(tokenResp.body), "token").trim()
        if (token.isEmpty()) throw RuntimeException("tempmail.ai: 未获取到令牌")

        return EmailInfo(
            email = address,
            channel = channel,
            token = token,
            expiresAt = ProviderUtil.str(account, "expires_at"),
        )
    }

    /** 读取邮件列表并逐封拉取正文，单封失败跳过。 */
    override suspend fun getEmails(info: EmailInfo): List<Email> {
        val token = info.token.trim()
        if (token.isEmpty()) throw RuntimeException("tempmail.ai: 空会话令牌")
        val authHeaders = acceptHeaders + ("Authorization" to "Bearer $token")
        val listResp = ProviderUtil.httpGet("$API_BASE/messages", authHeaders)
        listResp.ensureSuccess()
        val items = ProviderUtil.arr(ProviderUtil.parseObject(listResp.body), "items")
            ?: return emptyList()

        val result = mutableListOf<Email>()
        for (item in items.filterIsInstance<JsonObject>()) {
            val messageId = ProviderUtil.str(item, "id").trim()
            if (messageId.isEmpty()) continue
            val detail = try {
                val resp = ProviderUtil.httpGet(
                    "$API_BASE/messages/${ProviderUtil.urlEncode(messageId)}",
                    authHeaders,
                )
                if (!resp.isOk) null else ProviderUtil.parseObject(resp.body)
            } catch (_: Exception) {
                null
            } ?: continue
            result.add(
                Normalize.fromMap(
                    mapOf(
                        "id" to ProviderUtil.str(detail, "id"),
                        "from" to ProviderUtil.str(detail, "from"),
                        "subject" to ProviderUtil.str(detail, "subject"),
                        "body" to ProviderUtil.firstNonEmpty(
                            ProviderUtil.str(detail, "text"),
                            ProviderUtil.str(detail, "html"),
                        ),
                        "created_at" to ProviderUtil.str(detail, "created_at"),
                    ),
                    info.email,
                ),
            )
        }
        return result
    }

    private companion object {
        const val API_BASE = "https://www.tempmail.ai/api/v1"
    }
}
