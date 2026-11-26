# HealthConnect AI — Technical Reference (built-so-far)

> **Yeh doc kya hai:** jaise-jaise AI module banta hai, yahan likhte jaate hain — **kaun sa layer bana,
> usme kaun si technology/pattern use hui, aur important class ka 3-4 line summary.** Maqsad: code
> padhne se pehle **architecture clear** ho; kal koi (insaan ya AI agent builder) aaye to samajh ke,
> chaahe to follow kar sake.
>
> **Companion docs:** `AI_ARCHITECTURE.md` (poora vision), `AI_FLOW_ENGINE.md` (flow-engine end-state
> ka naksha), `AI_IMPLEMENTATION_PLAN.md` (phase-by-phase plan). **Yeh doc = jo ab tak *actually* bana.**
>
> **Rule:** har coding step ke baad is doc ko update karna (naye class + jo bana uska note).

---

## 1. Package / layer map (`in.healthconnect.ai`)

Package-by-feature: har layer ka apna folder. Abhi jo hai:

| Package | Layer ka kaam | Status |
|---|---|---|
| `web` | HTTP endpoints (controllers) | ✅ |
| `model` | LLM model config (DB) + ChatClient banana + plain chat | ✅ |
| `prompt` | saare prompts ek jagah (Text Block constants) | ✅ |
| `intent` | intent catalog (DB) + classify + route | ✅ |
| `orchestration` | ek turn ka coordinator (aage flow-engine) | ✅ |
| `observe` | RUN_ID + audit trail (run/step tables) | ✅ |
| `tool`, `flow`, `access(port/adapter)` | aage banenge (Step-5+) | ⏳ |

---

## 2. Technologies (kahan use hui)

| Tech | Kahan | Kyun |
|---|---|---|
| **Spring Boot 4.0.7 / Java 21** | poora module | LTS Java; Boot auto-config + DI |
| **Spring AI 2.1** (`ChatClient`, `OpenAiChatModel`) | `model/ModelGateway` | LLM se baat; programmatic client (key/model DB se) |
| **Spring Data JPA / Hibernate** | `*Repository`, `@Entity` | DB tables bina SQL likhe |
| **MySQL** | ai_model, ai_intent, ai_flow_run, ai_flow_step | config + audit storage |
| **Lombok** (`@Getter/@Setter`, `@RequiredArgsConstructor`) | entities, seeders | boilerplate kam |
| **SLF4J + MDC** | sab jagah logging; `AiOrchestrator` MDC | `[FLOW·ai]` trace, RUN_ID propagate |
| **Bean validation / records** | DTO-ish records (`IntentResult`, `AiStepRecord`) | immutable chhote data holders |

---

## 3. Patterns (kahan use hue)

| Pattern | Kahan | Kyun |
|---|---|---|
| **Gateway** | `ModelGateway` | DB config → LLM client, caching ek jagah |
| **DB-driven registry / catalog** | `ai_model`, `ai_intent` | config data me, code me nahi (recompile bina badlo) |
| **Router** | `IntentRouter` | intent → branch (switch) |
| **Orchestrator / Coordinator** | `AiOrchestrator` | ek turn ka poora lifecycle ek jagah |
| **Repository** | sab `*Repository` | data access abstraction |
| **Parameter Object** | `AiStepRecord` | 4-param rule; ek object me step ka data |
| **Data Initializer (seed)** | `AiIntentDataInitializer` (CommandLineRunner) | empty DB pe starter data |
| **Externalized prompt (Text Block)** | `AiPrompts` + `{placeholder}` | prompt = data, logic se alag |
| **Audit log (run + step)** | `observe/*` | correlation-id (RUN_ID) se poora turn trace |
| **Graceful degradation (best-effort)** | `AiRunRecorder`, `AssistantChatService` | audit/LLM fail ho to bhi user reply na toote |

---

## 4. Class-by-class summary (important classes)

### web
- **`AiPingController`** — `GET /api/v1/assistant/ping`. Sirf wiring/health check; koi LLM nahi.
- **`AssistantController`** — assistant ke endpoints: `/ask` (plain LLM), `/intent` (detect-only),
  `/handle` (classify + route + audit). Patla — kaam services me. Body key: `question`.

### model
- **`AiModel`** — `ai_model` table entity: name, provider, base_url, model_name, **api_key**, enabled.
  Har model ek row; **key DB me** (property me nahi). Ek `enabled` row use hota.
- **`AiModelRepository`** — enabled model dhoondhta (`findFirstByEnabledTrue...OrderByIdAsc`).
- **`ModelGateway`** — enabled `AiModel` row se **programmatically** `ChatClient` banata aur signature
  (baseUrl|model|key) badalne tak **cache** karta. DB config ko LLM se jodne ki ek jagah. Null = koi model nahi.
- **`AssistantChatService`** — `ask(question)`: gateway se client le ke LLM ko sawaal bhejta, reply
  deta. Client null / call fail → crash nahi, saaf message. Pehli real LLM call (koi tool/memory nahi).

### prompt
- **`AiPrompts`** — saare prompts ek jagah, har ek apna **Text Block** constant (e.g. `INTENT_CLASSIFY`).
  `{placeholder}` runtime pe bharta hai. Wording yahan; logic alag. Naya prompt = naya constant.

