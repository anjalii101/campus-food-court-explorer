package com.campusfoodcourt.campus_foodcourt.support;

import com.campusfoodcourt.campus_foodcourt.entity.AccountStatus;
import com.campusfoodcourt.campus_foodcourt.service.AccountStatusService;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP helpers for vendor onboarding and outlet management. Accounts are created through the real registration API;
 * an administrator is an ordinary registered user promoted with SQL on the embedded test database, exactly like the
 * documented bootstrap procedure (docs/admin-bootstrap.md).
 */
public abstract class AbstractVendorApiTest extends AbstractAuthApiTest {

    @Autowired
    protected AccountStatusService accountStatusService;

    /** A registered user: database id, email and a valid access token. */
    protected record Account(long id, String email, String token) {
    }

    /** An approved vendor and the outlet created by the approval. */
    protected record Vendor(Account account, UUID outletId, UUID applicationId) {
        public String token() {
            return account.token();
        }

        public long id() {
            return account.id();
        }
    }

    protected Account newStudent() throws Exception {
        Session session = newSession();
        long id = jdbc.queryForObject("select id from users where email = ?", Long.class, session.email());
        return new Account(id, session.email(), session.accessToken());
    }

    /** Roles are loaded from the database on every request, so the existing token is an admin token from now on. */
    protected Account newAdmin() throws Exception {
        Account account = newStudent();
        jdbc.update("update users set role = 'ROLE_ADMIN' where id = ?", account.id());
        return account;
    }

    protected Vendor newVendor(Account admin) throws Exception {
        return newVendor(admin, uniqueName("Outlet"));
    }

    protected Vendor newVendor(Account admin, String outletName) throws Exception {
        Account student = newStudent();
        JsonNode application = json(submit(student, applicationBody(outletName)).andExpect(status().isCreated())
                .andReturn());
        UUID applicationId = UUID.fromString(application.path("id").asText());
        JsonNode approved = json(approve(admin, applicationId, 0).andExpect(status().isOk()).andReturn());
        return new Vendor(student, UUID.fromString(approved.path("outletId").asText()), applicationId);
    }

    protected static String uniqueName(String prefix) {
        return prefix + " " + UUID.randomUUID().toString().substring(0, 8);
    }

    protected static Map<String, Object> applicationBody(String outletName) {
        Map<String, Object> body = new HashMap<>();
        body.put("proposedName", outletName);
        body.put("proposedDescription", "Dosa and filter coffee");
        body.put("proposedLocation", "Library Lawn");
        body.put("proposedContactPhone", "+91 98765 43210");
        body.put("proposedContactEmail", "counter@outlet.test");
        return body;
    }

    protected static MockHttpServletRequestBuilder bearer(MockHttpServletRequestBuilder request, Account account) {
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + account.token());
    }

    protected MockHttpServletRequestBuilder jsonBody(MockHttpServletRequestBuilder request, Object body)
            throws Exception {
        return request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
    }

    protected ResultActions submit(Account account, Map<String, Object> body) throws Exception {
        return mvc.perform(jsonBody(bearer(post("/api/v1/vendor-applications"), account), body));
    }

    protected ResultActions approve(Account admin, UUID applicationId, long version) throws Exception {
        return mvc.perform(jsonBody(bearer(post("/api/v1/admin/vendor-applications/{id}/approve", applicationId),
                admin), Map.of("version", version)));
    }

    protected ResultActions reject(Account admin, UUID applicationId, long version, String reason) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("version", version);
        body.put("reason", reason);
        return mvc.perform(jsonBody(bearer(post("/api/v1/admin/vendor-applications/{id}/reject", applicationId),
                admin), body));
    }

    protected ResultActions getAs(Account account, String url, Object... vars) throws Exception {
        return mvc.perform(bearer(get(url, vars), account));
    }

    protected ResultActions postAs(Account account, String url, Object body, Object... vars) throws Exception {
        return mvc.perform(jsonBody(bearer(post(url, vars), account), body));
    }

    protected ResultActions putAs(Account account, String url, Object body, Object... vars) throws Exception {
        return mvc.perform(jsonBody(bearer(put(url, vars), account), body));
    }

    protected void setStatus(long userId, AccountStatus status) {
        accountStatusService.changeStatus(userId, status);
    }

    protected String roleOf(long userId) {
        return jdbc.queryForObject("select role from users where id = ?", String.class, userId);
    }

    protected long outletVersion(UUID outletId) {
        return jdbc.queryForObject("select version from outlets where id = ?", Long.class, outletId);
    }

    /** (actor, action, target) of every audit event of the target, oldest first. */
    protected List<Map<String, Object>> auditEvents(UUID targetId) {
        return jdbc.queryForList("select actor_user_id, action, target_type, occurred_at from admin_audit_events"
                + " where target_id = ? order by occurred_at, id", targetId);
    }

    protected JsonNode body(MvcResult result) throws Exception {
        return json(result);
    }
}
