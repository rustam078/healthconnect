# HealthConnect AI — Implementation Plan (learn-as-you-build)

Yeh plan **AI_ARCHITECTURE.md** ko chhote, seekhne-layak phases me todta hai. Jaldi nahi — **ek phase poora
samajh ke, test karke, tabhi agla.** Har phase me: kya banega, **Spring Boot/Spring AI ka kya use hua aur
kyun (simple basha)**, aur "done" ka matlab.

> **Rule:** har phase ke baad `mvn test` (+ FE build/lint) green. Aur har AI request pe `[FLOW·ai][L#][traceId]`
> log — taaki kabhi issue aaye to **kaunsi layer** me hai, turant pata chale.

---

## Comment & notes style (poore project ke liye)
- **Comment = ek line, simple, "kyun" bataye** (jo code se nahi dikhta). "Kya" code khud bolta hai.
- **Bade paragraph nahi.** Sirf **important** methods/decisions pe.
- Technical word kam; aam basha me. (Yeh plan + architecture doc "kya/kyun" ka bada reference hai — code me usko dohrao mat.)

---

## Poora phase-map (kitne phase + ek-line)

| # | Phase | Ek line | Kya seekhoge | Arch roadmap |
|---|---|---|---|---|
| **0** | **Setup** | Java 21 bump + `ai` module skeleton + ek dummy `/ai/ping` | Boot module layout, security route | Phase 0 |
| 1 | Spring AI hello | Spring AI 2.0 add + ek `ChatClient` + real/stub reply | `ChatClient`, provider config, `@Bean` | Phase 0 |
| 2 | Model gateway (config-driven) | `ai_model` registry + `ModelRouter` + keys `app_setting` se | JPA entity/repo, provider abstraction | Phase 0 |
| 3 | Trace logging | `[FLOW·ai][L#][traceId]` + DEBUG switch | SLF4J, MDC, interceptor | Phase 0 |
| 4 | Ports & adapters | `AppointmentPort` + adapter → existing service | interfaces, DI, loose coupling | Phase 0 |
| 5 | First tool + ToolExecutor gate | `ai_tool` registry + `get_my_appointments` (read) | tool-calling, JSON schema, the gate | Phase 2 |
| 6 | Quota + usage + audit | atomic reserve (MySQL) + ledger + audit | transactions, atomic update | Phase 0 |
| 7 | Guardrails | injection screen, disclaimer, emergency, output-validate | Spring AI advisors, safety | Phase 0 |
| 8 | Patient Health Summary | structured + versioned + event-invalidate + cache | structured output, events, caching | Phase 1 |
| 9 | Chat + intent + booking flow | intent router + flow + confirm + SSE + memory | advisors, intent engine, SSE | Phase 2 |
| 10 | Documents + RAG | PDFBox → observations; policy in-memory vectors | ETL, SimpleVectorStore | Phase 3 |
| 11+ | Future | MCP + multi-audience + scale | OAuth2.1, token-exchange | Phase 4 |

**~11 chhote phases** (0–10), phir future (11+). Har ek apne-aap me ek sitting jitna. Phase 0 abhi neeche
detail me; **1–10 overview** — jaise aage badhenge, us phase ko detail karenge.

---

## Phase 0 — Setup (DETAIL)

**Goal:** app Java 21 pe chale, ek khaali `ai` module ban jaye, ek dummy AI route chale — **koi LLM abhi nahi.**
Sabse chhota, safe pehla kadam.

### Tasks
| # | Task | Technical note (kya/kyun — simple) |
|---|---|---|
| 0.1 | `pom.xml` me `<java.version>` **17 → 21** | Java version jis pe app compile/run karta. **21 = LTS** (lambi support). Bas ek line badalni; Java backward-compatible hai, kuch tootega nahi. |
| 0.2 | Build + existing tests chalao | Confirm karo **kuch nahi toota** version bump se. `mvn test` green hona chahiye. |
| 0.3 | `in.healthconnect.ai` package skeleton banao (web, orchestration, model, prompt, tool, guardrail, summary, document, rag, cost, access, observe, **port**, **adapter**, config) | **Package-by-feature** — har layer ka apna folder, taaki code dhoondhna/samajhna aasan. Abhi khaali, bas compile ho. |
| 0.4 | `AiPingController` → `GET /api/v1/ai/ping` → static JSON `{status:"ai up"}` | `@RestController` + `@GetMapping` = ek HTTP endpoint. Abhi **koi LLM nahi** — sirf wiring check. |
| 0.5 | Security: `/api/v1/ai/**` → `AUTHENTICATED` (existing `RequiredPermissionResolver` me ek override) | Naye route ko bhi hamara central security cover kare — bina login 403. Reuse, naya security code nahi. |

