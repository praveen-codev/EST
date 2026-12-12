# EST product vision and operating roadmap

EST helps Cognition Applied AI Engineers and forward-deployed engineers capture what happened when
they taught enterprise customers Devin features or worked through customer use cases. The promise is
**useful feedback in under a minute, with almost no typing**. The durable value is that the next
engineer can pick up the work without asking the customer to repeat it. EST is not a CRM, meeting
transcript store, or automatic measure of customer adoption.

## What the history establishes

| Source | Product decision |
| --- | --- |
| [Prototype README](https://github.com/praveen-codev/EST/blob/207b3bc/README.md) and [initial prototype](https://github.com/praveen-codev/EST/commit/207b3bc) | Calendar events become reviewable candidates. The invite and teammates' history supply evidence-backed suggestions. Confirmation, deduplication, keyboard triage, redaction, and per-field provenance were core from the start. The README references `enablement-session-tracker-plan.md`; that file is absent from reachable repository history, so its contents are unknown. |
| [Format policy](https://github.com/praveen-codev/EST/commit/c7e6cd0), [Today-first feedback](https://github.com/praveen-codev/EST/commit/5709107), and [ad-hoc choices](https://github.com/praveen-codev/EST/commit/332463a) | Today displaced inbox-first navigation. The short feedback form captures basics, participants, use cases and outcome. Admin formats distinguish eligible enablement work from noise; uncertain meetings stay reviewable. “Other…” keeps unusual real work recordable without leaving the form. |
| [Phase 0](https://github.com/praveen-codev/EST/pull/1), [Phase 1](https://github.com/praveen-codev/EST/pull/2), [Phase 2](https://github.com/praveen-codev/EST/pull/3), and [Phases 3–4](https://github.com/praveen-codev/EST/pull/4) | `main` gained the Spring API, Flyway, deterministic Java engine, Google sign-in and calendar linking/sync, API-backed web, and integration and hardening checks. The original TypeScript output remains a frozen fixture. These merges establish implementation, not production readiness. |
| [Cloud Run deployment lineage](https://github.com/praveen-codev/EST/pull/7) | The merged runbook converged on one browser origin, with Next proxying API requests. The repository does not establish which revision is deployed. |
| [Initial data plan](https://github.com/praveen-codev/EST/blob/15d5cd4/PLAN.md), [revised data plan](https://github.com/praveen-codev/EST/blob/58aaa2cb851eb603af60eb9dfa6c077330383814/PLAN.md), and [PR #11](https://github.com/praveen-codev/EST/pull/11) | The original plan was measure → reduce reads → cache/aggregate → archive bulky evidence. The revision puts production/sandbox isolation and one-way evidence delivery first. The branch documents provisioned tracks and manual replication and adds job entrypoints. Durable delivery, measurement, bounded reads, caching, aggregates and verified compaction are not implied shipped by the plan. Keep authoritative sessions hot; normal requests must not depend on archive availability. This is a separate branch, not the `main` deployment contract. |

The current [README](../README.md) still includes browser-prototype notes. For current boundaries use
[AGENTS.md](../AGENTS.md), the [OpenAPI contract](../contracts/openapi.yaml), and the implementation.
Today, inbox, feedback, timeline, calendar, linked calendars, and catalog admin are present. Reports
is disabled; HTTP member approval exists without a web workflow. Documents, broader administration,
and an external AI provider were deferred, not promised.

## Dispatch order

Each row is independently dispatchable unless its dependency is named. Use local or isolated
environments for verification. Coordinate with the session that owns Calendar and security work;
do not start overlapping fixes. Routine decisions and safe corrections do not need approval. Flag
only missing access or credentials, or an irreversible production operation.

| Priority | Dispatch | Done when |
| --- | --- | --- |
| P0 | Land and verify the dependency and PostgreSQL release fixes with their owners. | The production build, advisory review, and a real PostgreSQL write-path suite pass. The suite covers sign-in, refresh, sync, confirmation, feedback and audit writes, and fails if no tests run. Review overlap with #11 before choosing a JDBC patch. |
| P0 | Lock down member-owned writes before expanding the pilot. | An explicit member/admin policy preserves approved team history while preventing unauthorized candidate, suggestion, session and evidence access. Same-org and cross-org negative cases pass. |
| P1 | Make promotion repeatable. | Required checks run on PRs. One tested image pair is promoted to staging, then production; authenticated smoke, OAuth and sync are checked with a test tenant, and rollback and database restore are rehearsed. Confirm the supported platform before changing deploy infrastructure. |
| P1 | Remove pilot friction in the current path. | An admin can approve a pending engineer; an engineer can recover from an edit conflict or partial batch result without losing confirmed work. Pilot feedback establishes a baseline for completion time, corrections, and missing feedback. |
| P1 | Verify the API contract beyond path names. | Document the refresh CSRF response, calendar callback errors, and write preconditions in OpenAPI. Check methods, headers, status codes and payloads; reject invalid or wrongly scoped feedback references predictably. |
| P1 | Give calendar and session security risks explicit follow-up with their owners. | Review bounded rate limits, refresh concurrency and revocation, overlapping sync triggers, cancellation handling, and raw evidence retention. Add regression cases and a sync failure/lag alert; do not duplicate the active owners' work. |
| P1 | Pilot next-session context and handoff, in that order. | A teammate can find a customer's last confirmed work and open next step from existing session history; only add shared ownership or reminder state when the pilot shows where history falls short. |
| P2 | Add structured learning and small reporting slices after capture is reliable. | Confirmed Devin feature coverage, use-case progress, and blockers have distinct definitions. Reports explain windows, denominators, and unknowns; rollups reconcile with authorized source sessions. |
| P2 | Measure read, sync and data costs before introducing caching or archive dependencies. | Baseline `/snapshot` size, latency, read volume, sync lag, and eligible evidence bytes. Bound reads first. If the Neon path ships, validate track isolation and restore before considering compaction. |

## Field scenarios to test

These are forecasts, not commitments. Start with an existing screen and a synthetic customer example.

| Field situation | Smallest opportunity | What to measure or protect |
| --- | --- | --- |
| Three calls in a row, followed by travel | Make Today reopen the exact session with invite-backed fields prefilled and make missing required feedback obvious. | Time from opening to confirmed feedback; false prefills and completion rate. Do not add a mandatory wrap-up narrative. |
| Several recurring calls across teams at one customer | On session open, surface that team's last confirmed outcome and unresolved next step from timeline history. | Time to find prior work; keep separate teams and distinct sessions visible. A recurring invite is not proof a session happened. |
| A walkthrough covered enterprise features but the use case stalled | Pilot optional, separate fields for feature taught and use-case outcome/blocker, with “not recorded” states. | Can the next engineer tell whether the blocker is access, a technical issue, or an untested assumption? Do not infer completion from an invite or another team's outcome. |
| A different engineer takes over next week | Show last decision, next action, and confirmed owner in a small handoff summary linked to the source session. | Can a teammate resume without asking the customer again? Do not expose private evidence or treat attendees as action owners. |
| A team is preparing for rollout | Summarize readiness evidence and unresolved prerequisites from confirmed records, with freshness and provenance. | Can an engineer tell why a signal exists and what's unknown? Never equate a demo, attendance, or PR with enterprise adoption. |
| Leadership asks which enablement investments are working | Start with internal counts of confirmed outcomes, blockers, and follow-up by window and approved scope. | Can an authorized reader reconcile a count with source sessions? Keep sensitive notes and raw calendar evidence out of rollups and exports. |

Use the [opportunity evaluation skill](../.agents/skills/est-product-opportunity-eval/SKILL.md) to
turn a scenario into a trial and the [prefill iteration skill](../.agents/skills/est-ai-extraction-iteration/SKILL.md)
when the trial changes what EST proposes.
