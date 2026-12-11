# frozen_string_literal: true

require "cgi"

module TempmailSdk
  module Providers
    # YelMail 渠道 — https://yelmail.com
    # 匿名 POST /inboxes 即得地址与一次性 token，token 以 "inboxID|token" 形式保存；
    # 列表仅返回摘要，正文需逐封 GET /messages/{id}（均带 X-Inbox-Token）。
    module Yelmail
      CHANNEL = "yelmail"
      BASE_URL = "https://yelmail.com/api/v1"
      HEADERS = { "Accept" => "application/json", "Content-Type" => "application/json" }.freeze

      module_function

      # 创建收件箱
      # @return [EmailInfo]
      def generate_email
        resp = Http.post("#{BASE_URL}/inboxes", headers: HEADERS, json: {}, timeout: 20)
        resp.raise_for_status
        data = resp.json["data"] || {}
        inbox = data["inbox"] || {}
        address = inbox["address"].to_s.strip
        inbox_id = inbox["id"].to_s.strip
        token = data["token"].to_s.strip
        raise "yelmail: 无效的创建响应" if address.empty? || inbox_id.empty? || token.empty?

        EmailInfo.new(channel: CHANNEL, email: address, token: "#{inbox_id}|#{token}",
                      expires_at: inbox["expiresAt"])
      end

      # @param email [String]
      # @param token [String] "inboxID|token"
      # @return [Array<Email>]
      def get_emails(email, token)
        parts = token.to_s.split("|", 2)
        raise "yelmail: 无效的会话令牌" unless parts.length == 2 && parts.none?(&:empty?)

        inbox_id, inbox_token = parts
        resp = Http.get("#{BASE_URL}/inboxes/#{CGI.escape(inbox_id)}/messages",
                        headers: inbox_headers(inbox_token), timeout: 20)
        resp.raise_for_status
        data = resp.json["data"] || {}
        items = data["items"]
        return [] unless items.is_a?(Array)

        items.filter_map do |item|
          next unless item.is_a?(Hash)

          message_id = item["id"].to_s.strip
          next if message_id.empty?

          detail = message_detail(inbox_token, message_id)
          next unless detail

          Normalize.normalize_email(detail, email)
        end
      end

      # 收件箱鉴权头
      # @param token [String]
      # @return [Hash]
      def inbox_headers(token)
        { "Accept" => "application/json", "X-Inbox-Token" => token }
      end

      # 拉取单封详情并扁平化；失败返回 nil（与 Go 端一致，跳过该封）
      # @param token [String]
      # @param message_id [String]
      # @return [Hash, nil]
      def message_detail(token, message_id)
        resp = Http.get("#{BASE_URL}/messages/#{CGI.escape(message_id)}",
                        headers: inbox_headers(token), timeout: 20)
        return nil unless resp.ok?

        raw = resp.json["data"]
        return nil unless raw.is_a?(Hash)

        from = raw["from"].is_a?(Hash) ? raw["from"]["address"] : nil
        {
          "id" => raw["id"], "from" => from, "subject" => raw["subject"],
          "text" => raw["text"], "html" => raw["html"],
          "received_at" => raw["receivedAt"], "attachments" => raw["attachments"]
        }
      rescue StandardError
        nil
      end
    end
  end
end
