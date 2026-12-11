<?php

declare(strict_types=1);

namespace ChanhanzhanX\TempMail\Providers;

use ChanhanzhanX\TempMail\Email;
use ChanhanzhanX\TempMail\EmailInfo;
use ChanhanzhanX\TempMail\HttpClient;
use ChanhanzhanX\TempMail\Normalize;

/**
 * TempMail.ai 渠道实现（tempmail.ai）
 *
 * 匿名 POST /accounts 创建邮箱与密码，POST /token 换取 Bearer 令牌，
 * GET /messages 列摘要、GET /messages/{id} 取正文（含 text/html 与附件）。
 */
final class TempmailAi
{
    private const CHANNEL = 'tempmail-ai';
    private const BASE = 'https://www.tempmail.ai/api/v1';

    /** @var array<string,string> */
    private const HEADERS = [
        'Content-Type' => 'application/json',
        'Accept' => 'application/json',
    ];

    /** @var array<string,string> */
    private const GET_HEADERS = ['Accept' => 'application/json'];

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
     * 组装读信请求头（Bearer 令牌）。
     *
     * @return array<string,string>
     */
    private static function authHeaders(string $token): array
    {
        $headers = self::GET_HEADERS;
        $headers['Authorization'] = 'Bearer ' . $token;
        return $headers;
    }

    /**
     * 创建邮箱并换取读取令牌。
     */
    public static function generate(): EmailInfo
    {
        $resp = HttpClient::post(self::BASE . '/accounts', self::HEADERS, body: '{}');
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('tempmail-ai: 创建邮箱失败 http ' . $resp->getStatusCode());
        }
        $account = HttpClient::json($resp);
        $address = trim((string) ($account['address'] ?? ''));
        $password = trim((string) ($account['password'] ?? ''));
        if ($address === '' || $password === '') {
            throw new \RuntimeException('tempmail-ai: 创建邮箱响应缺少必要字段');
        }

        $tokenResp = HttpClient::post(self::BASE . '/token', self::HEADERS, json: [
            'address' => $address,
            'password' => $password,
        ]);
        if ($tokenResp->getStatusCode() < 200 || $tokenResp->getStatusCode() >= 300) {
            throw new \RuntimeException('tempmail-ai: 获取令牌失败 http ' . $tokenResp->getStatusCode());
        }
        $token = trim((string) (HttpClient::json($tokenResp)['token'] ?? ''));
        if ($token === '') {
            throw new \RuntimeException('tempmail-ai: 未获取到令牌');
        }
        return new EmailInfo(
            self::CHANNEL,
            $address,
            $token,
            expiresAt: self::expiresMs($account['expires_at'] ?? null),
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
            throw new \InvalidArgumentException('tempmail-ai: token 不能为空');
        }
        $resp = HttpClient::get(self::BASE . '/messages', self::authHeaders($token));
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('tempmail-ai: 获取邮件列表失败 http ' . $resp->getStatusCode());
        }
        $data = HttpClient::json($resp);
        $items = $data['items'] ?? null;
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
            $detail = self::messageDetail($token, $messageId);
            if ($detail === null) {
                continue;
            }
            $out[] = Normalize::email([
                'id' => $detail['id'] ?? '',
                'from' => $detail['from'] ?? '',
                'subject' => $detail['subject'] ?? '',
                'text' => $detail['text'] ?? '',
                'html' => $detail['html'] ?? '',
                'created_at' => $detail['created_at'] ?? '',
                'attachments' => $detail['attachments'] ?? null,
            ], $email);
        }
        return $out;
    }

    /**
     * 拉取单封邮件正文，失败返回 null。
     *
     * @return array<mixed>|null
     */
    private static function messageDetail(string $token, string $messageId): ?array
    {
        $resp = HttpClient::get(
            self::BASE . '/messages/' . rawurlencode($messageId),
            self::authHeaders($token),
        );
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            return null;
        }
        return HttpClient::json($resp);
    }
}
