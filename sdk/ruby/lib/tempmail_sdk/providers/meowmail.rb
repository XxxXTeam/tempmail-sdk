# frozen_string_literal: true

module TempmailSdk
  module Providers
    # MeowMail 渠道 — https://meowmail.in
    # 匿名 POST /api/v1/inboxes（body {}）即得地址（默认 catpost.site，TTL 1 小时）。
    # 列表仅返回摘要，正文需逐封 GET /api/v1/emails/{id}（text_body + html_body）。
    # 读取端点免密钥，地址本身即凭据。
    module Meowmail
      CHANNEL = "meowmail"
      BASE_URL = "https://api.meowmail.in/api/v1"
      HEADERS = { "Accept" => "application/json", "Content-Type" => "application/json" }.freeze

      module_function

      # 创建邮箱（默认随机域名）
      # @return [EmailInfo]
      def generate_email
        resp = Http.post("#{BASE_URL}/inboxes", headers: HEADERS, json: {}, timeout: 20)
        resp.raise_for_status
        data = resp.json["data"] || {}
        address = (data["address"] || "").to_s.strip
        raise "meowmail: 创建响应缺少地址" if address.empty?

        EmailInfo.new(channel: CHANNEL, email: address, token: "")
      end

      # 读取邮件列表并逐封补全正文
      # @param email [String]
      # @param _token [String] 地址本身即凭据，token 可为空
      # @return [Array<Email>]
      def get_emails(email, _token = "")
        address = (email || "").strip
        raise "meowmail: 邮箱地址为空" if address.empty?

        resp = Http.get("#{BASE_URL}/inboxes/#{address}/emails", headers: HEADERS, timeout: 20)
        resp.raise_for_status
        items = resp.json["data"]
        return [] unless items.is_a?(Array)

        items.filter_map do |item|
          next unless item.is_a?(Hash)

          message_id = item["id"].to_s
          text_body = ""
          html_body = ""
          unless message_id.empty?
            begin
              detail_resp = Http.get("#{BASE_URL}/emails/#{message_id}", headers: HEADERS, timeout: 20)
              if detail_resp.ok?
                detail = detail_resp.json["data"] || {}
                text_body = detail["text_body"].to_s
                html_body = detail["html_body"].to_s
              end
            rescue StandardError
              # 单封详情失败不影响其余邮件
            end
          end
          Normalize.normalize_email({
                                      "id" => message_id,
                                      "from" => item["sender"],
                                      "to" => item["address"] || address,
                                      "subject" => item["subject"],
                                      "body" => text_body,
                                      "html" => html_body,
                                      "date" => item["received_at"]
                                    }, address)
        end
      end
    end
  end
end
