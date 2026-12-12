package com.cognition.est.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cognition.est.audit.AuditRepository;
import com.cognition.est.auth.RefreshTokenRepository;
import com.cognition.est.auth.TokenHousekeeping;
import com.cognition.est.calendar.IdentityService;
import com.cognition.est.domain.model.CalendarEvent;
import com.cognition.est.domain.model.Candidate;
import com.cognition.est.domain.model.CatalogItem;
import com.cognition.est.domain.model.Classification;
import com.cognition.est.domain.model.Client;
import com.cognition.est.domain.model.Evidence;
import com.cognition.est.domain.model.Member;
import com.cognition.est.domain.model.Person;
import com.cognition.est.domain.model.Session;
import com.cognition.est.domain.model.Suggestion;
import com.cognition.est.domain.model.SyncRun;
import com.cognition.est.domain.model.Team;
import com.cognition.est.domain.repo.CandidateRepository;
import com.cognition.est.domain.repo.CatalogRepository;
import com.cognition.est.domain.repo.ClientRepository;
import com.cognition.est.domain.repo.EventRepository;
import com.cognition.est.domain.repo.IdentityRepository;
import com.cognition.est.domain.repo.MemberRepository;
import com.cognition.est.domain.repo.PersonRepository;
import com.cognition.est.domain.repo.SessionRepository;
import com.cognition.est.domain.repo.SuggestionRepository;
import com.cognition.est.domain.repo.SyncRunRepository;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("containers")
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "spring.datasource.driver-class-name=org.postgresql.Driver")
@ActiveProfiles("local")
@Transactional
class PostgresWritePathsContainersIT {

    @Container @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    private static final String ORG = "org_cognition";
    private static final String SEEDED_MEMBER = "mem_alex";
    private static final Instant NOW = Instant.parse("2025-01-15T15:00:00Z");
    private static final Instant LATER = NOW.plusSeconds(3600);

    @Autowired JdbcClient jdbc;
    @Autowired MemberRepository members;
    @Autowired RefreshTokenRepository refreshTokens;
    @Autowired TokenHousekeeping housekeeping;
    @Autowired IdentityService identityService;
    @Autowired IdentityRepository identities;
    @Autowired SyncRunRepository syncRuns;
    @Autowired EventRepository events;
    @Autowired CandidateRepository candidates;
    @Autowired SuggestionRepository suggestions;
    @Autowired CatalogRepository catalog;
    @Autowired ClientRepository clients;
    @Autowired PersonRepository people;
    @Autowired SessionRepository sessions;
    @Autowired AuditRepository audit;

    @Test
    void localSeedRunnerWritesDemoDataToPostgres() {
        assertThat(jdbc.sql("show server_version_num").query(Integer.class).single())
                .isBetween(170000, 179999);
        assertThat(count("select count(*) from local_seed_marker")).isEqualTo(1);
        assertThat(members.findById(SEEDED_MEMBER)).isPresent();
        assertThat(clients.findAll(ORG)).isNotEmpty();
        assertThat(people.findAll(ORG)).isNotEmpty();
        assertThat(count("select count(*) from sessions where provenance <> '{}'::jsonb"))
                .isPositive();
    }

