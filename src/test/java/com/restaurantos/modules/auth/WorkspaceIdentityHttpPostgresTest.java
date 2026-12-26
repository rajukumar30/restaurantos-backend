package com.restaurantos.modules.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "restaurantos.security.jwt-secret=synthetic-orvilo-http-ci-key-for-isolated-tests",
    "restaurantos.identity.enabled=true",
    "restaurantos.tenant-base-domain=orvilo.byraju.in",
    "restaurantos.bootstrap.admin-email=",
    "restaurantos.bootstrap.admin-password=",
    "restaurantos.billing.invoice-cron=-",
    "restaurantos.billing.reminder-cron=-",
    "restaurantos.billing.email-enabled=false"
})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "ORVILO_TEST_DATABASE", matches = "jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/isolated")
class WorkspaceIdentityHttpPostgresTest {
    private static final String ID = "https://id.orvilo.byraju.in";
    private static final String AUTH = "/api/v1/auth/workspace/";
    private static final String VERIFIER = "w".repeat(43);
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired PasswordEncoder passwords;
    @Autowired JwtService jwt;

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("ORVILO_TEST_DATABASE"));
        registry.add("spring.datasource.username", () -> "orvilo");
        registry.add("spring.datasource.password", () -> "test");
    }

    @Test void oneIdentityTwoWorkspacesAndCentralizedLogoutThroughRealHttpControllers() throws Exception {
        UUID user=UUID.randomUUID(), a=UUID.randomUUID(), b=UUID.randomUUID();
        String email=user+"@example.test", password="synthetic-test-password";
        String source=null, first=null, second=null;
        try {
            jdbc.update("INSERT INTO app_users(id,name,email,password_hash) VALUES(?,'Identity fixture',?,?)",
                user,email,passwords.encode(password));
            fixture(user,a); fixture(user,b);
            var login=Map.of("email",email,"password",password);
            postJson("login",origin(a),null,login).andExpect(status().isForbidden());
            source=value(postJson("login",ID,null,login).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.memberships.length()").value(2)), "accessToken");
            assertTrue(JwtService.identityOnly(jwt.parse(source)));
            branches(a,source).andExpect(status().isForbidden());
            String codeA=issue(source,a);
            String codeB=issue(source,b);
            postJson("exchange",origin(b),null,exchange(a,codeA,VERIFIER)).andExpect(status().isUnauthorized());
            postJson("exchange",origin(a),null,exchange(a,codeA,"z".repeat(43))).andExpect(status().isUnauthorized());
            first=value(postJson("exchange",origin(a),null,exchange(a,codeA,VERIFIER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.memberships.length()").value(1)), "accessToken");
            second=value(postJson("exchange",origin(b),null,exchange(b,codeB,VERIFIER))
                .andExpect(status().isOk()), "accessToken");
            postJson("exchange",origin(a),null,exchange(a,codeA,VERIFIER)).andExpect(status().isUnauthorized());
            branches(a,first).andExpect(status().isOk());
            branches(b,second).andExpect(status().isOk());
            branches(b,first).andExpect(status().isForbidden());
            branches(a,second).andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/auth/logout").header("Authorization","Bearer "+first))
                .andExpect(status().isNoContent());
            branches(a,first).andExpect(status().isUnauthorized());
            branches(b,second).andExpect(status().isUnauthorized());
            postJson("issue",ID,source,issueBody(a)).andExpect(status().isUnauthorized());
        } finally {
            for(String token:new String[]{source,first,second}) if(token!=null)
                jdbc.update("DELETE FROM revoked_workspace_sessions WHERE session_id=?",JwtService.session(jwt.parse(token)).id());
            jdbc.update("DELETE FROM workspace_transfer_codes WHERE user_id=?",user);
            jdbc.update("DELETE FROM user_roles WHERE tenant_id IN (?,?)",a,b);
            jdbc.update("DELETE FROM role_permissions WHERE role_id IN (SELECT id FROM roles WHERE tenant_id IN (?,?))",a,b);
            jdbc.update("DELETE FROM roles WHERE tenant_id IN (?,?)",a,b);
            jdbc.update("DELETE FROM tenant_users WHERE user_id=?",user);
            jdbc.update("DELETE FROM app_users WHERE id=?",user);
            jdbc.update("DELETE FROM tenants WHERE id IN (?,?)",a,b);
        }
    }

    private void fixture(UUID user,UUID tenant) {
        UUID membership=UUID.randomUUID(),role=UUID.randomUUID();
        jdbc.update("INSERT INTO tenants(id,name,slug,subdomain) VALUES(?,'Identity fixture',?,?)",tenant,label(tenant),label(tenant));
        jdbc.update("INSERT INTO tenant_users(id,tenant_id,user_id) VALUES(?,?,?)",membership,tenant,user);
        jdbc.update("INSERT INTO roles(id,tenant_id,role_key,display_name) VALUES(?,?,'OWNER','Owner')",role,tenant);
        jdbc.update("INSERT INTO permissions(permission_key) VALUES('branch:read') ON CONFLICT(permission_key) DO NOTHING");
        jdbc.update("INSERT INTO role_permissions(role_id,permission_id) SELECT ?,id FROM permissions WHERE permission_key='branch:read'",role);
        jdbc.update("INSERT INTO user_roles(tenant_id,tenant_user_id,role_id) VALUES(?,?,?)",tenant,membership,role);
    }

    private String label(UUID tenant){return "test-"+tenant;}
    private String origin(UUID tenant){return "https://"+label(tenant)+".orvilo.byraju.in";}
    private Map<String,Object> issueBody(UUID tenant){return Map.of("tenantId",tenant,"label",label(tenant),"challenge",WorkspaceTransferService.challenge(VERIFIER));}
    private String issue(String token,UUID tenant)throws Exception{
        return value(postJson("issue",ID,token,issueBody(tenant)).andExpect(status().isOk()),"code");
    }
    private Map<String,Object> exchange(UUID tenant,String code,String verifier){return Map.of("tenantId",tenant,"label",label(tenant),"code",code,"verifier",verifier);}
    private ResultActions postJson(String path,String origin,String token,Object body)throws Exception{
        var request=post(AUTH+path).header("Origin",origin).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        if(token!=null)request.header("Authorization","Bearer "+token);
        return mvc.perform(request);
    }
    private ResultActions branches(UUID tenant,String token)throws Exception{
        return mvc.perform(get("/api/v1/tenants/"+tenant+"/branches").header("Authorization","Bearer "+token));
    }
    private String value(ResultActions response,String field)throws Exception{
        return json.readTree(response.andReturn().getResponse().getContentAsString()).path("data").path(field).asText();
    }
}
