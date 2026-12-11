package com.xxxxteam.tempmail.providers

/**
 * txen.de 渠道 — Livewire2 协议，域名动态（wsym.de、xrap.de、skyrt.de、niede.de 等）。
 *
 * 协议、建箱 6 步与收信逻辑见 [Livewire2] 引擎；本类仅提供站点 URL 集。
 *
 * @property channel 对外渠道标识
 */
class TxenDe(channel: String) : Livewire2(channel, "https://txen.de")
