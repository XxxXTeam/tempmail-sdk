<?php

declare(strict_types=1);

namespace ChanhanzhanX\TempMail\Providers;

use ChanhanzhanX\TempMail\Email;
use ChanhanzhanX\TempMail\EmailInfo;

/**
 * BurnerMailbox 渠道实现（burnermailbox.com）— Livewire2 协议，与 txen-de 共享引擎。
 *
 * 与 txen-de 完全同协议，仅 URL 与域名不同；单域名 temeilo.com（动态返回）。
 * 站点有每日邮件数量限制，创建失败时以 effects.dispatches 报告错误。
 * 注意：mailbox 页为 /mailbox（无尾斜杠，官方 create 响应的 effects.redirect 指向它）；
 * /mailbox/ 会 301 到 /public/mailbox 再被 302 弹回首页，且 Ruby/PHP 端不跟随重定向。
 */
final class Burnermailbox
{
    private const CHANNEL = 'burnermailbox';

    /**
     * 建箱（Livewire2 六步流程）。
     */
    public static function generate(): EmailInfo
    {
        return Livewire2::generate(
            self::CHANNEL,
            'https://burnermailbox.com',
            'https://burnermailbox.com/livewire/message/frontend.actions',
            'https://burnermailbox.com/livewire/message/frontend.app',
            'https://burnermailbox.com/mailbox',
        );
    }

    /**
     * 收信（fetchMessages 轮询，content 即完整 HTML 正文）。
     *
     * @return Email[]
     */
    public static function getEmails(string $email, ?string $token): array
    {
        return Livewire2::getEmails($email, $token);
    }
}
