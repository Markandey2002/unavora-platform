package com.unavora.notifications.internal;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders a notification as a responsive HTML e-mail (single 600 px column, table layout, inline styles: works in
 * Gmail, Outlook and phone mail apps) plus a plain-text alternative. Wording comes from
 * {@code notifications/messages_<lang>.properties}; every inserted value is HTML-escaped. Internal alerts are English.
 */
class EmailRenderer {
    record Rendered(String subject, String html, String text) {}

    private static final Pattern VAR = Pattern.compile("\\{([a-zA-Z0-9_]+)}");
    private static final String GREEN = "#023A06", GOLD = "#C9A660", INK = "#101D35", MUTED = "#56657A", CREAM = "#FEFAF7";

    private final Properties en = load("en"), hi = load("hi");
    private final String siteUrl;

    EmailRenderer(String siteUrl) { this.siteUrl = siteUrl.replaceAll("/+$", ""); }

    Rendered render(String code, String lang, Map<String, String> data) {
        Templates.Def def = Templates.get(code);
        String l = def.internal() ? "en" : ("hi".equals(lang) ? "hi" : "en");
        String subject = fill(msg(l, code + ".subject"), data, false);
        String heading = fill(msg(l, code + ".heading"), data, false);
        List<String> paras = split(msg(l, code + ".body"));
        String cta = opt(l, code + ".cta");
        String ctaUrl = def.ctaPath() == null || cta == null ? null
                : siteUrl + "/" + l + def.ctaPath().replace("{leadId}", data.getOrDefault("leadId", ""));
        List<String[]> details = new ArrayList<>();
        for (String k : def.detailKeys()) {
            String v = data.get(k);
            if (v != null && !v.isBlank()) details.add(new String[]{msg(l, "label." + k), v});
        }
        String greeting = def.internal() ? null : fill(msg(l, "common.greeting"), data, false);
        String footer = msg(l, def.internal() ? "common.internalFooter" : "common.footer");

        // ---- plain text
        StringBuilder t = new StringBuilder();
        if (greeting != null) t.append(greeting).append("\n\n");
        t.append(heading).append("\n\n");
        for (String p : paras) t.append(fill(p, data, false)).append("\n\n");
        for (String[] d : details) t.append(d[0]).append(": ").append(d[1]).append('\n');
        if (!details.isEmpty()) t.append('\n');
        if (ctaUrl != null) t.append(cta).append(": ").append(ctaUrl).append("\n\n");
        if (!def.internal()) for (String s : split(msg(l, "common.signoff"))) t.append(s).append('\n');
        t.append("\n--\n").append(footer).append('\n');

        // ---- HTML
        StringBuilder h = new StringBuilder();
        h.append("<!doctype html><html lang=\"").append(l).append("\"><head><meta charset=\"utf-8\">")
         .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
         .append("<meta name=\"color-scheme\" content=\"light\"><title>").append(esc(subject)).append("</title></head>")
         .append("<body style=\"margin:0;padding:0;background:#F3EFE8;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"background:#F3EFE8;\"><tr><td align=\"center\" style=\"padding:24px 12px;\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"max-width:600px;background:#FFFFFF;border-collapse:collapse;\">")
         .append("<tr><td style=\"background:").append(CREAM).append(";border-bottom:3px solid ").append(GOLD)
         .append(";padding:20px 28px;font-family:Georgia,'Times New Roman',serif;font-size:20px;letter-spacing:1px;color:").append(GREEN)
         .append(";font-weight:bold;\">UNAVORA ANANT<br><span style=\"font-size:13px;letter-spacing:4px;\">REAL ESTATE</span></td></tr>")
         .append("<tr><td style=\"padding:28px;font-family:Arial,Helvetica,sans-serif;font-size:16px;line-height:1.6;color:").append(INK).append(";\">");
        if (greeting != null) h.append("<p style=\"margin:0 0 16px;\">").append(esc(greeting)).append("</p>");
        h.append("<h1 style=\"margin:0 0 16px;font-family:Georgia,'Times New Roman',serif;font-size:24px;line-height:1.3;color:").append(INK)
         .append(";font-weight:normal;\">").append(esc(heading)).append("</h1>");
        for (String p : paras) h.append("<p style=\"margin:0 0 16px;\">").append(fill(p, data, true)).append("</p>");
        if (!details.isEmpty()) {
            h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"margin:8px 0 20px;border-top:1px solid #E6E0D6;\">");
            for (String[] d : details) {
                h.append("<tr><td style=\"padding:10px 0;border-bottom:1px solid #E6E0D6;font-size:13px;color:").append(MUTED)
                 .append(";text-transform:uppercase;letter-spacing:1px;width:40%;vertical-align:top;\">").append(esc(d[0]))
                 .append("</td><td style=\"padding:10px 0;border-bottom:1px solid #E6E0D6;font-size:15px;font-weight:bold;\">")
                 .append(esc(d[1])).append("</td></tr>");
            }
            h.append("</table>");
        }
        if (ctaUrl != null) {
            h.append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" style=\"margin:8px 0 24px;\"><tr><td style=\"background:")
             .append(GREEN).append(";\"><a href=\"").append(esc(ctaUrl)).append("\" style=\"display:inline-block;padding:14px 24px;font-family:Arial,Helvetica,sans-serif;font-size:14px;font-weight:bold;letter-spacing:1px;color:#FFFFFF;text-decoration:none;\">")
             .append(esc(cta)).append("</a></td></tr></table>");
        }
        if (!def.internal()) {
            h.append("<p style=\"margin:0;\">");
            List<String> so = split(msg(l, "common.signoff"));
            for (int i = 0; i < so.size(); i++) h.append(i > 0 ? "<br>" : "").append(esc(so.get(i)));
            h.append("</p>");
        }
        h.append("</td></tr><tr><td style=\"padding:20px 28px;background:#FAF8F4;font-family:Arial,Helvetica,sans-serif;font-size:12px;line-height:1.5;color:")
         .append(MUTED).append(";\">").append(esc(footer));
        if (!def.internal()) {
            h.append("<br><a href=\"").append(esc(siteUrl + "/" + l + "/account")).append("\" style=\"color:").append(MUTED).append(";\">")
             .append(esc(msg(l, "common.preferences"))).append("</a>");
        }
        h.append("</td></tr></table></td></tr></table></body></html>");
        return new Rendered(subject, h.toString(), t.toString());
    }

    /** Request-type label for payloads ("Callback request"). */
    String typeLabel(String lang, String enquiryType) {
        String key = switch (enquiryType == null ? "" : enquiryType) {
            case "callback" -> "type.callback";
            case "site_visit" -> "type.site_visit";
            case "channel_partner" -> "type.channel_partner";
            case "property_owner" -> "type.property_owner";
            default -> "type.enquiry";
        };
        return msg("hi".equals(lang) ? "hi" : "en", key);
    }

    private String msg(String l, String key) {
        String v = opt(l, key);
        if (v == null) throw new IllegalStateException("Missing notification text " + key);
        return v;
    }

    private String opt(String l, String key) {
        String v = ("hi".equals(l) ? hi : en).getProperty(key);
        return v != null ? v : en.getProperty(key);
    }

    private static List<String> split(String s) { return List.of(s.split("\\|\\|")); }

    private static String fill(String s, Map<String, String> data, boolean html) {
        Matcher m = VAR.matcher(html ? esc(s) : s);
        StringBuilder b = new StringBuilder();
        while (m.find()) {
            String v = data.getOrDefault(m.group(1), "");
            m.appendReplacement(b, Matcher.quoteReplacement(html ? esc(v) : v));
        }
        return m.appendTail(b).toString();
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '&' -> b.append("&amp;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&#39;");
                default -> b.append(c);
            }
        }
        return b.toString();
    }

    private static Properties load(String lang) {
        Properties p = new Properties();
        try (Reader r = new InputStreamReader(EmailRenderer.class.getResourceAsStream("/notifications/messages_" + lang + ".properties"), StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return p;
    }
}
