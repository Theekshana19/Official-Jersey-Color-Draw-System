package com.rcc.jerseydraw.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;

/**
 * Drives the real HTTP surface in tests.
 *
 * Everything goes through MockMvc rather than calling services directly, because the properties being
 * checked — redaction, authorisation, what a projector can actually retrieve — are properties of the
 * responses, not of the service layer. A service-level test would happily pass while a DTO leaked a
 * colour.
 */
public class ApiClient {

    private static final String ADMIN_USER = "admin";
    private static final String ADMIN_PASSWORD = "test-admin-password";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    public record Response(int status, String body) {

        public JsonNode json(ObjectMapper mapper) {
            try {
                return mapper.readTree(body);
            } catch (Exception e) {
                throw new IllegalStateException("Response was not JSON: " + body, e);
            }
        }
    }

    // --- admin ---

    public JsonNode adminOverview(String drawCode) {
        return okJson(get("/api/admin/draws/{code}", drawCode));
    }

    public JsonNode validation(String drawCode) {
        return okJson(get("/api/admin/draws/{code}/validation", drawCode));
    }

    public Response lock(String drawCode) {
        return exchange(post("/api/admin/draws/{code}/lock", drawCode), true);
    }

    public Response openCeremony(String drawCode) {
        return exchange(post("/api/admin/draws/{code}/open-ceremony", drawCode), true);
    }

    public Response completeDraw(String drawCode) {
        return exchange(post("/api/admin/draws/{code}/complete", drawCode), true);
    }

    public Response cancelDraw(String drawCode, String reason) {
        return exchange(post("/api/admin/draws/{code}/cancel", drawCode)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"" + reason + "\"}"), true);
    }

    public Response setAttendance(String drawCode, Long batchId, String status) {
        return exchange(put("/api/admin/draws/{code}/participants/{batchId}/attendance", drawCode, batchId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"attendanceStatus\":\"" + status + "\"}"), true);
    }

    public Response setEligibility(String drawCode, Long batchId, String status) {
        return exchange(put("/api/admin/draws/{code}/participants/{batchId}/eligibility", drawCode, batchId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"eligibilityStatus\":\"" + status + "\"}"), true);
    }

    public Response revealOnBehalf(String drawCode, Long batchId) {
        return exchange(post("/api/admin/draws/{code}/participants/{batchId}/reveal", drawCode, batchId), true);
    }

    public String issueToken(String drawCode, Long batchId) {
        JsonNode response = okJson(
                post("/api/admin/draws/{code}/participants/{batchId}/issue-token", drawCode, batchId));
        return response.get("token").asText();
    }

    public Response createBatch(int batchYear) {
        return exchange(post("/api/admin/batches")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"batchYear\":" + batchYear + ",\"displayName\":\"" + batchYear + " A/L\"}"), true);
    }

    public JsonNode listColours() {
        return okJson(get("/api/admin/colours"));
    }

    public Response updateColour(Long colourId, String name) {
        return exchange(put("/api/admin/colours/{id}", colourId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"slotNumber":1,"name":"%s","primaryHex":"#112233","secondaryHex":"#223344",
                         "accentHex":"#FFFFFF","active":true,"displayOrder":1}
                        """.formatted(name)), true);
    }

    public JsonNode audit(String drawCode) {
        return okJson(get("/api/admin/draws/{code}/audit", drawCode));
    }

    // --- team (token authorised, no admin credential) ---

    public Response teamState(String token) {
        return exchange(get("/api/team/{token}/state", token), false);
    }

    public Response teamReady(String token) {
        return exchange(post("/api/team/{token}/ready", token), false);
    }

    public Response teamReveal(String token) {
        return exchange(post("/api/team/{token}/reveal", token), false);
    }

    public Response teamCompleteReveal(String token) {
        return exchange(post("/api/team/{token}/reveal/complete", token), false);
    }

    // --- public ---

    public Response publicLive(String drawCode) {
        return exchange(get("/api/public/draws/{code}/live", drawCode), false);
    }

    public Response publicVerification(String drawCode) {
        return exchange(get("/api/public/draws/{code}/verification", drawCode), false);
    }

    // --- plumbing ---

    public JsonNode json(Response response) {
        return response.json(objectMapper);
    }

    private JsonNode okJson(MockHttpServletRequestBuilder request) {
        Response response = exchange(request, true);
        if (response.status() != 200) {
            throw new IllegalStateException("Expected 200 but got " + response.status()
                    + ": " + response.body());
        }
        return response.json(objectMapper);
    }

    // --- generic, for routes that do not deserve a named helper ---

    /** GET any admin path as JSON, for read models without a named helper. */
    public JsonNode getAdminJson(String path) {
        return okJson(get(path));
    }

    /** PUT any admin path with a JSON body. */
    public Response putAdmin(String path, String body) {
        return exchange(put(path).contentType(MediaType.APPLICATION_JSON).content(body), true);
    }

    /** POST any admin path with a JSON body. */
    public Response postAdmin(String path, String body) {
        return exchange(post(path).contentType(MediaType.APPLICATION_JSON).content(body), true);
    }

    /** COMMITTEE_TEST_ONLY-friendly: POST any path as the administrator. */
    public Response postAdmin(String path) {
        return exchange(post(path), true);
    }

    /** POST with no credential, for proving a route is actually guarded. */
    public Response postUnauthenticated(String path) {
        return exchange(post(path), false);
    }

    private Response exchange(MockHttpServletRequestBuilder request, boolean asAdmin) {
        try {
            if (asAdmin) {
                request = request.with(httpBasic(ADMIN_USER, ADMIN_PASSWORD));
            }
            MvcResult result = mockMvc.perform(request).andReturn();
            return new Response(result.getResponse().getStatus(),
                    result.getResponse().getContentAsString());
        } catch (Exception e) {
            throw new IllegalStateException("Request failed", e);
        }
    }
}
