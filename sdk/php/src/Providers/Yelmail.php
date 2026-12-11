<?php

declare(strict_types=1);

namespace ChanhanzhanX\TempMail\Providers;

use ChanhanzhanX\TempMail\Email;
use ChanhanzhanX\TempMail\EmailInfo;
use ChanhanzhanX\TempMail\HttpClient;
use ChanhanzhanX\TempMail\Normalize;

/**
 * YelMail 渠道实现（yelmail.com）
 *
 * POST /api/v1/inboxes（空 JSON body）匿名建箱，响应 data.inbox.{id,address,expiresAt}
 * 与 data.token；token 以 "inboxID|token" 形式保存，读信时通过 X-Inbox-Token 头鉴权。
 * 列表只返回摘要，正文需逐封 GET /api/v1/messages/{id}。
 */
final class Yelmail
{
    private const CHANNEL = 'yelmail';
    private const BASE = 'https://yelmail.com/api/v1';

    /** @var array<string,string> */
    private const HEADERS = [
        'Content-Type' => 'application/json',
        'Accept' => 'application/json',
    ];

    /** @var array<string,string> */
    private const GET_HEADERS = ['Accept' => 'application/json'];

    /**
     * 将 expiresAt（ISO 字符串或秒/毫秒时间戳）统一为毫秒时间戳。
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
     * 匿名创建收件箱，token 以 "inboxID|token" 形式保存。
     */
    public static function generate(): EmailInfo
    {
        $resp = HttpClient::post(self::BASE . '/inboxes', self::HEADERS, body: '{}');
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('yelmail: 创建邮箱失败 http ' . $resp->getStatusCode());
        }
        $data = HttpClient::json($resp);
        $inbox = $data['data']['inbox'] ?? null;
        $token = trim((string) ($data['data']['token'] ?? ''));
        if (!is_array($inbox)) {
            throw new \RuntimeException('yelmail: 创建邮箱响应缺少 inbox');
        }
        $address = trim((string) ($inbox['address'] ?? ''));
        $inboxId = trim((string) ($inbox['id'] ?? ''));
        if ($address === '' || $token === '') {
            throw new \RuntimeException('yelmail: 创建邮箱响应缺少必要字段');
        }
        return new EmailInfo(
            self::CHANNEL,
            $address,
            $inboxId . '|' . $token,
            expiresAt: self::expiresMs($inbox['expiresAt'] ?? null),
        );
    }

    /**
     * 读取收件箱列表，并逐封拉取正文（单封失败不阻断列表）。
     *
     * @return Email[]
     */
    public static function getEmails(string $email, ?string $token): array
    {
        $raw = trim($token ?? '');
        if ($raw === '') {
            throw new \InvalidArgumentException('yelmail: token 不能为空');
        }
        $parts = explode('|', $raw, 2);
        if (count($parts) !== 2 || $parts[0] === '' || $parts[1] === '') {
            throw new \RuntimeException('yelmail: 无效的会话令牌');
        }
        [$inboxId, $inboxToken] = $parts;

        $headers = self::GET_HEADERS;
        $headers['X-Inbox-Token'] = $inboxToken;
        $resp = HttpClient::get(
            self::BASE . '/inboxes/' . rawurlencode($inboxId) . '/messages',
            $headers,
        );
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('yelmail: 获取邮件列表失败 http ' . $resp->getStatusCode());
        }
        $data = HttpClient::json($resp);
        $items = $data['data']['items'] ?? null;
        if (!is_array($items)) {
            return [];
        }

        $out = [];
        foreach ($items as $item) {
            if (!is_array($item)) {
                continue;
            }
            $messageId = trim((string) ($item['id'] ?? ''));
            if ($messageId === '') {
                continue;
            }
            $detail = self::messageDetail($inboxToken, $messageId);
            if ($detail === null) {
                continue;
            }
            $out[] = Normalize::email($detail, $email);
        }
        return $out;
    }

    /**
     * 拉取单封邮件详情并扁平化为归一化输入，失败返回 null。
     *
     * @return array<string,mixed>|null
     */
    private static function messageDetail(string $inboxToken, string $messageId): ?array
    {
        $headers = self::GET_HEADERS;
        $headers['X-Inbox-Token'] = $inboxToken;
        $resp = HttpClient::get(
            self::BASE . '/messages/' . rawurlencode($messageId),
            $headers,
        );
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            return null;
        }
        $data = HttpClient::json($resp);
        $raw = $data['data'] ?? null;
        if (!is_array($raw)) {
            return null;
        }
        $flat = [
            'id' => $raw['id'] ?? '',
            'subject' => $raw['subject'] ?? '',
            'text' => $raw['text'] ?? '',
            'html' => $raw['html'] ?? '',
            'received_at' => $raw['receivedAt'] ?? '',
            'attachments' => $raw['attachments'] ?? null,
        ];
        $from = $raw['from'] ?? null;
        if (is_array($from)) {
            $flat['from'] = $from['address'] ?? '';
        }
        return $flat;
    }
}
