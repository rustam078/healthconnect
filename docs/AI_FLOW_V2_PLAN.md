# AI Flow v2 — Implementation Plan

**Goal:** HMS ke config-driven flow engine ko ility-ai jaisa "asaan" banana — ek context-holding LLM front door + deterministic gap-filler engine — taaki user beech flow me kuch bhi bole (revision / doubt / date-change) to flow na tootе, context na khoye.

**Architecture:** Main LLM = front door (intent detect + slot prefill + mid-flow message interpret). Engine = deterministic gap-filler (missing slot ek-ek karke poochta, tool chalata). Ek `ai_session` row poori conversation bhar update hoti hai (naya row nahi). Tool outputs store nahi hote — read-only option-tools zaroorat pe dobara chalte hain; sirf chuni hui scalar values persist hoti hain.

**Tech Stack:** Spring Boot 4 / Java 21 / Spring AI (ChatClient) / MySQL / Jackson 3. Frontend: React 19 + AntD 6 (assistant chat widget).

## Global Constraints

- Commit/push NAHI — sirf `git add` (created/changed files). Kabhi stage na karein: `application.properties`, `application-local.properties`, `package.json`, `package-lock.json`, `tsconfig.json`.
- 203 backend tests green rehne chahiye; FE build + lint clean.
- SQL tools read-only; AI module core ko sirf HTTP tools se call kare (CoreApiClient boundary) — core API me AI-specific prose NA daalein.
- Seeder sirf khaali table seed karta hai → schema/definition badle to user `DELETE FROM` / `DROP TABLE` + restart karega.
- Har phase ke baad `docs/AI_TECHNICAL_REFERENCE.md` update.
- Code live likha jayega phase shuru hone par (TDD: test pehle), poora code yahan pre-nahi likha.

---

## Locked Design (reference)

**`ai_session` (ek conversation = ek row, update hoti rehti):**

| Column | Kaam |
|---|---|
| `id` | PK |
| `session_id` | conversation key — same row dhoondhne/update ko |
| `intent_name` | kaunsa intent (quick filter) |
| `status` | STARTED / AWAITING / COMPLETED / FAILED (quick filter) |
| `state_context` (TEXT) | lean live-state JSON (neeche) |
| `chat_log` (TEXT) | alag: poora user+ai transcript (append-only) |
| `created_at` / `updated_at` | BaseEntity |

**`state_context` JSON (lean, har turn LLM ko jaata):**

```json
{
  "intent": "book_appointment",
  "trigger": "<user ka pehla prompt>",
  "status": "AWAITING",
  "awaiting": { "key": "specialtyId", "type": "SUGGEST", "index": 1 },
  "lastAsked": "<abhi AI ne jo sawaal poocha>",
  "steps": [
    { "key": "symptom", "type": "ASK", "status": "DONE", "value": "headache", "source": "prompt", "error": null },
    { "key": "specialtyId", "type": "SUGGEST", "status": "PENDING", "value": null, "source": null, "error": null }
  ],
  "missing": ["specialtyId", "doctorId", "startTime", "__confirmed", "book_appointment"]
}
```
- step `status`: `PENDING → DONE / FAILED`. `source`: `prompt` (AI ne nikala) / `user` (poocha) / `tool`.
- TOOL step `value` = chhota summary (jaise `"0 doctors"`), poora output nahi.
- `missing` = `steps` se derived (PENDING wale), readability ke liye saath likhte hain.

**Behaviours (locked):**
1. **Prefill:** start pe LLM trigger (+ memory) se jitne slot mil sakein bhar deta (`source:"prompt"`).
2. **Revision:** awaiting ka valid jawab nahi → LLM re-extract (purane slots + naya prompt) → merge → badle slot ke downstream clear → cursor us step pe wapas → continue.
3. **Off-topic doubt:** LLM jawab deta, flow paused rehta, `lastAsked` dobara poochta.
4. **Empty list:** option-tool khaali (`data:[]`) → FAIL nahi; friendly message + upstream slot (date/specialty) re-ask; status AWAITING.
5. **Read-only re-run:** option-dene wale GET tools zaroorat pe dobara chalte; write tool (book) sirf ek baar.
6. **Cross-run memory:** pichli session ka summary + recent chat agli turn ke intent+prefill LLM ko milta.

**LLM context window (har LLM call pe):** LLM ko hamesha `state_context` (**poora**) + `chat_log` ke **sirf aakhri kuch turns** (window, jaise last 5–10) jaate hain — **poora transcript nahi**. Isse prompt chhota + sasta rehta, aur purane shor se hallucination risk kam.

**Session id (header + nayi chat):**
- Har assistant chat request **header** me `sessionId` bhejta hai (jaise `X-Ai-Session-Id`).
- **Nayi chat open** hone par FE ek **naya `sessionId`** banata hai (UUID) aur usi chat bhar reuse karta — tab tak backend wahi `ai_session` row update karta.
- Naya sessionId = nayi conversation = naya row; purani session apne aap alag rehti.

