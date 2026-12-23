// Article text format: plain text with a few line and inline marks. It is parsed into data and rendered as React
// elements, so nothing an author types can become HTML or script.

export type Inline = { type: "text"; text: string } | { type: "bold"; text: string } | { type: "link"; text: string; href: string };
export type Block =
  | { type: "h2" | "h3" | "quote" | "p"; text: string; id?: string }
  | { type: "ul" | "ol"; items: string[] };

/** Links may lead to this website (/path), a secure website, an e-mail address or a phone number. */
export function safeHref(href: string): string | null {
  if (/^\/(?![/\\])[^\s\\]*$/.test(href)) return href;
  return /^(https:\/\/[^\s\\]+|mailto:[^\s]+@[^\s]+|tel:\+?[\d-]+)$/.test(href) ? href : null;
}

export function parseInline(text: string): Inline[] {
  const out: Inline[] = [];
  let last = 0;
  for (const m of text.matchAll(/\*\*([^*]+)\*\*|\[([^\]]+)\]\(([^)\s]+)\)/g)) {
    const href = m[3] ? safeHref(m[3]) : null;
    if (m[3] && !href) continue;   // an unsafe link stays visible as the text that was typed
    if (m.index > last) out.push({ type: "text", text: text.slice(last, m.index) });
    out.push(href ? { type: "link", text: m[2], href } : { type: "bold", text: m[1] });
    last = m.index + m[0].length;
  }
  if (last < text.length) out.push({ type: "text", text: text.slice(last) });
  return out;
}

/** Blank line = new paragraph, "## " / "### " = headings, "- " = list, "1. " = numbered list, "> " = quotation. */
export function parseBlocks(text: string): Block[] {
  const out: Block[] = [];
  let open: { type: "p" | "quote" | "ul" | "ol"; lines: string[] } | null = null;
  let headings = 0;
  const flush = () => {
    if (open) out.push(open.type === "ul" || open.type === "ol" ? { type: open.type, items: open.lines } : { type: open.type, text: open.lines.join("\n") });
    open = null;
  };
  const add = (type: "p" | "quote" | "ul" | "ol", line: string) => {
    if (open?.type !== type) { flush(); open = { type, lines: [] }; }
    open!.lines.push(line);
  };
  // Browsers submit textarea line breaks as CRLF; normalise before splitting.
  for (const raw of text.replace(/\r\n?/g, "\n").split("\n")) {
    const l = raw.trim();
    const ol = /^\d{1,3}\. +(.+)$/.exec(l);
    if (!l) flush();
    else if (l.startsWith("### ")) { flush(); out.push({ type: "h3", text: l.slice(4).trim() }); }
    else if (l.startsWith("## ")) { flush(); out.push({ type: "h2", text: l.slice(3).trim(), id: `section-${++headings}` }); }
    else if (l.startsWith("- ")) add("ul", l.slice(2).trim());
    else if (ol) add("ol", ol[1]);
    else if (l.startsWith("> ")) add("quote", l.slice(2).trim());
    else add("p", l);
  }
  flush();
  return out;
}

const plainInline = (s: string) => parseInline(s).map((i) => i.text).join("");

export function tableOfContents(text: string): { id: string; text: string }[] {
  return parseBlocks(text).flatMap((b) => (b.type === "h2" && b.id ? [{ id: b.id, text: plainInline(b.text) }] : []));
}

/** Search description: the author's own, else the summary, extended with the opening text when it is too short. */
export function describeArticle(meta: string | null, excerpt: string | null, body: string): string {
  if (meta) return meta;
  const plain = parseBlocks(body).map((b) => ("items" in b ? b.items.map(plainInline).join(" ") : plainInline(b.text))).join(" ").replace(/\s+/g, " ");
  const text = excerpt && excerpt.length >= 70 ? excerpt : [excerpt, plain].filter(Boolean).join(" — ");
  return text.length > 160 ? `${text.slice(0, 157).trimEnd()}…` : text;
}
