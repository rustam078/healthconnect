// Patient-facing AI assistant module - a self-contained agent (Spring AI 2.0) that answers
// questions and performs guarded actions through tools. Built layer-by-layer; see
// docs/AI_IMPLEMENTATION_PLAN.md and docs/AI_ARCHITECTURE.md.
//
// Served under /api/v1/assistant (NOT /ai - that URL segment belongs to the admin Widget Engine).
// Sub-packages are added as each phase needs them:
//   web - orchestration - model - prompt - tool - guardrail - summary - document - rag
//   cost - access - observe - port - adapter - config
package in.healthconnect.ai;
