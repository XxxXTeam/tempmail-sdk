import { Email, Channel, InternalEmailInfo } from "../types";
import { generateEmail as lw2Generate, getEmails as lw2GetEmails, Livewire2Site } from "./livewire2";

/*
 * txen.de（txen.de）临时邮箱渠道，Livewire2 协议。
 * 多域名动态池（wsym.de/xrap.de/skyrt.de/niede.de 等），
 * 建箱与收信走共享 Livewire2 引擎（见 livewire2.ts）。
 */
const CHANNEL: Channel = "txen-de";
const SITE: Livewire2Site = {
  label: "txen-de",
  base: "https://txen.de",
  actions: "https://txen.de/livewire/message/frontend.actions",
  app: "https://txen.de/livewire/message/frontend.app",
  mailbox: "https://txen.de/mailbox/",
};

export async function generateEmail(): Promise<InternalEmailInfo> {
  const { email, tokenJson } = await lw2Generate(SITE);
  return { channel: CHANNEL, email, token: tokenJson };
}

export async function getEmails(email: string, token: string): Promise<Email[]> {
  return lw2GetEmails(token, email, CHANNEL);
}
