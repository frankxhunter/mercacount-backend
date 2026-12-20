package com.mercacount.oauth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class CimdTest {
    private static final String CLIENT = "https://chatgpt.com/oauth/client.json";
    private static final String REDIRECT = "https://chatgpt.com/connector_platform_oauth_redirect";

    @Test void validatesIdentityCallbackAndPublicMethod() throws Exception {
        String json = """
                {"client_id":"%s","redirect_uris":["%s"],"token_endpoint_auth_method":"private_key_jwt",
                 "token_endpoint_auth_methods_supported":["none","private_key_jwt"]}
                """.formatted(CLIENT, REDIRECT);
        byte[] data = json.getBytes(StandardCharsets.UTF_8);
        Cimd.validate(CLIENT, REDIRECT, data);
        assertThrows(IOException.class, () -> Cimd.validate(CLIENT + "/", REDIRECT, data));
        assertThrows(IOException.class, () -> Cimd.validate(CLIENT, REDIRECT + "/", data));
        assertThrows(IOException.class, () -> Cimd.validate(CLIENT, REDIRECT, json.replace("none", "basic").getBytes()));
        assertThrows(IOException.class, () -> Cimd.validate(CLIENT, REDIRECT, new byte[65537]));
    }

    @Test void rejectsLocalAndSpecialAddresses() throws Exception {
        for (String host : new String[]{"127.0.0.1", "10.1.1.1", "169.254.169.254", "100.64.1.1",
                "192.168.10.1", "172.20.1.1", "::1", "fe80::a", "fc00::1", "::ffff:10.0.0.1",
                "64:ff9b::a00:1", "2002:7f00:1::"}) {
            assertFalse(Cimd.isPublic(InetAddress.getByName(host)), host);
        }
        for (String uri : new String[]{"http://example.org/client", "https://127.0.0.1/client",
                "https://user@example.org/client", "https://example.org:8443/path", CLIENT + "#fragment"})
            assertThrows(IllegalArgumentException.class, () -> Cimd.verify(uri, REDIRECT));
    }

    @Test @EnabledIfSystemProperty(named = "mcp.liveMetadata", matches = "true")
    void claudePublicMetadata() {
        Cimd.verify("https://claude.ai/oauth/mcp-oauth-client-metadata", "https://claude.ai/api/mcp/auth_callback");
    }

    @Test @EnabledIfSystemProperty(named = "mcp.liveMetadata", matches = "true")
    void chatGptPublicMetadata() { Cimd.verify(CLIENT, REDIRECT); }
}
