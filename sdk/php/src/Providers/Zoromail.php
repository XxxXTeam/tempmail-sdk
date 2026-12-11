<?php

declare(strict_types=1);

namespace ChanhanzhanX\TempMail\Providers;

use ChanhanzhanX\TempMail\Email;
use ChanhanzhanX\TempMail\EmailInfo;
use ChanhanzhanX\TempMail\HttpClient;
use ChanhanzhanX\TempMail\Normalize;

/**
 * ZoroMail 渠道实现（zoromail.com）
 *
 * 会话式 JSON API：POST api.php 携带 op 操作码，创建返回 Bearer 令牌，
 * 读列表用 op=inbox，读正文用 op=message；需带 Origin/Referer 通过站点来源校验。
 */
final class Zoromail
{
    private const CHANNEL = 'zoromail';
    private const BASE = 'https://zoromail.com/api.php';

    /** @var array<string,string> */
    private const HEADERS = [
        'Content-Type' => 'application/json',
        'Accept' => 'application/json',
        'Origin' => 'https://zoromail.com',
        'Referer' => 'https://zoromail.com/',
    ];

    /**
     * 将 expires_at（ISO 字符串或秒/毫秒时间戳）统一为毫秒时间戳。
     */
    private static function expiresMs(mixed $raw): ?int
    {
        if (is_int($raw) || is_float($raw)) {
            return $raw > 1e12 ? (int) $raw : (int) ($raw * 1000);
        }
        if (is_string($raw) && $raw !== '') {
            if (is_numeric($raw)) {
                return self::expiresMs((float) $raw);
            }
            $ts = strtotime($raw);
            return $ts !== false ? $ts * 1000 : null;
        }
        return null;
    }

    /**
     * 调用 api.php，响应 ok 必须为布尔 true。
     *
     * @param array<mixed> $payload
     * @return array<mixed>
     */
    private static function call(array $payload, string $token = ''): array
    {
        $headers = self::HEADERS;
        if ($token !== '') {
            $headers['Authorization'] = 'Bearer ' . $token;
        }
        $resp = HttpClient::post(self::BASE, $headers, json: $payload);
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('zoromail: 请求失败 http ' . $resp->getStatusCode());
        }
        $out = HttpClient::json($resp);
        if (($out['ok'] ?? null) !== true) {
            throw new \RuntimeException('zoromail: 服务返回失败');
        }
        return $out;
    }

    /**
     * 创建邮箱，返回的 token 即后续读取凭据。
     */
    public static function generate(): EmailInfo
    {
        $out = self::call(['op' => 'generate']);
        $email = trim((string) ($out['email'] ?? ''));
        $token = trim((string) ($out['token'] ?? ''));
        if ($email === '' || $token === '') {
            throw new \RuntimeException('zoromail: 创建邮箱响应缺少必要字段');
        }
        return new EmailInfo(
            self::CHANNEL,
            $email,
            $token,
            expiresAt: self::expiresMs($out['expires_at'] ?? null),
        );
    }

    /**
     * 读取邮件列表并逐封拉取正文（单封失败不阻断列表）。
     *
     * @return Email[]
     */
    public static function getEmails(string $email, ?string $token): array
    {
        $token = trim($token ?? '');
        if ($token === '') {
            throw new \InvalidArgumentException('zoromail: token 不能为空');
        }
        $out = self::call(['op' => 'inbox'], $token);
        $rows = $out['messages'] ?? null;
        if (!is_array($rows)) {
            return [];
        }

        $result = [];
        foreach ($rows as $row) {
            if (!is_array($row)) {
                continue;
            }
            // 与 Go 端一致：消息 id 必须为 JSON 数值
            $id = $row['id'] ?? null;
            if (!is_int($id) && !is_float($id)) {
                continue;
            }
            try {
                $detail = self::call(['op' => 'message', 'id' => (int) $id], $token);
            } catch (\RuntimeException) {
                continue;
            }
            $result[] = Normalize::email([
                'id' => $detail['id'] ?? '',
                'from' => $detail['from'] ?? '',
                'subject' => $detail['subject'] ?? '',
                'text' => $detail['body_text'] ?? '',
                'html' => $detail['body_html'] ?? '',
                'received_at' => $detail['received_at'] ?? '',
                'attachments' => $detail['attachments'] ?? null,
            ], $email);
        }
        return $result;
    }
}
