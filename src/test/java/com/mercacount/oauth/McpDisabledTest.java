package com.mercacount.oauth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.web.context.WebApplicationContext;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringJUnitWebConfig(McpOAuthFlowTest.Config.class)
@TestPropertySource(properties = "MCP_OAUTH_ENABLED=false")
class McpDisabledTest {
    @Test void noIssuerOrTokenEndpoints(@Autowired WebApplicationContext context) throws Exception {
        var mvc = webAppContextSetup(context).apply(springSecurity()).build();
        assertFalse(context.containsBean("mcpTokenEndpoints"));
        mvc.perform(get("/.well-known/oauth-authorization-server")).andExpect(status().isNotFound());
        mvc.perform(get("/oauth2/authorize")).andExpect(status().isNotFound());
        for (String endpoint : new String[]{"token", "introspect", "revoke"})
            mvc.perform(post("/oauth2/" + endpoint)).andExpect(status().isNotFound());
    }
}
