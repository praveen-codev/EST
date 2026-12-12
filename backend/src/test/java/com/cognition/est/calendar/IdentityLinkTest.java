package com.cognition.est.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cognition.est.app.crypto.TokenCrypto;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Linking a second ("partner") calendar: PKCE state round trip, encrypted token at rest, first
 * import, unlink keeps evidence.
 */
@SpringBootTest(
        properties =
                "spring.datasource.url=jdbc:h2:mem:est_link;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ActiveProfiles("local")
class IdentityLinkTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired TokenCrypto crypto;
    @Autowired SyncService sync;
    @MockitoSpyBean MockCalendarProvider mockProvider;
    private static final JsonMapper JSON = JsonMapper.shared();

    @Test
    void completeWindowWithdrawsMissingEvidenceButKeepsEvidenceOutsideTheWindow() throws Exception {
        String memberId = "mem_alex";
        Instant now = Instant.now();
        var range = new CalendarProvider.Window(now.minusSeconds(60), now.plusSeconds(600));
        var meeting =
                new ProviderEvent(
                        "rolling-window-meeting",
                        null,
                        "Test meeting",
                        "",
                        null,
                        null,
                        now.plusSeconds(100),
                        now.plusSeconds(200),
                        "UTC",
                        null,
                        List.of(),
                        "original",
                        "confirmed",
                        null);
        var historical =
                new ProviderEvent(
                        "historical-meeting",
                        null,
                        "Historical test meeting",
                        "",
                        null,
                        null,
                        now.minusSeconds(500),
                        now.minusSeconds(300),
                        "UTC",
                        null,
                        List.of(),
                        "original",
                        "confirmed",
                        null);
        doReturn(
                        new CalendarProvider.Page(List.of(meeting, historical), null, null),
                        new CalendarProvider.Page(List.of(), null, range),
                        new CalendarProvider.Page(List.of(meeting), null, range))
                .when(mockProvider)
                .fetch(argThat(identity -> identity.memberId().equals(memberId)), any(), eq(now));

        sync.syncMember("org_cognition", memberId, "manual", now);
        assertThat(evidenceStatus(meeting.providerEventId())).isEqualTo("confirmed");
        sync.syncMember("org_cognition", memberId, "manual", now);
        assertThat(evidenceStatus(meeting.providerEventId())).isEqualTo("cancelled");
        assertThat(evidenceStatus(historical.providerEventId())).isEqualTo("confirmed");
        sync.syncMember("org_cognition", memberId, "manual", now);
        assertThat(evidenceStatus(meeting.providerEventId())).isEqualTo("confirmed");
    }

    private String evidenceStatus(String providerId) {
        return jdbc.sql("select status from calendar_events where provider_event_id = :id")
                .param("id", providerId)
                .query(String.class)
                .single();
    }

    @Test
    void linkPartnerAccount_tokenEncrypted_firstSyncRuns_unlinkRevokesButKeepsEvents()
            throws Exception {
        String body =
                mvc.perform(post("/api/v1/dev/token").param("email", "priya@cognition.ai"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String auth = "Bearer " + JSON.readTree(body).get("accessToken").asString();

        assertThat(
                        JSON.readTree(
                                mvc.perform(
                                                get("/api/v1/calendar/identities")
                                                        .header("Authorization", auth))
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsString()))
                .hasSize(1);

        var start =
                mvc.perform(
                                post("/api/v1/calendar/identities/link/start")
                                        .header("Authorization", auth))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        URI url =
                URI.create(
                        JSON.readTree(start.getContentAsString())
                                .get("authorizationUrl")
                                .asString());
        String state = UriComponentsBuilder.fromUri(url).build().getQueryParams().getFirst("state");
        assertThat(state).isNotBlank();
        Cookie browserState = start.getCookie("est_calendar_link_state");
        assertThat(browserState).isNotNull();
        assertThat(browserState.getValue()).isEqualTo(state);
        assertThat(start.getHeader("Set-Cookie")).contains("HttpOnly", "SameSite=Lax");
        assertThat(jdbc.sql("select count(*) from oauth_link_states").query(Integer.class).single())
                .isEqualTo(1);

        // Forged state is rejected; the real one links a partner account and triggers the first
        // import.
        String redirect =
                mvc.perform(
                                get("/api/v1/calendar/identities/link/callback")
                                        .param("code", "mock:priya.partner@cognition.ai")
                                        .param("state", "forged")
                                        .cookie(browserState))
                        .andExpect(status().isFound())
                        .andReturn()
                        .getResponse()
                        .getHeader("Location");
        assertThat(redirect).contains("error=");
        mvc.perform(
                        get("/api/v1/calendar/identities/link/callback")
                                .param("code", "mock:priya.partner@cognition.ai")
                                .param("state", state))
                .andExpect(status().isFound())
                .andExpect(
                        result ->
                                assertThat(result.getResponse().getHeader("Location"))
                                        .contains("error="));
        redirect =
                mvc.perform(
                                get("/api/v1/calendar/identities/link/callback")
                                        .param("code", "mock:priya.partner@cognition.ai")
                                        .param("state", state)
                                        .cookie(browserState))
                        .andExpect(status().isFound())
                        .andReturn()
                        .getResponse()
                        .getHeader("Location");
        assertThat(redirect).startsWith("http://localhost:3100/settings/calendars?linked=");
        var callbackParams = UriComponentsBuilder.fromUriString(redirect).build().getQueryParams();
        String identityId = callbackParams.getFirst("linked");
        assertThat(callbackParams.getFirst("initialImport")).isEqualTo("0");
        assertThat(jdbc.sql("select count(*) from oauth_link_states").query(Integer.class).single())
                .isZero();
        mvc.perform(
                        get("/api/v1/calendar/identities/link/callback")
                                .param("code", "mock:priya.partner@cognition.ai")
                                .param("state", state)
                                .cookie(browserState))
                .andExpect(status().isFound())
                .andExpect(
                        result ->
                                assertThat(result.getResponse().getHeader("Location"))
                                        .contains("error="));

        JsonNode list =
                JSON.readTree(
                        mvc.perform(
                                        get("/api/v1/calendar/identities")
                                                .header("Authorization", auth))
                                .andReturn()
                                .getResponse()
                                .getContentAsString());
        assertThat(list).hasSize(2);
        JsonNode partner =
                list.valueStream()
                        .filter(i -> i.get("id").asString().equals(identityId))
                        .findFirst()
                        .orElseThrow();
        assertThat(partner.get("email").asString()).isEqualTo("priya.partner@cognition.ai");
        assertThat(partner.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(partner.has("syncToken")).isFalse();

        // Refresh token is stored encrypted, never in clear.
        String enc =
                jdbc.sql("select refresh_token_enc from member_identities where id = :id")
                        .param("id", identityId)
                        .query(String.class)
                        .single();
        String iv =
                jdbc.sql("select refresh_token_iv from member_identities where id = :id")
                        .param("id", identityId)
                        .query(String.class)
                        .single();
        assertThat(enc).doesNotContain("mock-refresh");
        assertThat(crypto.decrypt(new TokenCrypto.Encrypted(enc, iv)))
                .isEqualTo("mock-refresh-priya.partner@cognition.ai");

        // First sync ran for the new identity (no fixtures for that email → 0 events, status ok).
        JsonNode runs =
                JSON.readTree(
                        mvc.perform(get("/api/v1/calendar/sync-runs").header("Authorization", auth))
                                .andReturn()
                                .getResponse()
                                .getContentAsString());
        assertThat(
                        runs.valueStream()
                                .anyMatch(
                                        r ->
                                                r.get("identityId").asString().equals(identityId)
                                                        && r.get("status").asString().equals("ok")))
                .isTrue();

        // Sync the primary identity so there is evidence, then unlink the partner: disabled, token
        // wiped, events untouched.
        mvc.perform(post("/api/v1/calendar/sync").header("Authorization", auth))
                .andExpect(status().isOk());
        int events = jdbc.sql("select count(*) from calendar_events").query(Integer.class).single();
        assertThat(events).isGreaterThan(0);
        mvc.perform(
                        delete("/api/v1/calendar/identities/" + identityId)
                                .header("Authorization", auth))
                .andExpect(status().isNoContent());
        assertThat(
                        jdbc.sql("select status from member_identities where id = :id")
                                .param("id", identityId)
                                .query(String.class)
                                .single())
                .isEqualTo("DISABLED");
        assertThat(
                        jdbc.sql("select refresh_token_enc from member_identities where id = :id")
                                .param("id", identityId)
                                .query(String.class)
                                .optional())
                .isEmpty();
        assertThat(jdbc.sql("select count(*) from calendar_events").query(Integer.class).single())
                .isEqualTo(events);

        // Someone else cannot unlink my identity.
        String alex =
                "Bearer "
                        + JSON.readTree(
                                        mvc.perform(
                                                        post("/api/v1/dev/token")
                                                                .param(
                                                                        "email",
                                                                        "alex@cognition.ai"))
                                                .andReturn()
                                                .getResponse()
                                                .getContentAsString())
                                .get("accessToken")
                                .asString();
        mvc.perform(
                        delete("/api/v1/calendar/identities/idn_mem_priya")
                                .header("Authorization", alex))
                .andExpect(status().isNotFound());
    }
}
