package com.mercacount.oauth;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/** Verifica solo las URL de clientes configurados por el operador al arrancar. */
public final class Cimd {
    private static final int LIMIT = 65536;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    private Cimd() {}

    public static void verify(String clientId, String redirectUri) {
        URI uri = URI.create(clientId);
        if (!"https".equals(uri.getScheme()) || uri.getRawUserInfo() != null ||
            uri.getRawQuery() != null || uri.getRawFragment() != null ||
            uri.getHost() == null || !uri.getHost().matches("[a-zA-Z0-9.-]+[.][a-zA-Z]{2,}") ||
            uri.getPort() != -1 || uri.getPath().length() < 2)
            throw new IllegalArgumentException("Invalid CIMD client_id");

        // Validar las direcciones que usará el socket, sin segunda resolución DNS.
        var connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(new SystemDefaultDnsResolver() {
                    @Override public InetAddress[] resolve(String host) throws UnknownHostException {
                        InetAddress[] addresses = super.resolve(host);
                        for (var address : addresses) {
                            if (!isPublic(address)) throw new UnknownHostException("Non-public address");
                        }
                        return addresses;
                    }
                })
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.ofSeconds(3)).setSocketTimeout(Timeout.ofSeconds(4)).build())
                .build();
        try (var client = HttpClients.custom().setConnectionManager(connections)
                .disableRedirectHandling().disableAutomaticRetries().disableContentCompression()
                .disableCookieManagement().build()) {
            var get = new HttpGet(uri);
            get.setHeader("Accept", "application/json");
            // Cortar también una respuesta que entregue bytes lentamente o sin Content-Length.
            var deadline = new java.util.concurrent.FutureTask<Boolean>(get::cancel);
            java.util.concurrent.CompletableFuture.delayedExecutor(8, java.util.concurrent.TimeUnit.SECONDS)
                    .execute(deadline);
            try (var response = client.executeOpen(null, get, null)) {
                var body = response.getEntity();
                if (response.getCode() != 200 || body == null || body.getContentLength() > LIMIT ||
                    body.getContentType() == null ||
                    !"application/json".equalsIgnoreCase(body.getContentType().split(";")[0].trim()))
                {
                    get.cancel();
                    throw new IOException("Invalid CIMD response");
                }
                byte[] data = body.getContent().readNBytes(LIMIT + 1);
                if (data.length > LIMIT) get.cancel();
                validate(clientId, redirectUri, data);
            } finally {
                deadline.cancel(false);
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not validate CIMD document");
        }
    }

    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress() ||
            address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        int a = bytes[0] & 255, b = bytes[1] & 255, c = bytes[2] & 255;
        if (bytes.length == 16) {
            // Solo unicast global, salvo mecanismos de transición, uso especial y documentación.
            return (a & 224) == 32 && !(a == 32 && (b == 2 || b == 1 &&
                    (c < 2 || c == 13 && (bytes[3] & 255) == 184))) && !(a == 63 && b == 255);
        }
        return a > 0 && a < 224 && !(a == 100 && b >= 64 && b < 128) &&
               !(a == 192 && (b == 0 || b == 88 && c == 99)) &&
               !(a == 198 && (b == 18 || b == 19 || b == 51 && c == 100)) &&
               !(a == 203 && b == 0 && c == 113);
    }

    static void validate(String clientId, String redirectUri, byte[] bytes) throws IOException {
        if (bytes.length > LIMIT) throw new IOException("Oversized CIMD");
        var doc = JSON.readTree(bytes);
        if (doc == null || !clientId.equals(doc.path("client_id").textValue()) ||
                !contains(doc.path("redirect_uris"), redirectUri) ||
                doc.has("grant_types") && !contains(doc.path("grant_types"), "authorization_code") ||
                doc.has("response_types") && !contains(doc.path("response_types"), "code") ||
                !(doc.has("token_endpoint_auth_methods_supported")
                        ? contains(doc.get("token_endpoint_auth_methods_supported"), "none")
                        : "none".equals(doc.path("token_endpoint_auth_method").textValue())))
            throw new IOException("CIMD metadata mismatch");
    }

    private static boolean contains(JsonNode values, String expected) {
        if (values.isArray()) for (var value : values) if (expected.equals(value.textValue())) return true;
        return false;
    }
}
