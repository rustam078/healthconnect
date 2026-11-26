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
| `tool` | tool registry (DB) + ToolExecutor gate + code handlers | ✅ |
| `adapter` | core module se baat karne ki ek jagah (HTTP boundary) | ✅ |
| `flow` | flow definition (DB) + generic engine (ASK/TOOL/SAY, multi-turn) | ✅ |
| `support` | chhote shared utils (Placeholders) | ✅ |
| `access(port)` | aage (jab zaroorat) | ⏳ |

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
| **Registry (name → handler)** | `ToolRegistry` | Spring saare `ToolHandler` beans inject; naam se dhoondo |
| **Gate / pipeline** | `ToolExecutor` | har tool call ek hi raaste se: find → validate → run → result |
| **Strategy (interface + beans)** | `ToolHandler` + `FindDoctorsHandler` | har tool ka apna handler, ek contract |
| **Anti-corruption / HTTP boundary** | `CoreApiClient` | AI core ko sirf REST API se chhue; **zero code dependency** (MCP-ready) |
| **State machine / flow engine** | `AiFlowEngine` | intent ka flow (DB JSON) step-by-step chalao |
| **Multi-turn / pause-resume** | run `slots_json`+`current_step`+`awaiting_slot` | ASK pe ruko, user ke reply pe aage |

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
- **`AiOrchestrator`** — ek turn ka **coordinator**: agar `runId` ek paused flow ka hai → **resume**;
  warna RUN_ID open → classify → intent ka **flow ho to engine.start**, warna router → audit; MDC me RUN_ID.
- **`HandleRequest`** — turn ka input: `question` + optional `runId` (paused flow continue karne ko).
- **`HandledResult`** — record: `runId` + `intent` + **`status`** (AWAITING/COMPLETED) + `reply`.

### flow (engine)
- **`AiFlow`** — `ai_flow` table: intent → `definition_json` (steps). Flow **DB me** (code me nahi).
- **`AiFlowRepository`** — intent ka enabled flow.
- **`AiFlowDataInitializer`** — BOOK_APPOINTMENT ka starter flow seed (ASK specialtyId → ASK date → TOOL
  find_available_doctors → SAY). Read-only abhi.
- **`FlowStep`** — ek step (record): `ASK` (user se slot), `TOOL` (tool chalao, saveAs), `SAY` (reply text).
- **`FlowResult`** — record: runId + intent + status (AWAITING/COMPLETED) + reply + data(slots).
- **`FlowRunStore`** — run ka state (slots/step/status) read/write + flow JSON → steps parse. Engine ko
  JDBC/JSON plumbing se door rakhta.
- **`AiFlowEngine`** — **generic engine**: ASK (user se slot), **SUGGEST** (LLM best option → confirm →
  id silently), **CHOOSE** (list me se number/naam se pick → value+label+item), TOOL, **CONFIRM** (write
  se pehle summary → haan/nahi), SAY. State run pe → **multi-turn**. `awaiting_type` (ASK/SUGGEST/CHOOSE/
  CONFIRM) batata resume kaise padhe. Dotted path (`pickedDoctor.slots`) se nested list bhi.
- **`OptionSuggester`** — LLM se options (real list) me se best **label** chunwata (symptom se) — grounded
  (sirf jo list me hai), warna pehla option. User **naam** deta; engine `matchValue` se **id** nikaalta.

### support
- **`Placeholders`** — `{{name}}` ko values se bharne wali ek shared util (HTTP tool + flow engine dono use karte).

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

### tool (registry + gate) — config-driven
- **`AiTool`** — `ai_tool` table: name, description, handler_type (**HTTP**/CODE), **base_url, endpoint,
  http_method**, input_schema, output_schema (JSON). **Poori tool-definition DB me** — URL/mapping code
  me nahi. input_schema me `{required, query, body}` + `{{input}}` placeholders; output_schema me `resultPath`.
- **`AiToolRepository`** — enabled tool by name (`findByNameAndEnabledTrue`).
- **`AiToolDataInitializer`** — seeds **patient-facing** HTTP tools: `list_specialties` (no-payload GET) +
  `find_available_doctors` (GET, specialtyId+date → doctors with slots) + **`book_appointment`** (POST
  customer-portal/appointments, **confirm_required**: sirf CONFIRM ke baad chale).
- **`ToolExecutor`** — **gate**: tool DB se load → required inputs check → **confirm-guard** (write tool
  `confirm_required` → sirf `__confirmed=true` ke saath chale) → type pe branch (HTTP/CODE) → `ToolResult`.
  Engine yahin se hi tool chalata (validate + uniform fail, never throws).
- **`HttpToolExecutor`** — HTTP tool ko **seedha us row se** chalata: `{{placeholder}}` inputs se bhar ke
  query/body/endpoint banata, `CoreApiClient` se call, `output_schema.resultPath` se useful data nikaalta.
  **Koi URL/mapping hardcode nahi** — naya HTTP tool = bas ek DB row.
