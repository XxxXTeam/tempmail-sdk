# frozen_string_literal: true

module TempmailSdk
  module Providers
    # Agent Temp Mail 渠道 — https://agent-temp-mail.com
    # POST /v1/bootstrap 返回永久地址与 Ed25519 私钥（PKCS8 base64url），
    # 私钥作为 Bearer 令牌调用 /v1/easy 工具接口读取邮件；正文仅提供纯文本。
    module AgentTempMail
      CHANNEL = "agent-temp-mail"
      BASE_URL = "https://agent-temp-mail.com"
      HEADERS = { "Accept" => "application/json", "Content-Type" => "application/json" }.freeze

      module_function

      # 生成密钥派生地址，私钥即读取凭据
      # @return [EmailInfo]
      def generate_email
        resp = Http.post("#{BASE_URL}/v1/bootstrap", headers: HEADERS, json: {}, timeout: 20)
        resp.raise_for_status
        data = resp.json
        address = data["address"].to_s.strip
        private_key = data["private_key_pkcs8"].to_s.strip
        raise "agent-temp-mail: 无效的创建响应" if address.empty? || private_key.empty?

        EmailInfo.new(channel: CHANNEL, email: address, token: private_key)
      end

      # 调用 /v1/easy 工具接口并返回 result 原始数据
      # @param token [String] PKCS8 私钥
      # @param payload [Hash]
      # @return [Object]
      def easy(token, payload)
        resp = Http.post("#{BASE_URL}/v1/easy",
                         headers: HEADERS.merge("Authorization" => "Bearer #{token}"),
                         json: payload, timeout: 20)
        resp.raise_for_status
        result = resp.json["result"]
        raise "agent-temp-mail: 无效的响应" if result.nil?

        result
      end

      # 列出消息元数据并逐封读取正文
      # @param email [String]
      # @param token [String] PKCS8 私钥
      # @return [Array<Email>]
      def get_emails(email, token)
        page = easy(token, { "tool" => "list_messages", "arguments" => {} })
        messages = page.is_a?(Hash) ? page["messages"] : nil
        return [] unless messages.is_a?(Array)

        messages.filter_map do |msg|
          next unless msg.is_a?(Hash)

          message_id = msg["id"].to_s.strip
          next if message_id.empty?

          detail = message_detail(token, message_id)
          next unless detail

          Normalize.normalize_email({
                                      "id" => detail["id"], "from" => detail["sender"],
                                      "subject" => detail["subject"], "text" => detail["text"],
                                      "received_at" => detail["received_at"]
                                    }, email)
        end
      end

      # 读取单封详情；失败返回 nil（与 Go 端一致，跳过该封）
      # @param token [String]
      # @param message_id [String]
      # @return [Hash, nil]
      def message_detail(token, message_id)
        detail = easy(token, { "tool" => "get_message",
                               "arguments" => { "message_id" => message_id } })
        detail.is_a?(Hash) ? detail : nil
      rescue StandardError
        nil
      end
    end
  end
end
