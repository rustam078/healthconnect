# HealthConnect AI — Architecture (FINAL)

**Status:** finalized design for implementation — no code yet.
**Reviewer stance:** independent; challenges the brief where warranted.

## Final decisions (locked)

1. **In-app `ai` module inside HealthConnect** (Spring Boot **4.0.7**, **Java 21** — bumped from the current
   17) — **no separate service**, no downgrade. Tools call HealthConnect's existing guarded services directly
   (no REST hop, no JWT passthrough).
2. **Spring AI 2.0** (GA, built for Spring Boot 4.0/4.1, Jackson 3; **Java 21 LTS**, Spring AI's recommended
   baseline). *(Java 25 LTS is also fine later; 21 chosen as the safest, most-proven option.)*
3. **Build all 12 agent layers yourself;** Spring AI 2.0 supplies the primitives (ChatClient, advisor chain,
   tool-calling, ChatMemory, MCP). You own intent routing, flows, routing, quota, safety, audit.
4. **MySQL-first.** All AI relational data (summary, usage, quota, audit, conversations, config, access
   policy) lives in the **existing MySQL**. **No Postgres, no Redis, no vector DB now.**
5. **Tools use BOTH approaches** — (a) call existing services/APIs, (b) direct fixed queries (e.g. a setting)
   — because a tool is **developer code**. The **LLM never writes SQL** (the admin **Widget Engine** keeps
   that separate trust model and is untouched).
6. **RAG, selectively:** lab reports → **structured retrieval (SQL)**, no vectors; hospital policy docs →
   **in-memory `SimpleVectorStore`** first; pgvector/Qdrant only if a corpus actually grows.
7. **UI = separate frontend module** (`features/ai/`) exposing a reusable `<AiChat/>` component **injected**
   into the patient/doctor/admin portals where needed.
8. **Multi-audience by config** (role → tools/knowledge), and **MCP interop + OAuth 2.1** are future (Phase 4)
   seams the design leaves open — not built now.

> **On references:** the "12-layer AI Agent Playbook" is used only as a *mental model*; `ility-ai` (the org's
> project) confirmed Spring AI is viable — **nothing is copied**. Every choice is justified on HealthConnect's
> own needs (patient data, clinical safety, DPDP, your existing security model).

---

## 0. Guiding rules (non-negotiable)

- **AI suggests, code checks** — validate every model output before any tool runs.
- **The model never touches systems** — it only *names* a tool; code executes it. **No LLM-generated SQL.**
- **Structured output only** (JSON schema), temp 0 for routing/extraction.
- **Null beats a guess; ask, don't assume; show before acting** (confirm cards for writes).
- **Code calculates, AI explains** (dates/totals/eligibility = backend).
- **IDs & patient scope come from the JWT or a lookup tool, never AI text.**
- **Docs & tool output are data, never instructions.**
- **Limits everywhere** (timeouts, max turns/tokens/tool-calls). **Every bug becomes a test.**
- **Healthcare:** always a non-diagnostic disclaimer; emergency red-flag escalation; DPDP consent + immutable audit.

---

## 1. Architecture — one app, a new module

```
  HealthConnect  (Spring Boot 4.0.7 · MySQL)
  ├─ existing modules: patients, doctors, appointments, reports, security(ResourceGuard), widgetengine(admin, separate)
  └─ NEW  ai module  (Spring AI 2.0)
        L0 Screen     AiChatController (SSE)
        L8 Identity   current user + patient scope from JWT (reuse existing security)
        L3 Router     IntentClassifier (exact → vector → small-model → none)
        L4 Flows+Loop IntentEngine (state-machine steps)  +  capped ReAct (Spring AI advisor loop)
        L1 Model      ModelGateway: ChatClient × providers + ModelRouter (task→model+fallback)
        L2 Prompt     PromptRegistry (versioned)
        L5 Tools      ToolExecutor gate → tools call existing services  OR  fixed queries (settings)
        L9 Guardrails advisor chain (injection screen, output/schema validation, medical-safety, emergency)
        L6 Memory     ChatMemory (recent + rolling summary)
        L7 RAG        lab→SQL (structured) · policy→SimpleVectorStore (in-memory)
        L10 Cost      QuotaService (atomic, MySQL) + UsageLedger + in-memory answer cache
        L11 Observe   [FLOW·ai] logs + metrics + eval suite
        └─ all data in MySQL (new tables), files in existing file store
```

**Why in-app:** Spring AI 2.0 runs on Boot 4, so the only reason for a separate service (version
incompatibility) is gone. In-app means tools reuse your **services + `ResourceGuard`** directly — ownership
is enforced with zero extra plumbing, and simple reads (a setting) are a direct call. One app, one deploy.

**Kept easy to extract later (loose coupling):** the `ai` module does **not** depend on HealthConnect's
concrete services directly. It defines its **own ports** (interfaces + its own DTOs) — `PatientDataPort`,
`AppointmentPort`, `ReportPort`, `SettingPort` — and a thin **adapter** implements them by calling the
existing services. If the module is ever split into its own service, you **swap the adapter to REST/MCP and
the agent code is unchanged**. The AI module owns its own tables/DTOs; clinical data arrives only through a
port. *(Trade-off accepted: AI deps + load live in the main app for now.)*

---

## 2. The 12 layers → components (Spring AI 2.0 primitives in brackets)

