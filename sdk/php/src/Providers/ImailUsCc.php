<?php

declare(strict_types=1);

namespace ChanhanzhanX\TempMail\Providers;

use ChanhanzhanX\TempMail\Email;
use ChanhanzhanX\TempMail\EmailInfo;
use ChanhanzhanX\TempMail\HttpClient;
use ChanhanzhanX\TempMail\Normalize;

/**
 * imail（imail.us.cc）渠道实现
 *
 * POST /v1/inbox 匿名创建并返回 access_token，读取时以 ?token= 鉴权；
 * 消息列表带 full=1 直接返回 text/html 正文。
 * 服务同时支持 rerouter.online / agpm.eu.cc / indev.eu.cc 等域名。
 */
final class ImailUsCc
{
    private const CHANNEL = 'imail-us-cc';
    private const BASE = 'https://imail.us.cc/v1';

    /** @var string[] 服务公开域名池 */
    private const DOMAINS = ['imail.us.cc', 'rerouter.online', 'agpm.eu.cc', 'indev.eu.cc'];

    /** @var array<string,string> */
    private const HEADERS = [
        'Content-Type' => 'application/json',
        'Accept' => 'application/json',
    ];

    /** @var array<string,string> */
    private const GET_HEADERS = ['Accept' => 'application/json'];

    /**
     * 判断域名是否在服务公开域名池内。
     */
    private static function domainSupported(string $domain): bool
    {
        return in_array(strtolower(trim($domain)), self::DOMAINS, true);
    }

    /**
     * 创建邮箱；仅在服务支持的域名上生成，否则忽略指定域名。
     */
    public static function generate(string $channel = self::CHANNEL, ?string $domain = null): EmailInfo
    {
        $selected = $domain ?? '';
        if ($selected !== '' && !self::domainSupported($selected)) {
            $selected = '';
        }
        $resp = $selected === ''
            ? HttpClient::post(self::BASE . '/inbox', self::HEADERS, body: '{}')
            : HttpClient::post(self::BASE . '/inbox', self::HEADERS, json: ['domain' => $selected]);
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('imail-us-cc: 创建邮箱失败 http ' . $resp->getStatusCode());
        }
        $data = HttpClient::json($resp);
        $address = trim((string) ($data['address'] ?? ''));
        $token = trim((string) ($data['access_token'] ?? ''));
        if ($address === '' || $token === '') {
            throw new \RuntimeException('imail-us-cc: 创建邮箱响应缺少必要字段');
        }
        return new EmailInfo($channel, $address, $token);
    }

    /**
     * 以 full=1 读取邮件列表（含正文）。
     *
     * @return Email[]
     */
    public static function getEmails(string $email, ?string $token): array
    {
        $address = trim($email);
        if ($address === '') {
            throw new \InvalidArgumentException('imail-us-cc: 邮箱地址为空');
        }
        $token = trim($token ?? '');
        if ($token === '') {
            throw new \InvalidArgumentException('imail-us-cc: token 不能为空');
        }
        $encoded = str_replace('%40', '@', rawurlencode($address));
        $resp = HttpClient::get(
            self::BASE . '/inbox/' . $encoded . '/messages',
            self::GET_HEADERS,
            query: ['full' => 1, 'token' => $token],
        );
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('imail-us-cc: 获取邮件列表失败 http ' . $resp->getStatusCode());
        }
        $data = HttpClient::json($resp);
        $messages = $data['messages'] ?? null;
        if (!is_array($messages)) {
            return [];
        }

        $out = [];
        foreach ($messages as $m) {
            if (!is_array($m)) {
                continue;
            }
            $from = trim((string) ($m['from'] ?? ''));
            if ($from === '') {
                $from = (string) ($m['from_name'] ?? '');
            }
            $out[] = Normalize::email([
                'id' => $m['id'] ?? '',
                'from' => $from,
                'subject' => $m['subject'] ?? '',
                'text' => $m['text'] ?? '',
                'html' => $m['html'] ?? '',
                'received_at' => $m['received_at'] ?? '',
                'attachments' => $m['attachments'] ?? null,
            ], $address);
        }
        return $out;
    }
}
