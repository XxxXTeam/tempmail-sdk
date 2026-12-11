import { Email, Channel, InternalEmailInfo } from "../types";
import { generateEmail as lw2Generate, getEmails as lw2GetEmails, Livewire2Site } from "./livewire2";

/*
 * burnermailbox（burnermailbox.com）临时邮箱渠道，Livewire2 协议。
 * 单域名 temeilo.com，与 txen-de 完全同协议，
 * 建箱与收信走共享 Livewire2 引擎（见 livewire2.ts）。
 */
const CHANNEL: Channel = "burnermailbox";
const SITE: Livewire2Site = {
  label: "burnermailbox",
  base: "https://burnermailbox.com",
  actions: "https://burnermailbox.com/livewire/message/frontend.actions",
  app: "https://burnermailbox.com/livewire/message/frontend.app",
  mailbox: "https://burnermailbox.com/mailbox/",
};

export async function generateEmail(): Promise<InternalEmailInfo> {
  const { email, tokenJson } = await lw2Generate(SITE);
  return { channel: CHANNEL, email, token: tokenJson };
}

export async function getEmails(email: string, token: string): Promise<Email[]> {
  return lw2GetEmails(token, email, CHANNEL);
}
