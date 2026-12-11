package com.xxxxteam.tempmail.providers

import com.xxxxteam.tempmail.Email
import com.xxxxteam.tempmail.EmailInfo
import com.xxxxteam.tempmail.Normalize
import com.xxxxteam.tempmail.Provider
import kotlinx.serialization.json.JsonObject

/**
 * imail 渠道（imail.us.cc）。
 *
 * POST /v1/inbox 匿名创建并返回 access_token，读取时以 ?token= 鉴权；
 * 消息列表带 full=1 直接返回 text/html 正文。
 * 服务同时支持 rerouter.online / agpm.eu.cc / indev.eu.cc 等域名，
 * 但本端 generate() 不接收域名参数，故创建时不带 domain。
 *
 * @property channel 对外渠道标识
 */
class ImailUsCc(private val channel: String) : Provider {

    private val acceptHeaders = mapOf("Accept" to "application/json")

    /** 创建邮箱，返回的 access_token 即读取凭据。 */
    override suspend fun generate(): EmailInfo {
        val resp = ProviderUtil.httpPost(
            "$API_BASE/inbox",
            body = "{}",
            contentType = "application/json",
            headers = acceptHeaders,
        )
        resp.ensureSuccess()
        val data = ProviderUtil.parseObject(resp.body)
        val address = ProviderUtil.str(data, "address").trim()
        val token = ProviderUtil.str(data, "access_token").trim()
        if (address.isEmpty() || token.isEmpty()) {
            throw RuntimeException("imail: 无效的创建响应")
        }
        return EmailInfo(email = address, channel = channel, token = token)
    }

    /** 以 full=1 读取邮件列表（含正文）。 */
    override suspend fun getEmails(info: EmailInfo): List<Email> {
        val address = info.email.trim()
        val token = info.token.trim()
        if (address.isEmpty() || token.isEmpty()) throw RuntimeException("imail: 无效的会话")
        val encodedAddress = ProviderUtil.urlEncode(address).replace("%40", "@")
        val resp = ProviderUtil.httpGet(
            "$API_BASE/inbox/$encodedAddress/messages?full=1&token=${ProviderUtil.urlEncode(token)}",
            acceptHeaders,
        )
        resp.ensureSuccess()
        val rows = ProviderUtil.arr(ProviderUtil.parseObject(resp.body), "messages")
            ?: return emptyList()

        return rows.filterIsInstance<JsonObject>().map { item ->
            Normalize.fromMap(
                mapOf(
                    "id" to ProviderUtil.str(item, "id"),
                    "from" to ProviderUtil.firstNonEmpty(
                        ProviderUtil.str(item, "from"),
                        ProviderUtil.str(item, "from_name"),
                    ),
                    "subject" to ProviderUtil.str(item, "subject"),
                    "body" to ProviderUtil.firstNonEmpty(
                        ProviderUtil.str(item, "text"),
                        ProviderUtil.str(item, "html"),
                    ),
                    "received_at" to ProviderUtil.str(item, "received_at"),
                ),
                address,
            )
        }
    }

    private companion object {
        const val API_BASE = "https://imail.us.cc/v1"
    }
}