### intent
- **`AiIntent`** — `ai_intent` table: name + description + enabled. Intent **catalog DB me** (naya intent
  = row, recompile nahi). Description classifier prompt me jaata. (Branch/flow abhi code me.)
- **`AiIntentRepository`** — enabled intents (`findByEnabledTrueOrderByIdAsc`); soft-deleted auto-hidden.
- **`AiIntentDataInitializer`** — empty table pe 4 starter intents seed (CommandLineRunner, `@Order(2)`).
  GENERAL = safe catch-all, hamesha hona chahiye. Idempotent (`count()>0` → skip).
- **`IntentClassifier`** — LLM se intent nikaalta: DB se enabled intents → prompt banata → ek LLM call →
  reply me se key match → intent name. Model/clear na ho → `GENERAL`. Har step `[FLOW·ai][intent]` log.
- **`IntentResult`** — record: `intent` (name) + `rawReply` (debug ke liye LLM ka kaccha jawab).
- **`IntentRouter`** — intent name pe `switch` → us branch ka reply. Specific intents = placeholder;
  `default` (GENERAL ya branch-rahit naya intent) → plain LLM chat. Routing prove karta.

### orchestration
- **`AiOrchestrator`** — ek turn ka **coordinator**: RUN_ID open → classify → route → har step audit →
  run close; MDC me RUN_ID (logs ke liye); exception pe `failRun`. Aage yahi **flow-engine** banega.
- **`HandledResult`** — record: `runId` + `intent` + `reply` (API response ka data).

### observe (RUN_ID + audit)
- **`AiFlowRun`** — `ai_flow_run`: ek turn = ek row. **id = RUN_ID** (poore turn ka dhaaga). question,
  intent_name, status (STARTED/COMPLETED/FAILED).
- **`AiFlowStep`** — `ai_flow_step`: ek step = ek row. run_id (same for turn), step_no (1,2,…), step_name,
  input_text, output_text, status. **Per-step audit.**
- **`AiStepRecord`** — record (param object): ek step ka data recorder ko ek saath dene ke liye.
- **`AiRunRecorder`** — audit likhne ki ek jagah: `startRun`→RUN_ID, `recordStep`, `completeRun`,
  `failRun`. **Best-effort** (har method try/catch) — audit fail ho to user reply na toote.
- **`AiFlowRunRepository` / `AiFlowStepRepository`** — run/step persist + `findByRunIdOrderByStepNoAsc`
  (ek turn ka poora trace padhne ke liye).

---

## 5. Current request flow — `POST /api/v1/assistant/handle`

```
AssistantController.handle(question)
   → AiOrchestrator.handle(question)
        startRun(question) → RUN_ID ; MDC[aiRunId]=RUN_ID
        IntentClassifier.classify  → ModelGateway.chatClient → LLM → intent name   (audit: step CLASSIFY)
        IntentRouter.route(intent) → placeholder, ya GENERAL → AssistantChatService.ask → LLM  (audit: step ROUTE)
        completeRun(RUN_ID, intent) ; MDC clear
   → response { runId, intent, reply }
```
Trace: `ai_flow_step WHERE run_id = <RUN_ID>` → us turn ke saare steps (input/output) ek saath.

---

## 6. DB tables (ab tak)

| Table | Kaam |
|---|---|
| `ai_model` | LLM model config + key (enabled row use hota) |
| `ai_intent` | intent catalog (classifier prompt isi se) |
| `ai_flow_run` | ek turn = ek row; id = RUN_ID |
| `ai_flow_step` | per-step audit (run_id se juda) |

---

## 7. Conventions (poore module me)

- **Naming:** variable poora-matlab wala; repository field = `<entity>Repository`.
- **Comments:** ek line, simple, "kyun" (kya code khud bolta). Bade paragraph nahi.
- **Methods:** ≤25 line, ≤4 param (zyada ho to param object, jaise `AiStepRecord`).
- **Reuse first:** existing service/class pehle; naya file tabhi jab zaroori.
- **Logging:** `[FLOW·ai][<layer>]` tag; turn-level pe `[run=<RUN_ID>]`.
- **Security:** `/api/v1/assistant/**` → AUTHENTICATED (central `RequiredPermissionResolver`).
- **Config/keys:** DB me (ai_model). `application.properties` me sirf placeholder (local, un-staged).

---

## 8. Build log (done)

| Step | Bana | Doc |
|---|---|---|
| 0 | ai skeleton + ping + security route | Plan Phase 0 |
| 1 | Spring AI + `ModelGateway` (DB-keyed ChatClient) + `/ask` | Plan Phase 1 |
| 2a | `IntentClassifier` + `AiPrompts` (detect) | Flow-engine §9 |
| 2b | `IntentRouter` + `AiOrchestrator` (branch + `/handle`) | Flow-engine §9 |
| 3 | intent DB (`ai_intent` + seeder), enum hata | Flow-engine §2 |
| 4 | RUN_ID + audit (`observe/*`, MDC) | Flow-engine §6 |

**Next:** Step-5 — `ai_tool` registry + ToolExecutor gate + pehla read-tool.
