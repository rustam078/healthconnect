# HealthConnect — Backend Learning Backlog

A step-by-step backlog that turns the HealthConnect HMS into a guided tour of the
concepts a backend engineer is expected to know. **Do the tasks in order** — each
one builds on the last. Every task explains *what*, *why*, *how* (in plain
English), what "done" means, and shows a short code snippet using **modern Java /
Spring Boot**.

> New to a concept? Each task has a **"What you'll learn"** line and a **Concepts**
> list with a one-line meaning. Google the concept name + "spring boot example",
> build the smallest version that passes the acceptance criteria, then move on.

---

## How to use this file

- **Difficulty:** 🟢 Easy · 🟡 Medium · 🔴 Hard
- **One ticket = one small pull request** with a test that proves the acceptance criteria.
- Ticket ids are `HC-1 … HC-26`. Phases are the recommended build order.

## Tech choices (use these — they're current & beginner-friendly)

| Need | Use | Why |
|---|---|---|
| Language | **Java 21** (records, text blocks, virtual threads) | Modern, less boilerplate |
| Framework | **Spring Boot 3.2+** | Latest, supports virtual threads |
| DB migrations | **Flyway** | Version your schema & SQL views |
| HTML templates (email/PDF) | **Handlebars.java** or **commons-text `StringSubstitutor`** | Plain HTML + `{{placeholders}}`, **no Thymeleaf** |
| HTML → PDF | **openhtmltopdf** | Renders HTML+CSS to PDF, actively maintained |
| Excel | **Apache POI (SXSSF)** | Streams big files without running out of memory |
| Caching | **Caffeine** | Fast in-memory cache |
| Resilience | **Resilience4j** | Retry / circuit breaker for 3rd-party calls |
| Scheduling lock | **ShedLock** | Run a scheduled job once across many servers |
| Secrets | **Jasypt** | Encrypt passwords/keys stored in DB |
| Payments (test) | **Razorpay** or **Stripe** test mode | Free sandbox, fake cards, no real money |

> **Modern async tip:** In Spring Boot 3.2+ with Java 21 you can turn on virtual
> threads with `spring.threads.virtual.enabled=true`. Combined with `@Async` this
> makes background work cheap. Prefer **Java `record`** types for all DTOs.

---

# PHASE 1 — Make appointments correct & complete

The appointment is the heart of the app. Before adding email/payments, make its
rules solid.

## HC-1 · Stop double-booking (conflict & availability check) 🟡

**What & why:** Right now two patients can book the same doctor at the same time,
and an appointment can be booked outside the doctor's working hours or during a
break. We'll block that. We'll also fix a bug where `endTime` can roll past
midnight.

**Steps (flow):**
1. When booking, load the doctor's availability for that weekday and their
   existing appointments for that date.
2. Check the new time is inside working hours and **not** inside a break.
3. Check it does **not overlap** any existing appointment for that doctor.
4. Compute `endTime = startTime + durationMinutes`; reject if it crosses midnight.

**Acceptance criteria:**
- [ ] Overlapping slot for the same doctor → **409 Conflict** with a clear message.
- [ ] Outside working hours or inside a break → **400** with the reason.
- [ ] `endTime` never wraps past midnight.
- [ ] Booking a free, valid slot still works.

**Validation:** Two time ranges overlap when `A.start < B.end AND B.start < A.end`.

**Concepts:**
- *Interval overlap* — the standard formula for "do these two time ranges clash?"
- *Custom exception → HTTP status* — throw `ConflictException`, map it to 409 in the global handler.

**Code snippet:**
```java
boolean overlaps(LocalTime aStart, LocalTime aEnd, LocalTime bStart, LocalTime bEnd) {
    return aStart.isBefore(bEnd) && bStart.isBefore(aEnd);
}
// endTime fix: reject if start + duration goes to the next day
LocalTime end = start.plusMinutes(duration);
if (!end.isAfter(start)) throw new BadRequestException("Appointment cannot cross midnight");
```

**What you'll learn:** turning business rules into validation, and mapping errors to the right HTTP status.

---

## HC-2 · Appointment status flow — mark COMPLETED 🟡

**What & why:** An appointment moves through states: `SCHEDULED → COMPLETED` or
`SCHEDULED → CANCELLED`. Some moves are illegal (you can't un-complete an
appointment). We put these rules in **one place** using the **State pattern**
idea, instead of `if` checks scattered around.

**Steps:**
1. Define which transitions are allowed in a single map.
2. Add `PATCH /api/v1/appointments/{id}/status` that takes the target status.
3. If the move isn't allowed → 409.

**Acceptance criteria:**
- [ ] `PATCH .../status` changes SCHEDULED → COMPLETED / CANCELLED.
- [ ] Illegal move (e.g. COMPLETED → SCHEDULED) → **409**.
- [ ] Transition rules live in one place.

**Concepts:**
- *State pattern* — an object behaves differently based on its current state; here, which next-states are legal.
- *`@PatchMapping`* — HTTP PATCH for a partial update (just the status).

**Code snippet:**
```java
static final Map<Status, Set<Status>> ALLOWED = Map.of(
    Status.SCHEDULED, EnumSet.of(Status.COMPLETED, Status.CANCELLED),
    Status.COMPLETED, EnumSet.noneOf(Status.class),
    Status.CANCELLED, EnumSet.noneOf(Status.class));

void changeStatus(Appointment a, Status target) {
    if (!ALLOWED.get(a.getStatus()).contains(target))
        throw new ConflictException("Cannot move from " + a.getStatus() + " to " + target);
    a.setStatus(target);
}
```

**What you'll learn:** modelling a small state machine cleanly.

---

## HC-3 · Cancel an appointment (with a reason) 🟢

**What & why:** Cancelling shouldn't delete the row — we keep it for history. We
store *why* and *when*, free the slot, and (later) trigger an email + calendar
removal via an event.

**Steps:**
1. Add `cancelReason` and `cancelledAt` columns.
2. Endpoint sets status = CANCELLED, fills those fields.
3. Publish `AppointmentCancelledEvent` (used in Phase 4).

**Acceptance criteria:**
- [ ] Cancel stores reason + timestamp; status becomes CANCELLED.
- [ ] The slot is bookable again.
- [ ] A cancellation event is published.

**Concepts:** *Soft state change* (keep the record, change its status) · *domain event* (announce "this happened").

**What you'll learn:** why we prefer status changes over hard deletes for audit/history.

---

## HC-4 · Reschedule safely (optimistic locking) 🔴

**What & why:** Two admins open the same appointment and both edit it. Without
protection, the second save silently overwrites the first ("lost update").
**Optimistic locking** makes the second save fail so nothing is lost.

**Steps:**
1. Add a `@Version` field to the appointment entity.
2. Reschedule endpoint changes date/time/duration and **re-runs HC-1's checks**.
3. If two saves race, the stale one throws — return 409.

**Acceptance criteria:**
- [ ] Reschedule re-validates the new slot.
- [ ] Concurrent edit → the later save gets **409** (stale version).

**Concepts:**
- *Optimistic locking* — every row has a version number; on save, JPA checks the version hasn't changed. If it has, it fails instead of overwriting.

**Code snippet:**
```java
@Version
private Long version;   // add to Appointment
// In the global handler: catch ObjectOptimisticLockingFailureException -> 409
```

**What you'll learn:** how databases + JPA prevent two users clobbering each other's changes.

---

## HC-5 · Admin comments on an appointment 🟢