### Spring Boot concepts (is phase me)
- **`pom.xml` / `<java.version>`** — project ki build settings + Java version.
- **`@RestController` / `@GetMapping`** — HTTP endpoint banana.
- **Existing security reuse** — naya route purane central permission se khud guard ho jaata.

### Done when (acceptance)
- App **Java 21** pe start ho; `GET /api/v1/ai/ping` login ke saath **200**, bina login **403**.
- `mvn test` + FE build/lint **green** (kuch purana nahi toota).
- `ai` package skeleton compile ho.

### Is phase se fayda
Boot module kaise jodte, Java version kaise bump, aur naya route **existing security** me kaise apne-aap fit
hota — yeh base samajh aa jayega. **Risk almost zero**, confidence high.

---

## Phase 1–10 — overview (detail jab wahaan pahunchenge)

- **1 · Spring AI hello** — Spring AI 2.0 dependency + ek `ChatClient` bean + `/ai/ping` ko real (ya stub) model
  reply se jodo. *Seekho:* `ChatClient` kya hai, provider/key config, `@Configuration`+`@Bean`.
- **2 · Model gateway** — `ai_model` table (provider, model, cost, enabled) + `ModelRouter` (task→model+fallback);
  keys `app_setting` se (git me nahi). *Seekho:* JPA entity/repository, config-driven design, provider abstraction.
- **3 · Trace logging** — har request ek `traceId`; har layer `[FLOW·ai][L#][traceId]` log. *Seekho:* SLF4J, **MDC**
  (traceId ko logs me propagate karna), ek interceptor/filter.
- **4 · Ports & adapters** — `AppointmentPort`/`ReportPort` interfaces + thin adapter jo existing service call kare.
  *Seekho:* interface pe depend karna (coupling kam), DI, future-separation seam.
- **5 · First tool + ToolExecutor gate** — `ai_tool` registry + `get_my_appointments` (read). Gate: schema→source-check
  →authz→run→trim→audit. *Seekho:* function/tool-calling, JSON schema validation, source-check.
- **6 · Quota + usage + audit** — per-patient atomic quota (`UPDATE ... WHERE used+est<=limit`), append-only ledger,
  immutable audit. *Seekho:* `@Transactional`, atomic update (race-free), ledger pattern.
- **7 · Guardrails** — injection screen, hamesha disclaimer, emergency red-flag short-circuit, output/schema validate.
  *Seekho:* Spring AI **advisors** (chain me guardrail), medical safety.
- **8 · Patient Health Summary** — structured summary + **versioned JSON schema** + event-invalidation
  (`@TransactionalEventListener`) + cache (saved reuse). *Seekho:* structured output, AFTER_COMMIT events, caching.
- **9 · Chat + intent + booking flow** — intent router + booking state-machine flow + Confirm card + **SSE** stream +
  memory + write tools. *Seekho:* advisor chain, intent engine, SSE streaming, confirm-before-write.
- **10 · Documents + RAG** — PDFBox text → structured observations; policy docs → **in-memory `SimpleVectorStore`**.
  *Seekho:* ETL pipeline (reader→splitter→store), retrieval, RAG do-phase.

**11+ future:** MCP (in/out) + OAuth 2.1, multi-audience config enable, pgvector/Redis/Qdrant agar zaroorat.

---

## Kaise chalega
1. Hum **ek phase** uthayenge, usme har task **kyun + kaise** samjhaate hue banayenge, test karke green karenge.
2. Phir **agle phase ka detail** (tasks + tech-notes) tab likhenge jab us pe pahunchenge — taaki hamesha agla kadam clear ho.
3. Doubt kabhi bhi — poochho, aage tabhi badhenge jab samajh aa jaye.

> Jab ready ho: **"Phase 0 shuru karo"** bolna. Koi jaldi nahi. 👍
