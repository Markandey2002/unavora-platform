package com.unavora.notifications.internal.webhooks;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Verifies Amazon SNS message signatures (SignatureVersion 1 = SHA1withRSA, 2 = SHA256withRSA) as documented by AWS:
 * the canonical string is built from the message's own fields, the signing certificate must come from an
 * {@code https://sns.<region>.amazonaws.com/…pem} URL (any other host is refused, so an attacker cannot supply their
 * own certificate), and the certificate must be currently valid. Certificates are cached per URL.
 * The key source is replaceable so tests can sign messages with a local key pair.
 */
public class SnsMessageVerifier {
    static final Pattern CERT_HOST = Pattern.compile("^sns\\.[a-z0-9-]+\\.amazonaws\\.com(\\.cn)?$");

    private final Function<URI, PublicKey> keys;

    public SnsMessageVerifier(Function<URI, PublicKey> keys) { this.keys = keys; }

    /** Production key source: downloads and caches the AWS signing certificate. */
    public static Function<URI, PublicKey> awsCertificates() {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        Map<URI, PublicKey> cache = new ConcurrentHashMap<>();
        return uri -> cache.computeIfAbsent(uri, u -> {
            try {
                HttpResponse<byte[]> r = http.send(HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
                if (r.statusCode() != 200) throw new IllegalStateException("certificate download failed");
                X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(r.body()));
                cert.checkValidity();
                return cert.getPublicKey();
            } catch (Exception e) {
                throw new IllegalStateException("SNS signing certificate unusable", e);
            }
        });
    }

    /** True only for a trusted certificate URL and a valid signature over the canonical string. */
    public boolean verify(JsonNode m) {
        try {
            URI cert = URI.create(m.path("SigningCertURL").asString(""));
            if (!trustedAwsUrl(cert) || !cert.getPath().endsWith(".pem")) return false;
            String version = m.path("SignatureVersion").asString("");
            String algorithm = switch (version) { case "1" -> "SHA1withRSA"; case "2" -> "SHA256withRSA"; default -> null; };
            if (algorithm == null) return false;
            Signature s = Signature.getInstance(algorithm);
            s.initVerify(keys.apply(cert));
            s.update(canonical(m).getBytes(StandardCharsets.UTF_8));
            return s.verify(Base64.getDecoder().decode(m.path("Signature").asString("")));
        } catch (Exception e) {
            return false;
        }
    }

    /** https and an sns.&lt;region&gt;.amazonaws.com host (also used to vet SubscribeURL before calling it). */
    static boolean trustedAwsUrl(URI u) {
        return u != null && "https".equals(u.getScheme()) && u.getHost() != null && CERT_HOST.matcher(u.getHost()).matches()
                && u.getPort() == -1 && u.getUserInfo() == null;
    }

    /** Package-private for tests: the exact string AWS signs. */
    static String canonical(JsonNode m) {
        String type = m.path("Type").asString("");
        String[] fields = "Notification".equals(type)
                ? new String[]{"Message", "MessageId", "Subject", "Timestamp", "TopicArn", "Type"}
                : new String[]{"Message", "MessageId", "SubscribeURL", "Timestamp", "Token", "TopicArn", "Type"};
        StringBuilder b = new StringBuilder();
        for (String f : fields) {
            JsonNode v = m.path(f);
            if ("Subject".equals(f) && (v.isMissingNode() || v.isNull())) continue;
            b.append(f).append('\n').append(v.asString("")).append('\n');
        }
        return b.toString();
    }
}