---

## Phases (har ek alag "Step", independently testable)

### Phase 1 — `state_context` + `ai_flow_step` hatao  _(do safe sub-steps me kiya)_
**Kyun:** Observability win + table kam. Do sub-steps taaki risk kam.

**Phase 1a — DONE ✅ (lean `state_context` likho, kuch hatao mat):**
- Create: `ai/flow/StateContextBuilder.java` (pure, unit-tested) — flow steps + slots se lean state: `intent/trigger/status/awaiting{key,type,index}/steps[]{key,type,status,value,source,error}/missing[]`; bada output summarise (`"N items"`).
- Modify: `AiFlowRun.java` — column `state_json` → `state_context`. `FlowRunStore.persist` builder se likhe. `AiRunRecorder` guard `"slots"`→`"steps"`.
- Engine logic untouched. 205 tests green.

**Phase 1b — DONE ✅ (`ai_flow_step` + audit plumbing hatao; tool error state_context me):**
- Delete: `AiFlowStep.java`, `AiFlowStepRepository.java`, `AiStepRecord.java`.
- Modify: `AiRunRecorder` (recordStep gaya, stepRepository gaya), `FlowRunStore` (recordToolStep gaya), `AiOrchestrator` (CLASSIFY/ROUTE audit gaya), `AiFlowEngine` (tool fail → `slots.__errors[key]`), `StateContextBuilder` (error → step `status:FAILED` + `error`).
- 206 tests green.
- **Migration:** user `DROP TABLE ai_flow_step;` + restart (orphan `state_json` column bhi `DROP COLUMN` kar sakte).

**DEFER → Phase 4 ke saath:** `question/current_step/awaiting_slot/awaiting_type` columns + `slots_json` hatana. Kyun: engine ko working-state chahiye aur `slots` abhi bhi bade outputs + control keys (`__suggestOptions` etc.) rakhta; Phase 4 (read-only re-run) me slots chhota hoga, tab yeh merge/removal clean hoga.

### Phase 2 — Ek row per conversation (`ai_session`) + `chat_log` — DONE ✅
**Kyun:** "2 rows / context lost" fix; transcript store.

**Jo bana:** Table `ai_flow_run` → **`ai_session`** (`@Table`); naye columns `session_id` + `chat_log`. `AiFlowRunRepository.findFirstBySessionIdOrderByIdDesc`. `AiRunRecorder.startRun(sessionId, question)` **row reuse/create** (ek row per session). `FlowRunStore.currentRunId()` + `appendChat()` (transcript, last 30 turns window). `AiOrchestrator.handle(question, sessionId)` — session se resume ya naya turn usi row me; har turn chat append. Controller **`X-Ai-Session-Id` header**; `HandleRequest` se `runId` gaya. FE: `crypto.randomUUID()` per chat + header; **"New chat"** button naya sessionId deta. _(Pragmatic: Java class naam `AiFlowRun` wahi rakha — sirf table + behaviour badla; rename baad me optional.)_
**Migration:** ddl `ai_session` table bana dega; purana `DROP TABLE ai_flow_run;` + restart. Backend 206 green; FE lint+build clean.


**Files:**
- Rename: `ai/observe/AiFlowRun.java` → `AiSession.java` (table `ai_session`); add `session_id`, `chat_log` (TEXT).
- Modify: repository — `findActiveBySessionId(...)`; naya row tabhi jab us `session_id` ka koi ACTIVE row na ho, warna wahi update.
- Modify: assistant controller — `sessionId` **header** se padho (jaise `X-Ai-Session-Id`); har turn usi row ko load/update.
- Modify: `ai/flow/FlowRunStore.java` — session-keyed load/save; har turn `chat_log` me `{user, ai}` append.
- Modify: FE assistant chat (widget + `features/ai/aiAdminApi.js` / hook):
  - nayi chat open hone par **naya `sessionId` (UUID)** generate karo, chat bhar reuse.
  - har request ke **header** me `X-Ai-Session-Id: <sessionId>` bhejo.
- Add: LLM ko context dete waqt `chat_log` se **window** (last N turns) lene wala helper — poora log nahi (upar "LLM context window" dekho).

**Test:** tests green. Manual: ek booking me conversation bhar **ek hi** `ai_session` row update ho; `chat_log` me saare turns; nayi chat = naya sessionId = naya row.
**Dependency:** FE header `X-Ai-Session-Id` + new-chat UUID (is phase me add).

### Phase 3 — Start pe LLM prefill + **source tracking** — DONE ✅
**Kyun:** Prefill pehle se kaam kar raha tha (preExtract ASK slots nikalta); ab `state_context` me dikhe **AI ne kitne prefill kiye (`prompt`) vs kitne poochhe (`user`)**.

