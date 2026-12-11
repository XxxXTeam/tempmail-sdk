package com.xxxxteam.tempmail.providers;

import com.xxxxteam.tempmail.Email;
import com.xxxxteam.tempmail.EmailInfo;

import java.util.List;

/**
 * BurnerMailbox 渠道 — Livewire2 协议，单域名 temeilo.com。
 *
 * <p>协议、建箱 6 步与收信逻辑见 {@link Livewire2} 引擎；本类仅提供站点 URL 集。
 * 站点有每日邮件数量限制，创建失败时经 effects.dispatches 返回可读错误。</p>
 */
public final class Burnermailbox {

    private static final String BASE = "https://burnermailbox.com";

    private Burnermailbox() {
    }

    /**
     * 匿名创建 burnermailbox.com 邮箱。
     *
     * @param channel 渠道标识
     * @return 邮箱信息（token 为 Livewire2 会话凭据 JSON 串）
     */
    public static EmailInfo generate(String channel) {
        return Livewire2.generate(channel, BASE);
    }

    /**
     * 获取邮件列表（fetchMessages 轮询）。
     *
     * @param email 邮箱地址
     * @param token 会话凭据 JSON 串
     * @return 邮件列表
     */
    public static List<Email> getEmails(String email, String token) {
        return Livewire2.getEmails(email, token);
    }
}
