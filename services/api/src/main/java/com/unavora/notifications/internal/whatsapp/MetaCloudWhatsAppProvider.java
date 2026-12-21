package com.unavora.notifications.internal.whatsapp;

import com.unavora.notifications.api.ProviderException;
import com.unavora.notifications.api.WhatsAppProvider;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Official Meta WhatsApp Cloud API: {@code POST {api-base}/{phone-number-id}/messages} with a template message.
 * No WhatsApp Web automation, no unofficial gateway.
 *
 * "Accepted" means Meta returned a {@code wamid}; sent/delivered/read/failed arrive later via the webhook.
 * The access token is a server secret (system-user token); it is never logged and never sent to the browser.
 * The sender is the phone-number id of the business number registered in WhatsApp Manager — it is NOT assumed to be
 * the company's public phone number until Meta verification is complete.
 */
public class MetaCloudWhatsAppProvider implements WhatsAppProvider {
    static final JsonMapper JSON = JsonMapper.builder().build();

    // https://developers.facebook.com/docs/whatsapp/cloud-api/support/error-codes
    private static final Set<Integer> THROTTLED = Set.of(4, 80007, 130429, 131048, 131056);
    private static final Set<Integer> TEMPORARY = Set.of(1, 2, 131000, 131016, 133004);
    private static final Set<Integer> INVALID_RECIPIENT = Set.of(131026, 131030, 131021, 131045);
    private static final Set<Integer> TEMPLATE = Set.of(132000, 132001, 132005, 132007, 132012, 132015, 132016, 132068, 132069);
    private static final Set<Integer> AUTH = Set.of(190, 10, 200, 3);

    private final HttpClient http;
    private final URI endpoint;
    private final String accessToken;
    private final Duration timeout;

    public MetaCloudWhatsAppProvider(String apiBase, String phoneNumberId, String accessToken, Duration timeout) {
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
        this.endpoint = URI.create(apiBase.replaceAll("/+$", "") + "/" + phoneNumberId + "/messages");
        this.accessToken = accessToken;
        this.timeout = timeout;
    }

    @Override
    public Accepted send(TemplateMessage m) {
        HttpRequest req = HttpRequest.newBuilder(endpoint).timeout(timeout)
                .header("Authorization", "Bearer " + accessToken)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body(m)))
                .build();
        HttpResponse<String> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw new ProviderException("timeout", true, "WhatsApp Cloud API timed out", e);
        } catch (IOException e) {
            throw new ProviderException("network_error", true, "WhatsApp Cloud API not reachable", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderException("interrupted", true, "Interrupted", e);
        }
        if (res.statusCode() / 100 == 2) {
            JsonNode id = JSON.readTree(res.body()).path("messages").path(0).path("id");
            if (id.isMissingNode() || id.asString().isBlank()) throw new ProviderException("bad_response", true, "No message id in the response");
            return new Accepted("meta", id.asString());
        }
        throw classify(res.statusCode(), res.body());
    }

    /** Maps an HTTP status + Graph API error body to a retryable or permanent failure. Package-private for tests. */
    static ProviderException classify(int status, String body) {
        int code = -1;
        try { code = JSON.readTree(body == null ? "{}" : body).path("error").path("code").asInt(-1); } catch (RuntimeException ignored) { /* non-JSON body */ }
        String detail = "WhatsApp Cloud API " + status + (code > 0 ? " error " + code : "");
        if (THROTTLED.contains(code) || status == 429) return new ProviderException("throttled", true, detail);
        if (TEMPORARY.contains(code) || status >= 500) return new ProviderException("provider_error", true, detail);
        if (INVALID_RECIPIENT.contains(code)) return new ProviderException("invalid_recipient", false, detail);
        if (TEMPLATE.contains(code)) return new ProviderException("template_error", false, detail);
        if (AUTH.contains(code) || status == 401 || status == 403) return new ProviderException("auth_error", false, detail);
        return new ProviderException("bad_request", false, detail);
    }

    /** Package-private for tests: the exact JSON sent to Meta. */
    static String body(TemplateMessage m) {
        List<Object> components = new ArrayList<>();
        List<Map<String, String>> params = new ArrayList<>();
        for (String p : m.bodyParams()) params.add(Map.of("type", "text", "text", p));
        if (!params.isEmpty()) components.add(Map.of("type", "body", "parameters", params));
        if (m.category() == Category.AUTHENTICATION && m.otpCode() != null) {
            // copy-code / one-tap authentication templates carry the code again in the URL button parameter
            components.add(Map.of("type", "button", "sub_type", "url", "index", "0",
                    "parameters", List.of(Map.of("type", "text", "text", m.otpCode()))));
        }
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("name", m.template());
        template.put("language", Map.of("code", m.language()));
        if (!components.isEmpty()) template.put("components", components);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("messaging_product", "whatsapp");
        root.put("recipient_type", "individual");
        root.put("to", m.toE164().replace("+", ""));     // Cloud API expects digits with country code
        root.put("type", "template");
        root.put("template", template);
        return JSON.writeValueAsString(root);
    }

    @Override public String name() { return "meta"; }
}