**Jo bana:** `AiFlowEngine.markSource()` deterministic `slots.__sources` me record karta — preExtract → `prompt`, resumeAsk/resumeSuggest/resumeChoose → `user`. `StateContextBuilder` `__sources` padh ke step pe `source` dikhata (`prompt`/`user`/`tool`). Unit test added. 207 tests green. _(Koi migration nahi — `__sources` slots me rehta.)_
**Manual verify:** "sar me dard, consultant chaiye today" → `state_context` me symptom+date `status:DONE, source:prompt`; jo poocha gaya woh `source:user`; tool output `source:tool`.

### Phase 4 — Options fresh rebuild + write-once — DONE ✅ (pragmatic)
**Kyun:** Revision (Phase 5) + empty-list (Phase 6) ka foundation; duplicate option-list bloat hatao.

**Jo bana (`AiFlowEngine`):**
- `optionList(flow, step, run, slots)` — options **fresh**: SUGGEST → options-tool; CHOOSE → jis slot se padhta woh **khaali to backing TOOL step dobara chalaye** (`toolStepFor`/`runToolList`). `currentStep()` resume pe step config deta.
- `__suggestOptions`/`__chooseOptions` + context keys **store band** — resume ab **step se** (labelKey/valueKey/slot/labelInto/pickInto) padhta. Duplicate list bloat gaya. (Store rehta: `suggested` scalar, chuni value, `doctorName`, `pickedDoctor`.)
- **Write-once**: `runTool` write-tool (jiske inputs me `__confirmed`) ko skip kare agar output already hai → double-book nahi.
- 207 tests green. _(Koi migration nahi.)_

**Pragmatic:** `doctors` (tool output) abhi bhi working-state me (reuse); CHOOSE khaali hone par hi re-run. Poora-strip nahi — par Phase 5 revision pe clear karega → fresh re-run.
**Manual verify:** poora booking chale (specialty→doctor→time→confirm→book); state_context me options duplicate nahi.

### Phase 5 — Re-interpret gate (don't assume / REVISION / OFF_TOPIC) — sub-steps
**Kyun:** Mukhya behaviour — value assume na kare; beech me doctor/date badlo; doubt pucho.

**Phase 5a — "Don't assume" at SUGGEST/CHOOSE — DONE ✅:**
- Bug 1: `matchByLabel` blank needle (`label.contains("")` har label pe true) → LLM NONE ("") pe **pehla option auto-pick**. Fix: blank needle → `null`.
- Bug 2: `INTERPRET_CHOICE` prompt ab explicit — question / "aur koi hai" / "ye kya hai" / unclear → **NONE** (guess nahi).
- Non-selection pe resumeSuggest **list dikhata** + re-ask (neutral wording), value set nahi karta.
- 207 green. _(Fixes: "aur koi speciality hai" → specialtyId=1 assume ho raha tha.)_

**Phase 5b — REVISION (change doctor/date) — DONE ✅:**
- Naya **`FlowSlots`** (pure, unit-tested): `keyOf` / `indexOfStepKey` / `clearFrom` (slot + downstream clear, incl. label/pick/source). `StateContextBuilder` bhi `FlowSlots.keyOf` use karta (DRY).
- `FlowLlm.detectRevision(msg, slotLines)` + `AiPrompts.DETECT_REVISION` — LLM batata **kaunsa slot change** + naya value (id khud assume nahi).
- `AiFlowEngine.tryRevision` — resumeSuggest/resumeChoose (deterministic fail hone par) + resumeConfirm (not-"haan") me gate: REVISION → `clearFrom(target)` → naya value set (match) → cursor `target+1` (ya re-ask) → continue. **Cancel nahi.** Named value → engine options re-match (hallucinate nahi).
- `PHRASE_QUESTION` ab Hinglish pe pin (English mix fix). 209 green. _(No migration.)_
- **"no Rahul"** → doctor Rahul, startTime clear, Rahul ke slots dikhe. **"doosri date"** → date + downstream clear → `find_available_doctors` re-run (Phase 4) → fresh. **Confirm pe "change doctor"** → ab cancel nahi, revise.

**Phase 5c — OFF_TOPIC explain-and-reask — DONE ✅:**
- `FlowLlm.answer()` (GENERAL_CHAT, graceful empty). `AiFlowEngine.answerDoubt()` — doubt ka short jawab + **wahi sawaal dobara**, flow **paused** rahe (current_step/awaiting untouched → agla reply continue).
- Wiring: resumeSuggest/resumeChoose me (answer + revision dono fail) → doubt answer + list. resumeConfirm me: not-"haan" → revision? → **`isCancel`** (CANCEL_WORDS exact "no/nahi/cancel" + phrases)? cancel : **doubt answer + confirm dobara**. (Pehle har not-yes cancel karta tha.)
- 209 green. _(No migration.)_
- **"ye kya hai" / "fee kya hai"** mid-flow → AI samjhaye + wahi sawaal; sirf saaf "nahi/cancel" pe hi cancel.

