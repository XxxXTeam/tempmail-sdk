# frozen_string_literal: true

require "cgi"

module TempmailSdk
  module Providers
    # TempMail.ai 渠道 — https://www.tempmail.ai
    # 匿名 POST /accounts 创建邮箱与密码，POST /token 换取 Bearer 令牌，
    # GET /messages 列摘要、GET /messages/{id} 取正文（含 text/html 与附件）。
    module TempmailAi
      CHANNEL = "tempmail-ai"
      BASE_URL = "https://www.tempmail.ai/api/v1"
      HEADERS = { "Accept" => "application/json", "Content-Type" => "application/json" }.freeze

      module_function

      # 创建邮箱并换取读取令牌
      # @return [EmailInfo]
      def generate_email
        account = create_account
        address = account["address"].to_s.strip
        password = account["password"].to_s.strip
        raise "tempmail.ai: 无效的创建响应" if address.empty? || password.empty?

        EmailInfo.new(channel: CHANNEL, email: address, token: fetch_token(address, password),
                      expires_at: account["expires_at"])
      end

      # 匿名创建账号
      # @return [Hash]
      def create_account
        resp = Http.post("#{BASE_URL}/accounts", headers: HEADERS, json: {}, timeout: 20)
        resp.raise_for_status
        resp.json
      end

      # 以地址+密码换取 Bearer 令牌
      # @param address [String]
      # @param password [String]
      # @return [String]
      def fetch_token(address, password)
        resp = Http.post("#{BASE_URL}/token", headers: HEADERS,
                         json: { "address" => address, "password" => password }, timeout: 20)
        resp.raise_for_status
        token = resp.json["token"].to_s.strip
        raise "tempmail.ai: 未获取到令牌" if token.empty?

        token
      end

      # 读取邮件列表并逐封拉取正文
      # @param email [String]
      # @param token [String]
      # @return [Array<Email>]
      def get_emails(email, token)
        resp = Http.get("#{BASE_URL}/messages", headers: auth_headers(token), timeout: 20)
        resp.raise_for_status
        items = resp.json["items"]
        return [] unless items.is_a?(Array)

        items.filter_map do |item|
          next unless item.is_a?(Hash)

          message_id = item["id"].to_s.strip
          next if message_id.empty?

          detail = message_detail(token, message_id)
          next unless detail

          Normalize.normalize_email({
                                      "id" => detail["id"], "from" => detail["from"],
                                      "subject" => detail["subject"],
                                      "text" => detail["text"], "html" => detail["html"],
                                      "created_at" => detail["created_at"],
                                      "attachments" => detail["attachments"]
                                    }, email)
        end
      end

      # Bearer 鉴权头
      # @param token [String]
      # @return [Hash]
      def auth_headers(token)
        { "Accept" => "application/json", "Authorization" => "Bearer #{token}" }
      end

      # 拉取单封邮件正文；失败返回 nil（与 Go 端一致，跳过该封）
      # @param token [String]
      # @param message_id [String]
      # @return [Hash, nil]
      def message_detail(token, message_id)
        resp = Http.get("#{BASE_URL}/messages/#{CGI.escape(message_id)}",
                        headers: auth_headers(token), timeout: 20)
        return nil unless resp.ok?

        data = resp.json
        data.is_a?(Hash) ? data : nil
      rescue StandardError
        nil
      end
    end
  end
end
