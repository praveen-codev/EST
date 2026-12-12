package com.cognition.est.calendar;

import com.cognition.est.domain.model.CalendarEvent;
import com.cognition.est.domain.model.Identity;
import com.cognition.est.domain.model.Ids;
import com.cognition.est.domain.model.Member;
import com.cognition.est.domain.model.SyncRun;
import com.cognition.est.domain.repo.CandidateRepository;
import com.cognition.est.domain.repo.EventRepository;
import com.cognition.est.domain.repo.IdentityRepository;
import com.cognition.est.domain.repo.MemberRepository;
import com.cognition.est.domain.repo.SyncRunRepository;
import com.cognition.est.domain.service.SessionOps;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Calendar sync (port of runSync in web/lib/domain/ops.ts). For each linked identity: fetch the
 * next page from the provider, upsert evidence by provider id, dedupe against the member's other
 * events, analyse new events into candidates + proposals, re-analyse changed ones (manual fields
 * protected), and record a sync run. Nothing is ever auto-confirmed.
 */
@Service
public class SyncService {
    private static final Logger log = LoggerFactory.getLogger(SyncService.class);

    private final Map<String, CalendarProvider> providers;
    private final IdentityRepository identities;
    private final MemberRepository members;
    private final EventRepository events;
    private final CandidateRepository candidates;
    private final SyncRunRepository runs;
    private final SessionOps ops;
    private final TransactionTemplate tx;

    public SyncService(
            List<CalendarProvider> providerList,
            IdentityRepository identities,
            MemberRepository members,
            EventRepository events,
            CandidateRepository candidates,
            SyncRunRepository runs,
            SessionOps ops,
            PlatformTransactionManager transactions) {
        this.providers =
                providerList.stream()
                        .collect(
                                java.util.stream.Collectors.toMap(
                                        CalendarProvider::name, Function.identity()));
        this.identities = identities;
        this.members = members;
        this.events = events;
        this.candidates = candidates;
        this.runs = runs;
        this.ops = ops;
        this.tx = new TransactionTemplate(transactions);
    }

    public boolean hasProvider(String name) {
        return providers.containsKey(name);
    }

    private final java.util.concurrent.ConcurrentHashMap<String, Object> memberLocks =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Sync every active identity of a member; returns one run per identity. Serialised per member
     * so two clicks never race on the same events.
     */
    public List<SyncRun> syncMember(String orgId, String memberId, String kind, Instant now) {
        synchronized (memberLocks.computeIfAbsent(memberId, k -> new Object())) {
            List<SyncRun> out = new ArrayList<>();
            for (Identity idn : identities.findByMember(orgId, memberId)) {
                if (!"ACTIVE".equals(idn.status())) continue;
                syncIdentity(orgId, idn, kind, now).ifPresent(out::add);
            }
            return out;
        }
    }

    /**
     * Sync one identity in its own transaction while holding its {@code member_identities} row
     * lock, so the API and the headless {@link CalendarSyncJob} never sync the same calendar at the
     * same time, even from different processes. Empty when another sync holds the lock or the
     * identity is no longer active.
     */
    public Optional<SyncRun> syncIdentity(String orgId, Identity idn, String kind, Instant now) {
        return Objects.requireNonNull(
                tx.execute(
                        status -> {
                            if (!identities.lockForSync(idn.id())) return Optional.empty();
                            return identities
                                    .findById(orgId, idn.memberId(), idn.id())
                                    .filter(current -> "ACTIVE".equals(current.status()))
                                    .flatMap(
                                            current ->
                                                    members.findById(current.memberId())
                                                            .filter(
                                                                    owner ->
                                                                            "ACTIVE"
                                                                                    .equals(
                                                                                            owner
                                                                                                    .status()))
                                                            .map(
                                                                    owner ->
                                                                            syncLocked(
                                                                                    orgId, current,
                                                                                    owner, kind,
                                                                                    now)));
                        }));
    }

