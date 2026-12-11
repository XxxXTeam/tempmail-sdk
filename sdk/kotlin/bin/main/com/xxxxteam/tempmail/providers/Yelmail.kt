package com.xxxxteam.tempmail.providers

import com.xxxxteam.tempmail.Email
import com.xxxxteam.tempmail.EmailInfo
import com.xxxxteam.tempmail.Normalize
import com.xxxxteam.tempmail.Provider
import kotlinx.serialization.json.JsonObject

/**
 * yelmail 渠道（yelmail.com）。
 *
 * 匿名 POST /inboxes 即得地址与一次性 token，token 以 "inboxID|token" 保存；
 * 列表只返回摘要，正文需逐封 GET /messages/{id}，读取凭据通过 X-Inbox-Token 头传递。
 *
 * @property channel 对外渠道标识
 */
class Yelmail(private val channel: String) : Provider {

    private val acceptHeaders = mapOf("Accept" to "application/json")

    /** 匿名创建收件箱，令牌保存为 "inboxID|token"。 */
    override suspend fun generate(): EmailInfo {
        val resp = ProviderUtil.httpPost(
            "$API_BASE/inboxes",
            body = "{}",
            contentType = "application/json",
            headers = acceptHeaders,
        )
        resp.ensureSuccess()
        val data = ProviderUtil.parseObject(resp.body)?.get("data") as? JsonObject
        val inbox = data?.get("inbox") as? JsonObject
        val address = ProviderUtil.str(inbox, "address").trim()
        val inboxId = ProviderUtil.str(inbox, "id").trim()
        val inboxToken = ProviderUtil.str(data, "token").trim()
        if (address.isEmpty() || inboxId.isEmpty() || inboxToken.isEmpty()) {
            throw RuntimeException("yelmail: 无效的创建响应")
        }
        return EmailInfo(
            email = address,
            channel = channel,
            token = "$inboxId|$inboxToken",
            expiresAt = ProviderUtil.str(inbox, "expiresAt"),
        )
    }

    /** 读取收件箱摘要列表并逐封拉取正文，单封失败跳过。 */
    override suspend fun getEmails(info: EmailInfo): List<Email> {
        val parts = info.token.split("|", limit = 2)
        if (parts.size != 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
            throw RuntimeException("yelmail: 无效的会话令牌")
        }
        val inboxId = parts[0]
        val inboxToken = parts[1]
        val listResp = ProviderUtil.httpGet(
            "$API_BASE/inboxes/${ProviderUtil.urlEncode(inboxId)}/messages",
            acceptHeaders + ("X-Inbox-Token" to inboxToken),
        )
        listResp.ensureSuccess()
        val data = ProviderUtil.parseObject(listResp.body)?.get("data") as? JsonObject
        val items = ProviderUtil.arr(data, "items") ?: return emptyList()

        val result = mutableListOf<Email>()
        for (item in items.filterIsInstance<JsonObject>()) {
            val messageId = ProviderUtil.str(item, "id").trim()
            if (messageId.isEmpty()) continue
            val detail = fetchDetail(inboxToken, messageId) ?: continue
            val from = when (val sender = detail["from"]) {
                is JsonObject -> ProviderUtil.str(sender, "address")
                else -> ProviderUtil.str(detail, "from")
            }
            result.add(
                Normalize.fromMap(
                    mapOf(
                        "id" to ProviderUtil.str(detail, "id"),
                        "from" to from,
                        "subject" to ProviderUtil.str(detail, "subject"),
                        "body" to ProviderUtil.firstNonEmpty(
                            ProviderUtil.str(detail, "text"),
                            ProviderUtil.str(detail, "html"),
                        ),
                        "received_at" to ProviderUtil.str(detail, "receivedAt"),
                    ),
                    info.email,
                ),
            )
        }
        return result
    }

    /** 拉取单封邮件详情，HTTP 失败或解析失败返回 null。 */
    private suspend fun fetchDetail(inboxToken: String, messageId: String): JsonObject? {
        return try {
            val resp = ProviderUtil.httpGet(
                "$API_BASE/messages/${ProviderUtil.urlEncode(messageId)}",
                acceptHeaders + ("X-Inbox-Token" to inboxToken),
            )
            if (!resp.isOk) null else ProviderUtil.parseObject(resp.body)?.get("data") as? JsonObject
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val API_BASE = "https://yelmail.com/api/v1"
    }
}
