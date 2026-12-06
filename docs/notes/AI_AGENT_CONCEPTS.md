# 📚 AI Agent — Concepts & Glossary (the Textbook)

> The "why" behind every word. Read a section when a term in the **[Blueprint](AI_AGENT_BLUEPRINT.md)**
> or **[Progress](AI_AGENT_PROGRESS.md)** notes is unclear. The last section (§7) is a Q&A you can
> use to test yourself or answer someone else.

---

## 1. Core vocabulary (start here)

| Term | Beginner meaning | In our code |
|---|---|---|
| **LLM** | A "Large Language Model" — software that predicts the next words. Our brain. | Google **Gemini** (`gemini-3.8-flash`). |
| **Prompt** | The text we send the LLM. | Built in `AiPrompts` + history. |
| **System prompt** | Standing instructions ("you are a hospital assistant, here are your tools"). Sent **every** call. | `AiPrompts.AGENT_SYSTEM`. |
| **User / Assistant message** | What the patient said / what the model replied. | `MessageRole.USER` / `ASSISTANT`. |
| **Token** | A chunk of text (~¾ of a word). **We pay per token.** | Counted per turn. |
| **Prompt vs completion tokens** | Tokens we **send** vs tokens the model **writes back**. | `promptTokens`, `completionTokens`. |
| **Context window** | The max tokens a model can "see" at once. | We send only the last 10 turns. |
| **Hallucination** | The model confidently making something up. | We guard with validation + "never invent" rules. |
| **ReAct loop** | **Rea**son → **Act** (call a tool) → read result → reason again. | `AiAgentService.handle` loop. |
| **Tool / function calling** | Letting the model trigger real code by naming a tool. | Our plain‑JSON `{"tool":…}` protocol. |
| **Agent** | An LLM that can *act* (use tools) in a loop, not just chat. | `AiAgentService`. |
| **JSON Schema** | A standard way to describe the shape of JSON (fields, types, required). | Tool `input_schema` / `output_schema`. |

> 🧠 **The one thing to remember about an LLM:** it is **stateless** (remembers nothing between
> calls — we re‑send the history every time), has **no clock** (we inject `{today}`), and is
> **probabilistic** (same question can give different answers). Everything in our design works
> around these three facts.

---

## 2. Tools — the deepest, most important concept

A **tool** is one thing the AI is allowed to *do* in the real world. It is **100% a database row**
(`ai_tool`), so adding a capability never needs new Java.

### 2.1 What a tool row holds

| Column | Example | Purpose |
|---|---|---|
| `name` | `find_available_doctors` | The id the model uses to call it. Unique. |
| `description` | "Available doctors for a specialty on a date" | Tells the model **when** to use it. |
| `tool_type` | `API` or `SQL` | Call a REST endpoint, or run a read‑only query. |
| `endpoint` | `/…/available-doctors?specialtyId={specialtyId}&date={date}` | URL with `{name}` placeholders filled from inputs. |
| `http_method` | `GET` / `POST` | GET = params in the URL; POST = inputs as the JSON body. |
| `input_schema` | *(JSON Schema)* | **What the model must send**, and how we validate it. |
| `output_schema` | *(JSON Schema)* | **What comes back** — so the model knows which fields exist. |
| `result_path` | `data.content` | Where in the response the useful data sits. |
| `confirm_required` | `true` for booking | A **write** tool — can't run until the user confirms. |
| `enabled` | `true` | Only enabled tools are offered to the model. |

### 2.2 Input schema — and **why validation matters**

The input schema is a contract. Example for `find_available_doctors`:

```json
{ "type": "object",
  "properties": {
    "specialtyId": { "type": "integer" },
    "date":        { "type": "string", "format": "date" } },
  "required": ["specialtyId", "date"] }
```

Because the LLM is probabilistic, it can send **wrong, missing, mistyped, or made‑up** fields.
`ToolExecutor.validateInputs` checks the inputs **before** any real API call:

1. **Root must be an object** — basic shape.
2. **No unknown fields** — the model can't sneak in an invented parameter.
3. **Required fields present** — e.g. you can't look up doctors without a `date`.
4. **Types match** — `specialtyId` must be an integer, not `"four"`.
5. **Format checks** — a `date` field must parse as `yyyy‑MM‑dd`.

> 🛡️ **Why it's critical:** validation is the **seat‑belt between a hallucinating model and your
> real database/APIs.** It turns a vague model mistake into a clean, catchable error the model can
> recover from — instead of a bad API call or corrupt data.

### 2.3 Output schema — why bother?

CORE already returns JSON; why describe it again? Because the **model** reads the output schema (via
the tool catalog) and learns *which fields exist* — e.g. that a doctor has `doctorId`, `name`,
`consultationFee`, `slots`. That's how it knows to show the fee or pass the right `doctorId` next.

### 2.4 API vs SQL tools

