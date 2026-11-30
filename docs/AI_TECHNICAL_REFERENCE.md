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
| `admin` | admin CRUD APIs (intent/tool/flow manage) — UI iske upar | ✅ |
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
- **`FlowLlm`** — engine ka LLM helper: **`pick()`** (options real list me se best label, grounded, symptom se)
  + **`phrase()`** (question ko natural reword) + **`choose()`** (free-text reply ko options ke against
  AI samjhe — jab keyword match fail ho: "thik hai pehla wala", typo, etc.). Sab **fallback** ke saath
  (model na ho/fail → pick=first, phrase=original). phrase ab **ASK + SUGGEST** questions aur
  "nahi mila/samajh nahi aaya" re-ask leads pe — har baar **alag/natural**, scripted nahi (suggested naam +
  option list verbatim, LLM sirf wording badalta). Flow ka question = fallback, AI primary.

### support
- **`Placeholders`** — `{{name}}` / `{name}` fill util (flow + HTTP tool).
- **`DateResolver`** — "tomorrow/kal/aaj/parso", ISO, DD/MM/YYYY, aur **month-name** ("29 nov", "nov 30",
  "29 november 2026", "29th nov", "on 30 nov") → real `YYYY-MM-DD` (no-year → future year assume). ASK step
  `format:"date"` pe engine normalize karta — tool ko hamesha valid date.

### admin (CRUD APIs — UI ke liye)
- **`AdminIntentController` / `AdminIntentService`** — `/api/v1/ai-admin/intents` CRUD (list/create/update/delete).
- **`AdminToolController` / `AdminToolService`** — `/api/v1/ai-admin/tools` CRUD. Soft-delete (is_deleted).
- **`AdminFlowController` / `AdminFlowService`** — `/api/v1/ai-admin/flows` CRUD. Create/update pe
  **FlowValidator** se steps JSON check. **Step order = JSON array order** (reorder = flow reorder).
- **`FlowValidator`** — save se pehle: valid JSON + non-empty `steps` + har step ka type+required fields +
  referenced tool (TOOL.tool / SUGGEST.optionsTool) **exist** karta. Galat → 400 (saari errors), engine tak nahi pahunchta.
- **`IntentRequest` / `ToolRequest` / `FlowRequest`** — create/update bodies.
- **Security:** `/api/v1/ai-admin/**` → segment `ai-admin` → **SETTINGS** module → **admin-only** (existing
  admins ko already hai, re-seed nahi; patient/doctor ko nahi).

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

### tool (registry + gate) — config-driven, standard structure
- **`AiTool`** — `ai_tool` table: name, description, **type (API/SQL)**, base_url, endpoint (`{name}`
  placeholders), http_method, **sql_text**, **input_schema/output_schema = standard JSON Schema**,
  **result_path**, confirm_required. **Poori definition DB me** — koi URL/SQL code me nahi.
- **`AiToolRepository`** — `findByNameAndEnabledTrue` + `existsByName` (flow validation).
- **`AiToolDataInitializer`** — API tools (new format): `list_specialties`, `find_available_doctors`
  (GET, url query `{name}`), `book_appointment` (POST, body = inputs, confirm_required).
- **`ToolExecutor`** — **gate**: load → required check (JSON Schema `required`) → **confirm-guard** →
  **type pe branch** (API → HttpToolExecutor, SQL → SqlToolExecutor) → `ToolResult` (never throws).
- **`HttpToolExecutor`** — API tool: GET → url `{name}` inputs se bharo (query url me); POST → inputs
  (minus `__`) = JSON body; `CoreApiClient` se call; `result_path` se useful data. Hardcode kuch nahi.
- **`SqlToolExecutor`** — SQL tool: admin ki query (`:name` inputs se bind) — **read-only** (sirf
  SELECT/WITH, koi write keyword nahi) — rows deta.
