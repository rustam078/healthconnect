# 🛤️ AI Agent — Progress & Roadmap (the Journey)

> The **story** of the module: what we've built stage by stage, the real bugs we hit and how we
> fixed them (this is where the best learning is), a map of every important file, and what's still
> left to build. Pairs with **[AI_AGENT_BLUEPRINT.md](AI_AGENT_BLUEPRINT.md)** (the map) and
> **[AI_AGENT_CONCEPTS.md](AI_AGENT_CONCEPTS.md)** (the glossary).

---

## 1. Stages at a glance

```
✅ Stage 1   Foundation: model config, tools CRUD, intents CRUD, admin UI
✅ Stage 1.5 The big clean-up: delete the v2 flow engine, reorganise into feature modules
✅ Stage 2   AI-only agent + conversation memory + chat test UI + token measurement   ← WE ARE HERE
⬜ Stage 3   Context management (compaction at ~80% of the window)
⬜ Stage 4   Intent-Flow engine (the deterministic brain)
⬜ Stage 5   Router: pick AI-only vs Intent-Flow per message; combine both
⬜ Stage 6   Portal integration (patient & doctor portals), productionising
```

---

## 2. What each completed stage achieved

### ✅ Stage 1 — Foundation (the plumbing)
**Goal:** be able to talk to an LLM, and store "tools" and "intents" as data we can edit from a UI.

- **Model config** — `AiModel` row holds the model id (`gemini-3.8-flash`), endpoint and API key;
  `ModelGateway` builds a Spring AI `ChatClient` from it. *The key lives in the DB, never in code.*
- **Tools as data** — `AiTool` entity + `AdminToolService`/`AdminToolController` + the React
  **Tools** pages (list / create / edit / delete). A tool carries a URL, HTTP method, and
  input/output **JSON Schema**.
- **Intents as data** — `AiIntent` + `AiIntentFlow` + their admin APIs and the **Intents** and
  **Flow Builder** React pages.
- **What you learn here:** how Spring AI wraps an LLM, and how to model a "capability" as a
  database row instead of code.

### ✅ Stage 1.5 — The great clean‑up
**Goal:** we had a first, messy "v2 flow engine" that mixed too many ideas. We deleted it to rebuild
cleanly.

- **Deleted ~26 files** of the old v2 engine (`AiFlowEngine`, `AiOrchestrator`, `IntentClassifier`,
  old chat log/observe classes, and their tests). We kept the *idea* (intents + flows as config)
  but threw away the tangled implementation.
- **Reorganised** the whole `ai` package into **feature modules** with layer sub‑folders
  (`intent/`, `tool/`, `conversation/`, `engine/`, `support/`), using `git mv` so history was
  preserved. The compiler guided us to fix every import.
- **What you learn here:** it's healthy to delete code. A clean, well‑named structure is worth more
  than code you're afraid to touch. Also: *refactor in small, compiler‑checked steps.*

### ✅ Stage 2 — The AI‑only agent (current)
**Goal:** a real working assistant that books appointments on its own, remembers the chat, and
**reports how many tokens each turn costs**.

- **The brain** — `AiAgentService` with the **ReAct loop** (think → call a tool → see result →
  repeat, max 5 steps). See the flow in the Blueprint.
- **Memory** — `AiConversation` + `AiConversationMessage` tables, driven by `ConversationStore`.
  Every USER / ASSISTANT / TOOL turn is saved; token counts ride on assistant turns.
- **Tools that work** — `list_specialties`, `find_available_doctors`, `book_appointment` (seeded as
  DB rows).
- **Chat test UI** — `AiChatTestPage.jsx`: a two‑pane chat (session list + conversation), a
  per‑turn token badge, and a box to paste a **patient token** so an admin can test *as* a patient.
- **Multilingual** — the prompt tells the model to reply in the user's language (English / Hindi /
  Hinglish).
- **What you learn here:** how an agent loop really works, how to count tokens, and how to persist a
  conversation so it can resume.

---

## 3. Bugs we hit & how we fixed them  🐞 → ✅  (the real learning)

Each one is written as **Symptom → Root cause → Fix → Lesson** so you can re‑tell the story.

