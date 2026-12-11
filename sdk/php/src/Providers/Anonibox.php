<?php

declare(strict_types=1);

namespace ChanhanzhanX\TempMail\Providers;

use ChanhanzhanX\TempMail\Email;
use ChanhanzhanX\TempMail\EmailInfo;
use ChanhanzhanX\TempMail\HttpClient;
use ChanhanzhanX\TempMail\Normalize;

/**
 * Anonibox 渠道实现（anonibox.com）
 *
 * 纯 REST，免 key，Bearer token 认证（24h TTL）：
 *   POST /api/inbox 匿名建箱 → address + token
 *   GET /api/inbox/{地址}/messages 列表（地址需 URL 编码，@ → %40）
 *   GET /api/inbox/{地址}/messages/{id} 详情（净化后的 text + html）
 *
 * 坑：anonibox.com 对所有请求 307 重定向到 www.anonibox.com；
 * 跟随跨子域重定向会丢失 Authorization 头导致 401，因此直接请求 www 主机。
 */
final class Anonibox
{
    private const CHANNEL = 'anonibox';
    private const BASE = 'https://www.anonibox.com/api';

    /** @var array<string,string> */
    private const HEADERS = [
        'Accept' => 'application/json',
        'Content-Type' => 'application/json',
    ];

    /**
     * 统一请求并解析 JSON。
     *
     * @param string $method HTTP 方法（GET/POST）
     * @param string $path   API 路径
     * @param string $token  Bearer token（建箱请求为空）
     * @return array<string,mixed>
     */
    private static function request(string $method, string $path, string $token): array
    {
        $headers = self::HEADERS;
        if ($token !== '') {
            $headers['Authorization'] = 'Bearer ' . $token;
        }
        $resp = $method === 'POST'
            ? HttpClient::post(self::BASE . $path, $headers, json: [], timeout: 20)
            : HttpClient::get(self::BASE . $path, $headers, timeout: 20);
        $status = $resp->getStatusCode();
        if ($status < 200 || $status >= 300) {
            throw new \RuntimeException('anonibox: http ' . $status);
        }
        return HttpClient::json($resp);
    }

    /**
     * 匿名建箱（24h TTL），返回 address + Bearer token。
     */
    public static function generate(): EmailInfo
    {
        $data = self::request('POST', '/inbox', '');
        $address = trim((string) ($data['address'] ?? ''));
        $token = trim((string) ($data['token'] ?? ''));
        if ($address === '' || $token === '') {
            throw new \RuntimeException('anonibox: 创建响应缺少 address 或 token');
        }
        return new EmailInfo(self::CHANNEL, $address, $token);
    }

    /**
     * 读取邮件列表并逐封拉取净化后的 text + html（单封失败不阻断列表）。
     *
     * @return Email[]
     */
    public static function getEmails(string $email, ?string $token): array
    {
        $address = trim($email);
        if ($address === '') {
            throw new \InvalidArgumentException('anonibox: 邮箱地址为空');
        }
        $bearer = trim((string) $token);
        if ($bearer === '') {
            throw new \InvalidArgumentException('anonibox: token 缺失');
        }

        // 地址进入路径前 URL 编码（@ → %40）
        $enc = rawurlencode($address);
        $listing = self::request('GET', '/inbox/' . $enc . '/messages', $bearer);
        $items = $listing['messages'] ?? null;
        if (!is_array($items)) {
            return [];
        }

        $out = [];
        foreach ($items as $item) {
            if (!is_array($item)) {
                continue;
            }
            $messageId = (string) ($item['id'] ?? '');
            $textBody = '';
            $htmlBody = '';
            if ($messageId !== '') {
                try {
                    $detail = self::request('GET', '/inbox/' . $enc . '/messages/' . $messageId, $bearer);
                    $textBody = (string) ($detail['text'] ?? '');
                    $htmlBody = (string) ($detail['html'] ?? '');
                } catch (\Throwable) {
                    // 单封详情失败不影响其余邮件
                }
            }
            $out[] = Normalize::email([
                'id' => $messageId,
                'from' => $item['from'] ?? '',
                'to' => $address,
                'subject' => $item['subject'] ?? '',
                'text' => $textBody,
                'html' => $htmlBody,
                'date' => $item['receivedAt'] ?? '',
            ], $address);
        }
        return $out;
    }
}
