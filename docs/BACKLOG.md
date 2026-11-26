# HealthConnect — Backlog

Small improvements noticed during design/build, to pick up later. Not part of the AI phases.

| # | Item | Why / detail | Status |
|---|---|---|---|
| B-1 | **Appointment booking window (max days ahead)** | A patient may book an available slot only up to **15 days** in the future; admin may have a wider/configurable window. Today `CommonUtils.validateDateAndTime` only rejects **past** times — there is **no max-ahead limit**. Add: reject `appointmentDate` more than N days ahead (N = 15 for patients, admin wider). Apply in the patient booking path (`CustomerPortalService.book`) and admin create (`AppointmentService.createAppointment`). Make N a **setting** (`app_setting`) so it's configurable, not hardcoded. | open |