    @Test
    void memberRefreshTokensAndHousekeepingWriteTheirLifecycle() {
        String member = "mem_postgres_auth";
        members.insert(
                new Member(
                        member,
                        ORG,
                        "pg-auth@cognition.ai",
                        "Before",
                        null,
                        "MEMBER",
                        "PENDING",
                        220,
                        "UTC"),
                null,
                NOW);
        members.updateRoleStatus(member, "MANAGER", "ACTIVE", NOW);
        members.recordSignIn(member, "pg-sub", "After", LATER);
        assertThat(members.findByGoogleSub("pg-sub"))
                .get()
                .extracting(Member::name, Member::role, Member::status)
                .containsExactly("After", "MANAGER", "ACTIVE");
        assertThat(
                        jdbc.sql("select last_sign_in_at from members where id = :member")
                                .param("member", member)
                                .query((rs, row) -> rs.getTimestamp(1).toInstant())
                                .single())
                .isEqualTo(LATER);

        refreshTokens.create("family_rotated", member, "pg-original", null, NOW, LATER);
        assertThat(refreshTokens.findByHash("pg-original").orElseThrow().expiresAt())
                .isEqualTo(LATER);
        refreshTokens.rotate("family_rotated", "pg-rotated", LATER);
        assertThat(refreshTokens.findByHash("pg-original"))
                .get()
                .extracting(
                        RefreshTokenRepository.Family::currentHash,
                        RefreshTokenRepository.Family::rotationCount)
                .containsExactly("pg-rotated", 1);
        refreshTokens.revoke("family_rotated", true, LATER);
        assertThat(refreshTokens.findByHash("pg-rotated"))
                .get()
                .extracting(
                        RefreshTokenRepository.Family::revokedAt,
                        RefreshTokenRepository.Family::reuseDetectedAt)
                .containsExactly(LATER, LATER);

        refreshTokens.create("family_other", member, "pg-other", null, NOW, LATER);
        assertThat(refreshTokens.revokeAllForMember(member, LATER)).isEqualTo(1);
        assertThat(refreshTokens.revokeAllForMember(member, LATER)).isZero();
        assertThat(refreshTokens.purgeExpired(LATER.plusSeconds(1))).isEqualTo(2);
        assertThat(refreshTokens.findByHash("pg-rotated")).isEmpty();

        Instant expired = Instant.now().minusSeconds(3600);
        refreshTokens.create("family_expired", member, "pg-expired", null, expired, expired);
        identityService.startLink(ORG, member, expired);
        assertThat(count("select count(*) from oauth_link_states")).isEqualTo(1);
        housekeeping.purge();
        assertThat(refreshTokens.findByHash("pg-expired")).isEmpty();
        assertThat(count("select count(*) from oauth_link_states")).isZero();
    }

