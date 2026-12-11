<?php

declare(strict_types=1);

namespace ChanhanzhanX\TempMail\Providers;

use ChanhanzhanX\TempMail\Email;
use ChanhanzhanX\TempMail\EmailInfo;
use ChanhanzhanX\TempMail\HttpClient;
use ChanhanzhanX\TempMail\Normalize;
use GuzzleHttp\Psr7\Response;

/**
 * TempMail.now 渠道实现（tempmail.now）
 *
 * 站点无正式 API：GET /api/temp_email 创建会话并下发 Cookie，后续 GET /fetch_emails
 * 凭 Cookie 读取整个收件箱（正文为 HTML，直接在列表返回）。
 * Cookie 值即读取凭据；请求显式携带 Cookie 头，不依赖客户端 Cookie 罐。
 */
final class TempmailNow
{
    private const CHANNEL = 'tempmail-now';
    private const BASE = 'https://tempmail.now';

    /** @var array<string,string> */
    private const HEADERS = ['Accept' => 'application/json'];

    /**
     * 从 Set-Cookie 头提取 name=value 对，并以 "; " 拼接。
     */
    private static function cookieFromResponse(Response $resp): string
    {
        $parts = [];
        foreach ($resp->getHeader('Set-Cookie') as $line) {
            $first = trim(explode(';', $line, 2)[0]);
            if ($first !== '') {
                $parts[] = $first;
            }
        }
        return implode('; ', $parts);
    }

    /**
     * 创建 30 分钟会话并保存 Cookie。
     */
    public static function generate(): EmailInfo
    {
        $resp = HttpClient::get(
            self::BASE . '/api/temp_email',
            self::HEADERS,
            query: ['duration' => 30],
        );
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('tempmail-now: 创建邮箱失败 http ' . $resp->getStatusCode());
        }
        $data = HttpClient::json($resp);
        $email = trim((string) ($data['email'] ?? ''));
        $cookie = self::cookieFromResponse($resp);
        if ($email === '' || $cookie === '') {
            throw new \RuntimeException('tempmail-now: 创建邮箱响应缺少必要字段');
        }
        return new EmailInfo(self::CHANNEL, $email, $cookie);
    }

    /**
     * 凭 Cookie 读取收件箱。
     *
     * @return Email[]
     */
    public static function getEmails(string $email, ?string $token): array
    {
        $cookie = trim($token ?? '');
        if ($cookie === '') {
            throw new \InvalidArgumentException('tempmail-now: token 不能为空');
        }
        $headers = self::HEADERS;
        $headers['Cookie'] = $cookie;
        $resp = HttpClient::get(self::BASE . '/fetch_emails', $headers);
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('tempmail-now: 获取邮件列表失败 http ' . $resp->getStatusCode());
        }
        $data = HttpClient::json($resp);
        $emails = $data['emails'] ?? null;
        if (!is_array($emails)) {
            return [];
        }

        $out = [];
        foreach ($emails as $m) {
            if (!is_array($m)) {
                continue;
            }
            $out[] = Normalize::email([
                'id' => $m['id'] ?? '',
                'from' => $m['from_address'] ?? '',
                'subject' => $m['subject'] ?? '',
                'body' => $m['body'] ?? '',
                'received_at' => $m['received_at'] ?? '',
                'attachments' => $m['attachments'] ?? null,
            ], $email);
        }
        return $out;
    }
}
