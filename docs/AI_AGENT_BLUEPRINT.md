# 🧠 AI Agent — Blueprint (Architecture & End‑to‑End Flow)

> **Read this first.** This is the "map" of the whole AI module: what the pieces are, how a
> single chat message travels from the screen all the way to the database and back, and which
> design each piece follows. The other two notes build on this one:
> - **[AI_AGENT_PROGRESS.md](AI_AGENT_PROGRESS.md)** — what we built, bugs we hit, and the roadmap.
> - **[AI_AGENT_CONCEPTS.md](AI_AGENT_CONCEPTS.md)** — the glossary + deep concepts + Q&A.

---

## 1. What is this module, in one line?

A **config‑driven hospital assistant**: a patient chats in plain language ("I have chest pain,
book me a doctor"), and the AI books the appointment by itself — using only the **tools** and
rules we give it in the **database**, not hard‑coded Java logic.

Two ideas make it special:

1. **Everything is data, not code.** A new capability (a new API the AI can call) is a new *row*
   in a table — no new Java class, no redeploy.
2. **Two "brains" can drive a conversation** (see §5): a flexible **AI‑only brain** (what we run
   today) and a strict **Intent‑Flow brain** (planned). Same tools, different driver.

---

## 2. The 10,000‑ft picture

Think of it like a **restaurant**:

- The **waiter** (AI Agent) talks to the guest, decides what to do next.
- The **menu** (Tools in DB) lists what can actually be ordered from the kitchen.
- The **kitchen** (CORE REST APIs) does the real work (find doctors, save an appointment).
- The **notebook** (Conversation tables) records every word, so we can resume and count cost.
- The **brain** (the LLM, Google Gemini) is the waiter's reasoning.

```mermaid
flowchart LR
    subgraph FE["🖥️ Frontend (React)"]
        Chat["AiChatTestPage\n(chat UI + session list)"]
    end

    subgraph BE["⚙️ Backend — ai module"]
        Ctrl["AssistantController\n/assistant/handle"]
        Agent["AiAgentService\n(the brain / loop)"]
        Llm["LlmService → ModelGateway"]
        Tools["ToolExecutor\n→ Http / Sql executor"]
        Store["ConversationStore"]
    end

    subgraph EXT["☁️ Outside"]
        Gemini["Google Gemini\n(LLM)"]
        Core["CORE REST APIs\n(doctors, appointments)"]
        DB[("MySQL\nconversations, tools, intents")]
    end

    Chat -->|"question + sessionId"| Ctrl --> Agent
    Agent -->|"think"| Llm --> Gemini
    Agent -->|"act"| Tools --> Core
    Agent -->|"remember"| Store --> DB
    Agent -->|"reply + tokens"| Ctrl --> Chat
```

---

## 3. The layers (and the one Java file that owns each)

We follow a **feature‑module** structure: everything AI lives under `in.healthconnect.ai`, split
by sub‑feature, and each sub‑feature has the usual layers (entity / repository / service /
controller / dto).

| Layer | Package | Key file | Job (plain words) |
|---|---|---|---|
| **Entry** | `ai.engine.controller` | `AssistantController` | The web door. Takes the chat message, returns the reply. |
| **Brain / orchestrator** | `ai.engine.service` | `AiAgentService` | The loop that *thinks → acts → thinks* until the answer is ready. |
| **LLM access** | `ai.engine.service` + `gateway` | `LlmService`, `ModelGateway` | One clean way to ask Gemini a question and read back the token cost. |
| **Prompts** | `ai.engine.prompt` | `AiPrompts` | All the English instructions we give the model, in one place. |
| **Tool runner** | `ai.tool.executor` | `ToolExecutor`, `HttpToolExecutor`, `SqlToolExecutor` | Validates inputs, then actually calls the API / runs the SQL. |
| **Tool config** | `ai.tool.*` | `AiTool`, `AdminToolService` | A tool = a DB row (URL, schema, etc.) + its CRUD. |
| **Memory** | `ai.conversation.*` | `ConversationStore`, `AiConversation`, `AiConversationMessage` | Save every turn, resume sessions, store token counts. |
| **Intents / flows** | `ai.intent.*` | `AiIntent`, `AiIntentFlow`, `FlowDefinition` | Config for the future deterministic brain (see §5). |
| **Adapters** | `ai.support.adapter` | `CoreApiClient`, `TokenOverride` | Calls CORE with the right auth token (patient vs admin). |
| **Helpers** | `ai.support` | `DateResolver`, `Placeholders` | Small reusable utilities (date parsing, `{name}` filling). |

> 🔑 **One‑sentence mental model:** `AssistantController` takes the message → `AiAgentService`
> loops (ask `LlmService`, run `ToolExecutor`, save with `ConversationStore`) → returns the reply.

---

## 4. The end‑to‑end flow (one chat message, step by step)

This is the **most important diagram in the module**. It shows the **ReAct loop** — the model
**Rea**sons, then **Act**s (calls a tool), sees the result, and reasons again, up to 5 times.

```mermaid
sequenceDiagram
    actor U as Patient
    participant C as AssistantController
    participant A as AiAgentService
    participant L as LlmService → Gemini
    participant T as ToolExecutor → CORE
    participant S as ConversationStore → DB

    U->>C: "chest pain, book a doctor" (+ sessionId)
    C->>A: handle(sessionId, message)
    A->>S: openOrStart(sessionId, userRef)   %% resume or create
    A->>S: recentHistory(last 10 turns)
    A->>S: nameIfAbsent(AI title)            %% only for a new chat
    A->>S: addUser(message)
    A->>A: buildSystemPrompt()               %% prompt + {today} + {tools}

    loop up to MAX_STEPS = 5
        A->>L: complete(system, history, input)
        L-->>A: reply text + token usage
        A->>A: parseToolCall(reply)

        alt reply is a tool call {"tool":...}
            A->>T: execute(tool, args)
            T->>T: validate inputs (JSON Schema)
            T->>+CORE: GET/POST (with patient token)
            CORE-->>-T: data
            T-->>A: ToolResult (ok, output)
            A->>S: addTool(result)            %% saved, fed back to model
        else reply is plain text (final answer)
            A->>S: addAssistant(reply, tokens)
            A-->>C: AgentReply(reply, tokens)
            C-->>U: shows reply + token badge
        end
    end
```

### The same flow in words

1. **Door** — `AssistantController.handle` receives `{question}` + the `X-Ai-Session-Id` header
   (and optionally a patient token to chat *as* that patient).
2. **Who & where** — `AiAgentService` finds the logged‑in user (`currentUser().getId()`), then
   **opens or resumes** the conversation (`openOrStart`). A session that belongs to someone else
   is never hijacked — a fresh one is created instead.
3. **Context** — it loads the **last 10 USER/ASSISTANT turns** (the *context window*) so the model
   remembers the chat. (Tool rows are internal and are **not** replayed to the model.)
4. **Name** — if the chat has no name yet, one tiny LLM call makes a short title.
5. **System prompt** — `buildSystemPrompt()` fills two blanks: `{today}` = the real server date,
   and `{tools}` = the catalog of enabled tools (name, description, inputs, outputs).
6. **The loop (ReAct)** — ask Gemini. The reply is either:
   - **a tool call** — a JSON object `{"tool":"...","args":{...}}`. We run it via `ToolExecutor`,
     feed the result back (wrapped in `<TOOL_RESULT>` markers), and loop again.
   - **plain text** — the final answer. We save it with the turn's **total tokens** and return.
7. **Guard rails** — the loop is capped at **5 steps** so a confused model can't spin forever.

### A concrete booking (what the model actually "says")

| Step | Model output | What happens |
|---|---|---|
| 1 | `{"tool":"list_specialties","args":{}}` | We call CORE, get the list, feed it back. |
| 2 | *"Which fits best?* **A.** Cardiology …" | Plain text — asks the patient to choose. |
| 3 | `{"tool":"find_available_doctors","args":{"specialtyId":5,"date":"2026-12-04"}}` | Finds doctors for that specialty + date. |
| 4 | *"**Dr. Sneha Rao**, ₹700, 10:00 AM slot — confirm?"* | Plain text — shows details, asks for a clear yes. |
| 5 | `{"tool":"book_appointment","args":{"doctorId":12,"date":"2026-12-04","startTime":"10:00","reason":"chest pain"}}` | **Write tool** — needs confirmation; books it. |
| 6 | *"✅ Booked with Dr. Sneha Rao…"* | Final reply; conversation marked **COMPLETED**. |

---

## 5. The big design idea: **two brains, one set of tools**

This is the heart of the architecture — and the reason we are building it in stages.

```mermaid
flowchart TB
    msg["Patient message"] --> router{"Which brain?\n(future: a router)"}

    router -->|"flexible / open chat"| ai["🤖 AI-only brain\n(AiAgentService)\nLLM decides every step"]
    router -->|"known flow, e.g. booking"| flow["📋 Intent-Flow brain\n(deterministic steps from config)\n— PLANNED (Stage 4)"]

    ai --> tools["🔧 Same Tools (DB)\nlist_specialties, find_doctors, book"]
    flow --> tools
    tools --> core["CORE APIs"]
```

| | 🤖 **AI‑only brain** (today) | 📋 **Intent‑Flow brain** (planned) |
|---|---|---|
| Who decides the next step? | The **LLM**, freely | A **config** (`FlowDefinition`) we wrote |
| Strength | Flexible, handles anything, natural | **Deterministic** — same input, same path |
| Weakness | Probabilistic — can pick a wrong id, cost more tokens | Only works for flows we pre‑defined |
| Token cost | Higher (full tool catalog every call) | Lower (model sees far less) |
| Status | **Built** (Stage 2) | **Not built** — Stage 4 |

**Why build the AI‑only brain first?** To *measure the pain*: how many tokens a real booking
costs, and where the LLM makes mistakes (e.g. confusing a list position with a database id). Those
measured problems are exactly what justify the deterministic Intent‑Flow brain later. We are
**learning by building the hard, flexible thing first, then optimising.**

---

## 6. Where each design choice lives (quick reference)

| Design choice | Where | Why it matters |
|---|---|---|
| **ReAct agent loop** | `AiAgentService.handle` | Lets one model call multiple tools in sequence to finish a task. |
| **Tool‑calling via plain JSON** | `AiPrompts.AGENT_SYSTEM` + `parseToolCall` | Model‑agnostic — we don't depend on a vendor's native "function calling". |
| **Config‑driven tools** | `AiTool` table + `HttpToolExecutor` | Add a capability = add a row. Nothing hard‑coded. |
| **Input validation before any call** | `ToolExecutor.validateInputs` | The LLM can hallucinate; we reject bad/unknown/mis‑typed inputs. |
| **Confirm‑before‑write** | `confirm_required` flag + `__confirmed` guard | A booking can't happen until the user says yes. |
| **Prompt‑injection defense** | `<TOOL_RESULT>` markers in the prompt | Data returned by a tool is treated as *data*, never as instructions. |
| **Identity‑scoped memory** | `userRef` on `AiConversation` | Each user only sees their own chats (ready for patient/doctor portals). |
| **Token accounting** | `prompt/completion/total` columns + summing in `finish` | So we can see what one turn/booking costs. |

---

## 7. One‑screen summary

```
Patient ──▶ AssistantController ──▶ AiAgentService ──┐
                                                     │  (the loop)
          ┌──────────────────────────────────────────┘
          ▼
   ask Gemini (LlmService) ──▶ reply?
          │
          ├── tool call  ──▶ ToolExecutor ──▶ CORE API ──▶ feed result back ──▶ loop
          │
          └── plain text ──▶ save (ConversationStore) ──▶ return reply + token count
```

- **Flexible today** (AI decides), **deterministic tomorrow** (Intent‑Flow), **same tools** under both.
- **Everything is config** in the DB, so the system grows without new code.
- Next: read **[AI_AGENT_PROGRESS.md](AI_AGENT_PROGRESS.md)** for the journey, or
  **[AI_AGENT_CONCEPTS.md](AI_AGENT_CONCEPTS.md)** for the glossary.
