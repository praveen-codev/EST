package com.cognition.est.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cognition.est.auth.TokenService;
import com.cognition.est.domain.model.Member;
import com.cognition.est.domain.repo.MemberRepository;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
        properties =
                "spring.datasource.url=jdbc:h2:mem:est_member_boundaries;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Transactional
class MemberDataBoundaryTest {
    private static final String API = "/api/v1";
    private static final String OTHER_ORG = "org_boundary_test";
    private static final JsonMapper JSON = JsonMapper.shared();

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired MemberRepository members;
    @Autowired TokenService tokens;

    @Test
    void inboxAndCalendarArePrivateButConfirmedSessionsAreSharedWithinTheOrg() throws Exception {
        Member alex = members.findById("mem_alex").orElseThrow();
        Member priya = members.findById("mem_priya").orElseThrow();
        String owner = token(alex);
        String teammate = token(priya);
        String outsider = token(otherOrgMember("mem_outside"));
        // Keep the subject fixed to verify the org constraint independently of the member
        // constraint.
        String wrongOrg =
                token(
                        new Member(
                                alex.id(),
                                OTHER_ORG,
                                alex.email(),
                                alex.name(),
                                alex.title(),
                                alex.role(),
                                alex.status(),
                                alex.hue(),
                                alex.timeZone()));

        assertThat(call(post(API + "/calendar/sync"), owner, 200)).isNotEmpty();
        JsonNode inbox = call(get(API + "/inbox"), owner, 200);
        JsonNode review =
                inbox.get("review")
                        .valueStream()
                        .filter(card -> !card.get("suggestions").isEmpty())
                        .findFirst()
                        .orElseThrow();
        String open = review.get("candidate").get("id").asString();
        String suggestion = review.get("suggestions").get(0).get("id").asString();
        String dismissed = inbox.get("unlikely").get(0).get("candidate").get("id").asString();
        JsonNode duplicate = inbox.get("duplicates").get(0).get("candidate");
        String duplicateId = duplicate.get("id").asString();
        String original = duplicate.get("duplicateOfCandidateId").asString();
        String identity =
                call(get(API + "/calendar/identities"), owner, 200).get(0).get("id").asString();
        call(post(API + "/candidates/{id}/dismiss", dismissed), owner, 204);
        String session =
                call(post(API + "/candidates/{id}/confirm", original), owner, 200)
                        .get("session")
                        .get("id")
                        .asString();
        JsonNode ownerSnapshot = call(get(API + "/snapshot"), owner, 200);
        for (String field :
                List.of("candidates", "suggestions", "events", "syncRuns", "identities"))
            assertThat(ownerSnapshot.get(field)).as(field).isNotEmpty();

        for (String caller : List.of(teammate, outsider, wrongOrg)) {
            call(post(API + "/candidates/{id}/confirm", open), caller, 404);
            call(post(API + "/candidates/{id}/confirm", original), caller, 404);
            call(post(API + "/candidates/{id}/dismiss", open), caller, 404);
            call(post(API + "/candidates/{id}/restore", dismissed), caller, 404);
            call(post(API + "/candidates/{id}/merge", duplicateId), caller, 404);
            call(post(API + "/suggestions/{id}/accept", suggestion), caller, 404);
            call(post(API + "/suggestions/{id}/reject", suggestion), caller, 404);
            call(delete(API + "/calendar/identities/{id}", identity), caller, 404);
            assertThat(
                            call(post(API + "/candidates/confirm-all-likely"), caller, 200)
                                    .get("confirmed")
                                    .asInt())
                    .isZero();
            assertPrivateDataHidden(caller, identity);
        }

        assertThat(ids(call(get(API + "/sessions"), teammate, 200))).contains(session);
        assertThat(
                        call(get(API + "/sessions/{id}", session), teammate, 200)
                                .get("session")
                                .get("id")
                                .asString())
                .isEqualTo(session);
        assertThat(ids(call(get(API + "/snapshot"), teammate, 200).get("sessions")))
                .contains(session);
        for (String caller : List.of(outsider, wrongOrg)) {
            call(get(API + "/sessions/{id}", session), caller, 404);
            assertThat(call(get(API + "/sessions"), caller, 200)).isEmpty();
            assertThat(call(get(API + "/snapshot"), caller, 200).get("sessions")).isEmpty();
        }

        call(post(API + "/suggestions/{id}/accept", suggestion), owner, 412);
        call(post(API + "/suggestions/{id}/reject", suggestion), owner, 412);
        call(post(API + "/candidates/{id}/restore", dismissed), owner, 204);
        assertThat(call(post(API + "/calendar/sync"), wrongOrg, 200)).isEmpty();
        call(post(API + "/calendar/identities/link/start"), wrongOrg, 404);
        assertThat(
                        call(get(API + "/calendar/identities"), owner, 200)
                                .get(0)
                                .get("status")
                                .asString())
                .isEqualTo("ACTIVE");

        jdbc.sql("update candidates set owner_member_id = :owner where id = :id")
                .param("owner", priya.id())
                .param("id", duplicateId)
                .update();
        call(post(API + "/candidates/{id}/merge", duplicateId), teammate, 404);
    }

