<?php

declare(strict_types=1);

namespace ChanhanzhanX\TempMail\Providers;

use ChanhanzhanX\TempMail\Email;
use ChanhanzhanX\TempMail\EmailInfo;
use ChanhanzhanX\TempMail\HttpClient;
use ChanhanzhanX\TempMail\Normalize;
use Psr\Http\Message\ResponseInterface;

/**
 * StopMailing 渠道实现（stopmailing.net）
 *
 * 创建: POST /api/emails（匿名，默认 10 分钟 TTL）→ email.address。
 * 收信: GET /api/emails/{address}/messages 列摘要（含 body），
 *       逐封 GET /api/emails/{address}/messages/{id} 取 body + body_html。
 * 地址本身即读取凭据，token 可为空。
 *
 * 注意：服务端 JSON 字符串内存在未转义控制字符（裸换行），json_decode 会拒绝，
 * 解析前需在字符串字面量内转义控制字符（与 Go 端 stopmailingSanitizeJSON 算法一致）。
 */
final class Stopmailing
{
    private const CHANNEL = 'stopmailing';
    private const BASE = 'https://stopmailing.net/api';

    /** @var array<string,string> */
    private const HEADERS = ['Accept' => 'application/json'];

    /**
     * 将字符串字面量内的裸控制字符转义，修复服务端非法 JSON。
     * 仅在 JSON 字符串内部处理，跳过已转义序列。
     */
    private static function sanitizeJson(string $raw): string
    {
        $out = '';
        $len = strlen($raw);
        $inString = false;
        $escaped = false;
        for ($i = 0; $i < $len; $i++) {
            $ch = $raw[$i];
            if (!$inString) {
                if ($ch === '"') {
                    $inString = true;
                }
                $out .= $ch;
                continue;
            }
            if ($escaped) {
                $escaped = false;
                $out .= $ch;
                continue;
            }
            if ($ch === '\\') {
                $escaped = true;
                $out .= $ch;
            } elseif ($ch === '"') {
                $inString = false;
                $out .= $ch;
            } elseif ($ch === "\n") {
                $out .= '\\n';
            } elseif ($ch === "\r") {
                $out .= '\\r';
            } elseif ($ch === "\t") {
                $out .= '\\t';
            } else {
                $out .= $ch;
            }
        }
        return $out;
    }

    /**
     * 解析响应 JSON（先净化字符串内裸控制字符）。
     *
     * @return array<mixed>
     */
    private static function decode(ResponseInterface $resp): array
    {
        $raw = (string) $resp->getBody();
        if ($raw === '') {
            return [];
        }
        $data = json_decode(self::sanitizeJson($raw), true);
        return is_array($data) ? $data : [];
    }

    /**
     * 发送 GET 并解析 JSON；$throw 为 false 时失败返回空数组（单封详情容错）。
     *
     * @return array<mixed>
     */
    private static function getJson(string $path, bool $throw = true): array
    {
        $resp = HttpClient::get(self::BASE . $path, self::HEADERS, timeout: 20);
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            if ($throw) {
                throw new \RuntimeException('stopmailing: 请求失败 http ' . $resp->getStatusCode());
            }
            return [];
        }
        return self::decode($resp);
    }

    /**
     * 匿名创建 stopmailing 邮箱：地址本身即读取凭据。
     */
    public static function generate(): EmailInfo
    {
        $resp = HttpClient::post(self::BASE . '/emails', self::HEADERS, timeout: 20);
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('stopmailing: 创建邮箱失败 http ' . $resp->getStatusCode());
        }
        $data = self::decode($resp);
        $email = $data['email'] ?? null;
        $address = trim((string) (is_array($email) ? ($email['address'] ?? '') : ''));
        if ($address === '') {
            throw new \RuntimeException('stopmailing: 创建响应缺少地址');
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
            throw new \InvalidArgumentException('stopmailing: 邮箱地址为空');
        }

        $listing = self::getJson('/emails/' . $address . '/messages');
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
            $bodyText = (string) ($item['body'] ?? '');
            $bodyHtml = '';
            if ($messageId !== '') {
                // 详情接口提供 text + html 双版本
                $detail = self::getJson('/emails/' . $address . '/messages/' . $messageId, false);
                $detailBody = (string) ($detail['body'] ?? '');
                if (trim($detailBody) !== '') {
                    $bodyText = $detailBody;
                }
                $bodyHtml = (string) ($detail['body_html'] ?? '');
            }
            $out[] = Normalize::email([
                'id' => $messageId,
                'from' => $item['from'] ?? '',
                'to' => $item['to'] ?? $address,
                'subject' => $item['subject'] ?? '',
                'body' => $bodyText,
                'html' => $bodyHtml,
                'date' => $item['date'] ?? ($item['received_at'] ?? ''),
            ], $address);
        }
        return $out;
    }
}
