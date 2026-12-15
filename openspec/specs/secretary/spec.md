# Personal secretary

## Purpose

FD-024 separates the personal secretary from the Control Plane. The user may replace its implementation and storage. The bundled reference is a Python process with an owner-bound SQLite database.

The bundled personal secretary is one replaceable Agent client. Its Control Plane connection SHALL use the generic Agent identity, pairing, authorization and state-change message protocol. Control Plane routes, persisted identity types and audit events SHALL NOT identify an Agent as a secretary, and the Control Plane SHALL NOT call back to the personal service.

## Requirements

### Requirement: Private ownership and replaceable process
Conversation, preferences, memory, reminders, personal schedules, original policy text, policy versions, templates, drafts, model reasoning, decisions and personal outbox SHALL stay in the personal process and private store. The platform SHALL NOT read that store or require its schema or implementation language. A user-submitted business Plan is platform data; a private conversation is not implicitly a task payload.

#### Scenario: Two private identities
- WHEN different owners or Workers use the reference implementation
- THEN each SHALL use a distinct identity-bound data directory, and a foreign private database SHALL be rejected

### Requirement: Independent human and machine authority
For a REMOTE Agent, only an authenticated human platform session with CSRF and the current role SHALL bind an owner, approve the paired identity, grant optional minimal capabilities and explicitly enable its current process. Pairing approval SHALL atomically approve the pending Agent and enable the current process; an exact initial Grant MAY be included. Ordinary Worker registration, shared protocol tokens, capability names and actor text SHALL NOT create this authority.

A LOCAL Agent MAY enroll without an Owner login or pairing invitation only through the dedicated direct-loopback registration endpoint. The Control Plane SHALL bind it to the configured administrator Owner, never an Owner supplied by the client, and SHALL grant only the existing Plan and Task defaults. The endpoint SHALL reject browser-originated and forwarded requests and SHALL not be exposed through the remote mTLS listener. Revoked identities SHALL remain revoked.

An enabled Secretary SHALL be able to read a bounded overview of its Owner's current Plans and active or waiting tasks without consuming an action permission. LOCAL uses its configured administrator Owner; REMOTE visibility SHALL be limited to Plans covered by its current Plan action permissions. The overview SHALL indicate truncation and SHALL distinguish a confirmed Plan from a running task.

Each REMOTE process boot SHALL begin a disabled session and require explicit human enablement. A LOCAL process SHALL become enabled after its authenticated loopback session is confirmed against the configured administrator Owner. A new boot or credential invalidates previous generation-bound candidates and permits; the platform boot invalidates prior enablement until a new session is established. A custom implementation cannot expand authority by editing its private database or counters. Physical restarts hidden by a custom implementation are not detectable from a reused credential alone.

### Requirement: Bounded private scheduling and Plan coordination
Scheduling SHALL freeze the approved Plan version and business spec digest. Missed minutes and changed targets SHALL require explicit reconfirmation; they SHALL NOT catch up automatically. The platform SHALL own clean-draft adoption, manager binding, role separation, fixed task attempts and source consumption. Real specialist results SHALL remain recordable while the manager is offline, but new advancement SHALL require fresh authenticated admission.

#### Scenario: Human takeover before continuation
- WHEN takeover or a target generation change precedes a pending continuation
- THEN the old continuation SHALL be rejected, and restart or heartbeat SHALL NOT return ownership

### Requirement: Private UI boundary
The personal UI SHALL have its own login, session, CSRF and explicit origin. It SHALL NOT import platform sessions, accept permissive CORS, trust localhost by itself or expose private content through a platform proxy. The reference binds loopback by default, validates Host and Origin, uses a bounded one-time pairing code and requires an explicit HTTPS origin for remote access.

### Requirement: No old secretary execution mode
The in-platform secretary, private APIs, schedulers and obsolete specialist profiles SHALL be removed, without aliases, a dual-mode flag or a compatibility bridge. V8/V9 migration history and existing data SHALL remain sealed. Existing private data SHALL block new delegation through a durable inventory Gate; no owner or migration permission is inferred. Real already-running outcomes may still be recorded, but retired queued or claimed private tasks SHALL NOT start.