    @Test
    void calendarLinkAndSyncPersistEvidenceAndDecisions() throws Exception {
        identityService.startLink(ORG, SEEDED_MEMBER, NOW.minusSeconds(601));
        String state = linkState(NOW);
        assertThat(count("select count(*) from oauth_link_states")).isEqualTo(1);
        assertThatThrownBy(() -> identityService.completeLink("mock:pg-calendar", "unknown", NOW))
                .isInstanceOf(IllegalArgumentException.class);
        String identity = identityService.completeLink("mock:pg-calendar", state, NOW).identityId();
        assertThat(count("select count(*) from oauth_link_states")).isZero();
        assertThat(
                        identityService
                                .completeLink("mock:pg-calendar", linkState(NOW), NOW)
                                .identityId())
                .isEqualTo(identity);
        assertThat(identities.refreshToken(identity)).isPresent();

        String run = "run_postgres";
        syncRuns.insert(
                ORG,
                new SyncRun(run, identity, "initial", NOW, null, "running", 0, 0, 0, 0, 0, null));
        assertThat(syncRuns.findRecentForMember(ORG, SEEDED_MEMBER, 1).getFirst().finishedAt())
                .isNull();

        String eventId = "event_postgres";
        CalendarEvent original = event(eventId, identity, "Before");
        events.upsert(ORG, original, "{\"source\":\"google\"}", run, NOW);
        assertThat(rawSource(eventId)).isEqualTo("google");
        CalendarEvent updated = event(eventId, identity, "After");
        events.upsert(ORG, updated, "{\"source\":\"updated\"}", run, LATER);
        assertThat(rawSource(eventId)).isEqualTo("updated");
        events.upsert(ORG, updated, null, run, LATER);
        assertThat(hasNullRaw(eventId)).isTrue();
        assertThat(events.findById(eventId)).contains(updated);
        CalendarEvent withoutRaw = event("event_no_raw", identity, "No payload");
        events.upsert(ORG, withoutRaw, null, run, LATER);
        assertThat(events.findById(withoutRaw.id())).isPresent();
        assertThat(hasNullRaw(withoutRaw.id())).isTrue();

        String candidateId = "candidate_postgres";
        Candidate candidate =
                new Candidate(
                        candidateId,
                        eventId,
                        SEEDED_MEMBER,
                        new Classification(0.8, "likely", List.of("title")),
                        null,
                        "open",
                        null,
                        "redacted",
                        List.of("email"),
                        NOW,
                        NOW);
        candidates.upsert(ORG, candidate);
        assertThat(candidates.findById(ORG, candidateId)).contains(candidate);
        Candidate reanalyzed =
                new Candidate(
                        candidateId,
                        eventId,
                        SEEDED_MEMBER,
                        new Classification(0.5, "review", List.of("description")),
                        null,
                        "open",
                        null,
                        "",
                        List.of(),
                        NOW,
                        LATER);
        candidates.upsert(ORG, reanalyzed);
        assertThat(candidates.findById(ORG, candidateId)).contains(reanalyzed);

        String suggestionId = "suggestion_postgres";
        Suggestion proposed =
                new Suggestion(
                        suggestionId,
                        candidateId,
                        null,
                        "title",
                        "Proposed title",
                        "Title",
                        0.7,
                        List.of(Evidence.of("title", "Before")),
                        "proposed",
                        "test-v1",
                        null,
                        null);
        suggestions.insert(ORG, proposed, NOW);
        assertThat(suggestions.findById(ORG, suggestionId)).contains(proposed);
        Suggestion evidenceChanged =
                new Suggestion(
                        suggestionId,
                        candidateId,
                        null,
                        "title",
                        "Proposed title",
                        "Updated title",
                        0.8,
                        List.of(Evidence.of("title", "After")),
                        "proposed",
                        "test-v1",
                        null,
                        null);
        suggestions.updateEvidence(evidenceChanged);
        suggestions.setStatus(suggestionId, "rejected", SEEDED_MEMBER, LATER);
        assertThat(suggestions.findById(ORG, suggestionId))
                .contains(evidenceChanged.withStatus("rejected", SEEDED_MEMBER, LATER));
        candidates.setStatus(candidateId, "dismissed", null, LATER);
        assertThat(candidates.findById(ORG, candidateId).orElseThrow().status())
                .isEqualTo("dismissed");

        SyncRun finished =
                new SyncRun(run, identity, "initial", NOW, LATER, "ok", 2, 2, 0, 0, 1, null);
        syncRuns.finish(finished);
        assertThat(syncRuns.findRecentForMember(ORG, SEEDED_MEMBER, 1)).containsExactly(finished);
        identities.recordSync(identity, "cursor", LATER);
        assertThat(identities.findById(ORG, SEEDED_MEMBER, identity).orElseThrow().lastSyncAt())
                .isEqualTo(LATER);
        identities.recordError(identity, "Unauthorized", true, LATER);
        assertThat(identities.findById(ORG, SEEDED_MEMBER, identity).orElseThrow().status())
                .isEqualTo("NEEDS_REAUTH");
        identityService.unlink(ORG, SEEDED_MEMBER, identity, LATER);
        assertThat(identities.findById(ORG, SEEDED_MEMBER, identity).orElseThrow().status())
                .isEqualTo("DISABLED");
        assertThat(identities.refreshToken(identity)).isEmpty();
        assertThat(events.findById(eventId)).isPresent();

        assertThatThrownBy(() -> events.upsert(ORG, updated, "not JSON", run, LATER))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause()
                .hasMessageContaining("invalid input syntax for type json");
    }

