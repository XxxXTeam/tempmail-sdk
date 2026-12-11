package com.xxxxteam.tempmail.providers

import com.xxxxteam.tempmail.Email
import com.xxxxteam.tempmail.EmailInfo
import com.xxxxteam.tempmail.Normalize
import com.xxxxteam.tempmail.Provider
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * agent-temp-mail 渠道（agent-temp-mail.com）。
 *
 * POST /v1/bootstrap 返回密钥派生地址与 Ed25519 私钥（PKCS8 base64url），
 * 私钥作为 Bearer 令牌调用 /v1/easy 工具接口：list_messages 列摘要，
 * get_message 取正文；正文只提供纯文本。
 *
 * @property channel 对外渠道标识
 */
class AgentTempMail(private val channel: String) : Provider {

    private val acceptHeaders = mapOf("Accept" to "application/json")

    /** 生成密钥派生地址，私钥即读取凭据。 */
    override suspend fun generate(): EmailInfo {
        val resp = ProviderUtil.httpPost(
            "$API_BASE/v1/bootstrap",
            body = "{}",
            contentType = "application/json",
            headers = acceptHeaders,
        )
        resp.ensureSuccess()
        val data = ProviderUtil.parseObject(resp.body)
        val address = ProviderUtil.str(data, "address").trim()
        val privateKey = ProviderUtil.str(data, "private_key_pkcs8").trim()
        if (address.isEmpty() || privateKey.isEmpty()) {
            throw RuntimeException("agent-temp-mail: 无效的创建响应")
        }
        return EmailInfo(email = address, channel = channel, token = privateKey)
    }

    /** 列出消息元数据并逐封读取正文，单封失败跳过。 */
    override suspend fun getEmails(info: EmailInfo): List<Email> {
        val token = info.token.trim()
        if (token.isEmpty()) throw RuntimeException("agent-temp-mail: 空会话令牌")
        val page = easy(token, """{"tool":"list_messages","arguments":{}}""")
        val messages = ProviderUtil.arr(page, "messages") ?: return emptyList()

        val result = mutableListOf<Email>()
        for (item in messages.filterIsInstance<JsonObject>()) {
            val messageId = ProviderUtil.str(item, "id").trim()
            if (messageId.isEmpty()) continue
            val payload = buildJsonObject {
                put("tool", "get_message")
                put("arguments", buildJsonObject { put("message_id", messageId) })
            }
            val detail = try {
                easy(token, payload.toString())
            } catch (_: Exception) {
                continue
            }
            result.add(
                Normalize.fromMap(
                    mapOf(
                        "id" to ProviderUtil.str(detail, "id"),
                        "from" to ProviderUtil.str(detail, "sender"),
                        "subject" to ProviderUtil.str(detail, "subject"),
                        "body" to ProviderUtil.str(detail, "text"),
                        "received_at" to ProviderUtil.str(detail, "received_at"),
                    ),
                    info.email,
                ),
            )
        }
        return result
    }

    /** 调用 /v1/easy 工具接口并返回 result 对象。 */
    private suspend fun easy(token: String, payload: String): JsonObject {
        val resp = ProviderUtil.httpPost(
            "$API_BASE/v1/easy",
            body = payload,
            contentType = "application/json",
            headers = acceptHeaders + ("Authorization" to "Bearer $token"),
        )
        resp.ensureSuccess()
        return ProviderUtil.parseObject(resp.body)?.get("result") as? JsonObject
            ?: throw RuntimeException("agent-temp-mail: 无效的响应")
    }

    private companion object {
        const val API_BASE = "https://agent-temp-mail.com"
    }
}