### Requirement: Offline migration planning only
The tool SHALL read only explicit offline snapshots and exact owner mappings, emit metadata-only plans, seal unknown ownership and mixed snapshots, validate versioned candidates and reject conflicting import batches. Records SHALL remain ARCHIVE_ONLY. Actual export, import, cutover, cleanup and rollback SHALL stay disabled, without a bypass flag. A snapshot inventory SHALL NOT be represented as proof of live reconciliation or backup readiness.

## Evidence limit

The FD workflow requires production compile-only and independent static implementation review by default. No runtime safety, actual migration or release readiness is established by this specification or a compile result.

### Formal question projection

The personal secretary SHALL use the same aiw.questions.v1 question ID and request version as Web Console and explicitly bound Telegram private chat. It SHALL show the selected goal, necessary context and original answer locally before explicit submission. Private chats, policy text, templates and credentials SHALL remain local. A19_ANSWER SHALL preserve the exact grant parameters, proposal digest, original envelope and receipt. Saving an answer SHALL NOT imply progression or extra authority. See docs/FORMAL-QUESTIONS.md.

### Requirement: Human action permission periods
When a human approves and enables a REMOTE Agent process, or a LOCAL Agent completes automatic loopback enrollment and session establishment, the platform SHALL provide owner-wide default action permission for A01–A10 and A19_ANSWER. These defaults SHALL cover the current Owner's existing and future applicable plans and tasks without a human-set expiry or cumulative action count. Target ownership, exact request parameters, process enablement, role authority, per-operation admission, accounting and audit SHALL remain enforced. A previous explicit period for a default action SHALL be retained as replaced history. Approvals, publication, deletion, budget increases, Worker and global configuration SHALL still require explicit human action permission periods.

For actions requiring separate authorization, the human authorization UI SHALL group actions by function and request only an Agent, one action, expiry and cumulative count, with optional applicable scope. ALL SHALL cover the current Owner's existing and future applicable targets and share one hard count. PLAN and exact source TASK scopes SHALL only narrow authority; step-wide or global actions SHALL NOT claim TASK scope. Ordinary Worker scope MAY be explicitly human-bound when unclaimed; machines SHALL NOT first-claim unowned global or Worker targets. Conflicting formal ownership SHALL deny access.

Each Owner/Agent/action SHALL have at most one current period. Explicit new periods SHALL replace prior same-action authority while preserving history. Once migrated, legacy issue paths SHALL NOT provide parallel authority, including after expiry or revocation. Creation retries SHALL retain the original request and detect concurrent replacement.

#### Scenario: Shared last use
- WHEN different applicable targets use the same period
- THEN each accepted original operation SHALL consume once in the business transaction, including required indirect publication authority; rejected/rolled-back operations and receipt replay SHALL NOT consume again
- AND exhaustion SHALL reject new operations while preserving the last already-admitted task's valid permit; later failure, cancellation or legacy budget settlement SHALL NOT refund the parent count

### Requirement: Inert fixed selections and durable recovery
The platform SHALL fix concrete target, business selections, actual state/version and immutable original Envelope under current identity and formal ownership. Preparation SHALL NOT execute actions or consume permission uses. Submission SHALL preserve existing role, restrictions, takeover, generation, unknown-effect and exact request checks. A child capability SHALL NOT admit a different request or outlive its parent.

The reference secretary SHALL persist the original selection/request before preparation, then persist the original Envelope before using the existing durable action/question outbox. Unknown results SHALL retain and reconcile the same request; stale process-bound preparations SHALL NOT be silently rebuilt. Full snapshots and private data SHALL NOT be exposed through preparation. Scoped formal-question reads SHALL NOT expand legacy read_scope; original question projection and source associations SHALL remain exact. Historical receipt reads SHALL require the same Owner and Worker. See docs/ACTION-PERMISSIONS.md.