- **`ToolResult`** — record: `ok` + `output` + `message`.
- **Tool test:** `POST /api/v1/ai-admin/tools/{id}/test` body=inputs → gate se chalaa ke result.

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
| `ai_flow_run` (+cols) | flow-state: slots_json, current_step, awaiting_slot/type, **state_json** (readable trace: trigger/status/step/slots) |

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
| 8a | **Admin CRUD APIs** (`/api/v1/ai-admin/intents`, `/tools`) — list/create/update/delete, admin-only (SETTINGS) | Flow-engine §8 |
| 8b | **Admin flows CRUD** (`/ai-admin/flows`) + **FlowValidator** (steps JSON validate + tool refs exist) | Flow-engine §8 |
| 9a | **Admin UI (FE)**: Intents + Tools list/CRUD screens (AntD), nav "AI Assistant", SETTINGS-gated | FE |
| 10a | **Tool model → standard**: type API/SQL + JSON Schema input/output + `result_path`; `SqlToolExecutor` (read-only); **tool test API**; existing tools migrated | Flow-engine §5 |
| 10b | **FE tool full-page editor** (`/ai/tools/:id`): left config / right JSON-Schema (CodeMirror) + **Test panel** (payload → run → result); list navigates to editor | FE |
| 10c | **FE intent 3-step wizard** (`/ai/intents/:id`): Details → **visual Flow builder** → Review (preview + live chat test) + **JSON validation** | FE |
| 10d | **Two-pane flow builder** (left step list / right inline `StepEditor`, arrows reorder) + **AI question phrasing** (`FlowLlm.phrase`: ASK question natural, flow question = fallback) | FE + Flow-engine §Appendix B |

| 11 (A+D) | **DateResolver** (ASK `format:date` → real date; fixes "tomorrow" cascade) + **empty-choose guard** (tool khali → saaf message, loop nahi) | robustness |
| 11 (C) | **Deflection** ("ap batao / koi bhi / pata nahi" → SUGGEST accepts suggestion, CHOOSE picks first); phrases not bare words ("koi aur batao" still re-asks) | robustness |
| 11 (B) | **Slot pre-extraction**: `FlowLlm.extract` pehli prompt se ASK slots (symptom/date) nikaale → pre-fill → dobara na poochhe (date normalized; CONFIRM galat extraction pakad le) | robustness |
| 11 (phrasing) | SUGGEST question + re-ask leads bhi AI-phrased (har baar natural, scripted nahi) | UX |

