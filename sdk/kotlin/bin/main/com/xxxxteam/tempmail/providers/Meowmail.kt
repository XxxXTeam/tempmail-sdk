package com.xxxxteam.tempmail.providers

import com.xxxxteam.tempmail.Email
import com.xxxxteam.tempmail.EmailInfo
import com.xxxxteam.tempmail.Normalize
import com.xxxxteam.tempmail.Provider
import kotlinx.serialization.json.JsonObject

/**
 * meowmail 渠道（meowmail.in）。
 *
 * 匿名 POST /inboxes（空 JSON body）创建地址，默认域名 catpost.site、TTL 1 小时；
 * GET /inboxes/{address}/emails 列摘要，逐封 GET /emails/{id} 取
 * text_body + html_body。读取端点免密钥，地址本身即凭据。
 *
 * @property channel 对外渠道标识
 */
class Meowmail(private val channel: String) : Provider {

    private val jsonHeaders = mapOf(
        "Accept" to "application/json",
        "Content-Type" to "application/json",
    )

    /** 匿名创建邮箱（默认随机域名）。 */
    override suspend fun generate(): EmailInfo {
        val resp = ProviderUtil.httpPost(
            "$API_BASE/inboxes",
            body = "{}",
            contentType = "application/json",
            headers = jsonHeaders,
        )
        resp.ensureSuccess()
        val data = ProviderUtil.parseObject(resp.body)?.get("data") as? JsonObject
        val address = ProviderUtil.str(data, "address").trim()
        if (address.isEmpty()) {
            throw RuntimeException("meowmail: 无效的创建响应")
        }
        return EmailInfo(email = address, channel = channel)
    }

    /** 获取邮件列表并逐封补全正文，单封详情失败时保留摘要。 */
    override suspend fun getEmails(info: EmailInfo): List<Email> {
        val address = info.email.trim()
        if (address.isEmpty()) {
            throw RuntimeException("meowmail: 邮箱地址为空")
        }
        val listResp = ProviderUtil.httpGet("$API_BASE/inboxes/$address/emails", jsonHeaders)
        listResp.ensureSuccess()
        val rows = ProviderUtil.arr(ProviderUtil.parseObject(listResp.body), "data")
            ?: return emptyList()

        val result = mutableListOf<Email>()
        for (item in rows.filterIsInstance<JsonObject>()) {
            val messageId = ProviderUtil.str(item, "id").trim()
            var textBody = ""
            var htmlBody = ""
            if (messageId.isNotEmpty()) {
                val detail = fetchDetail(messageId)
                if (detail != null) {
                    textBody = ProviderUtil.str(detail, "text_body")
                    htmlBody = ProviderUtil.str(detail, "html_body")
                }
            }
            result.add(
                Normalize.fromMap(
                    mapOf(
                        "id" to messageId,
                        "from" to ProviderUtil.str(item, "sender"),
                        "to" to ProviderUtil.firstNonEmpty(
                            ProviderUtil.str(item, "address"),
                            address,
                        ),
                        "subject" to ProviderUtil.str(item, "subject"),
                        "body" to ProviderUtil.firstNonEmpty(textBody, htmlBody),
                        "date" to ProviderUtil.str(item, "received_at"),
                    ),
                    address,
                ),
            )
        }
        return result
    }

    /** 拉取单封详情（text_body + html_body），失败返回 null。 */
    private suspend fun fetchDetail(messageId: String): JsonObject? {
        return try {
            val resp = ProviderUtil.httpGet("$API_BASE/emails/$messageId", jsonHeaders)
            if (!resp.isOk) {
                null
            } else {
                ProviderUtil.parseObject(resp.body)?.get("data") as? JsonObject
            }
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val API_BASE = "https://api.meowmail.in/api/v1"
    }
}
