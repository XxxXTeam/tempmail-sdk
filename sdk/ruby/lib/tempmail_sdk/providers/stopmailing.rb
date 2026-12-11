# frozen_string_literal: true

require "json"

module TempmailSdk
  module Providers
    # StopMailing 渠道 — https://stopmailing.net
    # 匿名 POST /api/emails 即得地址（默认 10 分钟 TTL），地址本身即读取凭据。
    # 列表返回摘要（含 body），正文需逐封 GET /api/emails/{address}/messages/{id}。
    # 注意：服务端 JSON 字符串内存在未转义控制字符（裸换行），
    # 标准 JSON.parse 会拒绝，解析前需在字符串字面量内转义控制字符。
    module Stopmailing
      CHANNEL = "stopmailing"
      BASE_URL = "https://stopmailing.net/api"
      HEADERS = { "Accept" => "application/json" }.freeze

      module_function

      # 将字符串字面量内的裸控制字符转义，修复服务端非法 JSON
      # 仅在 JSON 字符串内部处理，跳过已转义序列（与 Go 端算法一致）
      # @param raw [String]
      # @return [String]
      def sanitize_json(raw)
        out = +""
        in_string = false
        escaped = false
        raw.each_char do |ch|
          if in_string
            if escaped
              escaped = false
              out << ch
              next
            end
            case ch
            when "\\"
              escaped = true
              out << ch
            when '"'
              in_string = false
              out << ch
            when "\n"
              out << "\\n"
            when "\r"
              out << "\\r"
            when "\t"
              out << "\\t"
            else
              out << ch
            end
          else
            in_string = true if ch == '"'
            out << ch
          end
        end
        out
      end

      # 发送 GET 并解析净化后的 JSON
      # @param path [String]
      # @return [Object]
      def get_json(path)
        resp = Http.get("#{BASE_URL}#{path}", headers: HEADERS, timeout: 20)
        raise "stopmailing: HTTP #{resp.status_code}" unless resp.ok?

        JSON.parse(sanitize_json(resp.body))
      end

      # 创建邮箱
      # @return [EmailInfo]
      def generate_email
        resp = Http.post("#{BASE_URL}/emails", headers: HEADERS, timeout: 20)
        resp.raise_for_status
        data = JSON.parse(sanitize_json(resp.body))
        email = data["email"]
        address = (email.is_a?(Hash) ? email["address"] : "").to_s.strip
        raise "stopmailing: 创建响应缺少地址" if address.empty?

        EmailInfo.new(channel: CHANNEL, email: address, token: "")
      end

      # 读取邮件列表并逐封补全正文
      # @param email [String]
      # @param _token [String] 地址本身即凭据，token 可为空
      # @return [Array<Email>]
      def get_emails(email, _token = "")
        address = (email || "").strip
        raise "stopmailing: 邮箱地址为空" if address.empty?

        listing = get_json("/emails/#{address}/messages")
        items = listing["messages"]
        return [] unless items.is_a?(Array)

        items.filter_map do |item|
          next unless item.is_a?(Hash)

          message_id = item["id"].to_s
          body_text = item["body"].to_s
          body_html = ""
          unless message_id.empty?
            begin
              detail = get_json("/emails/#{address}/messages/#{message_id}")
              if detail.is_a?(Hash)
                detail_body = detail["body"].to_s
                body_text = detail_body unless detail_body.strip.empty?
                body_html = detail["body_html"].to_s
              end
            rescue StandardError
              # 单封详情失败不影响其余邮件
            end
          end
          Normalize.normalize_email({
                                      "id" => message_id,
                                      "from" => item["from"],
                                      "to" => item["to"] || address,
                                      "subject" => item["subject"],
                                      "body" => body_text,
                                      "html" => body_html,
                                      "date" => item["date"] || item["received_at"]
                                    }, address)
        end
      end
    end
  end
end
