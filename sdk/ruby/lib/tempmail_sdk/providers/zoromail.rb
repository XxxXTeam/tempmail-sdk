# frozen_string_literal: true

module TempmailSdk
  module Providers
    # ZoroMail 渠道 — https://zoromail.com
    # 会话式 JSON API：POST api.php 携带 op 操作码，创建返回 Bearer 令牌，
    # 读列表用 op=inbox，读正文用 op=message；需带 Origin/Referer 通过站点来源校验。
    module Zoromail
      CHANNEL = "zoromail"
      BASE_URL = "https://zoromail.com/api.php"
      HEADERS = {
        "Accept" => "application/json",
        "Content-Type" => "application/json",
        "Origin" => "https://zoromail.com",
        "Referer" => "https://zoromail.com/"
      }.freeze

      module_function

      # 统一调用 api.php：解析 JSON 后校验 HTTP 状态与 ok 布尔标志
      # @param payload [Hash]
      # @param token [String] 可为空
      # @return [Hash]
      def call_api(payload, token)
        headers = HEADERS.dup
        headers["Authorization"] = "Bearer #{token}" unless token.to_s.empty?
        resp = Http.post(BASE_URL, headers: headers, json: payload, timeout: 20)
        data = resp.json
        raise "zoromail: HTTP #{resp.status_code}" unless resp.ok?
        raise "zoromail: 服务返回失败" unless data.is_a?(Hash) && data["ok"] == true

        data
      end

      # 创建邮箱，返回的 token 即后续读取凭据
      # @return [EmailInfo]
      def generate_email
        data = call_api({ "op" => "generate" }, "")
        email = data["email"].to_s.strip
        token = data["token"].to_s.strip
        raise "zoromail: 无效的创建响应" if email.empty? || token.empty?

        EmailInfo.new(channel: CHANNEL, email: email, token: token,
                      expires_at: data["expires_at"])
      end

      # 读取邮件列表并逐封拉取正文
      # @param email [String]
      # @param token [String]
      # @return [Array<Email>]
      def get_emails(email, token)
        data = call_api({ "op" => "inbox" }, token)
        rows = data["messages"]
        return [] unless rows.is_a?(Array)

        rows.filter_map do |item|
          next unless item.is_a?(Hash)

          message_id = item["id"]
          next unless message_id.is_a?(Numeric)

          detail = message_detail(token, message_id.to_i)
          next unless detail

          Normalize.normalize_email({
                                      "id" => detail["id"], "from" => detail["from"],
                                      "subject" => detail["subject"],
                                      "text" => detail["body_text"], "html" => detail["body_html"],
                                      "received_at" => detail["received_at"],
                                      "attachments" => detail["attachments"]
                                    }, email)
        end
      end

      # 读取单封详情；失败返回 nil（与 Go 端一致，跳过该封）
      # @param token [String]
      # @param message_id [Integer]
      # @return [Hash, nil]
      def message_detail(token, message_id)
        call_api({ "op" => "message", "id" => message_id }, token)
      rescue StandardError
        nil
      end
    end
  end
end