### Requirement: Local Corps execution and independent model connections
New private conversations and daily work runs SHALL use the local Corps project through its isolated stdio entry point with the secretary's selected model connection. The secretary SHALL require an explicit model connection, preserve existing provider choices and keep authentication independent of the Control Plane. A model login SHALL NOT grant file or platform authority. Codex and custom commands SHALL require explicit selection. Failure SHALL NOT switch the model, account, execution engine or billing source.

When set, `AIW_CORPS_HOME` SHALL be an absolute project directory containing `src/secretary_host/bridge.py`. Invalid explicit settings SHALL stop execution. Otherwise the secretary SHALL look for that entry in `corps` beside `aiw-de`, then in `corps` beside `personal-secretary`. Discovery SHALL be relative to the secretary source directory or the packaged application directory and independent of the current working directory. The selected interpreter SHALL be the explicit `AIW_CORPS_PYTHON` or the project's virtual environment, with the running Python available as a fallback only in source installations. A run SHALL NOT silently change its project or interpreter path during execution, approval or resume.

The secretary SHALL record the engine with each new run and expose it in settings, run details and exports. Existing operations without an engine identifier SHALL retain their original runner. Unknown engine identifiers SHALL block execution. Resume SHALL preserve the original connection, tool receipts, private history, pending approvals and remaining budgets. The secretary SHALL use a single source checkout. It SHALL NOT silently use a second copy, start extensions or MCP servers during discovery, inherit secretary account secrets in child processes, or merge CLI memory with private secretary history.

Corps SHALL manage the model and tool loop across Responses, Chat Completions, ChatGPT OAuth, Codex and custom model programs. The secretary SHALL own the transports, tool definitions, current authorization, budgets, private history and durable effects. Only completed model responses MAY dispatch tools. The secretary SHALL validate the whole batch before execution and bind results to their original call IDs. Calls SHALL run sequentially through existing permissions and receipts. A confirmation, interruption or failure SHALL prevent execution of the remaining calls in the batch. A permission refresh SHALL NOT count as completion of the original action.

Complex work SHOULD have a short visible plan and success criteria. Planned work, work with multiple tool results (including repeated reads) and multi-step workflows SHALL receive a tool-free verification pass within the remaining request budget. Only the verified final result SHALL be published as the answer. Single-step text requests MAY finish directly. Corps SHALL rank only memory candidates selected within the secretary's scope unless the owner separately approves a query of the local Corps memory.

For a Corps run using Codex or a custom text program, an opening request to use a registered personal skill SHALL load its instructions through the existing recorded, budgeted skill reads. Resuming the run SHALL reuse those receipts. The skill grants no new permission. If the request explicitly requires a plan first, only a plan MAY be dispatched in that phase. Final verification SHALL require an explicit completion status and enforce a recognized character limit. For an unambiguous reporting cutoff and lookback, Corps SHOULD provide a start-inclusive, end-exclusive window. The latest completed cutoff SHALL be anchored to the saved run start across resumptions.

A model MAY request a registered Corps tool, skill, prompt, extension, memory query or MCP operation. Each additional operation, including each nested tool or model call, SHALL require a separate affirmative human decision bound to the current run, resolved parameters and original receipt. Capability discovery SHALL NOT imply consent. Changes to the requested step or tool definition SHALL invalidate the decision. A resumed workflow SHALL use completed step receipts without repeating effects. Rejection SHALL stop pending work and retain completed steps. An unknown outcome SHALL NOT be replayed.

A request for `pc_status` SHALL take no parameters and SHALL require a separate one-time human confirmation before any measurement. The confirmation SHALL disclose private recording and transfer to the selected model. Results SHALL be limited to observation time, operating system version, logical processor count, memory and system disk capacity. The tool SHALL NOT accept commands or arbitrary paths, change settings or inspect user files or processes.

