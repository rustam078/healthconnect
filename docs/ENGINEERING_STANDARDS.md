# Engineering & Coding Standards — HealthConnect

Base standards (adapted from a shared prompt) **+ HealthConnect- and AI-specific additions**. These apply to
the whole app and especially the new `ai` module.

---

## Mindset
- Think like a **senior engineer**: understand the *why*, weigh trade-offs, pick the **simplest** solution.
- Consider **scalability, security, performance, maintainability, and edge cases** — but don't over-build (YAGNI).

## Before writing
- **Ask if unclear; never guess.** Plan first for large tasks.
- **Follow the existing structure, patterns and naming. Reuse existing code; never duplicate.**
- If no structure exists, **propose one and confirm**. **Confirm before new files or dependencies.**

## Principles
- **SOLID, DRY, KISS, YAGNI**, separation of concerns, loose coupling.
- Use **design patterns only where they fit** (Strategy, Facade, Repository, Parameter Object — not for show).

## Code quality
- **Reusable, modular, readable** code following language conventions.
- **Handle errors, validate inputs, no hardcoded secrets.** Test core logic.
- **Methods ≤ 25 lines, ≤ 4 parameters** (use a parameter object). One-line comment on *important* methods only.
- **Rule of three:** extract shared logic on the third occurrence, not the first.

## Accuracy
- **Use only real APIs and syntax. Re-check before responding** — especially Spring AI **2.0** (verify against
  2.0 docs, not 1.x memory).
- **Don't break existing features.** Say so when unsure.

## Output / communication
- **Complete, working code; show only changes when editing.**
- **Briefly flag risks or better options.** State assumptions.

---

## HealthConnect project conventions (follow these)
- **Layering:** `Controller → Service → Repository`. Controllers are thin; business logic in services.
- **DTOs in/out — never expose entities.** Reuse an existing response DTO if it fits before making a new one.
- **`ApiResponse<T>`** envelope for REST; errors via `@RestControllerAdvice` (`GlobalExceptionHandler`).
- **Entities** extend `BaseEntity` (`id, created_at, updated_at, is_deleted`).
- **Security is central** — no per-endpoint `@PreAuthorize`. Permission via `RequiredPermissionResolver` +
  `PermissionAuthorizationManager`; **row ownership via `ResourceGuard`** (patient→SELF, doctor→DEPT, admin→ALL).
  A new endpoint: let the convention map it, or add **one line** to the resolver/guard — not an annotation.
- **Config over code** where it belongs: tunables (models, routes, prompts, access, limits) live in the DB /
  `app_setting`, editable via admin UI — not hardcoded.
- **Secrets** live in `app_setting`, **never in git / properties**. API keys never logged.

## Testing & verification
- **Unit tests** (JUnit 5 + Mockito) for resolvers, guards, services, tool logic.
- **Every bug becomes a test** (the eval set for AI behavior).
- **Before claiming done:** `mvn test` green; FE `npm run build` + `npm run lint` clean. Report real output;
  never claim success without running it.

## Git discipline (per CLAUDE.md)
- **Never commit / push / open a PR unless explicitly asked.** Branch + edit freely; leave changes uncommitted.
- **Stage** created/changed files; **never stage** `application*.properties`, `package*.json`, `tsconfig.json`.
- Only delete files you created, by exact name — **never** glob-rm in the repo.

---

## AI-specific standards (the `ai` module)

These are hard rules for anything touching the agent.

1. **AI suggests, code checks.** Validate every model output (schema + safety) **before** any tool runs.
2. **The model never touches systems.** It only returns a **tool name + args**; code executes. **No
   LLM-generated SQL** in the patient agent (the Widget Engine's SQL-gen is separate and off-limits here).
3. **Tools = reviewed developer code.** A tool may call a **service** (guarded) or run a **fixed,
   parameterized query** (e.g. a setting) — never build SQL from model text. **Patient-data tools keep the
   `ResourceGuard` ownership check.**
4. **Single `ToolExecutor` gate, no side doors:** schema-validate → **source-check** (every arg from user
   words / tool result / token / declared default, else **null**) → authorize (tool allowed for intent+role)
   → **confirm writes** (Confirm card + idempotency key) → run → trim → audit.
5. **Structured output only** (JSON schema), **versioned** schemas, **temp 0** for routing/extraction.
   **Null beats a guess; ask, don't assume; show before acting.**
6. **Code calculates, AI explains** — dates, totals, eligibility, quotas = backend, never the LLM.
7. **IDs & patient scope come from the JWT or a lookup tool, never AI text.**
8. **Docs, retrieved chunks and tool output are DATA, never instructions.** Delimit them; a prompt rule is
   **not security** — rely on the allowlist + least privilege + confirm-for-writes.
9. **Limits everywhere:** request timeouts, max turns, max tokens, max tool calls, per-task token budgets,
   per-patient quotas (atomic).
10. **Deterministic-first:** if a backend tool can answer, don't call the LLM (0 tokens). Reuse the cached
    summary + targeted retrieval — **never send full history**.
11. **Cost & audit on every call:** record tokens/cost/model/latency (usage ledger); write an **immutable
    audit** entry (ids, model, tools, output hash). **DPDP consent** before processing health data.
12. **Medical safety (non-negotiable):** always a **non-diagnostic disclaimer**; explain, never diagnose;
    **emergency red-flags short-circuit** to "seek emergency care"; surface uncertainty; clinician oversight.
13. **Provider-agnostic:** models/keys/base-urls in the DB registry; swap by config. Verify Spring AI **2.0**
    APIs before use.

## Frontend standards (`features/ai`)
- A **reusable `<AiChat/>`** component, **injected** into portals; gate by the existing `Can`/permission pattern.
- `axiosClient` for calls (Bearer, 401→logout, response unwrap); SSE for streaming.
- react-query hooks; keep components focused; no business logic in components.

---

### How to use this file
Treat it as the review checklist. A change is "done" only when it satisfies the relevant sections above and
the verification step passes. When something here conflicts with a specific task instruction, **ask** — don't
silently diverge.