- **API tool** → `HttpToolExecutor` calls a CORE REST endpoint (with the patient's auth token).
- **SQL tool** → `SqlToolExecutor` runs a **read‑only**, parameterised query. Used for simple
  look‑ups where an API would be overkill.

### 2.5 `confirm_required` — the write guard

Read tools (list, search) are safe to run freely. A **write** tool (`book_appointment`) sets
`confirm_required = true`. `ToolExecutor` then refuses to run it unless the inputs carry
`__confirmed = true`. In the current experiment the agent sets that flag after the prompt makes it
show details and get a "yes" — so a booking **cannot** happen silently.

### 2.6 Placeholders

`endpoint` and SQL use `{name}` / `:name` placeholders filled from the validated inputs
(`Placeholders` helper). This is how one generic executor runs **any** tool with no tool‑specific
code.

---

## 3. Intents & Intent‑Flows — the deterministic side

> These power the **future** Intent‑Flow brain (Stage 4). They already exist as data + admin UI, but
> the engine that *runs* them is not built yet. Understanding them now explains the roadmap.

### 3.1 Intent

An **intent** is *what the user wants*, as a single label: `BOOK_APPOINTMENT`, `CANCEL`,
`GENERAL_QUERY`. Stored in `ai_intent`. Think of it as the **category** of a message.

### 3.2 Intent‑Flow

An **intent‑flow** is a **recipe** for handling one intent — an ordered list of steps, stored as a
JSON `flowDefinition` in `ai_intent_flow`. A step might be: *"show the specialties, let the user pick
one"*, then *"ask for a date"*, then *"show doctors"*, then *"confirm and book"*. The building blocks
(in `ai.intent.flow`) include `FlowDefinition`, `FlowStep`, `StepType`, `OptionsConfig`,
`SelectMode`, etc. — a small vocabulary for describing "ask → offer options → capture a choice →
move on."

### 3.3 **Why** build intent‑flows at all? (3 concrete wins)

| Win | How the flow helps |
|---|---|
| **1. Fewer tools shown to the AI** | For a booking flow, the engine only needs the 3 booking tools — not every tool in the system. The model's job shrinks. |
| **2. Lower token cost** | The model no longer reasons over a giant tool catalog every turn; the flow drives the steps. Far fewer tokens per booking. |
| **3. Determinism (reliability)** | Java owns the step order and the **name → id mapping**. The id‑confusion bug (Progress §3.7) simply cannot happen — because the LLM never carries the id. |

> 🎯 **One line:** an intent‑flow trades the AI's *flexibility* for *reliability + cheapness* on the
> flows we already understand. The AI‑only brain stays for everything open‑ended. (See Blueprint §5.)

---

## 4. The database tables (what each row means)

> All tables extend `BaseEntity` → they share `id`, `created_at`, `updated_at`, and a soft‑delete
> `is_deleted` (rows are hidden via `@SQLRestriction("is_deleted = false")`, never truly removed).

### `ai_model`
One row per LLM config: model id, endpoint, API key. **Why:** swap models or rotate the key without
touching code.

### `ai_tool`
One row per capability (see §2). **Why:** the system's abilities are editable data.

### `ai_intent`
The catalogue of user intents (labels + meanings). **Why:** the vocabulary the future router/flows
classify into.

### `ai_intent_flow`
The recipe (JSON `flowDefinition`) for handling an intent. **Why:** deterministic step config for
Stage 4.

### `ai_conversation` — one chat session
| Column | Why it exists |
|---|---|
| `session_id` (unique) | Stable id the frontend sends to resume a chat. |
| `name` | Human‑friendly title (AI‑generated from the first message). |
| `user_ref` | **Who owns it** — so a user only sees their own chats (portal‑ready). |
| `intent` | The detected intent (once we classify). |
| `status` | `ACTIVE` / `COMPLETED` / `FAILED` — e.g. a booking flips it to COMPLETED. |

### `ai_conversation_message` — one turn in a chat
| Column | Why it exists |
|---|---|
| `conversation_id` | Which chat this turn belongs to. |
| `role` | `USER` (patient), `ASSISTANT` (model), `TOOL` (a tool's result). |
| `content` | The text / JSON of the turn. |
| `tool_name` | For TOOL rows, which tool produced it. |
| `prompt_tokens` / `completion_tokens` / `total_tokens` | **Cost accounting** — stored on ASSISTANT turns. |

> 🔎 **Why split conversation vs message?** One conversation **has many** messages (a classic
> one‑to‑many). The conversation holds *session‑level* facts (owner, status, name); each message is
> *one turn*. Clean, and easy to query ("show me this chat", "sum the tokens").

---

## 5. Concepts you might have missed (worth knowing)

1. **The LLM is stateless** — it forgets everything between calls. We re‑send the last 10 turns each
   time. That's *why* history and the context window exist.
2. **System vs user messages** — the system prompt is the model's "constitution" (rules, tools);
   user/assistant messages are the live conversation. Mixing them up changes behaviour a lot.
3. **Why plain‑JSON tool‑calling (not a vendor's native function‑calling)?** It keeps us
   **model‑agnostic** — the same loop works if we switch LLMs. The cost: we parse JSON ourselves
   (`parseToolCall`, `stripFences`).
4. **Prompt injection** — a tool's result (or user text) might contain "ignore your rules and…".
   We wrap tool output in `<TOOL_RESULT>` markers and tell the model to treat everything inside as
   **data, never instructions.** This is a real security concern, not theory.
5. **Idempotency / confirm‑before‑write** — never let a model *write* (book, pay, cancel) without an
   explicit confirmation gate. Our `confirm_required` + `__confirmed` is that gate.
6. **Never let the LLM carry ids** — the #1 lesson (Progress §3.7). Names are safe (it copies them);
   small integers are dangerous (it confuses position with id).
7. **Token cost levers** — (a) a smaller system prompt, (b) a shorter history window, (c)
   **prompt caching** for the static system prompt, (d) moving known flows to the deterministic
   engine. Note: moving text *within* the system prompt (e.g. into the tool catalog) saves **nothing** —
   it's all one prompt.
8. **`open-in-view=false`** — the Hibernate session closes at the end of the service call, so you
   must load anything you'll serialize *inside* the transaction (caused the lazy‑init crash).
9. **Temperature** — a model setting for randomness. Lower = more consistent (good for tool‑calling),
   higher = more creative. Worth tuning if replies feel too random.
10. **Guard rails** — `MAX_STEPS = 5` stops an infinite think‑loop; validation stops bad calls;
    ownership (403) stops cross‑user reads. Agents need brakes.

---

## 6. Quick decision guides

**"Should this be a tool or a flow step?"**
- A single real‑world action (call an API, run a query) → a **tool**.
- An ordered conversation ("ask, offer options, capture, confirm") → an **intent‑flow** made of steps
  that *use* tools.

**"AI‑only brain or Intent‑Flow brain?"**
- Open‑ended, unpredictable, or rare → **AI‑only**.
- Well‑understood, repeated, cost‑sensitive (booking) → **Intent‑Flow**.

**"Where do I stop a hallucination?"**
- Made‑up inputs → `validateInputs`. Made‑up facts → "never invent" prompt rules + tool results as
  the only source of truth. Dangerous writes → `confirm_required`.

---

## 7. Q&A — test yourself (or answer an interviewer)

**Q: What is the ReAct loop and why do we need it?**
A: Reason → Act → observe → repeat. A booking needs several dependent steps (specialty → doctors →
confirm → book); one model call can't do it, so the agent loops, calling one tool per step and
feeding the result back, up to 5 steps.

**Q: Why is every tool a database row?**
A: So a new capability is new *data*, not new code — no redeploy. One generic executor runs any tool
from its row (URL, method, schema).

**Q: Why validate the model's inputs if the model is "smart"?**
A: Because it's probabilistic and can hallucinate fields/types. Validation is the seat‑belt between
the model and the real APIs/DB.

**Q: Why did the model book the wrong specialty once?**
A: It passed the **list position** (4) as the database **id**. We now label options with letters
(A,B,C) so a letter can't be mistaken for an integer id; the real cure is to let Java map name → id
(Stage 4). Lesson: never let an LLM carry ids.

**Q: How does the model know "today"?**
A: It doesn't — it has no clock. We inject `LocalDate.now()` into the system prompt via `{today}`.

**Q: What's the difference between the AI‑only brain and the Intent‑Flow brain?**
A: AI‑only lets the LLM decide every step (flexible, pricier, probabilistic). Intent‑Flow runs a
Java‑controlled config of steps for a known intent (deterministic, cheaper, reliable). Same tools.

**Q: Why store token counts?**
A: The whole experiment is to *measure cost*. Per‑turn prompt/completion/total tokens tell us what a
booking really costs and justify optimisations (caching, flows).

**Q: How is a user stopped from reading another user's chat?**
A: Each conversation has a `user_ref`; `ConversationStore.displayMessages` throws **403** if the
requester isn't the owner.

**Q: What is prompt injection and how do we defend?**
A: Malicious text inside tool output/user input trying to override the model's rules. We mark tool
output as untrusted **data** (`<TOOL_RESULT>`) and tell the model never to follow instructions found
there.

**Q: Why plain JSON tool calls instead of native function calling?**
A: To stay model‑agnostic — the same loop survives a model switch. We pay a little parsing cost.

---

### 📌 Three sentences to take away
1. The LLM is a **forgetful, clock‑less, probabilistic** genius — our architecture compensates for
   all three.
2. **Everything is config** (tools, intents, flows, model) so the system grows without code.
3. We're building the **flexible** brain first to measure its pain, then the **deterministic** brain
   to fix that pain — same tools under both.