### 3.1 Flow steps wouldn't show in the UI
- **Symptom:** opening a `BOOK_APPOINTMENT` flow crashed / showed nothing.
- **Root cause:** `AiIntentFlow.intent` was a **LAZY** `@ManyToOne`. With `open-in-view=false`, the
  Hibernate session was already closed when Jackson tried to serialize it → lazy‑init crash.
- **Fix:** made that relation `EAGER`, and on the frontend matched a flow to its intent by parsing
  the stored `flowDefinition.intent`.
- **Lesson:** with `open-in-view=false` (a good production setting), you must load what you serialize
  **inside** the transaction. Lazy relations + JSON = a classic trap.

### 3.2 JSON shown as an ugly one‑liner
- **Symptom:** input/output schemas displayed as raw, unformatted JSON.
- **Fix:** a small `beautifyJson()` helper that `JSON.parse` → `JSON.stringify(…, null, 2)`.
- **Lesson:** tiny UX helpers matter; keep them in one reusable util (`jsonUtil.js`).

### 3.3 The reorg script blew up halfway
- **Symptom:** the bash reorg script stopped mid‑run.
- **Root cause:** `set -e` + a `grep` that found no match (grep returns exit‑code 1) aborted the
  script.
- **Fix:** guarded the no‑match greps with `|| true`.
- **Lesson:** in shell, a "no results" is not an error to you but *is* a non‑zero exit to `set -e`.

### 3.4 ⭐ The AI stopped calling tools
- **Symptom:** the model wrote *"Tool: list_specialties"* as **plain text** instead of calling it.
- **Root cause:** an edit had removed the **concrete JSON example** from the system prompt, so the
  model forgot the exact output shape it must produce. `parseToolCall` saw plain text → no tool ran.
- **Fix:** restored the exact format block in the prompt:
  `{"tool":"<tool_name>","args":{"<field>":"<value>"}}`.
- **Lesson:** an LLM follows a **shown example** far more reliably than a described rule. Never drop
  the example from a format‑critical prompt.

### 3.5 ⭐ The model had the wrong date
- **Symptom:** it thought "today" was 2025‑08‑31, so "tomorrow" was wrong.
- **Root cause:** the model's *training* has an old sense of "now"; it has no clock.
- **Fix:** inject the real date into the prompt — `AGENT_SYSTEM` has a `{today}` blank,
  `buildSystemPrompt()` fills it with `LocalDate.now()`.
- **Lesson:** an LLM knows **no real‑world "now"**. Any time‑relative task must be given the current
  date/time explicitly.

### 3.6 Browser kept offering to save the "token" field
- **Symptom:** the patient‑token input (type `password`) triggered the browser's save‑password popup.
- **Fix:** replaced it with a collapsible plain `Input` + a show/hide toggle.
- **Lesson:** `type=password` has browser side‑effects; for non‑login secrets use a plain field.

### 3.7 ⭐⭐ The model confused the list number with the database id
- **Symptom:** a patient picked **"4" = General Medicine**, but the model booked an **Orthopedics**
  doctor. The displayed list was numbered `1,2,3…` (by position), but General Medicine's real `id`
  was `5`, not `4`. The model passed the **position** `4` as the id → id `4` = Orthopedics.
- **Root cause:** we asked a **probabilistic LLM** to act as a database join (map a position → a
  name → an id) across turns. The number `4` was both a plausible position *and* a plausible id, so
  the model took the lazy shortcut.
- **Fixes, in order:**
  1. *Prompt rule* "numbers are not ids" → **didn't hold** (probabilistic).
  2. **Letter labels (A., B., C.)** instead of numbers. Now the model **cannot** pass a letter as an
     integer id — it's forced to look up the real id from the tool result. Cheap, removes the trap.
- **Deterministic cure (designed, not yet needed):** make the tool catalog advertise `specialty`
  *name* (a string) and have **Java** resolve name → id. Then the LLM never handles an id at all.
- **Lesson (the big one):** **never make an LLM carry/compute ids.** It's great at copying a string
  it just saw, bad at mapping small integers. This single bug is the strongest argument for the
  deterministic **Intent‑Flow brain** (Stage 4), where Java owns the mapping.