**Manual verify (5a):** AI "General Medicine?" suggest kare → "aur koi speciality hai" → ab **poori specialty list** dikhe (value assume nahi).

### Phase 6 — Empty-list guided re-ask — DONE ✅
**Kyun:** Dead-end / hallucination na ho.

**Jo bana:** `FlowSlots.previousSlotStepIndex` (nearest upstream ASK/SUGGEST/CHOOSE, unit-tested). `AiFlowEngine.handleEmptyOptions` — CHOOSE options khaali → **complete nahi**; upstream slot (`clearFrom(back)` + cursor wapas) dobara poocho friendly note ke saath, flow **AWAITING** rahe. Tool-backed empty → "is din/specialty me koi doctor nahi"; nested (startTime) → "is doctor ke paas slot nahi". Per-turn ek hi tool-run (loop nahi). 210 green. _(No migration.)_
**Verify:** jis date pe doctor nahi → "koi doctor nahi, doosri date?" → nayi date → fresh doctors. Cancel nahi.

**Files:**
- Modify: `ai/flow/AiFlowEngine.java` — option-source tool khaali → TOOL step `value:"0 ..."`, downstream clear, **upstream slot (date/specialty) re-ask**, status AWAITING. (Optional: core se structured `reason` code padho hint ke liye — prose nahi.)
- Modify: `ai/prompt/AiPrompts.java` — "koi doctor nahi" wala phrasing (AI, Hinglish).

**Test:** tests green. Manual: aisi date jahan doctor nahi → "us din koi doctor nahi, doosri date?" → nayi date → list → aage. Cancel nahi hota.

### Phase 7 — Terminal → naya run + cross-run memory
**Kyun:** Booking complete/cancel hone ke baad agla intent naya ho (purana overwrite na ho); aur follow-up ka context rahe.

**Phase 7a — Terminal flow → naya row — DONE ✅:**
- `AiRunRecorder.startRun` ab **sealed flow** (COMPLETED/FAILED + state me `"steps"`) ko reuse NAHI karta — naya row banata (booking record preserve). General (non-flow) row pehle jaisa reuse (proliferation nahi). "book again" ab purani booking overwrite nahi karega.

**Phase 7b — Cross-run memory — DONE ✅:**
- `AiFlowRunRepository.findFirstBySessionIdAndIdLessThanOrderByIdDesc` + `FlowRunStore.priorSlots` — usi session ke **pichle run** ke scalar slots (bade output skip).
- `FlowLlm.carryOver` + `AiPrompts.CARRY_OVER` — LLM decide kare pichle values me se kaunse **carry** karne hain naye message ke hisab se (change wale drop).
- `AiFlowEngine.start` ab: prior run hai → `memoryPrefill` (carry symptom/specialty/date; **CHOOSE doctor/time hamesha fresh**, dates normalise); warna normal `preExtract`. `carryableFields` = ASK/SUGGEST slots only. 210 green. _(No migration.)_
- **"ab doctor badal do"** (booking ke baad) → symptom/specialty/date carry → seedha doctor re-pick. **"koi aur specialty"** → specialty drop. **"book again"** → context carry, doctor/time dobara.

**Polish (saath me) — DONE ✅:** `FlowLlm.isAffirmative` + `AiPrompts.IS_AFFIRMATIVE` — confirm pe deterministic `isYes` fail ho to **AI decide** kare yes hai ya nahi (typo/koi bhi phrasing). `YES_PHRASES` list maintain nahi karni. CHOOSE question ab AI-phrased (scripted nahi).

### Phase 8 (optional) — Step model 6 → 4
**Kyun:** JSON saaf (`ASK+SUGGEST+CHOOSE → COLLECT`). Sirf tab jab baaki stable ho.

**Files:**
- Modify: `ai/flow/model/*` step types; `AiFlowEngine` collection logic; seed flow; FE `StepEditor.jsx` / `FlowBuilder.jsx`.

**Test:** tests green; booking same chale; FE flow builder naye types dikhaye.

---

## Risks / Notes
- **Session key (Phase 2):** FE se stable `sessionId` chahiye — exact wiring phase pe confirm.
- **Audit history trade-off:** `ai_flow_step` hatane se per-attempt history nahi; `chat_log` + step `error` debugging ke liye kaafi.
- **Exact class names:** orchestrator/controller ke actual naam har phase shuru karte waqt confirm karenge.
- Har phase ke baad `AI_TECHNICAL_REFERENCE.md` update.