| 11 (polish) | **Tool trace** (`tool X OK/FAILED: reason` in log + ai_flow_step) + **DateResolver** particle-strip ("kal ka", "27 nov ko", "for tomorrow") + **GENERAL chat** concise/hospital-only (no essays) | robustness |
| v2 Phase 1a | **Lean `state_context`**: naya `StateContextBuilder` (pure, unit-tested) flow steps + slots se readable state banata — `intent/trigger/status/awaiting{key,type,index}/steps[]{key,type,status,value,source,error}/missing[]`; bada tool output summarise (`"N items"`), store nahi. Column `state_json` → `state_context` (`AiFlowRun`); `AiRunRecorder` guard `"slots"`→`"steps"`. Engine logic untouched (safe). | [AI_FLOW_V2_PLAN](AI_FLOW_V2_PLAN.md) |
| v2 Phase 1b | **`ai_flow_step` table + audit plumbing removed**: `AiFlowStep`/`AiFlowStepRepository`/`AiStepRecord` deleted; `AiRunRecorder.recordStep` + `FlowRunStore.recordToolStep` + orchestrator CLASSIFY/ROUTE audit gaye. Tool **fail ab `slots.__errors[key]`** me → builder us step ko `status:FAILED` + `error` dikhata. Migration: `DROP TABLE ai_flow_step`. _(Defer: 4 working-state columns + `slots_json` → Phase 4.)_ | [AI_FLOW_V2_PLAN](AI_FLOW_V2_PLAN.md) |
| v2 Phase 2 | **Ek row per conversation**: table → **`ai_session`** + `session_id` + `chat_log`. `startRun(sessionId,question)` row reuse/create; `FlowRunStore.currentRunId/appendChat` (transcript window 30). `AiOrchestrator.handle(question, sessionId)` resume-or-new usi row me + chat append. Controller **`X-Ai-Session-Id` header** (runId gaya). FE: `crypto.randomUUID()` per chat + header + **New chat** button. Migration: `DROP TABLE ai_flow_run`. | [AI_FLOW_V2_PLAN](AI_FLOW_V2_PLAN.md) |
| v2 Phase 3 | **Source tracking**: `AiFlowEngine.markSource` → `slots.__sources` (`prompt` = AI prefill, `user` = asked); builder step pe `source` dikhata (`prompt`/`user`/`tool`). State_context se pata chale AI ne kitne prefill kiye vs poochhe. No migration. | [AI_FLOW_V2_PLAN](AI_FLOW_V2_PLAN.md) |
| v2 Phase 4 | **Options fresh rebuild + write-once**: `optionList/toolStepFor/runToolList/currentStep` — SUGGEST/CHOOSE options ab stored copy ke bajaye fresh (CHOOSE slot khaali → backing TOOL re-run). `__suggestOptions`/`__chooseOptions` duplicate store band (resume step se config padhta). `runTool` write-tool (inputs me `__confirmed`) ko output hone par skip → double-book safety. Foundation for Phase 5 revision. No migration. | [AI_FLOW_V2_PLAN](AI_FLOW_V2_PLAN.md) |
| v2 Phase 5a | **"Don't assume" fix**: `matchByLabel` blank needle (`contains("")`) ab `null` (NONE pe pehla option auto-pick nahi hota). `INTERPRET_CHOICE` prompt explicit NONE for question / "aur koi hai" / unclear. Non-selection → specialty list dikhe + re-ask, value assume nahi. No migration. | [AI_FLOW_V2_PLAN](AI_FLOW_V2_PLAN.md) |
| v2 Phase 5b | **Mid-flow REVISION**: naya `FlowSlots` (pure: `keyOf`/`indexOfStepKey`/`clearFrom`, unit-tested; builder bhi use karta). `FlowLlm.detectRevision` + `AiPrompts.DETECT_REVISION` → LLM batata kaunsa slot + naya value. `AiFlowEngine.tryRevision` (resumeSuggest/Choose/Confirm me gate) → `clearFrom(target)` + value re-match (engine, hallucinate nahi) + cursor jump → continue, cancel nahi. `PHRASE_QUESTION` Hinglish-pinned. "no Rahul"/"doosri date"/confirm-pe-change sab kaam. No migration. | [AI_FLOW_V2_PLAN](AI_FLOW_V2_PLAN.md) |
| v2 Phase 5c | **Mid-flow DOUBT (off-topic)**: `FlowLlm.answer` (GENERAL_CHAT, empty on no-model) + `AiFlowEngine.answerDoubt` → short jawab + wahi sawaal dobara, flow paused. resumeSuggest/Choose: answer+revision fail → doubt. resumeConfirm: not-yes → revision? → `isCancel` (exact no/nahi/cancel + phrases)? cancel : doubt+re-confirm (ab har not-yes cancel nahi karta). No migration. | [AI_FLOW_V2_PLAN](AI_FLOW_V2_PLAN.md) |
| v2 Phase 6 | **Empty-list guided re-ask**: `FlowSlots.previousSlotStepIndex` + `AiFlowEngine.handleEmptyOptions` — CHOOSE options khaali → complete nahi; nearest upstream slot (`clearFrom`+cursor) dobara poocho friendly note ke saath, flow AWAITING. Tool-backed → "koi doctor nahi"; nested → "slot nahi". No migration. | [AI_FLOW_V2_PLAN](AI_FLOW_V2_PLAN.md) |
| v2 polish | **CHOOSE question ab AI-phrased** (`pauseChoose` → `flowLlm.phrase`) — doctor/time list scripted nahi lagti. `YES_PHRASES` me typo tolerance (`goahed`, `go ahed`, `aage badho`) — "ok goahed" ab accept, deflection nahi. No migration. | — |
| v2 Phase 7a | **Terminal flow → naya row**: `AiRunRecorder.startRun` sealed flow (COMPLETED/FAILED + state me `"steps"`) ko reuse nahi karta — naya row (booking record preserve); general row reuse. "book again" ab overwrite nahi. **AI-yes**: `FlowLlm.isAffirmative` + `AiPrompts.IS_AFFIRMATIVE` — resumeConfirm me `isYes` fail → AI decide (typo/koi phrasing), list maintain nahi. No migration. | [AI_FLOW_V2_PLAN](AI_FLOW_V2_PLAN.md) |
| v2 tool-schemas | **Tool output schemas accurate** (seed): `list_specialties` (id/name/description), `find_available_doctors` (doctorId/name/qualification/consultationFee/slots/occupiedSlots), `book_appointment` (id/doctorName/appointmentDate/startTime/status… createdAt/updatedAt chhode) — result_path ke baad wali item shape, taaki UI step pe fields suggest kar sake. Migration: `DELETE FROM ai_tool`. | — |
| v2 generic-msgs | **Fallback messages config-driven**: `FlowStep` me `onEmpty`/`onError` (TOOL/CHOOSE) + `onCancel` (CONFIRM). `AiFlowEngine.emptyMessage` backing-tool ka onError(fail)/onEmpty, warna CHOOSE ka onEmpty, warna generic `EMPTY_DEFAULT` → AI-phrase. Confirm cancel → `onCancel` ya `CANCEL_DEFAULT`. 3 hardcoded booking-strings hataaye (engine ab domain-neutral). Seed flow me example messages. Migration: `DELETE FROM ai_flow` + restart (naye flow ke liye). FE StepEditor me fields expose karna = follow-up. | — |
| v2 fix | **Skip-slot loop fix**: revision (`tryRevision`) aur empty-re-ask (`handleEmptyOptions`) ab cursor ko `target+1`/`back` ke bajaye **0** set karte — `runSteps` filled skip karke pehle MISSING slot pe rukता hai. Pehle later slot (date) set karke cursor aage jump hota tha, **unset specialty skip** → `find_available_doctors` null specialty se empty → date baar-baar poochta (loop). | — |
| v2 Phase 7b | **Cross-run memory**: `repo.findFirstBySessionIdAndIdLessThanOrderByIdDesc` + `FlowRunStore.priorSlots` (pichle run ke scalar slots). `FlowLlm.carryOver` + `AiPrompts.CARRY_OVER` → LLM decide carry vs drop. `AiFlowEngine.start`→`memoryPrefill` (symptom/specialty/date carry, CHOOSE doctor/time fresh). "ab doctor badal do" → context carry + doctor re-pick. Session = `session_id` grouping (2-level: session + per-run row). No migration. | [AI_FLOW_V2_PLAN](AI_FLOW_V2_PLAN.md) |