    @Test
    void calendarLinkInitialSyncAndUnlinkUseTheMembersOrganization() throws Exception {
        Member member = otherOrgMember("mem_external");
        String token = token(member);
        var start =
                mvc.perform(
                                post(API + "/calendar/identities/link/start")
                                        .header("Authorization", "Bearer " + token))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        String authorizationUrl =
                JSON.readTree(start.getContentAsString()).get("authorizationUrl").asString();
        var stateCookie = start.getCookie("est_calendar_link_state");
        assertThat(stateCookie).isNotNull();
        URI callback = URI.create(authorizationUrl);
        String location =
                mvc.perform(
                                get(URI.create(
                                                callback.getRawPath()
                                                        + "?"
                                                        + callback.getRawQuery()))
                                        .cookie(stateCookie))
                        .andExpect(status().isFound())
                        .andReturn()
                        .getResponse()
                        .getRedirectedUrl();
        String identity =
                UriComponentsBuilder.fromUriString(location)
                        .build()
                        .getQueryParams()
                        .getFirst("linked");
        assertThat(identity).isNotBlank();
        assertThat(ids(call(get(API + "/calendar/identities"), token, 200)))
                .containsExactly(identity);
        assertThat(
                        call(get(API + "/calendar/sync-runs"), token, 200)
                                .get(0)
                                .get("identityId")
                                .asString())
                .isEqualTo(identity);

        call(delete(API + "/calendar/identities/{id}", identity), token, 204);
        assertThat(
                        call(get(API + "/calendar/identities"), token, 200)
                                .get(0)
                                .get("status")
                                .asString())
                .isEqualTo("DISABLED");
        assertThat(
                        jdbc.sql(
                                        "select action from audit_events where organization_id = :org and target_id = :id")
                                .param("org", member.orgId())
                                .param("id", identity)
                                .query(String.class)
                                .list())
                .containsExactlyInAnyOrder("identity.linked", "identity.unlinked");
    }

    private void assertPrivateDataHidden(String caller, String privateIdentity) throws Exception {
        assertThat(ids(call(get(API + "/calendar/identities"), caller, 200)))
                .doesNotContain(privateIdentity);
        assertThat(call(get(API + "/calendar/sync-runs"), caller, 200)).isEmpty();
        JsonNode snapshot = call(get(API + "/snapshot"), caller, 200);
        assertThat(ids(snapshot.get("identities"))).doesNotContain(privateIdentity);
        for (String field : List.of("candidates", "suggestions", "events", "syncRuns"))
            assertThat(snapshot.get(field)).as(field).isEmpty();
        JsonNode inbox = call(get(API + "/inbox"), caller, 200);
        for (String bucket : List.of("likely", "review", "duplicates", "unlikely", "dismissed"))
            assertThat(inbox.get(bucket)).as(bucket).isEmpty();
    }

    private Member otherOrgMember(String id) {
        Instant now = Instant.now();
        Member member =
                new Member(
                        id,
                        OTHER_ORG,
                        id + "@example.com",
                        "Outside member",
                        null,
                        "MEMBER",
                        "ACTIVE",
                        220,
                        "UTC");
        jdbc.sql(
                        "insert into organizations (id, name, created_at, updated_at) values (:id, :name, :now, :now)")
                .param("id", OTHER_ORG)
                .param("name", "Outside org")
                .param("now", now)
                .update();
        members.insert(member, null, now);
        return member;
    }

    private String token(Member member) {
        return tokens.mintAccess(member, Instant.now()).token();
    }

    private JsonNode call(MockHttpServletRequestBuilder request, String token, int expected)
            throws Exception {
        String body =
                mvc.perform(request.header("Authorization", "Bearer " + token))
                        .andExpect(status().is(expected))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        return body.isBlank() ? JSON.nullNode() : JSON.readTree(body);
    }

    private static List<String> ids(JsonNode array) {
        return array.valueStream().map(item -> item.get("id").asString()).toList();
    }
}