    private SyncRun syncLocked(String orgId, Identity idn, Member owner, String kind, Instant now) {
        CalendarProvider provider = providers.get(idn.provider());
        String runId = Ids.fresh("run");
        String runKind = idn.lastSyncAt() == null ? "initial" : kind;
        SyncRun running =
                new SyncRun(runId, idn.id(), runKind, now, null, "running", 0, 0, 0, 0, 0, null);
        runs.insert(orgId, running);
        if (provider == null) {
            SyncRun failed =
                    finish(
                            running,
                            now,
                            "failed",
                            0,
                            0,
                            0,
                            0,
                            0,
                            "No provider registered for " + idn.provider());
            identities.recordError(idn.id(), failed.error(), false, now);
            return failed;
        }
        try {
            if ("google".equals(idn.provider())
                    && !GoogleOAuthClientImpl.hasLeastPrivilegeCalendarGrant(idn.scopes()))
                throw new CalendarProvider.CalendarAccessException(
                        "Re-link Google Calendar to grant the current read-only event permission.",
                        true,
                        null);
            CalendarProvider.Page page =
                    provider.fetch(
                            new CalendarProvider.IdentityRef(
                                    idn.id(),
                                    idn.memberId(),
                                    idn.email(),
                                    idn.provider(),
                                    idn.syncToken()),
                            owner,
                            now);
            Counters c = ingest(orgId, idn, owner, page.events(), runId, now);
            if (page.completeWindow() != null)
                c.updated += reconcileWindow(orgId, idn.id(), page, runId, now);
            identities.recordSync(idn.id(), page.nextSyncToken(), now);
            return finish(
                    running,
                    now,
                    "ok",
                    page.events().size(),
                    c.added,
                    c.updated,
                    c.unchanged,
                    c.candidates,
                    null);
        } catch (CalendarProvider.CalendarAccessException e) {
            log.warn(
                    "sync failed for identity {} ({}): {}",
                    idn.id(),
                    idn.provider(),
                    e.getMessage());
            identities.recordError(idn.id(), e.getMessage(), e.needsReauth, now);
            return finish(running, now, "failed", 0, 0, 0, 0, 0, e.getMessage());
        }
    }

    private int reconcileWindow(
            String orgId,
            String identityId,
            CalendarProvider.Page page,
            String runId,
            Instant now) {
        Set<String> seen = new HashSet<>();
        page.events().forEach(event -> seen.add(event.providerEventId()));
        var window = page.completeWindow();
        int updated = 0;
        for (var old :
                events.findActiveInWindow(orgId, identityId, window.from(), window.until())) {
            if (seen.contains(old.providerEventId())) continue;
            events.markCancelled(orgId, old.id(), runId, now);
            candidates
                    .findByEvent(old.id())
                    .ifPresent(
                            candidate ->
                                    ops.reanalyzeCandidate(
                                            orgId,
                                            candidate,
                                            events.findById(old.id()).orElseThrow(),
                                            now));
            updated++;
        }
        return updated;
    }

    private static final class Counters {
        int added, updated, unchanged, candidates;
    }

    private Counters ingest(
            String orgId,
            Identity idn,
            Member owner,
            List<ProviderEvent> incoming,
            String runId,
            Instant now) {
        Counters c = new Counters();
        for (ProviderEvent p : incoming) {
            CalendarEvent next = EventFingerprint.toCalendarEvent(p, idn.id(), owner.id());
            var existing = events.findById(next.id());
            if (existing.isPresent()) {
                if (Objects.equals(existing.get().etag(), next.etag())
                        && Objects.equals(existing.get().status(), next.status())) {
                    c.unchanged++;
                    continue;
                }
                c.updated++;
                events.upsert(orgId, next, p.raw(), runId, now);
                candidates
                        .findByEvent(next.id())
                        .ifPresent(cand -> ops.reanalyzeCandidate(orgId, cand, next, now));
                continue;
            }
            c.added++;
            events.upsert(orgId, next, p.raw(), runId, now);
            ops.createCandidate(
                    orgId,
                    next,
                    EventFingerprint.candidateIdFor(owner.id(), next.providerEventId()),
                    now);
            c.candidates++;
        }
        return c;
    }

    private SyncRun finish(
            SyncRun r,
            Instant now,
            String status,
            int seen,
            int added,
            int updated,
            int unchanged,
            int created,
            String error) {
        SyncRun done =
                new SyncRun(
                        r.id(),
                        r.identityId(),
                        r.kind(),
                        r.startedAt(),
                        now,
                        status,
                        seen,
                        added,
                        updated,
                        unchanged,
                        created,
                        error);
        runs.finish(done);
        return done;
    }
}