For a question or lookup, the secretary SHALL answer in the conversation; a file-creation request without a recognizable current user file request or explicit work output location SHALL NOT write a file. The personal UI SHALL allow the Owner to inspect the path, content and receipt state of a proposed file in a run awaiting reconciliation without reading or rewriting the target.
The model settings UI SHALL request a bounded model directory from the selected connection or explicitly chosen process environment, preserve manual model entry, and SHALL NOT expose environment-sourced keys to the browser. DeepSeek uses DEEPSEEK_API_KEY and OpenAI uses OPENAI_API_KEY; no environment credential is selected implicitly.
Final text from Corps or the legacy SDK runner SHALL be treated only as a result. The secretary SHALL NOT execute actions embedded in that text. Text-only model connections MAY translate one complete, validated tool decision before the loop accepts a final answer.

### Requirement: Durable control and honest file and knowledge outcomes
Steering SHALL change the current request at a safe boundary; follow-up requests SHALL remain separate queued inputs. Pause/cancel requests SHALL NOT claim that in-flight effects were undone. Unknown outcomes SHALL be reconciled using original receipts and operation identities before replay. Interrupted tool calls SHALL distinguish not executed, waiting and unknown outcomes.
Chat submissions SHALL carry a durable client submission ID bound to the original content and target before creating a conversation or queueing execution. Replays SHALL return the original record; ID reuse with different content or target SHALL be rejected. Formal asynchronous receipts SHALL synchronize run terminal states without reviving cancelled runs. Follow-ups after failure or cancellation SHALL be marked not applied.

The secretary's document tools SHALL preserve the original by default and create revision copies with verified versions and unique exact replacements. Partial reads SHALL NOT authorize whole-document replacement. Original writeback via these tools SHALL remain unavailable without a verified platform protection boundary. Backups, diffs and restoration copies SHALL retain version checks, and complex formats SHALL NOT be rewritten as plain text.

Direct Corps `write-file` and `edit-file` operations SHALL require a current file request or explicit work output path and separate approval for the displayed target and content or replacement. The confirmation SHALL warn that the original may be overwritten without a draft or backup. The secretary SHALL apply its private-path exclusions to direct Corps file tools.

Knowledge Base tools SHALL preserve the existing optional remote API contract, source versions, trusted citations, request budgets and note-creation idempotency. Saving SHALL require the current user's explicit intent; accepted, saved and searchable states SHALL be distinct. Private conversations and memory SHALL NOT be automatically uploaded to the Knowledge Base.
Note reconciliation and replay SHALL require the original connection and credential identity. A shared service ID alone SHALL NOT authorize sending a prior principal's note using replacement credentials. Missing identity evidence SHALL block replay.

The reference private-store upgrade SHALL retain existing data, save a restricted pre-upgrade snapshot, and fence older writers out of the new runtime record format. Runtime metadata SHALL be observable without routinely returning full transcripts or credentials. Evidence remains subject to the limits above.
Permanent conversation deletion SHALL remove its private runtime graph and submission records in the same deletion transaction while retaining unrelated work, existing backups and output files under the existing deletion policy.
Both deletion entries SHALL reject nonterminal runs and terminal runs with unresolved effects, rechecking under the deletion transaction. Cancellation SHALL NOT discard recovery evidence. Reconciliation after cancellation SHALL keep the run cancelled and SHALL NOT resubmit a note on a missing remote creation record. Supported desktop chat clients SHALL retain the original submission ID, content and target while the outcome is unknown.

## Agent client transport

### Requirement: Remote Agent client mutual TLS
The personal-secretary client SHALL act as one Agent implementation. For a remote profile it SHALL verify the Control Plane server certificate, present its per-Agent client certificate and private key, reject HTTP downgrade, and use the Control Plane-approved certificate pin through the Agent protocol. Private CA trust may be configured locally without storing CA private keys in the application. Certificate replacement SHALL use the human-approved Control Plane rotation flow. Local profiles SHALL use explicit loopback only.

#### Scenario: Remote pairing
- **WHEN** the client pairs using a remote invitation
- **THEN** it verifies the HTTPS server and presents its configured client certificate before receiving a new Agent credential
