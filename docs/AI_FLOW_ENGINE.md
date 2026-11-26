# HealthConnect AI — Flow Engine (raw architecture)

> **Maqsad:** ek *generic, config-driven* engine. Intent detect ho → uska **DB-defined flow** step-by-step
> chale → zaroorat pe **tools** call ho → **slots** bharein (session/tool/user/LLM-suggest) → **confirm** →
> action. Sab **UI se manage** (intent banao, flow/step define karo, tools alag banao aur flow me add karo).
> Har run ek **RUN_ID** se **audit + trace**. AI pe **kam depend** — engine pehle, AI sirf zaroorat pe (token bachat).

Yeh doc *end-state* ka naksha hai. Banayenge **neeche se upar, ek-ek brick** (end me build-order).

---

## 1. Tables (kaun-kaun)

Do hisse: **definition** (admin/UI banata) aur **runtime** (execution + audit).

### Definition (config — UI se bharega)
| Table | Columns (raw) | Kaam |
|---|---|---|
| `ai_intent` | id, **name** (unique), description, enabled | Intent **catalog** (label + meaning). Classifier prompt isi se banega. |
| `ai_flow` | id, **intent_id** (FK), version, **definition_json** (JSON), enabled | Ek intent ka **flow** = ordered steps, JSON me. Versioned. |
| `ai_tool` | id, **name** (unique), description, **input_schema** (JSON), **output_schema** (JSON), **handler_type** (CODE/HTTP/SQL), **handler_ref**, enabled | **Tool registry**. Tool kya maangta (input) + kya deta (output) + kaun chalaata (handler). |

### Runtime (engine likhta — audit/trace)
| Table | Columns (raw) | Kaam |
|---|---|---|
| `ai_flow_run` | **id = RUN_ID**, intent_name, user_id, status, **slots_json** (abhi tak bhare slots), started_at, ended_at | Ek execution = ek row. `slots_json` = current state ("dobara na poochho" isi se). |
| `ai_flow_step` | id, **run_id** (FK), step_no, step_name, step_type, tool_name, **input_json**, **output_json**, status, message, created_at | **Audit**: har step = ek row. RUN_ID se poora safar trace. |

> **Note:** `ai_model` (already bana) + `purpose` column (aage) alag se model routing sambhaalta.

---

## 2. Intent: abhi hardcode ya DB?

| Kab | Kahan | Kyun |
|---|---|---|
| **Step-2 (abhi)** | **enum (hardcoded)** | Sirf **routing/branching** seekhna. 4 intent, koi flow nahi — table abhi faayda kam, complexity zyada. |
| **Step-3 se** | **`ai_intent` table (DB)** | Naya intent/enable-disable bina recompile. Classifier prompt DB list se. |

Yaani Step-2 enum se prove karenge, phir **turant DB** pe le jayenge. (Table design upar — raasta clear.)

---

## 3. Flow definition (JSON) — input/output

Ek intent = ek JSON (`ai_flow.definition_json`). **Overall input** = user prompt + session (patientId).
**Overall output** = final result (appointment booked). Beech me **slots** accumulate hote hain.

```json
{
  "intent": "BOOK_APPOINTMENT",
  "steps": [
    { "slot": "symptom",   "source": "USER",        "askIfUnknown": "Aapko kis tarah ki problem hai?" },
    { "slot": "specialty", "source": "LLM_SUGGEST",  "from": "symptom",
      "optionsFrom": "list_specialties", "confirm": true },
    { "slot": "date",      "source": "USER",         "askIfUnknown": "Kis din?" },
    { "slot": "doctor",    "source": "TOOL", "tool": "find_doctors",     "needs": ["specialty","date"], "present": "choice" },
    { "slot": "timeSlot",  "source": "TOOL", "tool": "get_availability", "needs": ["doctor","date"],     "present": "choice" },
    { "type": "CONFIRM",   "summary": "Dr. {doctor}, {date} {timeSlot} — book karu?" },
    { "type": "TOOL", "tool": "book_appointment", "needs": ["doctor","date","timeSlot"] }
  ]
}
```

- **slot step** → ek field bharna (source se).
- **tool step** → tool chalana (slots → tool input).
- **CONFIRM** → write se pehle user haan.
- Naya flow = naya JSON. **Code nahi.**

---

## 4. Slots & sources (dobara na poochho)

Har slot par ek **source** tag — engine pehle sasta/safe source try kare, user se **sirf** genuinely uska poochhe.

| Source | Kahan se | Engine |
|---|---|---|
| `SESSION` | login (patientId) | kabhi na poochho |
| `USER` | user se | natural bhasha me poochho (LLM phrase kare) |
| `TOOL` | tool output (availability) | tool chalao → options → **choice** do |
| `LLM_SUGGEST` | LLM infer (symptom→specialty) | **suggest → user confirm** (fact nahi, proposal) |

> **Safety rule:** LLM jo *infer* kare woh **proposal** hai — **confirm hone tak** use nahi. Aur LLM_SUGGEST hamesha
> **real DB list** (`optionsFrom`) se grounded — hallucination rok.

---

## 5. Tool kaise call hoga — **ToolExecutor gate**