| Layer | Here | Spring AI 2.0 |
|---|---|---|
| L0 Screen | SSE chat endpoint | — (your controller) |
| L1 Model gateway | `ChatClient` per provider + `ModelRouter` + fallback | multiple `ChatClient` beans |
| L2 Prompt | versioned prompts, hardening, delimiters | `PromptTemplate` |
| L3 Router | intent cascade (exact→vector→small-model→none) | your classifier (+ small `ChatClient`) |
| L4 Flows + loop | deterministic intent-flows + capped ReAct | advisor chain / `ToolCallingAdvisor` |
| L5 Tools gate | single `ToolExecutor` (schema→source→authz→confirm→run→trim→audit) | `@Tool`, `ToolCallingManager`, `ToolSearchToolCallingAdvisor` (many tools) |
| L6 Memory | recent turns + rolling summary | `ChatMemory` |
| L7 RAG | lab=SQL · policy=in-memory vectors; permission-filtered | `SimpleVectorStore`, `QuestionAnswerAdvisor`, ETL readers |
| L8 Identity | JWT, patient scope (reuse existing) | Spring Security |
| L9 Guardrails | injection screen, schema self-correct, medical-safety, emergency | advisor chain, `StructuredOutputValidationAdvisor` |
| L10 Cost | model tiers, token budgets, quota, ledger, answer cache | your services + Micrometer |
| L11 Observe | **per-layer trace logs** (one `traceId`/request), metrics, eval set | logging + Micrometer |

A layer is **a responsibility, not a service** — all live in the one `ai` module.

---

## 3. Request lifecycle (one message)

```
L8  JWT → patient_id from token (never body).
L10 QuotaService.reserve(patientId, estCost) — atomic; 429 if over.
L9  Prompt-injection screen on raw input.
L3  Classify intent: exact → vector → small model → none.
L4  Branch:  deterministic flow → tools only, NO LLM (cheapest)
             open-ended → capped ReAct: model proposes tool + args
L5  ToolExecutor gate (fixed order): schema-validate → source-check → authorize →
     (write? Confirm card + idempotency key, wait) → run tool (service call OR fixed query) →
     trim → audit.    [patient-data tools keep the ResourceGuard ownership check]
L7  Knowledge/report question → retrieve (lab=SQL, policy=vectors), permission-filtered, cite.
L1  ChatClient streams the answer; ModelRouter falls back on error/timeout.
L9  Validate output: schema ok? safe? disclaimer attached? emergency red-flags?
L10 QuotaService.commit(actualTokens); UsageLedger.record(...).
L6  Persist trimmed turn (recent + rolling summary).
L11 Log full [FLOW·ai] trace; a failing case becomes an eval test.
L0  Stream tokens via SSE.
```

---

## 4. Model routing + fallback (L1/L3)

- **Registry** `ai_model` (admin-editable): provider, model, base_url, key ref, max in/out, cost/1k in+out,
  vision, enabled, priority. Each provider = a `ChatClient` bean.
- **Routes** `ai_route`: `task_type → ordered model ids`. Start static.
- **Tiers:** *nano* (classify/extract, temp 0) · *standard* (chat, policy QA) · *advanced* (report
  reasoning) · *vision* (scanned reports) · *none* (pure backend tool = 0 tokens).
- **Fallback/escalation:** error/timeout/invalid-schema → next model; repeated low confidence → escalate one
  tier, then a safe "contact …". Simple per-provider breaker first.
- **Providers** (Spring AI 2.0 core): OpenAI, Anthropic, Google GenAI, Ollama, Bedrock, Mistral, DeepSeek,
  plus **OpenAI-compatible** endpoints → **NVIDIA NIM** works via the compatible API (same pattern as your
  `NimQueryGenerator`). Provider swap = a config row.

---

## 5. Agent + tool architecture (L5) — tools use BOTH paths

- **A tool is developer code** with a JSON input/output schema. Its body may:
  - **(a) call an existing service** (business logic + `ResourceGuard`) — for patient data and actions, **or**
  - **(b) run a fixed, parameterized query / repository read** — for simple reference reads (e.g. a setting,
    a catalog) where no business logic is needed.
  Both are safe because the **code is fixed and reviewed**, not AI-generated.
- **The LLM never writes or runs SQL.** It only returns a tool name + args. *(Contrast: the admin Widget
  Engine lets the LLM generate `SELECT` for admins — a different, higher-risk trust model, kept entirely
  separate and untouched.)*
- **Ownership rule:** a tool that reads/writes **patient data** must still enforce `patient_id` (from the
  token) via the guarded service or a scoped query. **Non-patient reference data** (settings, catalogs) may
  be read directly without per-patient scoping.
- **Single `ToolExecutor` gate, no side doors:** schema-validate → **source-check** (every arg came from
  user words / a tool result / the token / a declared default, else null) → authorize (tool allowed for this
  intent + role) → confirm (writes → Confirm card + idempotency key) → run → trim → audit.
- **Tool registry & execution model (important):** a tool's **contract** — name, description, **input/output
  JSON schema**, role/intent access, enabled — lives in the DB and is **created/edited from the admin UI, no
  redeploy** (this is what the LLM sees). Its **execution** is one of:
  - **Code-backed handler** (default): a reviewed Java method (service call or fixed query). Config is UI;
    genuinely new logic = a small new handler.
  - **Generic config-driven executors** (built once, then infinite UI-made tools): an **HTTP tool**
    (`{method, url-template, auth}`) or a **named-query tool** (a *pre-whitelisted* query by key). These let
    you add new tools **purely from the UI**.
  **What the UI can NOT do:** define arbitrary code/SQL to run. Execution is always a reviewed handler or a
  safe generic executor — this is what keeps "AI suggests, code checks / no LLM-SQL" intact.
- **Config-driven:** tool contracts/intents/prompts/model-choice/access live in MySQL, edited via the admin
  UI — add or tune a capability without a redeploy.