    @Test
    void sessionDirectoryCatalogAndAuditWritesRoundTrip() {
        Client client =
                new Client(
                        "client_postgres",
                        "Postgres Client",
                        null,
                        List.of("pg-client.example"),
                        220);
        clients.insert(ORG, client, SEEDED_MEMBER, NOW);
        assertThat(clients.findById(ORG, client.id())).contains(client);
        Team team = new Team("team_postgres", client.id(), "Postgres Team", List.of("postgres"));
        clients.insertTeam(ORG, team, NOW);
        assertThat(clients.findTeams(ORG)).contains(team);

        Person person =
                new Person("person_postgres", null, "PG Person", "pg@pg-client.example", null);
        people.insertMissing(ORG, List.of(person), NOW);
        people.attachClient(List.of(person.id()), client.id(), LATER);
        assertThat(people.findAll(ORG))
                .contains(
                        new Person(person.id(), client.id(), person.name(), person.email(), null));

        CatalogItem item =
                new CatalogItem(
                        "tech_postgres",
                        "technology",
                        "PostgreSQL",
                        "",
                        List.of("pg"),
                        null,
                        false,
                        20,
                        0,
                        SEEDED_MEMBER,
                        NOW);
        catalog.insert(ORG, item, NOW);
        assertThat(catalog.findById(ORG, item.id())).contains(item);
        CatalogItem archived =
                new CatalogItem(
                        item.id(),
                        item.kind(),
                        "PostgreSQL 17",
                        "",
                        List.of("postgres"),
                        null,
                        true,
                        20,
                        1,
                        SEEDED_MEMBER,
                        LATER);
        assertThat(catalog.update(ORG, archived, 0, LATER)).isTrue();
        assertThat(catalog.findById(ORG, item.id())).contains(archived);

        Session draft =
                new Session(
                        "session_postgres",
                        "planned",
                        "DB review",
                        client.id(),
                        team.id(),
                        SEEDED_MEMBER,
                        List.of(),
                        List.of(),
                        NOW,
                        LATER,
                        null,
                        null,
                        null,
                        List.of(),
                        null,
                        null,
                        List.of(item.id()),
                        List.of(),
                        "",
                        "",
                        List.of(),
                        Map.of(),
                        SEEDED_MEMBER,
                        NOW,
                        SEEDED_MEMBER,
                        NOW,
                        1);
        sessions.insert(ORG, draft);
        assertThat(sessions.findById(ORG, draft.id())).contains(draft);
        var edit = draft.toBuilder();
        edit.actualStart = NOW;
        edit.actualEnd = LATER;
        edit.updatedAt = LATER;
        edit.provenance = Map.of("actualStart", "manual", "actualEnd", "manual");
        edit.version = 2;
        Session saved = edit.build();
        assertThat(sessions.update(ORG, saved, 1)).isTrue();
        assertThat(sessions.update(ORG, saved, 1)).isFalse();
        assertThat(sessions.findById(ORG, draft.id())).contains(saved);

        audit.record(
                ORG,
                SEEDED_MEMBER,
                "test.wrote_session",
                "session",
                draft.id(),
                Map.of("newVersion", saved.version()));
        assertThat(
                        jdbc.sql(
                                        "select details ->> 'newVersion' from audit_events where target_id = :id")
                                .param("id", draft.id())
                                .query(String.class)
                                .single())
                .isEqualTo("2");
    }

    private int count(String sql) {
        return jdbc.sql(sql).query(Integer.class).single();
    }

    private String linkState(Instant now) {
        return UriComponentsBuilder.fromUri(
                        URI.create(
                                identityService
                                        .startLink(ORG, SEEDED_MEMBER, now)
                                        .authorizationUrl()))
                .build()
                .getQueryParams()
                .getFirst("state");
    }

    private CalendarEvent event(String id, String identity, String title) {
        return new CalendarEvent(
                id,
                identity,
                SEEDED_MEMBER,
                id,
                null,
                title,
                "",
                null,
                null,
                NOW,
                LATER,
                "UTC",
                null,
                List.of(),
                null,
                "hash",
                "confirmed");
    }

    private String rawSource(String id) {
        return jdbc.sql("select raw ->> 'source' from calendar_events where id = :id")
                .param("id", id)
                .query(String.class)
                .single();
    }

    private boolean hasNullRaw(String id) {
        return jdbc.sql("select raw is null from calendar_events where id = :id")
                .param("id", id)
                .query(Boolean.class)
                .single();
    }
}
