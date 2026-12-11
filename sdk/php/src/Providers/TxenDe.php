<?php

declare(strict_types=1);

namespace ChanhanzhanX\TempMail\Providers;

use ChanhanzhanX\TempMail\Email;
use ChanhanzhanX\TempMail\EmailInfo;

/**
 * Txen 渠道实现（txen.de）— Livewire2 协议，与 burnermailbox 共享引擎。
 *
 * 域名动态池：initial-data 的 data.domains（实测 wsym.de、xrap.de、skyrt.de、niede.de 等）。
 */
final class TxenDe
{
    private const CHANNEL = 'txen-de';

    /**
     * 建箱（Livewire2 六步流程）。
     */
    public static function generate(): EmailInfo
    {
        return Livewire2::generate(
            self::CHANNEL,
            'https://txen.de',
            'https://txen.de/livewire/message/frontend.actions',
            'https://txen.de/livewire/message/frontend.app',
            'https://txen.de/mailbox/',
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
