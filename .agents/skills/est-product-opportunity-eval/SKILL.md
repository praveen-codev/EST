---
name: est-product-opportunity-eval
description: Turn EST field-engineering friction or a feature idea into a focused trial without adding unnecessary feedback work or mixing calendar evidence, AI proposals, and confirmed sessions.
---

# Evaluate an EST product opportunity

Use when evaluating a workflow, UX request, reporting idea, or improvement to the feedback loop.
Read the [product roadmap](../../../docs/product-vision-and-roadmap.md) and [repository rules](../../../AGENTS.md).

1. Name the engineer, moment, decision, and current workaround. Walk the current path through Today,
   Inbox, session feedback, or Timeline before proposing another surface. Use a synthetic customer case.
2. Pick the smallest intervention that helps: reuse a confirmed value, surface a previous outcome,
   shorten a decision, or make a missing signal explicit. Put new input behind optional detail unless
   evidence shows it is needed for almost every session. State what is deliberately out of scope.
3. Assign each proposed field to its owner: calendar evidence, reviewable suggestion, or confirmed
   session. Separate what was scheduled, what was taught, what happened with the use case, and what
   is still unknown. A teammate's history can suggest context, not establish a new customer outcome.
4. Specify who can read and change it, including same-org peers, and how empty, uncertain, stale, and
   failed states appear. Keep raw evidence and unconfirmed outcomes out of reporting. If the wire
   shape changes, start with [OpenAPI](../../../contracts/openapi.yaml) and identify the snapshot mapper
   and write/reload path that need to stay aligned.
5. Make the trial measurable: pick a baseline and target for time to record, correction rate, completed
   feedback, time to resume a handoff, or ability to reconcile a report. Define one concrete stop or
   rollback condition; run the trial without requiring access to a real customer's calendar.

Return a dispatchable brief: **User and moment · Current friction · Smallest change · Record and
permissions · Acceptance checks · Success/stop signal · Dependencies or blockers.** Proceed with
routine safe decisions. Flag missing access, credentials, or irreversible production operations.