Yeh core hai. Step bola `tool: "get_availability"` → engine yeh karega:

```
1. ai_tool row load (input_schema, output_schema, handler_type, handler_ref)
2. MAP: current slots → tool input   (slots.doctor,slots.date → {doctorId, date})
3. VALIDATE input vs input_schema     (missing/galat → pehle wo slot bharo, call MAT karo)
4. AUTHZ: yeh user is tool/resource ka haqdaar? (central security reuse)
5. RUN handler:
      CODE → Spring bean (name se registry) → existing service (PORT ke through)
      HTTP → external/MCP endpoint (aage)
6. VALIDATE output vs output_schema → slot me daalo / choice dikhao
7. AUDIT: ai_flow_step row (input_json, output_json, status) with RUN_ID
```

**Dhyaan:** tool ko **engine** call karta (validated, mapped input ke saath) — LLM seedha nahi. LLM *decide/extract*
karta hai, **engine execute** karta (safety + audit).

### Tool handler (CODE) — mapping
```
interface ToolHandler {
    String name();                       // ai_tool.name se match
    Object execute(ToolInput input);     // existing service ko PORT se call
}
```
Spring saare `ToolHandler` beans ko `Map<name, handler>` me inject karta. Engine: `handlers.get(toolName).execute(input)`.
- **Naya tool (existing capability)** → nayi handler bean + ek DB row.
- Handler **existing `AppointmentService`/port** ko call karta → AI module **loosely coupled** (ports/adapters), kal alag karna aasan.

---

## 6. Run lifecycle (RUN_ID se trace)

```
user prompt
  │
① AI 1st call → intent + jo slots prompt me hain (pre-fill)
  │
② ai_flow_run banao → RUN_ID (slots_json = pre-filled)
  │
③ ai_flow.definition_json load → steps
  │
④ har step:
     slot bhara? skip
     SESSION/TOOL se milega? bharo
     LLM_SUGGEST? suggest→confirm
     USER-owned bacha? poochho (LLM phrase)
     tool step? ToolExecutor gate (§5)
     → har step: ai_flow_step audit (RUN_ID)  +  slots_json update
  │
⑤ CONFIRM → final tool (book) → run status COMPLETE
```

- **Audit (DB, full)** = har step row — insaan trace kare.
- **LLM context (compact)** = sirf `slots_json` + last question — raw log LLM ko nahi (token/clarity).
- Logs me `[FLOW·ai][RUN_ID][L#]` — ek id se poora safar.

---

## 7. Component architecture (raw)

```
                         ┌───────────────────────────────┐
HTTP  →  AssistantController →      AiOrchestrator        │  (generic engine)
                         │   (flow padho, step chalao)    │
                         └──┬───────┬────────┬────────┬───┘
                            │       │        │        │
                  IntentClassifier  │   SlotFiller    │   Auditor (flow_run/step)
                     (AI: intent)   │ (source resolve)│
                            │       │        │
                     ModelGateway   │   ToolExecutor ──→ ToolHandler(s) ──→ Port ──→ existing
                   (DB model/key)   │   (gate §5)                          (adapter)  AppointmentService...
                                 PromptLibrary (AiPrompts)
```

Packages (plan skeleton se): `web, orchestration, intent, prompt, model, tool, flow, access(port/adapter), observe`.

---

## 8. UI se kitna aasan

| UI screen | Admin kya kare | Code chahiye? |
|---|---|---|
| **Intents** | naam + description + enable | ❌ no-code |
| **Tools** | naam, input/output schema, **handler chuno** (backend registered CODE handlers me se) | handler **pehle se** hona chahiye |
| **Flows** | steps add/order, har step: slot (source) ya tool (slots→input map) ya confirm → **JSON ban ke save** | ❌ no-code |

- **Existing tools se naya flow** → **poora no-code** (sirf JSON config).
- **Bilkul nayi capability** (naya tool handler) → ek chhoti backend bean (ek baar), phir UI se reuse.
- "Intent banao → flow/steps define karo → tools alag banao, flow me use ho to add karo" = **exactly yahi**. ✅

---

## 9. Build order (neeche se upar)

| Step | Kya | Table/Code |
|---|---|---|
| **2 (ab)** | **enum branching + dummy reply** (routing prove) | `Intent` enum + `IntentRouter` (switch) |
| 3 | intent DB me | `ai_intent` + classifier prompt DB se |
| 4 | RUN_ID + audit | `ai_flow_run`, `ai_flow_step` + MDC log |
| 5 | tool registry + **ToolExecutor gate** | `ai_tool` + `ToolHandler` + 1 read tool (`find_doctors`) |
| 6 | flow definition JSON + **generic engine** | `ai_flow` + `AiOrchestrator` + `SlotFiller` |
| 7 | slot-filling (USER/TOOL/LLM_SUGGEST + confirm) | SlotFiller full + guardrails |
| 8 | model routing | `ai_model.purpose` + fallback |
| 9+ | Admin UI (intent/tool/flow builder) | FE |

**Ek step = ek nayi cheez.** Har step ke baad `mvn test` green + test karke aage.
