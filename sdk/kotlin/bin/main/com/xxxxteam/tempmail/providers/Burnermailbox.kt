package com.xxxxteam.tempmail.providers

/**
 * burnermailbox 渠道（burnermailbox.com）— Livewire2 协议，单域名 temeilo.com。
 *
 * 协议、建箱 6 步与收信逻辑见 [Livewire2] 引擎；本类仅提供站点 URL 集。
 * 站点有每日邮件数量限制，创建失败时经 effects.dispatches 返回可读错误。
 *
 * @property channel 对外渠道标识
 */
class Burnermailbox(channel: String) : Livewire2(channel, "https://burnermailbox.com")