> **Important (data):** date normalize tabhi hoga jab flow ke date ASK step pe **`format:"date"`** ho. Purana
> flow (bina format) → `DELETE FROM ai_flow` → restart (re-seed) ya admin UI se date step pe "Normalize: Date".

| 11 (robust+trace) | Robust **yes** (multi-word: "ok goahead/go ahead/chalo"), SUGGEST tries **named specialty first** then yes/defer; orchestrator **RESUME/NEW log** (runId thread dikhe); `ai_flow_run.state_json` trace column | robustness |

| 11 (AI interpret) | SUGGEST/CHOOSE reply ab **hybrid**: deterministic (number/exact/yes) pehle, na mile to **AI interpret** (`FlowLlm.choose`) — user kuch bhi natural bole, samajh le | robustness |

| 11 (test+trace) | **Tool test as patient** (`TokenOverride` thread-local; `__token` in test body) + `state_json` **never null** (recorder writes basic trace for non-flow runs) | testing/debug |

**Debug a failed step:** `ai_flow_step` row (`TOOL:x` → `FAILED <reason>`), `ai_flow_run.state_json` (trigger/status/step/slots), console `[FLOW·ai]` (RESUME/NEW, tool OK/FAILED), tool-test Result panel.

**Next:** re-ask-date on empty-doctors, per-flow phrasing toggle, patient chat widget, admin run-trace viewer.