> 💡 **Pattern across 3.4 / 3.5 / 3.7:** the LLM is a brilliant but *forgetful, clock‑less,
> shortcut‑taking* assistant. Give it examples, give it the date, and never trust it with an id.

---

## 4. Also shipped alongside (supporting fixes)

- **Appointment "reason" end‑to‑end** — added `reason` to the appointment detail API + drawer, and
  fixed the Record‑Consultation form which was saving a non‑existent field.
- **Session UX** — left‑side **session list** (like any chat app), AI‑generated chat **titles**
  (one tiny LLM call on the first message only), **Shift+Enter** for newlines, equal‑height panels,
  per‑session token totals.
- **User‑scoped ownership** — `userRef` on each conversation; `displayMessages` returns **403** if
  you try to read someone else's chat. Ready for the patient/doctor portals.

---

## 5. File map — what to open when

> Full module tree is in the Blueprint §3. These are the files you'll touch most.

| If you want to… | Open |
|---|---|
| Change the agent loop / step limit | `ai/engine/service/AiAgentService.java` |
| Change what we *tell* the model | `ai/engine/prompt/AiPrompts.java` |
| Change how we call Gemini / read tokens | `ai/engine/service/LlmService.java`, `gateway/ModelGateway.java` |
| Add / change a tool's validation | `ai/tool/executor/ToolExecutor.java` |
| Change how an API tool is called | `ai/tool/executor/HttpToolExecutor.java` |
| Add a seeded tool | `ai/tool/init/AiToolDataInitializer.java` |
| Change how chats are saved / resumed | `ai/conversation/service/ConversationStore.java` |
| Change the chat test screen | `healtconnectfe/src/features/ai/AiChatTestPage.jsx` |

---

## 6. Roadmap — what's left, and what you'll learn

### ⬜ Stage 3 — Context management (compaction)
**Problem it solves:** every turn we send recent history to the model. A long chat → a huge prompt →
high token cost and, eventually, overflowing the **context window**.
- **Plan:** when the conversation reaches ~**80%** of the window, summarise the older turns into one
  short "summary" message and keep only that + recent turns.
- **You'll learn:** context windows, summarisation, and the cost/÷quality trade‑off. (Deliberately
  deferred earlier — do this after we have real token numbers.)

### ⬜ Stage 4 — The Intent‑Flow engine (deterministic brain)
**Problem it solves:** the id‑confusion bug (§3.7), token cost, and unpredictability for *known*
flows like booking.
- **Plan:** for a recognised intent (e.g. `BOOK_APPOINTMENT`), run a **config‑defined sequence of
  steps** (`FlowDefinition` → `FlowStep`s): show options, capture a choice, resolve name → id **in
  Java**, call the next tool. The LLM is used only for small, safe jobs (phrasing, understanding a
  free‑text reply) — never to carry ids.
- **You'll learn:** deterministic orchestration, why config beats prompts for repeatable tasks, and
  how it slashes token cost (the model sees far less).

### ⬜ Stage 5 — The Router (use both brains)
**Problem it solves:** we want flexible chat *and* reliable flows.
- **Plan:** a lightweight classifier decides per message: a known intent → Intent‑Flow brain;
  anything open‑ended → AI‑only brain. Both share the same tools.
- **You'll learn:** intent classification and how to combine a deterministic and a generative system.

### ⬜ Stage 6 — Portal integration & hardening
- **Plan:** expose the chat inside the **patient** and **doctor** portals (ownership already scoped
  by `userRef`), add rate‑limits, observability, and admin analytics on token cost.
- **You'll learn:** taking an experiment to production.

---

## 7. How to pick this up again in 3 months

1. Read the **Blueprint** (§4 flow diagram) to recall how a message travels.
2. Read **this file §3** to recall the bugs — they explain *why* the code looks the way it does.
3. Check the stage list in §1 — whatever is the first ⬜ is your next target.
4. For any term you forgot, open **[AI_AGENT_CONCEPTS.md](AI_AGENT_CONCEPTS.md)**.
