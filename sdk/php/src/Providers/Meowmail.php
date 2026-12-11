<?php

declare(strict_types=1);

namespace ChanhanzhanX\TempMail\Providers;

use ChanhanzhanX\TempMail\Email;
use ChanhanzhanX\TempMail\EmailInfo;
use ChanhanzhanX\TempMail\HttpClient;
use ChanhanzhanX\TempMail\Normalize;

/**
 * MeowMail 渠道实现（meowmail.in）
 *
 * 创建: POST /api/v1/inboxes（body {}，默认域名 catpost.site，TTL 1 小时）→ data.address。
 * 收信: GET /api/v1/inboxes/{address}/emails 列摘要，
 *       逐封 GET /api/v1/emails/{id} 取 text_body + html_body。
 * 读取端点免密钥，地址本身即凭据。
 */
final class Meowmail
{
    private const CHANNEL = 'meowmail';
    private const BASE = 'https://api.meowmail.in/api/v1';

    /** @var array<string,string> */
    private const HEADERS = [
        'Content-Type' => 'application/json',
        'Accept' => 'application/json',
    ];

    /**
     * 匿名创建 meowmail 邮箱（默认随机域名）。
     */
    public static function generate(): EmailInfo
    {
        $resp = HttpClient::post(self::BASE . '/inboxes', self::HEADERS, body: '{}', timeout: 20);
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('meowmail: 创建邮箱失败 http ' . $resp->getStatusCode());
        }
        $data = HttpClient::json($resp);
        $inbox = $data['data'] ?? null;
        $address = trim((string) (is_array($inbox) ? ($inbox['address'] ?? '') : ''));
        if ($address === '') {
            throw new \RuntimeException('meowmail: 创建响应缺少地址');
        }
        return new EmailInfo(self::CHANNEL, $address, '');
    }

    /**
     * 读取邮件列表并逐封补全正文（单封失败不阻断列表）。
     *
     * @return Email[]
     */
    public static function getEmails(string $email, ?string $token): array
    {
        $address = trim($email);
        if ($address === '') {
            throw new \InvalidArgumentException('meowmail: 邮箱地址为空');
        }

        $resp = HttpClient::get(
            self::BASE . '/inboxes/' . $address . '/emails',
            self::HEADERS,
            timeout: 20,
        );
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('meowmail: 获取邮件列表失败 http ' . $resp->getStatusCode());
        }
        $data = HttpClient::json($resp);
        $items = $data['data'] ?? null;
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
                // 详情接口提供 text_body + html_body
                $detailResp = HttpClient::get(self::BASE . '/emails/' . $messageId, self::HEADERS, timeout: 20);
                if ($detailResp->getStatusCode() >= 200 && $detailResp->getStatusCode() < 300) {
                    $detail = HttpClient::json($detailResp);
                    $payload = $detail['data'] ?? null;
                    if (is_array($payload)) {
                        $textBody = (string) ($payload['text_body'] ?? '');
                        $htmlBody = (string) ($payload['html_body'] ?? '');
                    }
                }
            }
            $out[] = Normalize::email([
                'id' => $messageId,
                'from' => $item['sender'] ?? '',
                'to' => $item['address'] ?? $address,
                'subject' => $item['subject'] ?? '',
                'body' => $textBody,
                'html' => $htmlBody,
                'date' => $item['received_at'] ?? '',
            ], $address);
        }
        return $out;
    }
}