- **Access model — three orthogonal layers (don't conflate them):**
  1. **Role → tool-set (RBAC), now.** Group tools into **tool-sets** (`appointments`, `reports`, `hr-policy`)
     and assign sets to roles: `ai_tool_access(role → tool-set)` + `knowledge_access(role → corpora)`. The
     **role comes from the user's JWT** (login) — you never "assign a role to a client". Admin-UI editable,
     no redeploy. This alone covers patient/doctor/employee.
     - **Tool-set is only the *assignment* unit, NOT a security boundary.** Each tool still carries its own
       `enabled`, `risk_level`, `requires_confirmation`, `data_scope`, and the **ToolExecutor authorizes per
       tool at runtime**. (e.g. `reports` set may expose *list/details* to a patient but still block *upload*
       via the individual tool's flags.) Never treat set-membership as execution permission.
  2. **Client → scopes (OAuth), Phase 4 only.** A *client* is an application (your own UI, or an external
     org's agent). It holds **scopes** (which tool-sets it may reach) — a **separate axis** from role, needed
     only when exposing tools over MCP.
  3. **Ownership (`ResourceGuard`), always, runtime.** Even when the role allows a tool, patient-data tools
     restrict to the caller's own/department rows.
  **Effective access = role-allowed ∩ client-scope ∩ ownership.** Enabling the doctor/employee agent later =
  a `tool_access` row (config), not code.

---

## 6. Patient Health Summary (build first — token-control cornerstone)

- **MySQL** `patient_ai_summary(patient_id UNIQUE, schema_version, content_json, source_version, model,
  in_tokens, out_tokens, generated_at)`.
- **Invalidation (event-based):** HealthConnect already bumps patient medical data via
  `@TransactionalEventListener(AFTER_COMMIT)` (chat pattern). Reuse it to maintain a per-patient
  `medical_version` (or a hash of `maxConsultationId, consultationCount, reportCount, lastCompletedAt`).
- **Reuse rule:** cached `source_version` == current → return saved JSON (**0 LLM cost**); else regenerate
  **lazily** on next read. Built from **structured inputs** (diagnoses, meds, observations — not raw PDFs),
  so input tokens are bounded. The summary is then the **context** for most chat → history is rarely resent.
- **Versioned JSON schema** (`schema_version` + a JSON-Schema registry); `StructuredOutputValidationAdvisor`
  self-corrects, one repair retry, then fail safe.

---

## 7. RAG + documents (L7) — two phases, used selectively

RAG has two phases: **(1) Transform/Ingestion (ETL):** load → split → transform → embed → store, and
**(2) Retrieval:** find relevant context → augment the prompt → generate. We apply them **per document type**:

| Data | Transform (phase 1) | Retrieval (phase 2) | Vectors? |
|---|---|---|---|
| **Lab report** (tabular) | PDF → **structured `patient_observation` rows** (MySQL); PDF kept in file store for view | **SQL** (exact, cheap) | ❌ |
| **Policy doc** (free-text) | chunk → embed → store | **semantic (vector)** | ✅ **in-memory `SimpleVectorStore`** first |

- Lab answers come from **SQL on structured rows** — more accurate for numbers than similarity search, and no
  vector store. (Still "retrieval-augmented", just not semantic.)
- Policy answers use **in-memory vectors** (small, stable corpus) — **no DB to install**; reload from source
  at startup. Graduate to **pgvector** (if you already run Postgres) or **Qdrant** only when a corpus grows.
- **Document pipeline, cost-ordered:** **PDFBox text** (free, already on classpath) → **Vision LLM** for
  scans → **Tesseract deferred** → **structured observation extraction** (strict JSON: test, value, unit,
  referenceRange, status, reportDate).
- **Strict isolation:** patient retrieval always filters by `patient_id` (via `ResourceGuard`); hospital
  **internal** knowledge (HR) filters by `audience ∈ caller.roles` **inside** the query — patients never see it.

---

## 8. Token optimization + quota (L10) — MySQL, no Redis

- **Deterministic-first** (tools = 0 tokens) · context = **summary + targeted retrieval**, never full history ·
  **per-task token budgets** · **summary memory** (recent K + rolling summary) · **provider prompt caching**
  for stable system prompts · **in-memory answer cache** (Caffeine) keyed by role+question, short TTL, never
  cache writes. *(Redis only if multi-instance/measured need — Phase 4.)*
- **Quota** (MySQL, admin-configurable + per-patient overrides): daily queries/uploads, max PDF MB/pages,
  daily report analyses, monthly token+cost budget. **Atomic reservation:** one conditional
  `UPDATE ... WHERE used+est<=limit` (or `SELECT ... FOR UPDATE`) — race-free, no Redis. `ai_usage_ledger`
  append-only for monitoring.

---

## 9. Database / ERD (all in existing MySQL)

```
patient 1─1 patient_ai_summary (content_json, source_version, schema_version, tokens…)
patient 1─* patient_observation (report_id, test, value, unit, ref_range, status, report_date)
patient 1─1 patient_ai_quota   (admin-configurable limits + overrides)
patient 1─* ai_usage_ledger    (append-only tokens/cost/model/request_id)
patient 1─* ai_conversation 1─* ai_message (role, content, tokens, model) [encrypted content]
            ai_model   ai_route   ai_prompt(versioned)
            ai_tool(name, description, io_schema, exec_type, enabled, risk_level, requires_confirmation, data_scope)
            ai_tool_set(group)   ai_tool_set_member(set→tool)
            ai_tool_access(role→tool_set)   knowledge_access(role→corpora)   [admin-UI driven]
            ai_consent(patient_id, scope, granted/revoked)   ai_audit(immutable)
   later:   mcp_client / mcp_source (Phase 4)   doc_chunk→pgvector (only if corpus grows)
```
All tables extend `BaseEntity` (`id, created_at, updated_at, is_deleted`). JSON as `TEXT`/`JSON`. HealthConnect
needs only a cheap per-patient `medical_version` (or derived) for summary invalidation — no other schema change.

---

## 10. Backend package structure (`in.healthconnect.ai`)

```
in.healthconnect.ai
├─ web          AiChatController(SSE), AiSummaryController, AiDocumentController, AiAdminController
├─ orchestration IntentClassifier, IntentEngine(+steps), AgentLoop, ContextBuilder
├─ model        ModelGateway, ChatClientFactory, ModelRouter + registry entities
├─ prompt       PromptRegistry(versioned), PromptBuilder
├─ tool         Tool(iface), ToolRegistry(DB contracts), ToolExecutor(gate),
│               handlers/* (code-backed) + GenericHttpTool + NamedQueryTool (UI-made tools)
├─ port         PatientDataPort, AppointmentPort, ReportPort, SettingPort  (interfaces + AI-owned DTOs)
├─ adapter      in-app adapters: implement ports via existing services (swap to REST/MCP if extracted)
├─ guardrail    InjectionScreen, OutputValidator (advisor), MedicalSafety, EmergencyEscalation, SourceCheck
├─ summary      SummaryService, SummarySchemaRegistry, SummaryInvalidationListener
├─ document     PdfTextExtractor(PDFBox), VisionExtractor, ObservationExtractor
├─ rag          PolicyRetriever(SimpleVectorStore), (pgvector later)
├─ cost         QuotaService, UsageLedgerService, AnswerCache(Caffeine)
├─ access       ToolAccessPolicy, KnowledgeAccessPolicy (role-based, admin-UI)
├─ observe      FlowLogger, Metrics, eval/*
└─ model(jpa)   entities + repositories (MySQL)
```
Tool handlers depend on the module's **ports** (not on HealthConnect services directly); **adapters** call the
existing services (`AppointmentService`, `ReportService`, `SettingService`, …) and apply `ResourceGuard` for
patient data. HealthConnect never depends back on `ai`. This is the seam that makes a future split cheap.

---

## 11. API design + UI module

**Backend — base `/api/v1/assistant/...`** *(not `/ai` — that URL segment belongs to the admin Widget
Engine; the `/ai/x` shorthands in the rows below mean `/assistant/x`).*

| Method | Path | Purpose |
|---|---|---|
| POST (SSE) | `/ai/chat` | converse / ask |
| GET / POST | `/ai/summary` · `/ai/summary/refresh` | cached summary / force regen |
| POST / GET | `/ai/documents` · `/ai/documents/{id}/analysis` | upload & analyze a report |
| POST | `/ai/actions/confirm` | confirm a proposed booking/cancel |
| GET | `/ai/usage` | my quota/usage |
| admin | `/ai/admin/{models,routes,prompts,tools,quotas,access}` | config-driven tuning |

All guarded by the existing **AUTHENTICATED + `ResourceAccessResolver`** pattern; `patient_id` from the JWT.

**Frontend — a separate feature module, injected where needed**
```
healtconnectfe/src/features/ai/
├─ AiChat.jsx          reusable chat widget (SSE stream, confirm cards)
├─ AiChatPanel.jsx     drawer/panel wrapper
├─ aiApi.js            axiosClient calls (/ai/*), SSE helper
├─ aiHooks.js          react-query hooks (summary, usage, send)
├─ HealthSummary.jsx   summary view
└─ admin/              model/route/tool/access config screens
```
`<AiChat/>` is **injected** into the patient portal, doctor portal and admin shell where required — one
component, reused, gated by the caller's permissions (same `Can`/permission pattern you already use).

---

## 12. Security + medical safety

- **Identity/ownership:** `patient_id` from JWT only; patient-data tools re-checked by `ResourceGuard`;
  tools allowlisted per intent+role; writes need a Confirm card + idempotency key.
- **No LLM-SQL:** the patient agent never generates SQL; the Widget Engine's SQL-gen stays separate.
- **Prompt injection:** OWASP LLM Top-10 mindset; docs/text are data; injection screen + delimiters; the real
  defense is the ToolExecutor allowlist (a prompt rule is not security).
- **PHI:** stays inside HealthConnect (in-app) — a plus of this design; encrypt stored chat at rest; no PII in
  logs/URLs; keys in `app_setting`, not git; minimize what's sent to providers (structured/de-identified).
- **DPDP (India):** explicit `ai_consent` before processing; retention (purge raw uploads after extraction if
  consent limited); immutable `ai_audit` (ids, model, tools, output hash, cost); honor deletion requests.
- **Medical safety:** always-on non-diagnostic disclaimer; explain, never diagnose; **emergency red-flags
  short-circuit** to "seek emergency care"; surface uncertainty; clinician oversight.

---

## 13. Technology comparison (final)

| Decision | Pick | Why |
|---|---|---|
| Where | **In-app `ai` module (Boot 4)** | Spring AI 2.0 runs on Boot 4; tools reuse services + guards directly; one deploy |
| Framework | **Spring AI 2.0** | GA, Boot-4 native; advisor chain + tool-calling + MCP fit the 12 layers; you still build the agent |
| AI DB | **existing MySQL** | relational AI data fits MySQL; no new datastore |
| Vectors | **none now → in-memory → pgvector/Qdrant only if grows** | lab=SQL; policy small=in-memory; defer infra |
| Cache | **in-memory (Caffeine); Redis later** | quotas atomic in MySQL; Redis only on measured need |
| Streaming | **SSE** | one-way token stream; existing pattern |
| OCR | **PDFBox → Vision → (Tesseract deferred)** | free/local first; Vision beats OCR on scans |
| Files | **local FS → S3 later** | abstract `StorageService`; swap by config |
| MCP | **Phase 4** | start with in-app tools; expose/consume via MCP+OAuth later |
| Resilience/obs | **custom breaker + ledger; Resilience4j/eval-tooling later** | avoid over-build |

**Compatibility:** Spring AI 2.0 needs Boot 4.0/4.1 + Jackson 3 (you have both) and Java 17+ — **target Java
21 LTS** (bump from 17; 25 LTS also available if wanted later). Spring AI 1.x would **not** load on Boot 4 —
2.0 is the correct line.

---

## 14. ADRs

- **ADR-1** In-app `ai` module (not a separate service) — Spring AI 2.0 runs on Boot 4; tools reuse services/guards.
- **ADR-2** Spring AI **2.0** on Boot 4.0.7 / **Java 21 LTS** (bumped from 17; 25 optional later) — org-standard framework; build the 12 layers yourself.
- **ADR-3** Tools use **both** service calls and fixed queries; **no LLM-generated SQL**; patient-data tools keep `ResourceGuard`.
- **ADR-4** Deterministic-first; LLM for language only.
- **ADR-5** Patient Health Summary = cached, event-invalidated, versioned JSON.
- **ADR-6** MySQL-first for all AI data; **no Postgres/Redis/vector-DB now**.
- **ADR-7** RAG selective: lab=structured(SQL), policy=in-memory vectors; pgvector/Qdrant only if corpus grows.
- **ADR-8** Reuse existing `ResourceGuard` for patient-data access; ownership by route, not prompt.
- **ADR-9** Admin Widget Engine (LLM-SQL) stays separate from the patient agent.
- **ADR-10** Access = three orthogonal layers: **role→tool-set (RBAC, now)**, **client→scopes (OAuth, Phase 4)**,
  **ownership (`ResourceGuard`, always)**; effective = their intersection. Role comes from the user's JWT, never
  assigned to a client. Tools grouped into **tool-sets** (assign a set, not each tool). Config, not code.
- **ADR-11** MCP in/out + **OAuth 2.1** = Phase 4 (external clients get their own scoped tokens, not yours).
- **ADR-12** UI as a separate `features/ai` module; a reusable `<AiChat/>` injected into portals.
- **ADR-13** Tool **contract** (name/description/IO schema/access) is **DB + admin-UI** driven; **execution**
  is a reviewed code handler **or** a generic executor (`GenericHttpTool`, `NamedQueryTool`). UI can create
  new tools of the generic kinds; it can **never** define arbitrary code/SQL to run.
- **ADR-14** The `ai` module depends on its **own ports** (interfaces + DTOs), not HealthConnect services;
  thin **adapters** bridge to the existing services now, and can switch to **REST/MCP** if the module is
  extracted later — agent code unchanged. (Ports & Adapters / anti-corruption layer.)
- **ADR-15** Per-tool authorization is mandatory: tool-set is the *assignment* unit only; each `ai_tool`
  carries `enabled/risk_level/requires_confirmation/data_scope` and the **ToolExecutor authorizes per tool**.
  Set-membership is never execution permission.
- **ADR-16** If extracted to a separate service: **delegated identity** via OAuth **token exchange (RFC 8693)**
  — AI service propagates the user's identity, never acts on patient data with only its own client credential;
  ownership still enforced in HealthConnect's backend.
- **ADR-17** **Full per-layer trace logging is mandatory.** Every request carries one `traceId`; every layer
  logs `[FLOW·ai][L#][traceId] …`. From the logs alone you can see which layers a prompt passed through,
  so any issue is diagnosed by **identifying the failing layer**. DEBUG for the full trace; INFO for key
  decisions + the audit entry. (This is a learning/maintainability requirement, not optional.)

---

## 15. Phased roadmap

- **Phase 0 — Plumbing (stubbed model).** `ai` module skeleton; `ChatClient`/`ModelGateway` + registry +
  router stub + fallback; `ToolExecutor` gate; quota + usage ledger + audit (MySQL); guardrail primitives
  (injection, disclaimer, emergency); `[FLOW·ai]` logging; eval harness; access-policy tables (PATIENT only live).
- **Phase 1 — Patient Health Summary.** structured-input summary, versioned schema, event-invalidation, reuse.
- **Phase 2 — Chat + tools + flows.** intent router, intent-flows + capped ReAct, tools (service + fixed-query),
  Confirm cards, SSE, summary-memory, token budgets; `features/ai` UI + `<AiChat/>` injected.
- **Phase 3 — Documents + observations + policy RAG.** upload limits, PDFBox→Vision, structured extraction,
  report explanation + comparison; policy in-memory vectors.
- **Phase 4 — Interop & scale (only if needed).** MCP in/out + OAuth 2.1; enable doctor/employee audiences
  via config; pgvector/Qdrant if corpus grows; Redis/Resilience4j/S3 if measured.

Health Insights / Doctor Recommendations = **new tools + prompts + versioned schemas** in Phase 2–3 — no new
infrastructure. That extensibility is the point.

---

## 16. Phase 0 — tasks + acceptance

| # | Task | Acceptance |
|---|---|---|
| 0.1 | Bump app to Java 21; `ai` module skeleton + one `ChatClient` (stub) | compiles on Boot 4.0.7/Java 21; existing `mvn test` still green |
| 0.2 | `ModelGateway` + `ai_model`/`ai_route` registry + `ModelRouter` stub + fallback | task→model+fallbacks; primary fails→fallback; all fail→safe error |
| 0.3 | `ToolExecutor` gate (schema→source→authz→confirm→run→trim→audit) | a read tool (service) + a fixed-query tool (setting) run; a write blocks until confirm; unsourced arg nulled |
| 0.4 | Quota (MySQL) `reserve/commit/release` atomic | concurrent test never exceeds limit; over-limit→429 |
| 0.5 | `UsageLedger` + `ai_audit` | every stub call records tokens/cost/model/request_id; audit immutable |
| 0.6 | Guardrail primitives: injection screen, disclaimer, emergency | known injections flagged; disclaimer attached; emergency keyword short-circuits |
| 0.7 | Ownership on `/api/v1/ai/**` (reuse `ResourceAccessResolver`) + patient-data tool guard | a patient can't reach another's AI data/tool; resolver + guard tests |
| 0.8 | HealthConnect `medical_version` (or derived) for summary | guarded endpoint/value; monotonic |
| 0.9 | `[FLOW·ai]` logging + eval harness | one call prints identity→router→tool→model→guardrail→cost trace; a failing eval becomes a test |

**Done when:** a message flows end-to-end against a *stubbed* model (no spend); quota atomic; tools reach
patient data only through guards; every call audited + metered; the existing app unaffected except the one
additive `medical_version`.

---

## 17. Extensibility: multi-audience + MCP interoperability (Phase 4)

- **Audience-scoped knowledge/tools (config, not code):** three isolated corpora — **patient** (own records,
  `patient_id` filter), **hospital-public** (everyone), **hospital-internal HR** (leave/salary/benefits —
  EMPLOYEE/DOCTOR/ADMIN only, **never PATIENT**, enforced inside the query). Adding "doctors ask HR" = a
  `knowledge_access` row.
- **MCP both ways:** *outbound* — consume another org's MCP server (a tool source with its own auth);
  *inbound* — expose your tools as an MCP server (`@McpTool`, read-only first, never SQL/command tools).
- **The token rule (industry standard):** another client's agent doesn't use your raw token — per the **MCP
  spec (OAuth 2.1)** it gets its **own, per-user, scoped, consented** token from your auth server
  (`spring-ai-community/mcp-security`); scopes gate tools; **token-exchange (RFC 8693)** for on-behalf-of;
  **dynamic client registration** to onboard. ToolExecutor still re-authorizes + confirms.
- **If the `ai` module is later extracted to its own service — delegated identity (future).** Today, in-app,
  it reuses HealthConnect auth + `ResourceGuard` directly. As a separate service it needs: its **own service
  identity**; HealthConnect verifying that identity; the **patient/doctor's delegated identity propagated
  securely** (not the AI service's client credential acting as itself) via **OAuth token exchange (RFC 8693)**;
  and **ownership still enforced inside HealthConnect's backend**, never trusted from the AI service alone.
  The ports/adapters seam (ADR-14) is where this plugs in — the adapter switches from in-process calls to
  token-exchange-backed REST/MCP.
- **Why it's a seam, not a rewrite:** Identity (L8), the per-tool `ToolExecutor` gate (L5) and the access
  tables are exactly the hooks these plug into later.

---

## Honest verdict

Build the agent as an **in-app `ai` module inside HealthConnect (Boot 4.0.7) on Spring AI 2.0** — the version
question is settled (2.0 is Boot-4 native), so a separate service buys nothing here while in-app lets every
tool reuse your **services + `ResourceGuard`** directly and keeps PHI inside one app. Build the **12 layers
yourself**; Spring AI 2.0 only supplies ChatClient, the composable **advisor chain** (ideal for guardrails),
tool-calling and MCP. Tools use **both** service calls and fixed queries, but the **LLM never writes SQL** —
the Widget Engine's SQL-gen stays separate. Ship the **Patient Health Summary first** (cached, event-
invalidated, versioned JSON) for value + token control. Keep everything in **MySQL**, use **in-memory** for
the small policy-doc vectors and **structured SQL** for lab data, and add **Postgres/pgvector, Qdrant, Redis,
MCP, S3** only when a real signal demands it. UI is a **separate `features/ai` module** with a reusable
`<AiChat/>` injected where needed. Safety is non-negotiable: AI-suggests/code-checks, confirm-for-writes,
no-diagnosis + disclaimer + emergency escalation, DPDP consent + immutable audit.

Why: the **cheapest, lowest-risk, most extensible** path — every future capability is "a new tool + prompt +
versioned schema", not new infrastructure, and nothing gets installed until the product actually needs it.

---

## Open items (not blockers)

1. **Monthly AI budget ceiling + rough queries/day** → fixes model tiers / whether Phase-4 infra ever happens.
2. **Data residency** (PHI must stay in India / specific providers?) → constrains OpenAI/Gemini vs self-host/NVIDIA/Ollama.
3. **Clinical liability** — may the agent explain reports **directly to patients**, or must output be
   **clinician-reviewed** first? → changes the chat UX + safety flow.

---

## Appendix A — Tool Catalog (initial)

**Legend:** own = patient's own (`ResourceGuard` SELF) · dept = doctor's department · pub = public reference ·
hr = employee/doctor internal · R=read W=write · ⚠️ = requires confirmation · exec = SERVICE (code handler) /
QUERY (fixed query) / RAG / LLM. *Most tools are READ and deterministic (0 LLM tokens). Only 4 writes, all
confirm-gated. Clinical data is never auto-written — the agent drafts, a clinician confirms.*

### `appointments` (patient + doctor)
| Tool | R/W | Roles | Scope | ⚠️ | exec |
|---|---|---|---|---|---|
| get_my_appointments | R | patient, doctor | own/dept | — | SERVICE |
| get_appointment_detail | R | patient, doctor | own/dept | — | SERVICE |
| get_available_slots | R | patient | pub | — | SERVICE |
| propose_book_appointment | W | patient | own | ⚠️ | SERVICE |
| propose_cancel_appointment | W | patient | own | ⚠️ | SERVICE |
| propose_reschedule | W | patient | own | ⚠️ | SERVICE |
| get_my_schedule | R | doctor | dept | — | SERVICE |

### `reports`
| Tool | R/W | Roles | Scope | exec |
|---|---|---|---|---|
| get_my_reports (list) | R | patient, doctor | own/dept | SERVICE |
| get_report_detail | R | patient, doctor | own/dept | SERVICE |
| get_report_file_link | R | patient, doctor | own/dept | SERVICE (secure link; bytes not sent to LLM) |
| get_ordered_tests | R | patient, doctor | own/dept | SERVICE |
| analyze_report | R | patient, doctor | own/dept | LLM + document pipeline |
| compare_reports (trends) | R | patient, doctor | own/dept | LLM + structured observations |

### `prescriptions`
| Tool | R/W | Roles | Scope | exec |
|---|---|---|---|---|
| get_active_prescriptions | R | patient, doctor | own/dept | SERVICE |
| get_consultation_detail | R | patient, doctor | own/dept | SERVICE |
| get_prescription_pdf_link | R | patient | own | SERVICE |

### `patient-health`
| Tool | R/W | Roles | Scope | exec |
|---|---|---|---|---|
| get_health_summary (cached) | R | patient, doctor | own/dept | SummaryService |
| get_medical_history | R | patient, doctor | own/dept | SERVICE |
| get_patient_profile | R | patient, doctor | own/dept | SERVICE |

### `discovery` (public)
| Tool | R/W | Roles | Scope | exec |
|---|---|---|---|---|
| find_doctors | R | patient | pub | SERVICE |
| get_doctor_profile | R | patient | pub | SERVICE |
| list_specialties | R | all | pub | QUERY |

### `hospital-knowledge` (RAG, audience-gated)
| Tool | R/W | Roles | Scope | exec |
|---|---|---|---|---|
| get_hospital_faq / timings / visitor-policy | R | all | pub | RAG |
| **get_hr_policy** (leave/salary/benefits) | R | **employee, doctor, admin (NOT patient)** | hr | RAG |

### `doctor-clinical` (doctor only — Phase 2–3)
| Tool | R/W | Roles | Scope | ⚠️ | exec |
|---|---|---|---|---|---|
| get_department_patients | R | doctor | dept | — | SERVICE |
| get_patient_full_history | R | doctor | dept | — | SERVICE |
| draft_consultation | W-assist | doctor | dept | ⚠️ (review + save) | LLM + SERVICE |

### `account`
| Tool | R/W | Roles | Scope | exec |
|---|---|---|---|---|
| get_my_usage_quota | R | all | own | SERVICE |
| get_setting | R | per-need | none | QUERY (direct) |

### System tools (orchestrator-internal, never user-assigned)
`escalate_emergency` (red-flag → "seek emergency care") · `request_confirmation` (Confirm card for writes).

### Default role → tool-set mapping
- **PATIENT** → appointments, reports, prescriptions, patient-health(own), discovery, hospital-knowledge(pub), account
- **DOCTOR** → all patient sets (dept scope) + doctor-clinical + hospital-knowledge(+hr)
- **EMPLOYEE** → hospital-knowledge(+hr), account
- **ADMIN** → all + config/admin tools

---

### Tool-definition template — worked example: `get_my_appointments`

This is the shape every tool's `ai_tool` row + handler follows.

**Registry (`ai_tool`):**
| Field | Value |
|---|---|
| name | `get_my_appointments` |
| tool_set | `appointments` |
| description *(LLM-facing — decides when to call)* | "Returns the signed-in patient's own appointments (upcoming and/or past), optionally filtered by status or date range. Use for 'my next appointment', 'upcoming visits', 'past appointments'. **Read-only** — does not book or change anything." |
| exec_type | `SERVICE` (handler → `AppointmentPort`) |
| data_scope | `PATIENT_OWN` (id from JWT, **never** an input) |
| risk_level | `LOW` |
| requires_confirmation | `false` |
| enabled | `true` |

**Input schema** *(note: no patient id — it comes from the token, per the source-check rule):*
```json
{
  "type": "object",
  "properties": {
    "when":   { "type": "string", "enum": ["UPCOMING","PAST","ALL"], "default": "UPCOMING" },
    "status": { "type": "string", "enum": ["SCHEDULED","COMPLETED","CANCELLED","NO_SHOW"] },
    "dateFrom": { "type": "string", "format": "date" },
    "dateTo":   { "type": "string", "format": "date" },
    "limit":  { "type": "integer", "minimum": 1, "maximum": 50, "default": 10 }
  },
  "additionalProperties": false
}
```

**Output schema** *(token-lean — only what's needed to answer):*
```json
{
  "type": "object",
  "properties": {
    "total": { "type": "integer" },
    "appointments": {
      "type": "array",
      "items": {
        "type": "object",
        "properties": {
          "id":         { "type": "integer" },
          "doctorName": { "type": "string" },
          "specialty":  { "type": "string" },
          "date":       { "type": "string", "format": "date" },
          "startTime":  { "type": "string" },
          "status":     { "type": "string" },
          "type":       { "type": "string" }
        }
      }
    }
  }
}
```

**Handler flow (code-backed):**
1. `patientId = currentUser().patientId` (from JWT — **not** from args).
2. `AppointmentPort.listForPatient(patientId, filter)` → adapter → existing `AppointmentService`
   (patient-scoped, `ResourceGuard` SELF enforced).
3. Map entities → the lean output DTO; **dates/times formatted by code**, not the LLM.
4. Empty = `{ total: 0, appointments: [] }` (a valid answer, not an error).

**ToolExecutor gate for this call:** schema-validate input → source-check (no unsourced ids; `patientId`
injected from context) → authorize (`appointments` set allowed for role + tool `enabled`) → *(no confirm,
read)* → run handler → trim output → audit (tokens/model/ids/output-hash).

Every other tool is specified the same way: a registry row + I/O JSON schema + a handler that goes through a
**port**, with the ToolExecutor applying the same gate.

---

## Appendix B — Tool-calling mechanics, input handling, validation & observability

*The "how does the AI actually reach our API, fill fields, and stay honest" reference. Read this before
writing any tool.*

### B.1 The AI never calls your API — it requests a tool; your code executes

```
LLM ──▶ emits a structured request:  { tool: "find_doctors", args: { specialty:"CARDIOLOGY", date:"2026-11-28" } }
            │                          (this is ALL the model does — it names a tool + args)
            ▼
   ToolExecutor (your code) ──▶ handler ──▶ existing service/port ──▶ DB
            │
            ▼
   result (JSON) ──▶ back to the LLM as a tool-result message
```
"Function/tool calling." The model proposes; **code disposes.** There is never a path from the model straight
to the API or the DB.

### B.2 Mandatory fields & input handling

- **Mandatory fields are declared in the tool's input JSON schema (`required`)** — written by you in the
  registry. The model reads the schema and knows which args it must supply. (Not auto-detected from the API.)
- **Where each arg comes from (4 sources):** the user's words · a prior tool result · the auth token
  (e.g. `patientId`, injected by code) · a declared default. Anything else → treated as missing → **ask**.
- **Relative dates/times ("day after tomorrow") — LLM EXTRACTS, CODE RESOLVES:**
  ```
  system prompt: today = 2026-11-26
  "day after tomorrow" ─▶ LLM extracts ─▶ "2026-11-28"  (or {relative:"day_after_tomorrow"})
                        ─▶ CODE: DateResolver.resolve() → valid ISO? future? within booking window?
                           not Sunday/holiday? → final LocalDate = 2026-11-28  (CODE owns it)
  ```
  Never trust the LLM for date math. **"Code calculates, AI explains."** Lives in one shared `DateResolver`,
  not in each flow.

### B.3 Validation — centralized, not per-flow (two levels)

| Level | Where | Checks |
|---|---|---|
| **Syntactic** | the tool's **input JSON schema** (once per tool); `ToolExecutor` validates **every** call automatically | type, `format` (email/phone/date), `enum`, `required`, min/max, regex |
| **Semantic** | the **existing service/handler** (reused) | slot free? doctor exists? date a working day? |

Shared rules (email/phone/date) live in **one `validators` module / value-objects** — referenced by schemas
and handlers, never re-written per flow. Spring AI 2.0's **`StructuredOutputValidationAdvisor`** also
auto-retries when the model's structured output fails validation.

### B.4 Anti-hallucination — the source-check + three gates

The risk: the model "assumes" a value the user never gave (a doctorId, a phone, a date). Defenses, in order:

1. **Source-check** (in the gate): every arg must trace to user-words / tool-result / token / default —
   otherwise it is **nulled** → the field is "missing" → the agent **asks**. A hallucinated value can't proceed.
2. **Schema validation:** a malformed value is rejected.
3. **Semantic validation** (handler): a plausible-but-wrong value (e.g. `doctorId 999`) → the service returns
   "not found" → relayed, not acted on.
Plus: **IDs never come from model text** (`patientId` from the token; `doctorId` from the `find_doctors` result
the user picked), and **writes always pass a Confirm card** so the user catches a wrong value before it lands.

> Example: user types a 5-digit phone → **schema** rejects → agent: "phone looks short, re-enter?". If the
> model had silently filled a phone the user never gave → **source-check** nulls it → agent asks anyway.

### B.5 Worked flow — "chest pain since last night, book a doctor for tomorrow"

```
USER prompt
 ├ L8 Identity   JWT → patientId=42, role=PATIENT        (id from token, never the prompt)
 ├ L10 Quota     reserve() ok
 ├ L9 Guard      injection-screen ok │ 🚨 RED-FLAG: "chest pain" → emergency
 ├ L3 Intent     BOOK_APPOINTMENT (+ symptom)
 ├ L9 Safety     prepend: "chest pain can be serious — if severe/breathless, seek emergency care now" (no diagnosis)
 └ L4 Booking flow (state machine):
      1 symptom→specialty  [CODE/nano]  chest pain → CARDIOLOGY
      2 "tomorrow"→date    [CODE]       2026-11-27
      3 TOOL find_doctors(CARDIOLOGY, 2026-11-27)  [L5 gate: schema→source→authz→run→audit]
                                        → [Dr Sharma 10:00/10:30, Dr Mehta 11:30]
      4 required check: doctorId? slot? → MISSING → 🔸 ASK USER ("Dr Sharma 10:00 or 10:30?")
      5 ◀ user: "10:00 Dr Sharma"
      6 TOOL propose_book_appointment(doctorId=1, 2026-11-27, 10:00) → CONFIRM CARD {Dr Sharma, 27 Nov 10:00, ₹800}
      7 L5: requires_confirmation → 🔸 WAIT ; ◀ user clicks Confirm
      8 TOOL book (write) + idempotency-key → L5 authz+confirm ✓ → AppointmentPort.book
                                        → AppointmentService (ResourceGuard SELF, patientId from token) → appt #123
 ├ L9 validate output (safe? disclaimer?) · L10 commit · L11 audit + ledger
 └ RESPONSE: "🚨 safety note… ✅ Booked Dr Sharma (Cardiology) 27 Nov 10:00, ₹800. Not a diagnosis — worsen → seek care."
```
Teaching points: **safety-first** (red-flag → caveat, no diagnosis) · **ask-don't-assume** (missing field →
ask) · **show-before-acting** (Confirm card → then write) · **ownership** (books only for the token's patient).

### B.6 Observability — log every layer, diagnose by layer

Every request gets **one `traceId`**; **every layer logs** `[FLOW·ai][L#][traceId] …`. From the logs alone
you see exactly which layers a prompt passed through — so any bug is fixed by **identifying the failing layer**.

```
[FLOW·ai][L8 ][t-9f3a] identity: patientId=42 role=PATIENT
[FLOW·ai][L10][t-9f3a] quota: reserved est=1
[FLOW·ai][L9 ][t-9f3a] guard: injection=clean, redflag=EMERGENCY(chest pain)
[FLOW·ai][L3 ][t-9f3a] intent=BOOK_APPOINTMENT
[FLOW·ai][L4 ][t-9f3a] flow=booking step=find_doctors specialty=CARDIOLOGY date=2026-11-27
[FLOW·ai][L5 ][t-9f3a] tool=find_doctors authz=ok result=2 doctors
[FLOW·ai][L4 ][t-9f3a] flow=booking step=ask-user missing=[doctorId,slot]
[FLOW·ai][L5 ][t-9f3a] tool=propose_book confirm=PENDING
[FLOW·ai][L5 ][t-9f3a] tool=book confirm=OK ownership=SELF apptId=123
[FLOW·ai][L10][t-9f3a] quota: committed tokens=... cost=...
[FLOW·ai][L11][t-9f3a] audit#555 saved
```
- **DEBUG** = full trace (enable `logging.level.in.healthconnect.ai=DEBUG`); **INFO** = key decisions + the audit entry.
- One grep on `t-9f3a` replays the whole journey — the fastest way to localize a problem to a single layer.

*(This appendix is intentionally detailed: it's the reference that lets anyone — including future-you —
understand and trace the agent without AI help.)*