**What & why:** Staff want to jot notes on an appointment ("patient called to
confirm"). This is a classic **one-to-many** relationship.

**Steps:**
1. New entity `AppointmentComment` (id, appointment, authorName, text, createdAt).
2. `POST .../{id}/comments` to add, `GET .../{id}/comments` to list (newest first, paginated).

**Acceptance criteria:**
- [ ] Add a comment to an appointment.
- [ ] List comments newest-first with pagination.
- [ ] Comment on a missing appointment → 404.

**Concepts:** *`@ManyToOne` / `@OneToMany`* (a comment belongs to one appointment; an appointment has many comments) · *`Pageable`* (page/size/sort).

**What you'll learn:** entity relationships and pagination done right.

---

# PHASE 2 — Walk-in patient at booking time

## HC-6 · Find a patient by their code 🟢

**What & why:** Reception often has the patient's card/id (the `patientCode`).
Let them book by that code — we look up the patient first.

**Acceptance criteria:**
- [ ] Booking accepts `patientCode` and finds the active patient.
- [ ] Unknown / deleted code → 404 with a clear message.
- [ ] Booking by `patientId` still works.

**Concepts:** *Derived query* (Spring builds the SQL from the method name) · *`Optional`* (a value that may or may not be present).

**Code snippet:**
```java
Optional<Patient> findByPatientCodeIgnoreCase(String code);
// service: .orElseThrow(() -> new ResourceNotFoundException("No patient with code " + code));
```

---

## HC-7 · Book + create a brand-new walk-in patient (in one transaction) 🔴

**What & why:** A new patient walks in. We shouldn't force reception to create the
patient first, then book. Let the booking request carry either a `patientId`, a
`patientCode`, **or** a small `newPatient` object. If new, we create the patient
(and generate their code) **and** the appointment **together** — if anything
fails, both roll back.

**Steps (flow):**
1. Change the request DTO (a Java `record`) to accept one of the three inputs.
2. In the service, inside **one `@Transactional` method**:
   - if `patientId`/`patientCode` → load it;
   - else look up by email/phone (reuse if the person already exists);
   - else create a new patient.
3. Then validate the slot (HC-1) and save the appointment.

**Acceptance criteria:**
- [ ] Walk-in booking creates the patient (with code) **and** appointment atomically.
- [ ] If the appointment fails, the new patient is **not** saved (rollback).
- [ ] If the email/phone already exists, reuse that patient (no duplicates).
- [ ] Response tells you whether the patient was **created** or **matched**.

**Validation:** exactly one of `{patientId, patientCode, newPatient}` — enforce with a small custom class-level validator.

**Concepts:**
- *`@Transactional` atomicity* — everything in the method commits together or not at all.
- *Find-or-create* — reuse an existing record if it matches, else insert.
- *Class-level Bean Validation* — validate a rule that spans several fields.

**Code snippet:**
```java
public record BookRequest(Integer patientId, String patientCode,
                          NewPatient newPatient,   // minimal: name, phone, gender, dob
                          Integer doctorId, LocalDate date, LocalTime start, Integer duration) {}

@Transactional
public BookResult book(BookRequest r) {
    Patient p = resolveOrCreate(r);     // reuse by code/email/phone, else insert
    validateSlot(r);                    // HC-1
    Appointment saved = appointmentRepo.save(build(r, p));
    return new BookResult(saved, p.isNew());
}
```

**What you'll learn:** transactions across two inserts, and the find-or-create pattern (a lightweight Factory).

---

# PHASE 3 — Settings (needed by email, payments, Google)

## HC-8 · A settings store with encrypted secrets 🔴

**What & why:** Email SMTP, payment keys, and Google keys shouldn't be hard-coded.
Store them in the DB behind a simple service, and **encrypt** the secret ones so
they're safe at rest.

**Steps:**
1. `Setting` entity (key, value, type, isSecret).
2. `SettingsService` **facade** with typed getters (`getInt`, `getBool`, `getSecret`).
3. Encrypt secret values with Jasypt; never return them in plain text via the API.
4. Cache settings; an update refreshes the cache.

**Acceptance criteria:**
- [ ] SMTP / payment / reminder-time editable at runtime.
- [ ] Secret values stored encrypted; API never returns them raw.
- [ ] Reads are cached; updating a setting refreshes it.

**Concepts:**
- *Facade pattern* — one simple class hides the messy details (decrypt, cache, type-convert).
- *Encryption at rest* — secrets in the DB are unreadable without the key.

**Code snippet:**
```java
int hour = settings.getInt("reminder.hour", 18);
String key = settings.getSecret("razorpay.keySecret");   // decrypts on read
```

**What you'll learn:** configuration that changes without a redeploy, and keeping secrets safe.

---

# PHASE 4 — Events + Email (HTML templates, no Thymeleaf)

## HC-9 · Domain events that fire *after commit*, on a background thread 🔴

**What & why:** Booking an appointment should also send an email and (later) create
a Google Calendar event. We **don't** want to do those inside the booking method —
if the email server is slow, the user waits; if the DB save rolls back, we must
**not** send an email. The fix: publish an **event**, and handle it **after the
transaction commits**, on a **separate thread**.

**Steps:**
1. Publish `AppointmentBookedEvent` (and Cancelled/Completed) with
   `ApplicationEventPublisher`.
2. Write listeners annotated with `@Async` +
   `@TransactionalEventListener(phase = AFTER_COMMIT)`.
3. Enable async with `@EnableAsync` and a thread pool (or virtual threads).

**Acceptance criteria:**
- [ ] Side effects run **only after** a successful commit.
- [ ] A rollback → no email, no calendar event.
- [ ] The listener runs off the web thread (check the thread name in logs).
- [ ] A failing listener does **not** break the booking.

**Concepts:**
- *Observer pattern* — publishers announce events; listeners react. They don't know about each other.
- *`AFTER_COMMIT`* — run only once the DB change is safely committed.
- *`@Async`* — run on another thread so the user isn't kept waiting.

**Code snippet:**
```java
// publish (inside the service)
publisher.publishEvent(new AppointmentBookedEvent(appointmentId));

// react (a separate @Component)
@Async
@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
public void onBooked(AppointmentBookedEvent e) {
    emailService.sendConfirmation(e.appointmentId());
}

// config
@Configuration @EnableAsync
class AsyncConfig {
    @Bean ThreadPoolTaskExecutor taskExecutor() { /* core/max pool sizes */ }
}
```

**What you'll learn:** the single most important pattern for clean side effects — event-driven design.

---

## HC-10 · HTML email templates (stored in DB) + JavaMail 🟡

**What & why:** Emails should be **HTML**, and editable **without a redeploy**.
Store each template as an HTML string with `{{placeholders}}` in the DB, fill the
placeholders with a tiny template engine (**not Thymeleaf**), and send with
JavaMail. Different email types (confirmation, reminder, cancellation) are chosen
with the **Strategy pattern**.

**Steps:**
1. `EmailTemplate` entity (code, subject, htmlBody).
2. Render with **Handlebars.java** or commons-text `StringSubstitutor`.
3. Send the rendered HTML with `JavaMailSender` + `MimeMessageHelper` (html = true).
4. SMTP config comes from Settings (HC-8).

**Acceptance criteria:**
- [ ] Templates are DB rows; `{{patientName}}`, `{{doctorName}}`, `{{time}}` get filled.
- [ ] Email arrives as HTML.
- [ ] Confirmation / reminder / cancellation each resolve their own template.
- [ ] Missing template → safe fallback + a warning log.

**Concepts:**
- *Strategy pattern* — one class per email type behind a common interface; adding a new type is one new class, no `switch`.
- *Templating* — HTML with holes you fill at runtime.

**Code snippet (latest, no Thymeleaf):**
```java
// Option A: commons-text (simplest)
String html = new StringSubstitutor(Map.of(
        "patientName", p.getFirstName(),
        "time", "10:00 AM"), "{{", "}}").replace(template.getHtmlBody());

// Option B: Handlebars.java (supports loops/conditionals)
Template t = new Handlebars().compileInline(template.getHtmlBody());
String html = t.apply(model);

// send
MimeMessage msg = mailSender.createMimeMessage();
new MimeMessageHelper(msg, true, "UTF-8").setText(html, true);   // true = HTML
mailSender.send(msg);
```

**What you'll learn:** HTML email, DB-driven content, and the Strategy pattern.

---

## HC-11 · Confirmation & cancellation emails (wire it together) 🟢

**What & why:** Connect Phase-4 pieces: booking → confirmation email;
cancellation → cancellation email. All via the events from HC-9.

**Acceptance criteria:**
- [ ] Booking sends an HTML confirmation with the appointment details.
- [ ] Cancellation sends a notice.
- [ ] Emails go out after commit, on a background thread.

**What you'll learn:** composing small pieces (events + templates + mail) into a feature.

---

# PHASE 5 — Scheduling & bulk reminders

## HC-12 · Every day at 6 PM IST, remind tomorrow's patients (bulk) 🟡

**What & why:** A daily job runs at 18:00 India time, finds **tomorrow's**
scheduled appointments, and emails each patient a reminder — **once**.

**Steps:**
1. `@Scheduled(cron = "0 0 18 * * *", zone = "Asia/Kolkata")`.
2. One query for tomorrow's SCHEDULED appointments.
3. Send reminders; set a `reminderSentAt` flag so re-runs don't double-send.
4. Keep going if one email fails (collect failures).

**Acceptance criteria:**
- [ ] Runs at 18:00 IST; only tomorrow + SCHEDULED.
- [ ] Each patient reminded exactly once (idempotent).
- [ ] Running it again the same evening sends nothing new.
- [ ] One failed email doesn't stop the batch.

**Concepts:**
- *Cron + timezone* — schedule with an explicit zone; never trust the server's clock zone.
- *Idempotency* — safe to run twice; the flag prevents duplicates.
- *Bulk processing* — handle many rows in one pass (in chunks).

**Code snippet:**
```java
@Scheduled(cron = "0 0 18 * * *", zone = "Asia/Kolkata")
public void remindTomorrow() {
    LocalDate tomorrow = LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(1);
    for (Appointment a : repo.findTomorrowScheduledNotReminded(tomorrow)) {
        try { email.sendReminder(a); a.setReminderSentAt(Instant.now()); }
        catch (Exception ex) { log.warn("reminder failed for {}", a.getId(), ex); }
    }
}
```

**What you'll learn:** scheduled jobs, timezones, and writing jobs that are safe to re-run.

---

## HC-13 · Run the job once across many servers (ShedLock) 🔴

**What & why:** If you deploy 2+ copies of the app, the reminder job would run
twice. **ShedLock** makes only one instance run it.

**Acceptance criteria:**
- [ ] With N instances, the job body runs on exactly one.
- [ ] If a node dies mid-run, the lock releases.

**Concepts:** *Distributed lock* — a shared "only one at a time" flag (in the DB) across servers.

**What you'll learn:** a real production concern most tutorials skip.

---

# PHASE 6 — Caching

## HC-14 · Cache the data that's read a lot 🟡

**What & why:** Specialties and doctor availability are read constantly but change
rarely. Cache them so we don't hit the DB every time. The hard part is
**invalidation** — clearing the cache when the data changes.

**Acceptance criteria:**
- [ ] Repeated reads are served from cache (prove it via a log/metric).
- [ ] A write **evicts** the affected entry (not the whole cache).
- [ ] Entries expire after a sensible TTL.

**Concepts:** *Spring Cache abstraction* (`@Cacheable` / `@CacheEvict`) · *cache invalidation* (the famously hard part).

**Code snippet:**
```java
@Cacheable(value = "availability", key = "#doctorId")
public List<Availability> forDoctor(Integer doctorId) { ... }

@CacheEvict(value = "availability", key = "#doctorId")   // on any write
public void updateAvailability(Integer doctorId, ...) { ... }
```

**What you'll learn:** caching and — more importantly — how to invalidate it correctly.

---

# PHASE 7 — Reporting with database views

## HC-15 · Create SQL views for reporting (via migration) 🟡

**What & why:** Let the database do the heavy counting. A **view** is a saved query
you can read like a table. Create them with a Flyway migration.

**Acceptance criteria:**
- [ ] Views created through a versioned migration.
- [ ] Mapped **read-only** (no writing to a view).

**Concepts:** *SQL view* · *Flyway migration* (versioned `.sql` files) · *`@Immutable` read-only entity*.

**Code snippet:**
```sql
-- V2__reporting_views.sql
CREATE VIEW v_doctor_monthly_load AS
SELECT doctor_id,
       DATE_FORMAT(appointment_date, '%Y-%m') AS ym,
       COUNT(*)                       AS appt_count,
       COUNT(DISTINCT patient_id)     AS patients
FROM appointments
WHERE status <> 'CANCELLED'
GROUP BY doctor_id, ym;
```

**What you'll learn:** pushing aggregation into the DB and versioning schema changes.

---

## HC-16 · Dashboard summary endpoint 🟡

**What & why:** One endpoint that returns the numbers a dashboard shows: today's
appointments, counts by status, totals, top specialties — in a few queries, not
dozens.

**Acceptance criteria:**
- [ ] Returns today's count, status breakdown, patient/doctor totals, top specialties.
- [ ] Built with a handful of efficient queries.

**Concepts:** *JPA interface projections* (map query rows straight to a small read-only interface) · *aggregate queries*.

**What you'll learn:** efficient read models for dashboards.

---

## HC-17 · Monthly doctor load report 🟢

**What & why:** "How many patients did each doctor see this month?" — read straight
from the view (HC-15).

**Acceptance criteria:**
- [ ] `GET /api/v1/reports/doctors/monthly?month=YYYY-MM` returns per-doctor rows.
- [ ] Sortable by appointment count; paginated. (Export it in Phase 8.)

**What you'll learn:** reading from a view and shaping report responses.

---

# PHASE 8 — Documents (HTML → PDF, Excel, async)

## HC-18 · Async Excel export with a job status 🔴

**What & why:** Big exports take time. Don't make the user's request hang. Instead:
submit the export → get a **job id** immediately → poll until it's ready →
download.

**Steps:**
1. `POST /exports/appointments` returns **202** + `jobId`.
2. A background method (`@Async`) builds the `.xlsx` with POI's **streaming**
   workbook and marks the job READY / FAILED.
3. `GET /exports/{jobId}` returns status; `GET /exports/{jobId}/file` downloads.

**Acceptance criteria:**
- [ ] Submit returns 202 + jobId right away.
- [ ] Status goes PENDING → READY / FAILED.
- [ ] Large exports don't run out of memory (use `SXSSFWorkbook`).

**Concepts:** *`@Async` + `CompletableFuture`* · *job-status pattern* (submit → poll → download) · *streaming Excel*.

**Code snippet:**
```java
@Async
public CompletableFuture<Void> buildXlsx(String jobId, ReportQuery q) {
    try (SXSSFWorkbook wb = new SXSSFWorkbook(100)) {  // keep 100 rows in memory
        // write rows...
        store(jobId, wb); jobs.markReady(jobId);
    } catch (Exception e) { jobs.markFailed(jobId, e.getMessage()); }
    return CompletableFuture.completedFuture(null);
}
```

**What you'll learn:** the correct pattern for slow/large work behind an HTTP API.

---

## HC-19 · HTML → PDF slips & reports 🟡

**What & why:** Generate an appointment slip and the monthly report as PDF. We
**design the PDF as an HTML page** (easy to style with CSS) and convert it with
**openhtmltopdf** — the same HTML-template approach as our emails, so you reuse
what you learned in HC-10.

**Acceptance criteria:**
- [ ] Appointment slip PDF (patient, doctor, date/time, fee).
- [ ] Monthly report PDF from the view data.
- [ ] Generated on a background thread (reuse HC-18's job pattern for big ones).

**Concepts:** *HTML → PDF* (author in HTML+CSS, render to PDF) · reuse of the templating from HC-10.

**Code snippet (openhtmltopdf, no Thymeleaf):**
```java
String html = render("slip.html", model);   // same {{placeholder}} engine as emails
try (var out = new FileOutputStream(file)) {
    var b = new com.openhtmltopdf.pdfboxout.PdfRendererBuilder();
    b.withHtmlContent(html, null);
    b.toStream(out);
    b.run();
}
```

**What you'll learn:** producing PDFs the easy way — by writing HTML.

---

# PHASE 9 — Payments (Razorpay / Stripe, test mode)

> **Free for developers?** Yes. **Stripe test mode** (test card `4242 4242 4242 4242`,
> any future expiry & any CVC), **Razorpay test mode** (test cards + test UPI), and
> **PayPal Sandbox** are all free — no real money moves. Since HealthConnect is
> India/INR-focused, **Razorpay** is a natural fit; **Stripe** has the best docs.
> We'll support **both** behind one interface using the **Strategy pattern**.

## HC-20 · One payment interface, many gateways (Strategy + Factory) 🟡

**What & why:** Don't hard-wire one payment provider. Define a `PaymentGateway`
interface; write `RazorpayGateway` and `StripeGateway`; pick which to use from
Settings (HC-8). Adding a third gateway later is one new class.

**Acceptance criteria:**
- [ ] A `PaymentGateway` interface with `createOrder(...)` and `verify(...)`.
- [ ] Razorpay and Stripe implementations.
- [ ] The active gateway is chosen from settings at runtime.

**Concepts:**
- *Strategy pattern* — interchangeable algorithms (gateways) behind one interface.
- *Factory* — pick the right implementation by name/config.

**Code snippet:**
```java
public interface PaymentGateway {
    String name();                                   // "razorpay" | "stripe"
    PaymentOrder createOrder(long amountPaise, String currency, String refId);
    boolean verify(PaymentCallback cb);              // signature check
}

@Component
class PaymentGatewayFactory {
    private final Map<String, PaymentGateway> byName;  // Spring injects all impls
    PaymentGateway active(String cfgName) { return byName.get(cfgName); }
}
```

**What you'll learn:** the Strategy + Factory combo — the textbook way to support pluggable providers.

---

## HC-21 · Create a payment order for the consultation fee 🟡

**What & why:** When an appointment is booked (or from a "Pay" action), create a
payment **order** for the doctor's consultation fee via the active gateway, and
store a `Payment` row (status = CREATED).

**Steps:**
1. `POST /appointments/{id}/pay` → gateway `createOrder(fee, "INR", appointmentRef)`.
2. Save a `Payment` (appointmentId, gateway, orderId, amount, status).
3. Return the order id + key so the frontend can open the checkout.

**Acceptance criteria:**
- [ ] Creates a real **test-mode** order via Razorpay/Stripe.
- [ ] A `Payment` row is saved as CREATED.
- [ ] Amount matches the doctor's consultation fee (in the smallest unit — paise/cents).

**Validation:** amount > 0; currency matches; appointment exists and isn't already paid.

**Concepts:** *money in the smallest unit* (store paise/cents as integers, never floats) · *SDK usage* (Razorpay/Stripe Java client).

**Code snippet (Razorpay test mode):**
```java
RazorpayClient client = new RazorpayClient(keyId, keySecret);   // test keys
JSONObject req = new JSONObject()
    .put("amount", feePaise)      // e.g. 50000 = ₹500.00
    .put("currency", "INR")
    .put("receipt", "appt_" + appointmentId);
Order order = client.orders.create(req);
```

**What you'll learn:** integrating a real payment SDK and modelling money correctly.

---

## HC-22 · Verify the payment + handle the webhook 🔴

**What & why:** After the user pays, the gateway calls back (and also sends a
**webhook**). We must **verify the signature** (so nobody fakes a payment), mark
the `Payment` PAID, mark the appointment paid, and publish a `PaymentReceivedEvent`
(email receipt via Phase 4). Webhooks can arrive twice → handle **idempotently**.

**Acceptance criteria:**
- [ ] Signature verified before trusting any callback/webhook.
- [ ] On success: Payment = PAID, appointment marked paid, receipt event published.
- [ ] Duplicate webhook doesn't double-process (idempotent by order/payment id).
- [ ] Failed/invalid signature → 400, nothing changes.

**Concepts:**
- *Webhook* — the provider POSTs to your server when something happens.
- *Signature verification (HMAC)* — proves the callback really came from the gateway.
- *Idempotency* — the same webhook twice = one effect.

**Code snippet (Razorpay signature check):**
```java
String expected = HmacUtils.hmacSha256Hex(keySecret, orderId + "|" + paymentId);
boolean ok = MessageDigest.isEqual(
        expected.getBytes(UTF_8), receivedSignature.getBytes(UTF_8));
if (!ok) throw new BadRequestException("Payment signature mismatch");
```

**What you'll learn:** the security-critical parts of payments — signatures, webhooks, idempotency.

---

# PHASE 10 — Google Calendar integration (3rd-party)

## HC-23 · Connect to Google from Settings 🟡

**What & why:** Configure the Google API client using a **service-account** key
stored in Settings (HC-8). A "test connection" endpoint proves it works.

**Acceptance criteria:**
- [ ] Client authenticates with the stored service account.
- [ ] Test endpoint reports success/failure clearly.

**Concepts:** *service account / OAuth2* (server-to-server auth) · *secure secret storage*.

**What you'll learn:** authenticating to a big third-party API.

---

## HC-24 · One Google Calendar per doctor 🟡

**What & why:** Give each doctor their own Google Calendar and save its
`googleCalendarId`. Wrap the Google SDK behind an **Adapter** so the rest of the
app never touches Google types directly.

**Acceptance criteria:**
- [ ] Each doctor ends up with a stored `googleCalendarId`.
- [ ] Idempotent — never creates a second calendar for the same doctor.

**Concepts:** *Adapter pattern* — translate our world ↔ Google's API · *idempotency* · *storing external ids*.

**What you'll learn:** isolating a third-party SDK behind your own clean interface.

---

## HC-25 · Sync bookings to Google Calendar (resilient) 🔴

**What & why:** Driven by the events from HC-9: booking → create a calendar event
in the doctor's calendar; cancel → delete it; reschedule → update it. Google might
be slow or down — that must **never** fail the booking. Use **retry + circuit
breaker**, store the `googleEventId`, and keep it idempotent.

**Acceptance criteria:**
- [ ] Booking creates a matching calendar event; cancel removes it.
- [ ] A Google failure is retried; the booking still succeeds (eventual consistency).
- [ ] Retries don't create duplicate events.

**Concepts:**
- *Resilience4j retry / circuit breaker* — retry transient failures; stop hammering a dead service.
- *Eventual consistency* — the calendar catches up shortly after; it isn't part of the booking transaction.

**Code snippet:**
```java
@Retry(name = "gcal")
@CircuitBreaker(name = "gcal", fallbackMethod = "queueForLater")
public String createEvent(String calendarId, AppointmentView a) { ... }
```

**What you'll learn:** calling flaky external services without letting them break your app.

---

# PHASE 11 — Bulk operations

## HC-26 · Bulk import patients from CSV/Excel 🔴

**What & why:** Upload a file of patients; validate every row; insert the good ones
in **batches**; return a report saying which rows worked and exactly why the rest
failed.

**Acceptance criteria:**
- [ ] Partial success — valid rows import even if some fail.
- [ ] Per-row errors (line number + reason).
- [ ] Inserts use **JDBC batching**; a big file doesn't blow up memory.

**Concepts:** *file parsing* (Apache POI / OpenCSV) · *JDBC batch insert* (send many inserts at once) · *chunked transactions*.

**What you'll learn:** processing data at volume, the professional way.

---

# Noticed improvements (outside the phases)

Small, real fixes spotted while building the app. They don't depend on the phase order — pick them
up any time.

## NI-1 · Max booking window — reject dates too far ahead 🟢

**What & why:** Today `CommonUtils.validateDateAndTime` only rejects times in the **past** — there is
**no upper limit**, so a patient could book months ahead. A patient should be able to book only up to
**N days** ahead (e.g. 15); admin may have a wider window.

**Steps:**
1. Add a max-ahead check: reject `appointmentDate` more than **N days** from today.
2. Make **N a setting** (`app_setting`), not a hard-coded constant — patient vs admin can differ.
3. Apply it in **both** booking paths: patient (`CustomerPortalService.book`) and admin create
   (`AppointmentService.createAppointment`).

**Acceptance criteria:**
- [ ] Booking more than N days ahead → **400** with a clear message.
- [ ] N comes from settings (configurable), with a sensible default of 15.
- [ ] Patient and admin can have different windows.

**Concepts:** *configurable business rule* (a limit that lives in settings, not code) · *shared
validation* (one rule, reused by both booking paths — see HC-1).

> 📌 **About the "daily 6 PM reminder for tomorrow's patients":** that idea is **already a ticket** —
> the scheduled job is **HC-12** (Phase 5) and the HTML email template is **HC-10** (Phase 4). No
> separate backlog item is needed; build those two to get it.

---

## NI-2 · Safe patient deletion — block active schedules, disable login & hide old history 🟡

**What & why:** Right now `DELETE /api/v1/patients/{id}` only soft-deletes the `Patient` row. That causes 3 bugs:
1. **Active `SCHEDULED` appointments are not blocked:** You can delete a patient who still has an upcoming visit booked with a doctor.
2. **Deleted patient can still log in to the portal:** Their account in `app_user` (`User.patientId`) stays `enabled = true`, so they can still log in and keep using old JWT tokens.
3. **`All Appointments` (`GET /api/v1/appointments?page=0&size=20`) crashes with `500`:** Any remaining `Appointment` row pointing to a soft-deleted `Patient` throws `EntityNotFoundException` (`"An error occurred"`).

**Business rule:**
- Patient has **at least 1 active `SCHEDULED` appointment** → **block delete** (**409 Conflict**).
- Patient has **NO `SCHEDULED` appointments** (only `COMPLETED`, `CANCELLED`, `NO_SHOW`, or none) → **allow delete**, **disable their portal login**, and **soft-delete their old appointments, consultations, ordered tests & reports** so nothing crashes.

---

### How to build `NI-2` (4 small tasks — do them in order)

> **Industry tip:** Do **one small task** at a time, test it, and think through the code yourself using the file and method pointers below.

#### Task 1 · Block delete if the patient has an active `SCHEDULED` appointment
- **Why:** Deleting a patient with an upcoming appointment breaks the doctor's schedule. Business-rule conflicts return **409 Conflict**, and `@Transactional` ensures all deletes run together or roll back together.
- **Files & methods:**
  - `AppointmentRepository` → add a derived query method `existsByPatientIdAndStatus(Integer patientId, AppointmentStatus status)` (plus `findAllByPatientId(Integer patientId)` for Task 3).
  - `PatientService.deletePatientById(Integer id)` → mark with `@Transactional`, check if any `AppointmentStatus.SCHEDULED` appointment exists for this `id`, and throw `AppointmentConflictException` (already mapped to **409** in `GlobalExceptionHandler`).

#### Task 2 · Disable the patient's portal login & reject old JWT tokens
- **Why:** Setting `enabled = false` stops new logins (`AuthService.login`), and checking `user.isEnabled()` stops an already-logged-in user from using an old JWT token.
- **Files & methods:**
  - `UserRepository` → add `findAllByPatientId(Integer patientId)`.
  - `PatientService.deletePatientById(Integer id)` → find all users linked to this patient, set `enabled = false`, and save them.
  - `CurrentUserProvider.currentUser()` → after loading `User`, check `user.isEnabled()`; if `false`, throw `DisabledException`.
  - `GlobalExceptionHandler` → add an `@ExceptionHandler(DisabledException.class)` (next to `handleBadCredentials`) returning **401 Unauthorized**.

#### Task 3 · Soft-delete the patient's old history (`OrderedTest`, `Consultation`, `Appointment`, `PatientReport`)
- **Why:** `Appointment`, `Consultation`, `OrderedTest`, and `PatientReport` all extend `BaseEntity` and already have `@SQLDelete`. Soft-deleting them alongside the patient keeps **All Appointments**, **Doctor Schedule**, and **Lab Orders** clean with zero `500` crashes.
- **Files & methods:**
  - `PatientService` → inject `ConsultationRepository`, `OrderedTestRepository`, and `PatientReportRepository`.
  - `PatientService.deletePatientById(Integer id)` → before deleting the `Patient`:
    1. Fetch the patient's old appointments via `AppointmentRepository.findAllByPatientId(id)`.
    2. For each appointment, delete its ordered tests (`OrderedTestRepository.findByAppointmentIdOrderByIdAsc`) and its consultation if present (`ConsultationRepository.findByAppointmentId`).
    3. Delete the old appointments (`appointmentRepository.deleteAll(...)`) and the patient's reports (`PatientReportRepository.findByPatientIdOrderByCreatedAtDesc(id)`).
    4. Finally delete the `Patient` (`patientRepository.delete(patient)`).

#### Task 4 · Step-by-step testing checklist (Swagger / Postman)
- **Step 1 (Blocked case):** Book 1 `SCHEDULED` appointment for a patient → `DELETE /api/v1/patients/{id}` must return **409 Conflict**; patient and user remain active.
- **Step 2 (Allowed case):** Mark that appointment `COMPLETED` (or use a patient with 0 `SCHEDULED` appointments) → `DELETE /api/v1/patients/{id}` must return **200 OK**.
- **Step 3 (Login & old token blocked):** `POST /api/v1/auth/login` with that patient's credentials → **401**; calling `GET /api/v1/customer-portal/appointments` with their *old* Bearer token → **401**.
- **Step 4 (No other API breaks):**
  - `GET /api/v1/appointments?page=0&size=20` → **200 OK** (no 500 crash).
  - `GET /api/v1/appointments/{doctorId}` → **200 OK**.
  - `GET /api/v1/reports/lab-orders` → **200 OK**.
  - `GET /api/v1/patients/{id}/details` → **404 Not Found**.

**Concepts:** *`@Transactional` atomicity* · *`409 Conflict` business validation* · *credential revocation* · *cascading soft-delete*.

---

## NI-3 · Safe doctor deactivation (`active = false`) — protect schedules & preserve patient history 🟡

**What & why:** Today `DoctorService.deleteDoctorById` calls `doctorRepository.delete(doctor)` (`is_deleted = true`) with no checks. That causes two major bugs:
1. **Patients lose their own appointment history & prescriptions:** Soft-deleting a `Doctor` breaks `GET /api/v1/appointments` and `GET /api/v1/customer-portal/appointments` (`EntityNotFoundException` 500) on past `COMPLETED` visits.
2. **Active `SCHEDULED` appointments & doctor login are ignored:** A doctor with upcoming patient visits can be deleted, and their login (`User.doctorId`) stays active.

**Business rule:**
- Doctor has **at least 1 active `SCHEDULED` appointment** → **block delete/deactivate** (**409 Conflict**).
- Doctor has **NO `SCHEDULED` appointments** → **do NOT set `is_deleted = true`**. Instead, mark **`active = false`** on the doctor and **disable their portal login** (`User.enabled = false`).
- **Result:** Inactive doctors cannot log in, disappear from the Doctors list, and cannot receive new bookings — **while patients still see their full past appointment history, the doctor's real name, and prescription PDFs with zero crashes.**

---

### How to build `NI-3` (4 small tasks — do them in order)

#### Task 1 · Add `active` flag to `Doctor` & exclude inactive doctors from searches/booking
- **Why:** Filtering on `active = true` keeps inactive doctors out of booking and admin screens while leaving `is_deleted = false` untouched so historical appointments never break.
- **Files & methods:**
  - `Doctor` entity → add `private boolean active = true;` (`@Column(name = "active", nullable = false)`, `@Builder.Default`). *(After `ddl-auto=update`, verify existing DB rows in `doctors` have `active = true`.)*
  - `DoctorRepository` → add `findByIdAndActiveTrue(Integer id)` and update `findActiveDoctorForUpdate` to also check `d.active = true`.
  - `DoctorSpecification.search` → add a predicate requiring `active == true`.

#### Task 2 · Block deactivation if `SCHEDULED` appointments exist & disable doctor's login
- **Why:** Prevents leaving patients with orphaned upcoming bookings and locks the doctor out immediately.
- **Files & methods:**
  - `AppointmentRepository` → add `existsByDoctorIdAndStatus(Integer doctorId, AppointmentStatus status)`.
  - `UserRepository` → add `findAllByDoctorId(Integer doctorId)`.
  - `DoctorService` → inject `AppointmentRepository` and `UserRepository`:
    - In `deleteDoctorById(Integer id)` (add `@Transactional`): load via `findByIdAndActiveTrue`, throw `AppointmentConflictException` (**409**) if any `SCHEDULED` appointment exists, disable all linked `User` accounts (`enabled = false`), and set `doctor.setActive(false)` + save (instead of `doctorRepository.delete`).
    - In `searchDoctors` (single-id branch) and `updateDoctor`: switch `findById` to `findByIdAndActiveTrue`.

#### Task 3 · Exclude inactive doctors from Customer Portal & availability/specialty edits
- **Why:** Patients should not see or book inactive doctors, and admins should not edit availability/specialties for deactivated doctors.
- **Files & methods:**
  - `CustomerPortalService.availableDoctors` → skip any `Doctor` where `!doctor.isActive()`.
  - `DoctorAvailabilityService` (`createOrUpdateDoctorAvailability`, `getDoctorDetails`) & `DoctorSpecialtyService` (`assignSpecialties`, `removeSpecialty`) → switch to `DoctorRepository.findByIdAndActiveTrue(doctorId)`.

#### Task 4 · Step-by-step testing checklist (Swagger / Postman)
- **Step 1 (Blocked case):** Doctor has 1 upcoming `SCHEDULED` appointment → `DELETE /api/v1/doctors/{id}` returns **409 Conflict**.
- **Step 2 (Allowed case):** Doctor has only `COMPLETED` / `CANCELLED` / `NO_SHOW` (or 0) appointments → `DELETE /api/v1/doctors/{id}` returns **200 OK**.
- **Step 3 (Doctor hidden & locked out):**
  - `POST /api/v1/auth/login` with doctor credentials → **401** (and old JWT fails on `/api/v1/doctor-portal/**`).
  - Doctor is absent from `POST /api/v1/doctors/search` and `GET /api/v1/customer-portal/doctors`.
  - Booking a new appointment for that doctor (`POST /api/v1/appointments` or `/customer-portal/appointments`) → **404 Not Found**.
- **Step 4 (Patient history preserved):**
  - Log in as a patient who had a past `COMPLETED` visit with that inactive doctor.
  - `GET /api/v1/customer-portal/appointments`, `GET /api/v1/appointments/{id}/consultation/pdf`, and `GET /api/v1/appointments?page=0&size=20` all return **200 OK** and **still display the doctor's real name and full visit history**.

**Concepts:** *archive flag (`active`) vs soft-delete (`is_deleted`)* · *preserving medical history* · *pre-deactivation guard (`409 Conflict`)* · *credential revocation*.

---

## NI-4 · Appointment time guards, `NO_SHOW` status, patient overlap & scheduler 🟡

**What & why:** A few subtle bugs remain in appointment booking and status updates:
1. **Midnight wraparound:** `startTime.plusMinutes(durationMinutes)` can wrap into the next day (e.g., `17:30` + `durationMinutes = 400` → `00:10`), bypassing end-of-day availability checks, and `SlotService.freeSlots` can infinite-loop if `slotMinutes <= 0` or a slot wraps past midnight.
2. **`NO_SHOW` missing from state table:** `AppointmentService.ALLOWED` does not include `AppointmentStatus.NO_SHOW`, so calling `PATCH /appointments/{id}/status` on a `NO_SHOW` row throws **400** (`IllegalArgumentException`) instead of **409** (`AppointmentConflictException`).
3. **Patient double-booking:** We block two patients from booking the same doctor at the same time, but one patient can still book two different doctors at the exact same slot.
4. **Once-daily `NO_SHOW` scheduler & timezone mismatch:** `AppointmentScheduler` only runs once a day at `10:10 AM`, and `CommonUtils.validateDateAndTime` uses JVM default timezone instead of `Asia/Kolkata`.

### How to build `NI-4` (4 small tasks)

#### Task 1 · Guard `durationMinutes`, midnight wrap & `SlotService` loop
- **Files & methods:**
  - `CreateAppointmentRequest` → add `@Max` on `durationMinutes` (e.g., `120` or `180` minutes).
  - `AppointmentService.createAppointment` & `AppointmentService.rescheduleAppointment` → after computing `endTime`, reject with **400** (`IllegalArgumentException`) if `!endTime.isAfter(startTime)`.
  - `SlotService.freeSlots` → return empty / throw **400** if `slotMinutes <= 0`, and stop the loop if `start.plusMinutes(slotMinutes)` wraps past midnight (`!end.isAfter(start)`).

#### Task 2 · Prevent patient double-booking
- **Files & methods:**
  - `AppointmentRepository` → add an overlap query checking `patient.id = :patientId` (ignoring `CANCELLED` and `deleted = true`, plus `id <> :excludedId` for reschedule).
  - `AppointmentService.createAppointment` & `AppointmentService.rescheduleAppointment` → call the check and throw `AppointmentConflictException` (**409**) if the patient already has an overlapping appointment.

#### Task 3 · Fix `NO_SHOW` transitions, scheduler interval & clinic timezone
- **Files & methods:**
  - `AppointmentService.ALLOWED` → add `AppointmentStatus.NO_SHOW` mapped to `EnumSet.noneOf(AppointmentStatus.class)` (or allowed targets if reception can reschedule/cancel).
  - `AppointmentScheduler.markNoShowAppointments` → change cron from `0 10 10 * * *` to run periodically during the day (e.g., every 15 or 30 minutes) and filter `a.deleted = false` in `AppointmentRepository.markMissedAppointments`.
  - `CommonUtils.validateDateAndTime` → use `LocalDateTime.now(ZoneId.of("Asia/Kolkata"))` so server timezone differences don't reject valid slots.

#### Task 4 · Test checklist
- [ ] Booking with `durationMinutes` > max or crossing midnight → **400**.
- [ ] Same patient booking two doctors at overlapping times → **409 Conflict**.
- [ ] Updating status of a `NO_SHOW` appointment → **409 Conflict** (not 400).
- [ ] `SlotService` with `slotMinutes = 0` or near-midnight window terminates immediately without hanging.

**Concepts:** *Bean Validation (`@Max`)* · *interval wraparound guards* · *cron scheduling* · *consistent `ZoneId`*.

---

## NI-5 · Doctor availability clinic hours, break validation & HTTP status fixes 🟢

**What & why:**
1. `DoctorAvailabilityController` catches `Exception` in `createOrUpdateDoctor` and returns **500** for every error (hiding `404` and `400`), and `getDoctorDetails` (`@GetMapping`) returns **201 CREATED** instead of **200 OK**.
2. `DoctorAvailabilityService.validateAvailability` does not enforce clinic operating hours (so someone can still save a night shift like `15:00 → 23:55`) and never validates `breakStartTime` / `breakEndTime`.
3. `deleteDoctorAvailability` lacks `@Transactional` while reading lazy `availability.getDoctor().getId()` with `open-in-view=false`.

### How to build `NI-5` (4 small tasks)

#### Task 1 · Fix `DoctorAvailabilityController` status codes & remove catch-all `try/catch`
- **Files & methods:**
  - `DoctorAvailabilityController.createOrUpdateDoctor` → remove the `try { ... } catch (Exception e)` block so `GlobalExceptionHandler` properly returns **400** / **404**.
  - `DoctorAvailabilityController.getDoctorDetails` → change `HttpStatus.CREATED` to `HttpStatus.OK`.

#### Task 2 · Enforce clinic working hours & break validation
- **Files & methods:**
  - `DoctorAvailabilityService.validateAvailability` →
    1. Enforce clinic open/close hours (e.g., `startTime` not before `06:00` and `endTime` not after `18:00` / `20:00` — read the limit from `SettingService.getOrDefault` if you want it configurable without code changes).
    2. Validate break times: reject if only one of `breakStartTime` / `breakEndTime` is set, if `breakStartTime >= breakEndTime`, or if the break is outside `[startTime, endTime]`.
  - `DoctorAvailabilityService.createOrUpdateDoctorAvailability` → reject duplicate `dayOfWeek` items inside the same request list with **400** before saving.

#### Task 3 · Add `@Transactional` on delete
- **Files & methods:**
  - `DoctorAvailabilityService.deleteDoctorAvailability` → add Spring's `@Transactional` so lazy `availability.getDoctor().getId()` never risks a `LazyInitializationException`.

#### Task 4 · Test checklist
- [ ] `GET /api/v1/doctors/details/{doctorId}` returns **200 OK** (not 201).
- [ ] Posting availability for a missing `doctorId` returns **404** (not 500).
- [ ] Saving night hours (e.g. `15:00 → 23:55`), invalid breaks (`breakStart > breakEnd` or outside shift), or duplicate weekdays in one payload returns **400**.

**Concepts:** *REST HTTP semantics (`200` vs `201` vs `400`/`404`)* · *letting `@RestControllerAdvice` handle errors* · *domain boundary validation*.

---

## NI-6 · Follow-up, consultation, PDF & lab-order safety guards 🟢

**What & why:** Several visit-workflow endpoints lack basic status or null checks:
1. `DoctorPortalService.scheduleFollowUp` crashes with a `NullPointerException` if `followUpValidUntil` is `null`, and `scheduleFollowUp`, `refer`, and `orderTests` work even on `CANCELLED` or `NO_SHOW` visits.
2. `ConsultationService.createConsultation` allows saving a consultation on a `NO_SHOW` visit, and `applyMedicines` throws NPE if `medicines` is `null`.
3. `ConsultationPdfService.recommendedTestRows` calls `t.getCategory().name()` without a null check.
4. `TestOrderService.order` does not check if `appointmentId` exists / isn't `CANCELLED` or `NO_SHOW`, ignores `LabTest.active`, and silently skips unknown `labTestIds`.

### How to build `NI-6` (4 small tasks)

#### Task 1 · Guard `DoctorPortalService` & `DoctorPortalController`
- **Files & methods:**
  - `DoctorPortalController.orderTests` → add `@Valid` on `@RequestBody OrderTestsRequest`.
  - `DoctorPortalService.scheduleFollowUp` → null-check `appointment.getFollowUpValidUntil()` before comparing dates, and block `CANCELLED` / `NO_SHOW` appointments with `AppointmentConflictException` (**409**).
  - `DoctorPortalService.refer` & `DoctorPortalService.orderTests` → block `CANCELLED` / `NO_SHOW` appointments, and verify the target `specialtyId` exists in `refer`.

#### Task 2 · Guard `ConsultationService` & `ConsultationPdfService`
- **Files & methods:**
  - `ConsultationService.createConsultation` → block `NO_SHOW` (in addition to `CANCELLED`).
  - `ConsultationService.applyMedicines` → treat `request.getMedicines() == null` as an empty list instead of throwing NPE.
  - `ConsultationPdfService.recommendedTestRows` → null-check `t.getCategory()` before calling `.name()`.

#### Task 3 · Validate appointment & active tests in `TestOrderService`
- **Files & methods:**
  - `TestOrderService.order` → load the `Appointment` via `AppointmentRepository` (**404** if missing, **409** if `CANCELLED`/`NO_SHOW`), reject unknown `labTestIds` (**404**), and reject inactive `LabTest` items (`!test.isActive()` → **400**).

#### Task 4 · Test checklist
- [ ] Ordering tests, referring, or recording a consultation on a `CANCELLED` or `NO_SHOW` visit → **409**.
- [ ] Saving a consultation with `"medicines": null` → **200/201** (or clean **400** if required) without NPE.
- [ ] Ordering a non-existent or inactive `labTestId` → **404** / **400**.

**Concepts:** *defensive null checks* · *enforcing lifecycle state across related endpoints*.

---

## NI-7 · Patient, doctor & specialty `PUT` update validation fixes 🟢

**What & why:**
1. `PatientController.updatePatientById`, `DoctorController.updateDoctor`, and `SpecialtyController.updateSpecialty` omit `@Valid`.
2. `PatientService.updateExistPatientById` does not check for duplicate email against other patients before saving (unlike `DoctorService.updateDoctor`).
3. `SpecialityService` (`getSpecialties`, `updateSpeciality`, `deleteSpeciality`) throws `IllegalArgumentException` (**400**) instead of `ResourceNotFoundException` (**404**) for missing IDs, and `updateSpeciality` ignores `name` and rejects `null` description.

### How to build `NI-7` (4 small tasks)

#### Task 1 · Add dedicated update DTOs (or `@Valid`) on `PUT` endpoints
- **Files & methods:**
  - `PatientController.updatePatientById`, `DoctorController.updateDoctor`, `SpecialtyController.updateSpecialty` → add `@Valid` (if reusing `Create*Request` causes required-field friction on partial updates, create `UpdatePatientRequest`, `UpdateDoctorRequest`, `UpdateSpecialtyRequest`).

#### Task 2 · Check duplicate email on patient update
- **Files & methods:**
  - `PatientRepository` → add `boolean existsByEmailIgnoreCaseAndIdNot(String email, Integer id)`.
  - `PatientService.updateExistPatientById` → trim/validate `email` and throw **409** (`EmailExistException`) if another patient already uses it; add `@Transactional`.

#### Task 3 · Fix `SpecialityService` 404s and update behavior
- **Files & methods:**
  - `SpecialityService` (`getSpecialties`, `updateSpeciality`, `deleteSpeciality`) → throw `ResourceNotFoundException` (**404**) when the specialty ID is not found.
  - `SpecialityService.updateSpeciality` → allow updating `name` (checking duplicates against other rows) and allow `description` to be updated cleanly without throwing on `null`; add `@Transactional`.

#### Task 4 · Test checklist
- [ ] Updating a patient with another patient's email → **409** (not 500).
- [ ] Updating a patient/doctor with invalid email or phone format → **400** validation error.
- [ ] Updating or deleting a non-existent specialty ID → **404 Not Found**.

**Concepts:** *separate Create vs Update DTOs* · *uniqueness checks excluding current row (`IdNot`)* · *correct `404` vs `400` status codes*.

---

## NI-8 · Clean up `GlobalExceptionHandler` & map missing HTTP errors 🟢

**What & why:** `GlobalExceptionHandler` still has a debug `System.out.println` (`🔥`), only lists one allowed method on `405`, and lets common client errors (missing query param, bad URL, oversized upload, bean constraint violation) fall into the generic `500 "An error occurred"` handler.

### How to build `NI-8` (3 small tasks)

#### Task 1 · Clean up `405` handler
- **Files & methods:**
  - `GlobalExceptionHandler.handleMethodNotAllowed` → remove `System.out.println(...)` and join all supported HTTP methods in the error message.

#### Task 2 · Map common Spring/JPA exceptions to proper 4xx codes
- **Files & methods:**
  - `GlobalExceptionHandler` → add `@ExceptionHandler` methods for:
    - `MissingServletRequestParameterException` → **400 Bad Request**
    - `NoResourceFoundException` → **404 Not Found**
    - `MaxUploadSizeExceededException` → **413 Payload Too Large**
    - `jakarta.validation.ConstraintViolationException` → **400 Bad Request**

#### Task 3 · Test checklist
- [ ] Calling an endpoint without a required `@RequestParam` → **400** with parameter name (not 500).
- [ ] Calling a non-existent `/api/v1/...` path → **404** JSON `ApiResponse` (not 500).
- [ ] Uploading a file larger than `10MB` → **413** with a clear message.

**Concepts:** *centralized REST error handling* · *accurate 4xx HTTP status codes*.

---

## NI-9 · Speed up Appointment & Portal queries (Fix N+1 queries) 🟡

**What & why:** Several endpoints run extra SQL queries inside loops (`N + 1` problem), slowing down pages as data grows:
1. `AppointmentService.search` (`GET /api/v1/appointments`) runs `2N + 1` queries per page because `findAll(Specification, Pageable)` loads `patient` and `doctor` lazily per row.
2. `DoctorPortalService.fullHistory` runs `1 + 2N` queries (fetching consultation and ordered tests inside the loop for every appointment).
3. `CustomerPortalService.availableDoctors` queries `doctor_availability` twice per doctor inside the loop (`slotsFor` + `occupiedSlotsFor`).

### How to build `NI-9` (4 small tasks)

#### Task 1 · Fetch `doctor` and `patient` with `AppointmentService.search`
- **Files & methods:**
  - `AppointmentRepository` / `AppointmentSpecifications` → configure `@EntityGraph(attributePaths = {"doctor", "patient"})` (or override `findAll(Specification, Pageable)` on `AppointmentRepository`) so each page loads in 1 query + count query instead of `2N + 1`.

#### Task 2 · Batch-load consultations & ordered tests in `DoctorPortalService.fullHistory`
- **Files & methods:**
  - `ConsultationRepository` & `OrderedTestRepository` → add `findByAppointmentIdIn(...)` queries.
  - `DoctorPortalService.fullHistory` → load all consultations and ordered tests for the list of appointment IDs once before the loop, group them into `Map<Integer, ...>`, and map `HistoryItemResponse` in memory.

#### Task 3 · Fetch availability once per doctor in `CustomerPortalService.availableDoctors`
- **Files & methods:**
  - `CustomerPortalService.availableDoctors` (`slotsFor`, `occupiedSlotsFor`) → query `DoctorAvailabilityRepository` once per doctor (or batch for all doctors in the specialty via `findByDoctorIdInAndDayOfWeek`) and reuse that list for both free and occupied slots.

#### Task 4 · Verify SQL count
- Temporarily set `spring.jpa.show-sql=true` in `application.properties`, call the 3 endpoints with 10+ records, and confirm the SQL query count stays small and constant instead of growing with `N`.

**Concepts:** *N+1 query problem* · *`@EntityGraph`* · *batching queries with `IN (...)` + `Map` grouping*.

---

## NI-10 · Safe file uploads, post-commit deletion & unified storage (`report` & `storage`) 🟡

**What & why:**
1. **Path traversal & extension-only validation:** `FileService.extensionOf` + `FileStorageService.store` do not strip `/`, `\`, or `..` from uploaded filenames and do not verify `.normalize().startsWith(baseDir)`. `ReportService.validateFile` only checks the filename extension (not actual file bytes).
2. **Missing `@Transactional` & ID checks:** `ReportService.upload` lacks `@Transactional` and never checks whether `patientId` or `appointmentId` exist before saving.
3. **File deleted before DB commit:** `ReportService.deleteReportIfPresent` and `FileService.delete` delete bytes on disk *before* the DB transaction commits—if the DB rolls back, the file on disk is permanently lost.
4. **Duplicate storage & `LAB_REPORT` gap:** `ReportStorageService` duplicates `FileStorageService`, and `FileService.requireReadable` has no `FileAccessGuard` for `FileCategory.LAB_REPORT`.

### How to build `NI-10` (4 small tasks)

#### Task 1 · Sanitize paths & verify magic bytes on upload
- **Files & methods:**
  - `FileService.extensionOf` & `FileStorageService.store` (and `ReportStorageService.store`) → allow only clean alphanumeric extensions (no `/`, `\`, `..`) and verify `target.toAbsolutePath().normalize().startsWith(baseDir.toAbsolutePath().normalize())`.
  - `ReportService.validateFile` & `FileService.validate` → inspect the first few file bytes (magic bytes for PDF `%PDF-`, PNG, JPEG, etc.) instead of trusting only filename extension or HTTP `Content-Type`.

#### Task 2 · Validate IDs & wrap `ReportService.upload` in `@Transactional`
- **Files & methods:**
  - `ReportService.upload` → add `@Transactional`, verify `patientId` exists (`PatientRepository`), and if `appointmentId != null`, verify the appointment exists and belongs to `patientId`.

#### Task 3 · Delete physical files *after* DB commit & unify storage
- **Files & methods:**
  - `ReportService.deleteReportIfPresent` & `FileService.delete` → register a `TransactionSynchronization` (`afterCommit()`) so disk deletion runs only after the DB delete/soft-delete commits.
  - `FileController.download` & `ReportController.inline` → sanitize `Content-Disposition` using Spring's `ContentDisposition.inline().filename(...)` and prefer streaming (`Resource`) over loading `byte[]`.
  - *(Optional cleanup)* Retire `ReportStorageService` into `FileStorageService` and implement a `LabReportFileGuard` for `FileCategory.LAB_REPORT`.

#### Task 4 · Test checklist
- [ ] Uploading a `.txt` renamed to `.pdf` or a filename containing `../` → **400 Bad Request**.
- [ ] Uploading a report for a non-existent `patientId` → **404 Not Found**.
- [ ] If a DB save fails during delete/replace, the old file on disk is NOT lost.

**Concepts:** *path traversal prevention* · *magic-byte validation* · *`TransactionSynchronization.afterCommit`* · *Spring `ContentDisposition`*.

---

## NI-11 · Appointment reschedule race, shift break check & portal timezone fixes 🟡

**What & why:**
1. **Reschedule lock order & dropped fields:** `AppointmentService.rescheduleAppointment` loads the appointment *before* locking the doctor (`findActiveDoctorForUpdate`), allowing a concurrent cancel/reschedule race, and ignores `appointmentType`, `reason`, and `followUpValidUntil` on the request; `createAppointment` also allows `followUpValidUntil < appointmentDate`.
2. **Break check across all windows:** `AppointmentService.validateDoctorAvailability` checks `duringBreak` across *every* availability window on that weekday instead of only the window matching the booking time.
3. **Portal slot alignment & timezone:** `CustomerPortalService.availableDoctors` uses JVM default `LocalDate.now()` / `LocalTime.now()` instead of `Asia/Kolkata`, and `CustomerPortalService.book` doesn't validate alignment with the 30-minute slot grid.

### How to build `NI-11` (4 small tasks)

#### Task 1 · Fix reschedule lock order & `followUpValidUntil` validation
- **Files & methods:**
  - `AppointmentService.rescheduleAppointment` → lock the target doctor first (or lock both if changing doctors in consistent ID order), re-verify appointment status is `SCHEDULED`, and update `reason` / `appointmentType` / `followUpValidUntil` if applicable (or use a dedicated `RescheduleAppointmentRequest`).
  - `AppointmentService.createAppointment` & `rescheduleAppointment` → reject `followUpValidUntil` if it is before `appointmentDate` (**400**).

#### Task 2 · Match break check to the active shift & enforce 30-min slot alignment
- **Files & methods:**
  - `AppointmentService.validateDoctorAvailability` → check the break only on the `DoctorAvailability` window that contains `[startTime, endTime]`.
  - `CustomerPortalService.book` → verify `request.startTime()` matches one of the free 30-minute grid slots returned by `SlotService` (reject off-grid times with **400**).

#### Task 3 · Align `CustomerPortalService` to `Asia/Kolkata`
- **Files & methods:**
  - `CustomerPortalService.availableDoctors` → pass `ZoneId.of("Asia/Kolkata")` to `LocalDate.now(...)` / `LocalTime.now(...)`.

#### Task 4 · Test checklist
- [ ] Booking with `followUpValidUntil` earlier than `appointmentDate` → **400**.
- [ ] Doctor with morning and afternoon shifts only rejects breaks inside the chosen shift.
- [ ] Customer portal rejects off-grid booking times (e.g., `10:07`).

**Concepts:** *pessimistic locking order* · *consistent clinic `ZoneId`* · *domain invariant checks*.

---

## NI-12 · Search, pagination, wildcard escaping & null-safe timestamps 🟢

**What & why:**
1. `AppointmentController.getAllAppointmentByDoctorId` accepts `@RequestParam String search` and ignores it.
2. `DoctorService.searchDoctors` and `PatientService.searchPatients` ignore other filters and hardcode `totalElements = 1` when `doctorId`/`patientId` is passed, even when `page > 0`.
3. `DoctorSpecification` (`qualification != null`) and `PatientSpecification` (`firstName != null`) treat `""` as an active filter and do not escape `%` / `_` in `LIKE` patterns.
4. `AppointmentUtils`, `DoctorUtils`, `SpecialityUtils`, and `ConsultationService` call `.getCreatedAt().atZone(...)` / `.getUpdatedAt().atZone(...)` without null checks; `ConsultationService.createConsultation` calls `save` instead of `saveAndFlush`, returning a stale `updatedAt` on edits.

### How to build `NI-12` (4 small tasks)

#### Task 1 · Fix `search` param & single-ID pagination
- **Files & methods:**
  - `AppointmentController.getAllAppointmentByDoctorId` & `AppointmentService.getAllAppointmentsByDoctorId` → either wire `search` into the repository query (filtering by patient name/code) or remove the unused parameter.
  - `DoctorService.searchDoctors` & `PatientService.searchPatients` → route `doctorId`/`patientId` through the `Specification` (or return `Page.empty(pageable)` when `pageable.getPageNumber() > 0`).

#### Task 2 · Clean `LIKE` filters in Specifications
- **Files & methods:**
  - `DoctorSpecification` & `PatientSpecification` → replace `!= null` string checks with `StringUtils.hasText(...)` and escape `%` / `_` (and `\`) in `LIKE` terms.

#### Task 3 · Null-safe timestamps & fresh `updatedAt`
- **Files & methods:**
  - `AppointmentUtils.mapToAppointmentResponse`, `DoctorUtils.mapToDoctorResponse`, `SpecialityUtils.mapToSpecialityResponse`, `ConsultationService.mapToResponse` → null-guard `getCreatedAt()` and `getUpdatedAt()` before calling `.atZone(...)`.
  - `ConsultationService.createConsultation` → use `saveAndFlush` so `@LastModifiedDate` is populated before mapping `ConsultationResponse`.

#### Task 4 · Test checklist
- [ ] Filtering patients/doctors with `""` or `%` returns expected results (not everything).
- [ ] Requesting `page=1` with a single `doctorId` / `patientId` returns an empty page (not duplicate row).
- [ ] Updating a consultation returns the new `updatedAt` timestamp immediately.

**Concepts:** *JPA Specifications* · *`LIKE` wildcard escaping* · *JPA auditing flush timing (`saveAndFlush`)*.

---

## NI-13 · PDF placeholder safety, department scope & test DB profile 🟡

**What & why:**
1. `ConsultationPdfService.buildHtml` iterates `html.replace(key, val)` in a loop—if a doctor's notes or chief complaint contain literal `{{diagnosis}}`, a later loop pass replaces it again.
2. `AppointmentRepository.findDistinctPatientIdsByDoctorSpecialties` counts `CANCELLED` appointments, giving department doctors access to patients who cancelled before ever visiting, and `DoctorPortalService.departmentPatients` loads an unpaginated `List`.
3. Running `./mvnw test` fails on `@SpringBootTest` tests (`HealthConnectApplicationTests`, `DepartmentQueryTest`, etc.) unless a local MySQL server is running on `localhost:3306`.

### How to build `NI-13` (4 small tasks)

#### Task 1 · Single-pass PDF template substitution
- **Files & methods:**
  - `ConsultationPdfService.buildHtml` → replace all `{{...}}` placeholders in a single pass (using regex `Pattern` + `Matcher.appendReplacement` / `Matcher.quoteReplacement`) so user-entered `{{...}}` text is never re-interpreted as a template variable.

#### Task 2 · Exclude `CANCELLED` visits from department scope & paginate patients
- **Files & methods:**
  - `AppointmentRepository.findDistinctPatientIdsByDoctorSpecialties` → add `AND a.status <> 'CANCELLED'` (or pass `AppointmentStatus.CANCELLED` param).
  - `DoctorPortalController.departmentPatients` & `DoctorPortalService.departmentPatients` → support `Pageable` / `Page<PatientResponse>` so large clinics don't load thousands of rows at once.

#### Task 3 · Add an isolated test profile (`application-test.properties`)
- **Files & methods:**
  - `pom.xml` & `src/test/resources/application-test.properties` → add H2 (`com.h2database:h2`, `test` scope) configured in MySQL compatibility mode (`MODE=MySQL`) or Testcontainers, and annotate `@SpringBootTest` tests with `@ActiveProfiles("test")` so `./mvnw test` passes without external MySQL.

#### Task 4 · Test checklist
- [ ] Entering `{{diagnosis}}` inside `chiefComplaint` renders literally in the PDF instead of duplicating the diagnosis.
- [ ] A patient with only a `CANCELLED` appointment with Doctor A is not visible to Doctor B in the same specialty.
- [ ] `./mvnw test` runs and passes cleanly without a manual local MySQL setup.

**Concepts:** *single-pass template replacement* · *least-privilege data scoping* · *portable integration testing*.

---

# Design patterns map

You'll apply these to real problems in this backlog — not memorise them:

| Pattern | Plain meaning | Where you use it |
|---|---|---|
| **Observer** | Announce an event; others react, decoupled | HC-9 (domain events) |
| **State** | Behaviour depends on current state | HC-2 (status transitions) |
| **Strategy** | Swap interchangeable implementations | HC-10 (email types), HC-20 (payment gateways) |
| **Factory** | Pick the right implementation at runtime | HC-7 (resolve-or-create), HC-20 (gateway) |
| **Adapter** | Wrap a third-party API in your own interface | HC-24/25 (Google) |
| **Facade** | One simple door over a messy subsystem | HC-8 (SettingsService) |
| **Template Method** | Shared skeleton, fill in the steps | HC-18/19 (document generation) |
| **Builder** | Readable object construction (already in use) | Entities & DTOs |

---

# Suggested rhythm

1. Read the ticket → understand the **acceptance criteria** first.
2. Learn just enough of the concept to build the smallest version.
3. Write a test that proves the acceptance criteria.
4. Open a small PR. Repeat.

> Tip: the frontend already has **Update / Cancel** buttons sitting disabled in the
> appointment details drawer — finishing **HC-2 / HC-3 / HC-4** lets you switch
> them on. And once **HC-21/22** (payments) are done, the booking screen can show a
> "Pay ₹fee" step.

_HealthConnect learning backlog · 11 phases · 26 tickets · build in order._
