<?php

declare(strict_types=1);

namespace ChanhanzhanX\TempMail\Providers;

use ChanhanzhanX\TempMail\Email;
use ChanhanzhanX\TempMail\EmailInfo;
use ChanhanzhanX\TempMail\HttpClient;
use ChanhanzhanX\TempMail\Normalize;

/**
 * Agent Temp Mail 渠道实现（agent-temp-mail.com）
 *
 * POST /v1/bootstrap（空 JSON body）返回永久地址与 Ed25519 私钥（PKCS8 base64url），
 * 私钥作为 Bearer 令牌调用 /v1/easy 工具接口读取邮件；正文只提供纯文本。
 */
final class AgentTempMail
{
    private const CHANNEL = 'agent-temp-mail';
    private const BASE = 'https://agent-temp-mail.com';

    /** @var array<string,string> */
    private const HEADERS = [
        'Content-Type' => 'application/json',
        'Accept' => 'application/json',
    ];

    /**
     * 调用 /v1/easy 工具接口并返回 result 原始数据。
     *
     * @param array<mixed> $payload
     * @return array<mixed>
     */
    private static function easy(string $token, array $payload): array
    {
        $headers = self::HEADERS;
        $headers['Authorization'] = 'Bearer ' . $token;
        $resp = HttpClient::post(self::BASE . '/v1/easy', $headers, json: $payload);
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('agent-temp-mail: 请求失败 http ' . $resp->getStatusCode());
        }
        $data = HttpClient::json($resp);
        $result = $data['result'] ?? null;
        if (!is_array($result)) {
            throw new \RuntimeException('agent-temp-mail: 无效的响应');
        }
        return $result;
    }

    /**
     * 生成密钥派生地址，私钥即读取凭据。
     */
    public static function generate(): EmailInfo
    {
        $resp = HttpClient::post(self::BASE . '/v1/bootstrap', self::HEADERS, body: '{}');
        if ($resp->getStatusCode() < 200 || $resp->getStatusCode() >= 300) {
            throw new \RuntimeException('agent-temp-mail: 创建邮箱失败 http ' . $resp->getStatusCode());
        }
        $data = HttpClient::json($resp);
        $address = trim((string) ($data['address'] ?? ''));
        $privateKey = trim((string) ($data['private_key_pkcs8'] ?? ''));
        if ($address === '' || $privateKey === '') {
            throw new \RuntimeException('agent-temp-mail: 创建邮箱响应缺少必要字段');
        }
        return new EmailInfo(self::CHANNEL, $address, $privateKey);
    }

    /**
     * 列出消息元数据并逐封读取正文（单封失败不阻断列表）。
     *
     * @return Email[]
     */
    public static function getEmails(string $email, ?string $token): array
    {
        $token = trim($token ?? '');
        if ($token === '') {
            throw new \InvalidArgumentException('agent-temp-mail: token 不能为空');
        }
        $page = self::easy($token, [
            'tool' => 'list_messages',
            'arguments' => (object) [],
        ]);
        $messages = $page['messages'] ?? null;
        if (!is_array($messages)) {
            return [];
        }

        $out = [];
        foreach ($messages as $msg) {
            if (!is_array($msg)) {
                continue;
            }
            $messageId = trim((string) ($msg['id'] ?? ''));
            if ($messageId === '') {
                continue;
            }
            try {
                $raw = self::easy($token, [
                    'tool' => 'get_message',
                    'arguments' => ['message_id' => $messageId],
                ]);
            } catch (\RuntimeException) {
                continue;
            }
            $out[] = Normalize::email([
                'id' => $raw['id'] ?? '',
                'from' => $raw['sender'] ?? '',
                'subject' => $raw['subject'] ?? '',
                'text' => $raw['text'] ?? '',
                'received_at' => $raw['received_at'] ?? '',
            ], $email);
        }
        return $out;
    }
}
