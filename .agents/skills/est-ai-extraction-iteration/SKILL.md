---
name: est-ai-extraction-iteration
description: Change EST deterministic classification, extraction, evidence, or prefill rules using synthetic examples, golden fixtures, and manual-provenance checks.
---

# Iterate on EST classification and prefill

Use when EST misses a genuine enablement session, classifies noise, suggests a wrong field, or
shows insufficient evidence for a proposal. Follow the [repository rules](../../../AGENTS.md).
Coordinate with current owners before changing Calendar ingestion or security behavior.

1. Write a synthetic before/after example with the minimum calendar and permitted history needed
   to reproduce it. Include a similar negative example (for instance, a planning meeting that
   mentions the same Devin feature), plus missing or contradictory evidence. Never copy real
   invites, meeting links, customer notes, credentials, or provider payloads into fixtures.
2. Locate the first incorrect step: `ai/SuggestionEngine` hands input to `Redactor`, `Classifier`,
   and `Extractor` in the [Java engine](../../../backend/src/main/java/com/cognition/est/ai).
   Inspect `domain/service/EngineContextFactory` for history and catalog context. Prefer an existing
   catalog keyword or narrowly scoped extraction rule to global threshold changes.
3. Preserve deterministic IDs, evidence and confidence for identical inputs. Catalog format matching
   controls eligibility for Likely; no format match must not silently become Likely. Use the existing
   prefill and chip tiers. Propose context, not completed outcomes or adoption, and do not let
   automatic reanalysis overwrite manually set session fields.
4. Check [golden fixtures](../../../contracts/ai-fixtures) against
   [GoldenFixtureParityTest](../../../backend/src/test/java/com/cognition/est/ai/GoldenFixtureParityTest.java).
   They capture the historical TypeScript baseline; there is no active web extraction engine to
   update. Add focused tests for the new case and its negative examples. If an expected golden value
   must change, review that specific delta and explain it instead of regenerating the entire baseline.
5. For changed decisions or persistence, extend
   [SessionFlowApiTest](../../../backend/src/test/java/com/cognition/est/api/SessionFlowApiTest.java)
   to exercise confirmation and reanalysis after a manual edit. If the proposal's wire format changes,
   update [OpenAPI](../../../contracts/openapi.yaml) first and check the frontend mapping. Run
   `make verify-api`; for user-visible changes also run the applicable web verification and smoke flow.

In the review, show the changed proposals or classifications, the evidence and confidence behind
them, and which manual, unrelated, and uncertain cases stayed unchanged.