- **`ToolHandler` / `ToolRegistry`** — CODE tools ke liye (jab simple HTTP kaafi na ho): interface +
  naam se handler. Abhi koi CODE tool nahi (find_doctors HTTP hai).
- **`ToolResult`** — record: `ok` + `output` + `message`.
- **`ToolCallRequest`** — test endpoint ka body: `name` + `params`.

### adapter (core boundary)
- **`CoreApiClient`** — AI module ka core app se baat karne ka **ek hi darwaza**: core ki REST API ko
  **HTTP** se call karta (`RestClient`), caller ka **auth token forward** karta (core apni security lagata).
  **Rule:** koi AI code core service ko seedha call nahi karta — sab yahin se. Aage iski jagah **MCP
  client** aa sakta, tool badle bina. Base URL: `app.ai.core-base-url` (default `http://localhost:8080`).

---

## 5. Current request flow — `POST /api/v1/assistant/handle`

```
AssistantController.handle({question, runId?})
   → AiOrchestrator.handle(question, runId)
        runId ek paused flow ka? → AiFlowEngine.resume(runId, question)   (user ka answer slot me, aage chalo)
        warna: startRun → RUN_ID ; classify intent
                 intent ka flow hai? → AiFlowEngine.start(RUN_ID, intent)
                     steps: ASK → pause (status AWAITING, question wapas) ; TOOL → ToolExecutor ; SAY → reply
                 warna → IntentRouter.route (placeholder/chat)
   → response { runId, intent, status, reply }
```
**Multi-turn:** ASK pe engine **ruk** jaata (`status=AWAITING`, run me slots+step save). Client wahi `runId`
agle message me wapas bhejta → `resume` slot bhar ke **aage** badhta. Ek flow = ek RUN_ID, kai turn.
Trace: `ai_flow_step WHERE run_id = <RUN_ID>` → us turn ke saare steps (input/output) ek saath.

### Tool test flow — `POST /api/v1/assistant/tool` (Step-5)
```
AssistantController.tool({name, params})
   → ToolExecutor.execute(name, params)
        AiToolRepository.findByNameAndEnabledTrue   (tool DB me hai + enabled?)
        firstMissingRequired(input_schema, params)  (required inputs aaye?)
        ToolRegistry.find(name) → ToolHandler
        runByType(tool, inputs):
          HTTP → HttpToolExecutor.run(tool, inputs)   (row se {{}} bhar ke query/body/endpoint banao)
                   → CoreApiClient.exchange(method, baseUrl, endpoint, query, body) → HTTP → core
                   → output_schema.resultPath se useful data
          CODE → ToolRegistry.find(name).execute(inputs)   (jab logic chahiye)
   → ToolResult { ok, output, message }
```
> **Config-driven:** tool ka URL/method/mapping **DB row** me (code me nahi). `/tool` sirf **naam** deta,
> executor baaki DB se padhta. Naya HTTP tool = **ek DB row** (code nahi).
> **Decoupling:** AI code core service ko kabhi seedha nahi chhoota. Sab `CoreApiClient` (HTTP) se. AI
> module ka core pe **zero compile dependency** — kal alag ho sake / MCP ban sake (ility-ai ka simple version).
> Abhi tool call ka DB-audit nahi (standalone test). Jab **flow engine (Step-6)** tool ko ek run ke
> andar chalayega, tab har tool ek `ai_flow_step` ban ke RUN_ID se jud jayega. Authz bhi tab (user-data tools).

---

## 6. DB tables (ab tak)

| Table | Kaam |
|---|---|
| `ai_model` | LLM model config + key (enabled row use hota) |
| `ai_intent` | intent catalog (classifier prompt isi se) |
| `ai_flow_run` | ek turn = ek row; id = RUN_ID |
| `ai_flow_step` | per-step audit (run_id se juda) |
| `ai_tool` | tool registry (name, base_url, endpoint, method, schema) — poori HTTP definition DB me |
| `ai_flow` | intent → flow steps (JSON) — definition DB me |
| `ai_flow_run` (+cols) | ab flow-state bhi: slots_json, current_step, awaiting_slot (multi-turn) |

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
| 5 | tool registry (`ai_tool`) + ToolExecutor gate + **config-driven HTTP tool** (URL/mapping DB me, `{{placeholder}}`) + `CoreApiClient` boundary + patient tools (`list_specialties`, `find_available_doctors`) + `/tool` | Flow-engine §5 |
| 6 | **flow engine**: `ai_flow` (DB JSON) + `AiFlowEngine` (ASK/TOOL/SAY) + multi-turn pause/resume (run slots/step) + `Placeholders` util | Flow-engine §6 |
| 7a | **SUGGEST** step: `OptionSuggester` (LLM picks specialty from real list, grounded) + confirm + **name→id behind the scenes**; tool output → plain Java | Flow-engine §4 |
| 7b | **CHOOSE** (doctor + slot select by number/name) + **CONFIRM** gate + **`book_appointment`** write tool (`confirm_required` guard); full booking flow end-to-end | Flow-engine §3 |

**Next:** Step-8 — Admin CRUD APIs (intent/tool/flow create/update/enable) so the UI (Step-9) can manage config.
