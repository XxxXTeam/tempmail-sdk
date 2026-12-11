<?php

declare(strict_types=1);

namespace ChanhanzhanX\TempMail\Providers;

use ChanhanzhanX\TempMail\Email;
use ChanhanzhanX\TempMail\EmailInfo;
use ChanhanzhanX\TempMail\HttpClient;
use ChanhanzhanX\TempMail\Normalize;

/**
 * Mohmal 渠道实现（mohmal.com）
 *
 * 会话型（connect.sid Cookie）：
 *   GET /en 建立初始会话 → POST /en/create/random 随机分配地址（不跟随 302）
 *   并从 Set-Cookie 收集会话 → GET /en/inbox 解析 data-email 与邮件行。
 * 读取时显式携带 token 中的 Cookie，不依赖共享 Cookie 罐。
 */
final class Mohmal
{
    private const CHANNEL = 'mohmal';
    private const BASE = 'https://www.mohmal.com';

    private const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 '
        . '(KHTML, like Gecko) Chrome/149.0.0.0 Safari/537.36';

    /** @var array<string,string> */
    private const HEADERS = [
        'Accept' => 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
        'Accept-Language' => 'en-US,en;q=0.9',
        'User-Agent' => self::UA,
    ];

    /**
     * 合并响应 Set-Cookie 到 cookie 映射。
     *
     * @param array<string,string> $cookies
     * @param string[]             $setCookies
     * @return array<string,string>
     */
    private static function mergeCookies(array $cookies, array $setCookies): array
    {
        foreach ($setCookies as $line) {
            $pair = trim(explode(';', $line, 2)[0]);
            if (!str_contains($pair, '=')) {
                continue;
            }
            [$name, $value] = explode('=', $pair, 2);
            $name = trim($name);
            if ($name !== '') {
                $cookies[$name] = trim($value);
            }
        }
        return $cookies;
    }

    /**
     * 将 cookie 映射序列化为 Cookie 头。
     *
     * @param array<string,string> $cookies
     */
    private static function cookieHeader(array $cookies): string
    {
        $parts = [];
        foreach ($cookies as $name => $value) {
            $parts[] = $name . '=' . $value;
        }
        return implode('; ', $parts);
    }

    /**
     * 去除 HTML 标签与常见实体，用于列表摘要字段。
     */
    private static function stripTags(string $raw): string
    {
        $text = html_entity_decode(strip_tags($raw), ENT_QUOTES | ENT_HTML5);
        return trim(str_replace("\u{00A0}", ' ', $text));
    }

    /**
     * 带会话拉取 /en/inbox 原始 HTML。
     */
    private static function fetchInbox(string $cookie): string
    {
        $headers = self::HEADERS;
        $headers['Referer'] = self::BASE . '/en';
        $headers['Cookie'] = $cookie;
        $resp = HttpClient::get(self::BASE . '/en/inbox', $headers, timeout: 20);
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('mohmal: 获取收件箱失败 http ' . $resp->getStatusCode());
        }
        return (string) $resp->getBody();
    }

    /**
     * 拉取单封正文（完整 HTML 邮件体），失败返回空串。
     */
    private static function fetchMessage(string $cookie, string $messageId): string
    {
        $headers = self::HEADERS;
        $headers['Referer'] = self::BASE . '/en/inbox';
        $headers['Cookie'] = $cookie;
        try {
            $resp = HttpClient::get(self::BASE . '/en/message/' . $messageId, $headers, timeout: 20);
            if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
                return '';
            }
            return (string) $resp->getBody();
        } catch (\Throwable) {
            return '';
        }
    }

    /**
     * 解析邮件行内指定 class 的 td 单元格。
     */
    private static function cell(string $row, string $class): string
    {
        if (preg_match('/<td class="' . $class . '">(.*?)<\/td>/is', $row, $m) !== 1) {
            return '';
        }
        return self::stripTags($m[1]);
    }

    /**
     * 匿名创建 mohmal 邮箱：首页建会话 → create/random 分配地址。
     */
    public static function generate(): EmailInfo
    {
        $home = HttpClient::get(self::BASE . '/en', self::HEADERS, timeout: 20);
        if ($home->getStatusCode() < 200 || $home->getStatusCode() >= 300) {
            throw new \RuntimeException('mohmal: 首页请求失败 http ' . $home->getStatusCode());
        }
        $cookies = self::mergeCookies([], $home->getHeader('Set-Cookie'));

        // POST 不跟随重定向，从 Set-Cookie 收集 connect.sid
        $createHeaders = self::HEADERS;
        $createHeaders['Referer'] = self::BASE . '/en';
        $create = HttpClient::post(
            self::BASE . '/en/create/random',
            $createHeaders,
            timeout: 20,
            allowRedirects: false,
        );
        $cookies = self::mergeCookies($cookies, $create->getHeader('Set-Cookie'));
        if (($cookies['connect.sid'] ?? '') === '') {
            throw new \RuntimeException('mohmal: 未获取到会话 Cookie');
        }
        $cookie = self::cookieHeader($cookies);

        $html = self::fetchInbox($cookie);
        if (preg_match('/data-email="([^"]+@[^"]+)"/', $html, $m) !== 1) {
            throw new \RuntimeException('mohmal: 收件箱页未返回邮箱地址');
        }
        return new EmailInfo(self::CHANNEL, $m[1], $cookie);
    }

    /**
     * 读取邮件列表并逐封拉取正文（单封失败不阻断列表）。
     *
     * @return Email[]
     */
    public static function getEmails(string $email, ?string $token): array
    {
        $cookie = trim((string) $token);
        if ($cookie === '') {
            throw new \InvalidArgumentException('mohmal: token 为空（缺少会话）');
        }

        $html = self::fetchInbox($cookie);
        $matched = preg_match_all(
            '/<tr data-msg-id="(\d+)"[^>]*>(.*?)<\/tr>/is',
            $html,
            $matches,
            PREG_SET_ORDER,
        );
        if ($matched === false || $matched === 0) {
            return [];
        }

        $out = [];
        foreach ($matches as $m) {
            $messageId = $m[1];
            $row = $m[2];
            $out[] = Normalize::email([
                'id' => $messageId,
                'from' => self::cell($row, 'sender'),
                'to' => $email,
                'subject' => self::cell($row, 'subject'),
                'body' => self::fetchMessage($cookie, $messageId),
                'date' => self::cell($row, 'time'),
            ], $email);
        }
        return $out;
    }
}
