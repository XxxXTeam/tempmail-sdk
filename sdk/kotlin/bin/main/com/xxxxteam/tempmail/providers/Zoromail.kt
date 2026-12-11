package com.xxxxteam.tempmail.providers

import com.xxxxteam.tempmail.Email
import com.xxxxteam.tempmail.EmailInfo
import com.xxxxteam.tempmail.Normalize
import com.xxxxteam.tempmail.Provider
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * zoromail 渠道（zoromail.com）。
 *
 * 会话式 JSON API：POST api.php 携带 op 操作码，创建返回 Bearer 令牌，
 * 读列表用 op=inbox，读正文用 op=message；需带 Origin/Referer 通过站点来源校验，
 * 响应中 ok 非 true 即视为失败。
 *
 * @property channel 对外渠道标识
 */
class Zoromail(private val channel: String) : Provider {

    private val baseHeaders = mapOf(
        "Accept" to "application/json",
        "Content-Type" to "application/json",
        "Origin" to "https://zoromail.com",
        "Referer" to "https://zoromail.com/",
    )

    /** 调用 api.php 并返回通过 ok 校验的响应对象。 */
    private suspend fun call(payload: String, token: String): JsonObject {
        val headers = if (token.isEmpty()) {
            baseHeaders
        } else {
            baseHeaders + ("Authorization" to "Bearer $token")
        }
        val resp = ProviderUtil.httpPost(
            API_URL,
            body = payload,
            contentType = "application/json",
            headers = headers,
        )
        if (!resp.isOk) throw RuntimeException("zoromail: HTTP ${resp.statusCode}")
        val out = ProviderUtil.parseObject(resp.body) ?: throw RuntimeException("zoromail: 无效的响应")
        if (!ProviderUtil.bool(out, "ok")) throw RuntimeException("zoromail: 服务返回失败")
        return out
    }

    /** 创建邮箱，返回的 token 即后续读取凭据。 */
    override suspend fun generate(): EmailInfo {
        val data = call("""{"op":"generate"}""", "")
        val email = ProviderUtil.str(data, "email").trim()
        val token = ProviderUtil.str(data, "token").trim()
        if (email.isEmpty() || token.isEmpty()) {
            throw RuntimeException("zoromail: 无效的创建响应")
        }
        return EmailInfo(
            email = email,
            channel = channel,
            token = token,
            expiresAt = ProviderUtil.str(data, "expires_at"),
        )
    }

    /** 读取邮件列表并逐封拉取正文，单封失败跳过。 */
    override suspend fun getEmails(info: EmailInfo): List<Email> {
        val token = info.token.trim()
        if (token.isEmpty()) throw RuntimeException("zoromail: 空会话令牌")
        val inbox = call("""{"op":"inbox"}""", token)
        val rows = ProviderUtil.arr(inbox, "messages") ?: return emptyList()

        val result = mutableListOf<Email>()
        for (item in rows.filterIsInstance<JsonObject>()) {
            val id = (item["id"] as? JsonPrimitive)?.longOrNull ?: continue
            val detail = try {
                call("""{"op":"message","id":$id}""", token)
            } catch (_: Exception) {
                continue
            }
            result.add(
                Normalize.fromMap(
                    mapOf(
                        "id" to ProviderUtil.str(detail, "id"),
                        "from" to ProviderUtil.str(detail, "from"),
                        "subject" to ProviderUtil.str(detail, "subject"),
                        "body" to ProviderUtil.firstNonEmpty(
                            ProviderUtil.str(detail, "body_text"),
                            ProviderUtil.str(detail, "body_html"),
                        ),
                        "received_at" to ProviderUtil.str(detail, "received_at"),
                    ),
                    info.email,
                ),
            )
        }
        return result
    }

    private companion object {
        const val API_URL = "https://zoromail.com/api.php"
    }
}
