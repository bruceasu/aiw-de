-- Fresh-install schema. Configuration values have an explicit namespace, owner scope and revision.
-- 系统配置 · 按模块、作用域和配置键保存版本化配置。
CREATE TABLE app_config (
    namespace VARCHAR(96) NOT NULL,
    scope VARCHAR(256) NOT NULL,
    config_key VARCHAR(320) NOT NULL,
    revision BIGINT NOT NULL CHECK (revision > 0),
    value_json TEXT NOT NULL,
    updated_ms BIGINT NOT NULL,
    PRIMARY KEY (namespace,scope,config_key)
);

-- Initial schema for a fresh database. Existing database history and data are not migrated.

-- 员工接入 · 员工身份、能力、心跳和状态。
CREATE TABLE worker (
    id VARCHAR(128) PRIMARY KEY,
    runtime_type VARCHAR(64) NOT NULL,
    capabilities VARCHAR(2048) NOT NULL DEFAULT '',
    max_concurrency INTEGER NOT NULL,
    active_leases INTEGER NOT NULL DEFAULT 0,
    status VARCHAR(32) NOT NULL,
    registered_at_epoch_ms BIGINT NOT NULL,
    last_heartbeat_at_epoch_ms BIGINT NOT NULL,
    updated_at_epoch_ms BIGINT NOT NULL,
    retired_at_epoch_ms BIGINT,
    retired_by VARCHAR(256),
    CHECK (retired_by IS NULL OR retired_at_epoch_ms IS NOT NULL),
    CHECK (max_concurrency >= 1),
    CHECK (active_leases >= 0 AND active_leases <= max_concurrency),
    CHECK (status IN ('ACTIVE','DRAINING','OFFLINE'))
);

-- 任务 · 任务说明、调度状态和领取租约。
CREATE TABLE work_task (
    id VARCHAR(128) PRIMARY KEY,
    task_type VARCHAR(64) NOT NULL,
    state VARCHAR(32) NOT NULL,
    subject_type VARCHAR(64) NOT NULL,
    subject_id VARCHAR(512) NOT NULL,
    required_capabilities VARCHAR(2048) NOT NULL DEFAULT '',
    skill_ref VARCHAR(512),
    priority INTEGER NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    attempt_no INTEGER NOT NULL DEFAULT 0,
    current_worker_id VARCHAR(128),
    lease_token VARCHAR(128),
    lease_acquired_at_epoch_ms BIGINT,
    lease_expires_at_epoch_ms BIGINT,
    lease_heartbeat_at_epoch_ms BIGINT,
    created_at_epoch_ms BIGINT NOT NULL,
    updated_at_epoch_ms BIGINT NOT NULL,
    instruction TEXT NOT NULL DEFAULT '',
    repository_ref VARCHAR(256),
    base_revision VARCHAR(128),
    instruction_revision INTEGER NOT NULL DEFAULT 1,
    FOREIGN KEY (current_worker_id) REFERENCES worker(id),
    CHECK (attempt_no >= 0),
    CHECK (state IN ('BLOCKED','READY','CLAIMED','RUNNING','YIELDING','WAITING_INPUT','CONTINUED','COMPLETED','FAILED','CANCELLED')),
    CHECK (
        (lease_token IS NULL AND current_worker_id IS NULL
            AND lease_acquired_at_epoch_ms IS NULL AND lease_expires_at_epoch_ms IS NULL
            AND lease_heartbeat_at_epoch_ms IS NULL)
        OR
        (lease_token IS NOT NULL AND current_worker_id IS NOT NULL
            AND lease_acquired_at_epoch_ms IS NOT NULL AND lease_expires_at_epoch_ms IS NOT NULL
            AND lease_heartbeat_at_epoch_ms IS NOT NULL)
    )
);

-- 任务 · 任务之间的前置依赖。
CREATE TABLE work_task_dependency (
    task_id VARCHAR(128) NOT NULL,
    depends_on_task_id VARCHAR(128) NOT NULL,
    PRIMARY KEY (task_id, depends_on_task_id),
    FOREIGN KEY (task_id) REFERENCES work_task(id) ON DELETE CASCADE,
    FOREIGN KEY (depends_on_task_id) REFERENCES work_task(id),
    CHECK (task_id <> depends_on_task_id)
);

-- 任务执行 · 每次领取后的执行状态、时间和报告。
CREATE TABLE execution_attempt (
    id VARCHAR(128) PRIMARY KEY,
    task_id VARCHAR(128) NOT NULL,
    attempt_no INTEGER NOT NULL,
    worker_id VARCHAR(128) NOT NULL,
    lease_token VARCHAR(128) NOT NULL UNIQUE,
    state VARCHAR(32) NOT NULL,
    external_session_id VARCHAR(512),
    created_at_epoch_ms BIGINT NOT NULL,
    started_at_epoch_ms BIGINT,
    finished_at_epoch_ms BIGINT,
    workspace_key VARCHAR(256),
    branch_name VARCHAR(512),
    base_revision VARCHAR(128),
    result_revision VARCHAR(128),
    changed_files TEXT,
    publication_ref VARCHAR(2048),
    completion_verdict VARCHAR(32),
    completion_summary TEXT,
    engineering_gate_status VARCHAR(32),
    engineering_gate_review_task_id VARCHAR(128),
    engineering_gate_verification_task_id VARCHAR(128),
    engineering_gate_closed_at_epoch_ms BIGINT,
    termination_reason VARCHAR(64),
    ai_profile_id VARCHAR(64),
    ai_profile_version VARCHAR(64),
    ai_provider VARCHAR(120),
    ai_runtime VARCHAR(120),
    ai_model VARCHAR(120),
    ai_effort VARCHAR(120),
    ai_fast BOOLEAN,
    ai_selection_reason VARCHAR(512),
    failure_category VARCHAR(32),
    instruction_revision INTEGER NOT NULL DEFAULT 1,
    stop_requested_at_epoch_ms BIGINT,
    stop_acknowledged_at_epoch_ms BIGINT,
    FOREIGN KEY (task_id) REFERENCES work_task(id),
    FOREIGN KEY (worker_id) REFERENCES worker(id),
    UNIQUE (task_id, attempt_no),
    CHECK (attempt_no >= 1),
    CHECK (state IN ('CLAIMED','RUNNING','YIELDED','COMPLETED','FAILED','EXPIRED'))
);

CREATE INDEX idx_work_task_ready_order
    ON work_task(state, priority DESC, created_at_epoch_ms, id);

CREATE INDEX idx_work_task_subject
    ON work_task(subject_type, subject_id, created_at_epoch_ms);

CREATE INDEX idx_work_task_dependency_predecessor
    ON work_task_dependency(depends_on_task_id, task_id);

CREATE INDEX idx_work_task_lease_expiry
    ON work_task(state, lease_expires_at_epoch_ms, id);

CREATE INDEX idx_work_task_worker
    ON work_task(current_worker_id, state);

CREATE INDEX idx_execution_attempt_task
    ON execution_attempt(task_id, attempt_no);

CREATE INDEX idx_work_task_repository_ready
    ON work_task(repository_ref, state, priority DESC, created_at_epoch_ms);

-- 审批 · 人工审批请求及决定。
CREATE TABLE approval_request (
    id VARCHAR(128) PRIMARY KEY,
    source_task_id VARCHAR(128) NOT NULL UNIQUE,
    subject_type VARCHAR(64) NOT NULL,
    subject_id VARCHAR(512) NOT NULL,
    result_revision VARCHAR(128) NOT NULL,
    engineering_gate_closed_at_epoch_ms BIGINT NOT NULL,
    status VARCHAR(32) NOT NULL,
    requested_by VARCHAR(256) NOT NULL,
    channel VARCHAR(32) NOT NULL,
    channel_ref VARCHAR(1024),
    requested_at_epoch_ms BIGINT NOT NULL,
    decided_by VARCHAR(256),
    decision_note VARCHAR(4096),
    decided_at_epoch_ms BIGINT,
    FOREIGN KEY (source_task_id) REFERENCES work_task(id),
    CHECK (status IN ('PENDING','APPROVED','REJECTED')),
    CHECK (channel IN ('API','TEAMS','WEB','CLI')),
    CHECK (
        (status='PENDING' AND decided_by IS NULL AND decided_at_epoch_ms IS NULL)
        OR
        (status IN ('APPROVED','REJECTED') AND decided_by IS NOT NULL AND decided_at_epoch_ms IS NOT NULL)
    )
);

CREATE INDEX idx_approval_request_subject
    ON approval_request(subject_type, subject_id, requested_at_epoch_ms);

CREATE INDEX idx_approval_request_status
    ON approval_request(status, requested_at_epoch_ms);

-- 员工调度 · 调度并发上限。
CREATE TABLE fleet_admission_budget (
    id VARCHAR(32) PRIMARY KEY,
    max_parallelism INTEGER NOT NULL DEFAULT 0 CHECK (max_parallelism >= 0 AND max_parallelism <= 65535),
    updated_at_epoch_ms BIGINT NOT NULL
);

INSERT INTO fleet_admission_budget(id, max_parallelism, updated_at_epoch_ms)
VALUES ('GLOBAL', 0, 0);

-- 员工调度 · 并发上限的变更历史。
CREATE TABLE fleet_admission_budget_event (
    budget_id VARCHAR(32) NOT NULL,
    sequence_no BIGINT NOT NULL,
    event_type VARCHAR(64) NOT NULL CHECK (event_type IN ('MAX_PARALLELISM_CHANGED')),
    actor VARCHAR(256) NOT NULL,
    previous_max_parallelism INTEGER NOT NULL CHECK (previous_max_parallelism >= 0 AND previous_max_parallelism <= 65535),
    max_parallelism INTEGER NOT NULL CHECK (max_parallelism >= 0 AND max_parallelism <= 65535),
    active_leases INTEGER NOT NULL CHECK (active_leases >= 0),
    reason VARCHAR(4096),
    occurred_at_epoch_ms BIGINT NOT NULL,
    PRIMARY KEY (budget_id, sequence_no),
    FOREIGN KEY (budget_id) REFERENCES fleet_admission_budget(id)
);

CREATE INDEX idx_fleet_admission_budget_event_time
    ON fleet_admission_budget_event(budget_id, occurred_at_epoch_ms);

-- 任务控制 · 任务指令的修订记录。
CREATE TABLE work_task_instruction_revision (
    task_id VARCHAR(128) NOT NULL,
    revision INTEGER NOT NULL,
    instruction TEXT NOT NULL,
    actor VARCHAR(256) NOT NULL,
    reason VARCHAR(2000) NOT NULL,
    predecessor_revision INTEGER,
    created_at_epoch_ms BIGINT NOT NULL,
    PRIMARY KEY (task_id, revision),
    FOREIGN KEY (task_id) REFERENCES work_task(id) ON DELETE CASCADE,
    CHECK (revision >= 1),
    CHECK (predecessor_revision IS NULL OR predecessor_revision = revision - 1)
);

-- 任务控制 · 控制操作的事件回执。
CREATE TABLE work_task_control_event (
    id VARCHAR(128) PRIMARY KEY,
    task_id VARCHAR(128) NOT NULL,
    attempt_id VARCHAR(128),
    action VARCHAR(32) NOT NULL,
    actor VARCHAR(256) NOT NULL,
    reason VARCHAR(2000) NOT NULL,
    warning_confirmed INTEGER NOT NULL DEFAULT 0,
    created_at_epoch_ms BIGINT NOT NULL,
    FOREIGN KEY (task_id) REFERENCES work_task(id),
    FOREIGN KEY (attempt_id) REFERENCES execution_attempt(id),
    CHECK (warning_confirmed IN (0,1))
);

-- 任务交付 · 原任务与补正任务的关系。
CREATE TABLE work_task_correction (
    completed_task_id VARCHAR(128) NOT NULL,
    correction_task_id VARCHAR(128) NOT NULL,
    created_by VARCHAR(256) NOT NULL,
    reason VARCHAR(2000) NOT NULL,
    created_at_epoch_ms BIGINT NOT NULL,
    PRIMARY KEY (completed_task_id, correction_task_id),
    UNIQUE (correction_task_id),
    FOREIGN KEY (completed_task_id) REFERENCES work_task(id),
    FOREIGN KEY (correction_task_id) REFERENCES work_task(id)
);

CREATE INDEX idx_task_instruction_revision_history
    ON work_task_instruction_revision(task_id, revision);

CREATE INDEX idx_task_control_event_history
    ON work_task_control_event(task_id, created_at_epoch_ms, id);

CREATE INDEX idx_task_correction_parent
    ON work_task_correction(completed_task_id, created_at_epoch_ms);

-- 任务交付 · 任务输出文件包和交付摘要。
CREATE TABLE task_output_bundle (
    attempt_id VARCHAR(128) PRIMARY KEY,
    task_id VARCHAR(128) NOT NULL,
    repository_ref VARCHAR(256) NOT NULL,
    base_revision VARCHAR(64),
    result_revision VARCHAR(64),
    directory TEXT NOT NULL,
    created_at_epoch_ms BIGINT NOT NULL,
    manifest_json TEXT NOT NULL,
    execution_state VARCHAR(32) NOT NULL DEFAULT 'REGISTERED'
);

CREATE INDEX idx_task_output_task ON task_output_bundle(task_id, created_at_epoch_ms);

-- 任务交付 · 输出包中的文件索引。
CREATE TABLE task_output_file (
    id VARCHAR(128) PRIMARY KEY,
    attempt_id VARCHAR(128) NOT NULL,
    relative_path VARCHAR(512) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    content_hash VARCHAR(64) NOT NULL,
    byte_count BIGINT NOT NULL,
    content_base64 TEXT NOT NULL,
    FOREIGN KEY (attempt_id) REFERENCES task_output_bundle(attempt_id),
    UNIQUE (attempt_id, relative_path)
);

-- 任务交付 · 交付件发布请求和结果。
CREATE TABLE task_output_publication (
    plan_id VARCHAR(128) PRIMARY KEY,
    file_id VARCHAR(128) NOT NULL,
    review_task_id VARCHAR(128) NOT NULL,
    target_path VARCHAR(512) NOT NULL,
    actor VARCHAR(256) NOT NULL,
    reason VARCHAR(2000) NOT NULL,
    created_at_epoch_ms BIGINT NOT NULL,
    FOREIGN KEY (file_id) REFERENCES task_output_file(id)
);

-- 任务交付 · 供下游任务读取的上游输出。
CREATE TABLE task_output_input (
    consumer_attempt_id VARCHAR(128) NOT NULL,
    source_attempt_id VARCHAR(128) NOT NULL,
    PRIMARY KEY (consumer_attempt_id, source_attempt_id)
);

-- 任务验收 · 输出包的审阅结果。
CREATE TABLE task_output_review (
    source_attempt_id VARCHAR(128) NOT NULL,
    review_task_id VARCHAR(128) NOT NULL,
    review_attempt_id VARCHAR(128) NOT NULL,
    review_worker_id VARCHAR(128) NOT NULL,
    source_worker_id VARCHAR(128) NOT NULL,
    reviewed_at_epoch_ms BIGINT NOT NULL,
    PRIMARY KEY (source_attempt_id, review_task_id)
);

-- 任务提问 · 随任务继续执行传递的图片。
CREATE TABLE question_task_image (
    task_id VARCHAR(128) PRIMARY KEY,
    images_json TEXT NOT NULL
);

-- 授权实例 · Plane 实例标识及人工认证要求。
CREATE TABLE authority_metadata (id INTEGER PRIMARY KEY CHECK(id=1), instance_id VARCHAR(64), human_auth_required BOOLEAN NOT NULL);

INSERT INTO authority_metadata VALUES(1,NULL,FALSE);

-- 授权身份 · 操作员账户到所有者标识的映射。
CREATE TABLE authority_owner (id VARCHAR(64) PRIMARY KEY, actor VARCHAR(256) NOT NULL UNIQUE);

-- 授权身份 · 秘书身份与配对状态。
CREATE TABLE authority_identity (
 worker_id VARCHAR(128) PRIMARY KEY, owner_id VARCHAR(64) NOT NULL, key_hash VARCHAR(64) NOT NULL,
 generation BIGINT NOT NULL, changed_by VARCHAR(256) NOT NULL, changed_ms BIGINT NOT NULL,
 worker_boot VARCHAR(64),
    connection_profile VARCHAR(16) NOT NULL DEFAULT 'LOCAL',
    client_cert_sha256 VARCHAR(64),
    status VARCHAR(16) NOT NULL CHECK(status IN ('PENDING','ENABLED','DISABLED','REVOKED')));

-- 授权审计 · 重要操作的审计记录。
CREATE TABLE authority_audit (
 id VARCHAR(128) PRIMARY KEY, target_key VARCHAR(1024), secretary_id VARCHAR(128), request_id VARCHAR(128),
 actor VARCHAR(256) NOT NULL, event VARCHAR(64) NOT NULL, detail TEXT NOT NULL, created_ms BIGINT NOT NULL
);

CREATE INDEX idx_authority_audit_actor_time ON authority_audit(actor,created_ms DESC);

-- 执行 Guard · 执行准入、暂停及限制策略。
CREATE TABLE execution_policy (
    plan_id VARCHAR(128) PRIMARY KEY, owner_id VARCHAR(128) NOT NULL REFERENCES authority_owner(id),
    revision BIGINT NOT NULL, digest VARCHAR(64) NOT NULL,
    policy_json TEXT NOT NULL, expires_ms BIGINT NOT NULL, revoked BOOLEAN NOT NULL DEFAULT FALSE,
    paused BOOLEAN NOT NULL DEFAULT FALSE, confirmed_by VARCHAR(256) NOT NULL, confirmed_ms BIGINT NOT NULL, price_unit VARCHAR(32)
);

-- 执行 Guard · 任务冻结的授权与执行约束。
CREATE TABLE execution_context (
    task_id VARCHAR(128) PRIMARY KEY REFERENCES work_task(id), plan_id VARCHAR(128) NOT NULL REFERENCES execution_policy(plan_id),
    config_digest VARCHAR(64) NOT NULL, input_json TEXT NOT NULL, input_digest VARCHAR(64) NOT NULL,
    resumes_task_id VARCHAR(128) UNIQUE REFERENCES work_task(id),
    successor_task_id VARCHAR(128) UNIQUE REFERENCES work_task(id)
);

-- 执行计量 · 单次尝试的时间、用量和已知费用。
CREATE TABLE execution_meter (
    attempt_id VARCHAR(128) PRIMARY KEY REFERENCES execution_attempt(id), task_id VARCHAR(128) NOT NULL REFERENCES work_task(id),
    plan_id VARCHAR(128) NOT NULL REFERENCES execution_policy(plan_id), started_ms BIGINT,
    input_tokens BIGINT NOT NULL DEFAULT 0, cached_tokens BIGINT NOT NULL DEFAULT 0, output_tokens BIGINT NOT NULL DEFAULT 0,
    usage_unknown BOOLEAN NOT NULL DEFAULT FALSE, settled BOOLEAN NOT NULL DEFAULT FALSE,
    time_unknown BOOLEAN NOT NULL DEFAULT FALSE,
    elapsed_ms BIGINT, cost_micros BIGINT
);

-- 执行 Guard · 受控操作的意图、结果和回执。
CREATE TABLE execution_operation (
    operation_id VARCHAR(128) PRIMARY KEY, task_id VARCHAR(128) NOT NULL REFERENCES work_task(id),
    attempt_id VARCHAR(128) NOT NULL REFERENCES execution_attempt(id), worker_id VARCHAR(128) NOT NULL,
    lease_token VARCHAR(128) NOT NULL, plan_id VARCHAR(128) NOT NULL REFERENCES execution_policy(plan_id),
    request_digest VARCHAR(64) NOT NULL, tool_id VARCHAR(32) NOT NULL, repository_ref VARCHAR(120) NOT NULL,
    resource VARCHAR(1024) NOT NULL, state VARCHAR(32) NOT NULL,
    started_ms BIGINT NOT NULL, finished_ms BIGINT, finish_digest VARCHAR(64), result_digest VARCHAR(64), evidence_ref VARCHAR(1024),
    reconciliation_json TEXT, CHECK(state IN ('STARTED','SUCCEEDED','FAILED','UNKNOWN','REJECTED','RECONCILED'))
);

CREATE INDEX idx_execution_operation_task_state ON execution_operation(task_id,state);

-- 执行续跑 · 任务交还及继续执行的交接。
CREATE TABLE execution_yield (
    task_id VARCHAR(128) PRIMARY KEY REFERENCES work_task(id), operation_id VARCHAR(128) NOT NULL UNIQUE,
    attempt_id VARCHAR(128) NOT NULL REFERENCES execution_attempt(id), worker_id VARCHAR(128) NOT NULL,
    lease_token VARCHAR(128) NOT NULL, checkpoint_json TEXT NOT NULL, request_digest VARCHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL, acknowledged_ms BIGINT, CHECK(state IN ('PREPARED','ACKNOWLEDGED'))
);

-- 执行交付 · 文件修改及必需检查的证据。
CREATE TABLE execution_delivery (
    task_id VARCHAR(128) NOT NULL REFERENCES work_task(id), attempt_id VARCHAR(128) PRIMARY KEY REFERENCES execution_attempt(id),
    digest VARCHAR(64) NOT NULL, delivery_json TEXT NOT NULL, created_ms BIGINT NOT NULL
);

-- 执行交付 · 任务完成的固定证据。
CREATE TABLE execution_completion (
    attempt_id VARCHAR(128) PRIMARY KEY REFERENCES execution_attempt(id), task_id VARCHAR(128) NOT NULL REFERENCES work_task(id), workspace_json TEXT, report_json TEXT,
    event_type VARCHAR(16) NOT NULL DEFAULT 'COMPLETED', failure_reason VARCHAR(4096),
    applied BOOLEAN NOT NULL DEFAULT FALSE
);

-- 执行恢复 · 执行已停止的可验证证据。
CREATE TABLE execution_stop_evidence (
    attempt_id VARCHAR(128) PRIMARY KEY REFERENCES execution_attempt(id), decision_json TEXT NOT NULL
);

-- 执行配置 · 供执行配置引用的受管资源。
CREATE TABLE execution_asset (
    kind VARCHAR(16) NOT NULL, ref VARCHAR(96) NOT NULL, version VARCHAR(64) NOT NULL,
    digest VARCHAR(64) NOT NULL, owner_id VARCHAR(128) NOT NULL, repository_ref VARCHAR(120) NOT NULL,
    asset_json TEXT NOT NULL, PRIMARY KEY(kind,ref,version,owner_id,repository_ref)
);

-- 平台 Skills · 技能内容和启用版本。
CREATE TABLE platform_skill_version (
    actor VARCHAR(256) NOT NULL,
    skill_ref VARCHAR(96) NOT NULL,
    version INTEGER NOT NULL CHECK (version > 0),
    enabled BOOLEAN NOT NULL,
    title VARCHAR(160) NOT NULL,
    content TEXT NOT NULL,
    digest VARCHAR(64) NOT NULL,
    created_ms BIGINT NOT NULL,
    PRIMARY KEY (actor, skill_ref, version)
);

-- 执行配置 · 配置正文、摘要和修订版本。
CREATE TABLE execution_configuration (
    owner_id VARCHAR(128) NOT NULL REFERENCES authority_owner(id), id VARCHAR(96) NOT NULL, revision BIGINT NOT NULL,
    digest VARCHAR(64) NOT NULL, repository_ref VARCHAR(120) NOT NULL, content_json TEXT NOT NULL,
    PRIMARY KEY(owner_id,id,revision)
);

-- 员工接入 · 员工登记的执行配置能力。
CREATE TABLE execution_worker_configuration (
    worker_id VARCHAR(128) PRIMARY KEY REFERENCES worker(id), capabilities_json TEXT NOT NULL, capabilities_digest VARCHAR(64) NOT NULL
);

-- 任务提问 · 员工提问正文、版本和处理状态。
CREATE TABLE formal_question (
 id VARCHAR(128) PRIMARY KEY, owner_id VARCHAR(128) NOT NULL, plan_id VARCHAR(128) NOT NULL,
 source_key VARCHAR(128) NOT NULL, source_digest VARCHAR(64) NOT NULL, request_digest VARCHAR(64) NOT NULL,
 payload_json TEXT NOT NULL, state VARCHAR(24) NOT NULL, request_version BIGINT NOT NULL,
 answer_revision BIGINT NOT NULL DEFAULT 0, answer_json TEXT, successor_task_id VARCHAR(128),
 blocked_reason VARCHAR(128), created_ms BIGINT NOT NULL, updated_ms BIGINT NOT NULL,
 UNIQUE(owner_id,plan_id,source_key)
);

-- 任务提问 · 问题回答及修订历史。
CREATE TABLE formal_question_answer (
 question_id VARCHAR(128) NOT NULL, answer_revision BIGINT NOT NULL, answer_json TEXT NOT NULL,
 PRIMARY KEY(question_id,answer_revision)
);

-- 任务提问 · 回答请求的幂等收件记录。
CREATE TABLE formal_question_inbox (
 owner_id VARCHAR(128) NOT NULL, channel VARCHAR(32) NOT NULL, message_id VARCHAR(128) NOT NULL,
 question_id VARCHAR(128) NOT NULL, request_digest VARCHAR(64) NOT NULL, receipt_json TEXT NOT NULL,
 PRIMARY KEY(owner_id,channel,message_id)
);

-- 任务提问 · 原任务、问题检查点与续跑任务的绑定。
CREATE TABLE formal_question_slot (
 source_task_id VARCHAR(128) PRIMARY KEY, question_id VARCHAR(128) NOT NULL UNIQUE,
 checkpoint_json TEXT NOT NULL, successor_task_id VARCHAR(128)
);

-- 平台 Skills · 任务冻结的技能包及摘要。
CREATE TABLE execution_task_skills (
    task_id TEXT PRIMARY KEY REFERENCES work_task(id),
    binding_json TEXT NOT NULL,
    digest TEXT NOT NULL,
    configured INTEGER NOT NULL CHECK(configured IN (0,1))
);

-- 执行工作台 · 工作台会话与执行尝试的绑定。
CREATE TABLE execution_workbench_session (
    attempt_id VARCHAR(128) PRIMARY KEY REFERENCES execution_attempt(id),
    task_id VARCHAR(128) NOT NULL REFERENCES work_task(id),
    owner_id VARCHAR(128) NOT NULL REFERENCES authority_owner(id),
    instruction_revision INTEGER NOT NULL, runtime VARCHAR(32) NOT NULL,
    phase VARCHAR(32) NOT NULL, updated_ms BIGINT NOT NULL
);

-- 执行工作台 · 工作台消息及顺序。
CREATE TABLE execution_workbench_message (
    id VARCHAR(96) PRIMARY KEY, owner_id VARCHAR(128) NOT NULL REFERENCES authority_owner(id),
    task_id VARCHAR(128) NOT NULL REFERENCES work_task(id),
    attempt_id VARCHAR(128) NOT NULL REFERENCES execution_workbench_session(attempt_id),
    instruction_revision INTEGER NOT NULL, request_id VARCHAR(80) NOT NULL,
    mode VARCHAR(24) NOT NULL, state VARCHAR(24) NOT NULL, body TEXT NOT NULL, images_json TEXT,
    digest VARCHAR(64) NOT NULL, sequence_no BIGINT NOT NULL, batch_id VARCHAR(96),
    created_ms BIGINT NOT NULL, updated_ms BIGINT NOT NULL,
    UNIQUE(owner_id,request_id), UNIQUE(attempt_id,sequence_no)
);

-- 执行工作台 · 成批提交到工作台的操作。
CREATE TABLE execution_workbench_batch (
    attempt_id VARCHAR(128) NOT NULL REFERENCES execution_workbench_session(attempt_id),
    batch_id VARCHAR(96) NOT NULL, mode VARCHAR(24) NOT NULL, digest VARCHAR(64) NOT NULL,
    operation_id VARCHAR(128) REFERENCES execution_operation(operation_id),
    state VARCHAR(24) NOT NULL, created_ms BIGINT NOT NULL,
    PRIMARY KEY(attempt_id,batch_id)
);

-- 执行工作台 · 工作台操作的正式回执。
CREATE TABLE execution_workbench_receipt (
    owner_id VARCHAR(128) NOT NULL REFERENCES authority_owner(id), request_id VARCHAR(80) NOT NULL,
    command_digest VARCHAR(64) NOT NULL, result_json TEXT NOT NULL,
    PRIMARY KEY(owner_id,request_id)
);

CREATE INDEX execution_workbench_message_scope ON execution_workbench_message(owner_id,attempt_id,sequence_no);


-- 员工接入 · 工厂登记的员工实例。
CREATE TABLE factory_worker_registration (
    worker_id VARCHAR(128) PRIMARY KEY,
    compatibility_key VARCHAR(64) NOT NULL
);

-- 代理接入 · 配对邀请码和有效期。
CREATE TABLE agent_pairing_invitation (
 id VARCHAR(36) PRIMARY KEY, owner_id VARCHAR(64) NOT NULL, code_hash VARCHAR(64) NOT NULL UNIQUE,
 profile VARCHAR(16) NOT NULL, server_origin VARCHAR(512) NOT NULL,
 state VARCHAR(16) NOT NULL, created_by VARCHAR(256) NOT NULL, created_ms BIGINT NOT NULL,
 expires_ms BIGINT NOT NULL, consumed_ms BIGINT, agent_id VARCHAR(128)
);

CREATE INDEX agent_pairing_expiry ON agent_pairing_invitation(state,expires_ms);

-- 代理接入 · 代理证书轮换请求及状态。
CREATE TABLE agent_certificate_rotation (
 id VARCHAR(36) PRIMARY KEY, agent_id VARCHAR(128) NOT NULL,
 client_cert_sha256 VARCHAR(64) NOT NULL, state VARCHAR(16) NOT NULL,
 requested_ms BIGINT NOT NULL, decided_ms BIGINT, decided_by VARCHAR(256),
 FOREIGN KEY(agent_id) REFERENCES authority_identity(worker_id)
);

CREATE INDEX agent_certificate_rotation_pending ON agent_certificate_rotation(agent_id,state,requested_ms);

-- 代理通信 · 发给代理的状态消息及投递回执。
CREATE TABLE agent_message_outbox (
 id VARCHAR(36) PRIMARY KEY, agent_id VARCHAR(128) NOT NULL, event_type VARCHAR(64) NOT NULL,
 resource_id VARCHAR(256) NOT NULL, resource_version BIGINT NOT NULL,
 dedupe_key VARCHAR(64) NOT NULL, state VARCHAR(24) NOT NULL,
 attempts INTEGER NOT NULL, created_ms BIGINT NOT NULL, available_ms BIGINT NOT NULL,
 expires_ms BIGINT NOT NULL, lease_until_ms BIGINT, lease_hash VARCHAR(64), acked_ms BIGINT,
 last_error VARCHAR(256), UNIQUE(agent_id,dedupe_key)
);

CREATE INDEX agent_message_ready ON agent_message_outbox(agent_id,state,available_ms,created_ms);

CREATE INDEX agent_message_expiry ON agent_message_outbox(state,expires_ms);

-- 工作区定位 · 任务或计划的执行目录。
CREATE TABLE plan_execution_location (
    scope_id VARCHAR(512) PRIMARY KEY,
    location VARCHAR(4096) NOT NULL,
    temporary INTEGER NOT NULL,
    created_at_epoch_ms BIGINT NOT NULL,
    cleaned_at_epoch_ms BIGINT,
    CHECK (temporary IN (0,1))
);

-- 执行续跑 · 尝试之间的交接内容与位置。
CREATE TABLE execution_handoff (
    attempt_id VARCHAR(128) PRIMARY KEY REFERENCES execution_attempt(id) ON DELETE CASCADE,
    task_id VARCHAR(128) NOT NULL REFERENCES work_task(id) ON DELETE CASCADE,
    location VARCHAR(4096) NOT NULL,
    manifest_path VARCHAR(1024) NOT NULL,
    sha256 VARCHAR(64) NOT NULL
);

-- 运行工作台 · Worker 实际运行会话的状态。
CREATE TABLE execution_run_session (
    attempt_id VARCHAR(128) PRIMARY KEY REFERENCES execution_attempt(id),
    task_id VARCHAR(128) NOT NULL REFERENCES work_task(id),
    owner_id VARCHAR(128) NOT NULL REFERENCES authority_owner(id),
    instruction_revision INTEGER NOT NULL, capabilities_json TEXT NOT NULL,
    open_digest VARCHAR(64) NOT NULL, phase VARCHAR(32) NOT NULL,
    revision BIGINT NOT NULL, ack_sequence BIGINT NOT NULL DEFAULT 0,
    event_bytes BIGINT NOT NULL DEFAULT 0, last_contact_ms BIGINT NOT NULL,
    configuration_capability VARCHAR(96));

-- 运行工作台 · 运行事件与顺序。
CREATE TABLE execution_run_event (
    attempt_id VARCHAR(128) NOT NULL REFERENCES execution_run_session(attempt_id),
    sequence_no BIGINT NOT NULL, event_type VARCHAR(48) NOT NULL,
    occurred_ms BIGINT NOT NULL, payload_json TEXT NOT NULL, digest VARCHAR(64) NOT NULL,
    PRIMARY KEY(attempt_id,sequence_no)
);

-- 运行工作台 · 发给运行会话的控制命令与回执。
CREATE TABLE execution_run_command (
    owner_id VARCHAR(128) NOT NULL REFERENCES authority_owner(id), request_id VARCHAR(80) NOT NULL,
    task_id VARCHAR(128) NOT NULL REFERENCES work_task(id),
    attempt_id VARCHAR(128) NOT NULL REFERENCES execution_run_session(attempt_id),
    sequence_no BIGINT NOT NULL, action VARCHAR(16) NOT NULL, command_digest VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL, actor VARCHAR(256) NOT NULL,
    created_ms BIGINT NOT NULL, updated_ms BIGINT NOT NULL,
    PRIMARY KEY(owner_id,request_id), UNIQUE(attempt_id,sequence_no)
);

CREATE INDEX execution_run_owner ON execution_run_session(owner_id,last_contact_ms);

-- 命令审批 · 具体命令的审批、来源与执行凭证。
CREATE TABLE execution_tool_approval (
    id VARCHAR(128) PRIMARY KEY,
    task_id VARCHAR(128) NOT NULL REFERENCES execution_context(task_id),
    plan_id VARCHAR(128) NOT NULL REFERENCES execution_policy(plan_id),
    owner_id VARCHAR(128) NOT NULL,
    attempt_id VARCHAR(128) NOT NULL REFERENCES execution_attempt(id),
    operation_id VARCHAR(128) NOT NULL UNIQUE,
    binding_json TEXT NOT NULL,
    binding_digest VARCHAR(64) NOT NULL,
    request_digest VARCHAR(64) NOT NULL,
    policy_digest VARCHAR(64) NOT NULL,
    state VARCHAR(24) NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    expires_ms BIGINT NOT NULL,
    decision_json TEXT,
    decided_by VARCHAR(256),
    created_ms BIGINT NOT NULL,
    decided_ms BIGINT,
    consumption_json TEXT,
    start_digest VARCHAR(64),
    consumed_task_id VARCHAR(128) REFERENCES execution_context(task_id),
    consumed_ms BIGINT,
    successor_task_id VARCHAR(128) REFERENCES work_task(id),
    CHECK(state IN ('PENDING','APPROVED','REJECTED','EXPIRED','INVALIDATED','CONSUMED'))
);

CREATE INDEX idx_tool_approval_plan ON execution_tool_approval(plan_id,created_ms);

CREATE UNIQUE INDEX idx_tool_approval_successor ON execution_tool_approval(successor_task_id) WHERE successor_task_id IS NOT NULL;

-- 模型用量 · 单次模型请求的用量和测量状态。
CREATE TABLE model_usage_request (
    attempt_id VARCHAR(128) NOT NULL REFERENCES execution_attempt(id),
    request_id VARCHAR(128) NOT NULL,
    task_id VARCHAR(128) NOT NULL REFERENCES work_task(id),
    worker_id VARCHAR(128) NOT NULL,
    provider VARCHAR(64) NOT NULL,
    model VARCHAR(200) NOT NULL,
    protocol VARCHAR(64) NOT NULL,
    purpose VARCHAR(32) NOT NULL,
    connection_kind VARCHAR(32) NOT NULL,
    price_scope VARCHAR(32) NOT NULL,
    service_tier VARCHAR(64) NOT NULL,
    started_ms BIGINT NOT NULL,
    finished_ms BIGINT,
    state VARCHAR(16) NOT NULL,
    input_tokens BIGINT,
    cached_tokens BIGINT,
    output_tokens BIGINT,
    cache_write_tokens BIGINT,
    request_digest VARCHAR(64) NOT NULL,
    terminal_digest VARCHAR(64),
    PRIMARY KEY (attempt_id, request_id),
    CHECK (state IN ('STARTED', 'COMPLETED', 'UNKNOWN')),
    CHECK (input_tokens IS NULL OR input_tokens >= 0),
    CHECK (cached_tokens IS NULL OR cached_tokens >= 0),
    CHECK (output_tokens IS NULL OR output_tokens >= 0),
    CHECK (cache_write_tokens IS NULL OR cache_write_tokens >= 0)
);

CREATE INDEX idx_model_usage_task_time ON model_usage_request(task_id, started_ms);

CREATE INDEX idx_model_usage_price_match ON model_usage_request(provider, model, started_ms);

-- 模型计价 · 请求用量匹配价格后的费用估算。
CREATE TABLE model_usage_estimate (
    attempt_id VARCHAR(128) NOT NULL,
    request_id VARCHAR(128) NOT NULL,
    estimate_revision BIGINT NOT NULL,
    snapshot_id VARCHAR(128) NOT NULL,
    rule_id VARCHAR(128) NOT NULL,
    currency VARCHAR(16) NOT NULL,
    cost_micros BIGINT NOT NULL,
    calculated_ms BIGINT NOT NULL,
    PRIMARY KEY (attempt_id, request_id, estimate_revision),
    FOREIGN KEY (attempt_id, request_id) REFERENCES model_usage_request(attempt_id, request_id),
    CHECK (estimate_revision > 0 AND cost_micros >= 0)
);

-- 员工角色 · 角色职责、状态和版本。
CREATE TABLE worker_team_member (
    id VARCHAR(80) PRIMARY KEY,
    actor VARCHAR(128) NOT NULL,
    name VARCHAR(80) NOT NULL,
    purpose TEXT NOT NULL,
    skills_json TEXT NOT NULL,
    notes TEXT NOT NULL,
    revision BIGINT NOT NULL,
    state VARCHAR(24) NOT NULL,
    created_ms BIGINT NOT NULL,
    updated_ms BIGINT NOT NULL,
    settings_json TEXT NOT NULL DEFAULT '{}',
    CHECK(state IN ('ACTIVE','DRAINING','ARCHIVED'))
);

CREATE INDEX worker_team_actor ON worker_team_member(actor,state,updated_ms);

-- 员工接入 · 员工接入凭证的摘要与撤销状态。
CREATE TABLE worker_access_credential (
 id VARCHAR(36) PRIMARY KEY,
 worker_id VARCHAR(128) NOT NULL,
 label VARCHAR(120) NOT NULL,
 token_hash VARCHAR(64) NOT NULL,
 state VARCHAR(16) NOT NULL CHECK(state IN ('ACTIVE','DRAINING','REVOKED')),
 revision BIGINT NOT NULL,
 created_by VARCHAR(128) NOT NULL,
 created_ms BIGINT NOT NULL,
 last_used_ms BIGINT
);

CREATE INDEX worker_access_identity ON worker_access_credential(worker_id,state);

-- 员工复盘 · 按角色检查和整理的技能修订。
CREATE TABLE worker_team_skill_revision (
    member_id VARCHAR(80) NOT NULL REFERENCES worker_team_member(id),
    skill_ref VARCHAR(96) NOT NULL,
    version INTEGER NOT NULL CHECK(version >= 0),
    content TEXT NOT NULL,
    content_hash VARCHAR(64) NOT NULL,
    reason VARCHAR(1000) NOT NULL,
    source_task_id VARCHAR(128) REFERENCES work_task(id),
    created_ms BIGINT NOT NULL,
    PRIMARY KEY(member_id,skill_ref,version),
    UNIQUE(source_task_id,skill_ref)
);

-- Human assessments are revisions of one finished attempt. Retain the original report on the attempt.
-- 员工复盘 · 交付验收与复盘记录。
CREATE TABLE worker_team_review (
    attempt_id VARCHAR(128) NOT NULL REFERENCES execution_attempt(id) ON DELETE CASCADE,
    revision INTEGER NOT NULL CHECK (revision > 0),
    member_id VARCHAR(80) NOT NULL REFERENCES worker_team_member(id),
    actor VARCHAR(128) NOT NULL,
    evidence_digest VARCHAR(64) NOT NULL,
    human_verdict VARCHAR(24) NOT NULL CHECK (human_verdict IN ('PASS','REPAIR_REQUIRED','FAILED')),
    rationale TEXT NOT NULL,
    lesson TEXT NOT NULL,
    created_ms BIGINT NOT NULL,
    PRIMARY KEY (attempt_id, revision)
);

CREATE INDEX worker_team_review_member ON worker_team_review(member_id, actor, created_ms DESC);

-- References to review revisions stay on the proposal. Never mutate a historical attempt or Skill.
-- Only keyed external submissions have a receipt. Keep it independently of task edits.
-- 客户业务 · 客户委托及所有者。
CREATE TABLE client_work (
    id VARCHAR(64) PRIMARY KEY,
    actor VARCHAR(256) NOT NULL,
    title VARCHAR(160) NOT NULL,
    task_id VARCHAR(64) REFERENCES work_task(id) ON DELETE SET NULL
);

-- 客户业务 · 委托内容、版本和跟进时间。
CREATE TABLE client_work_revision (
    client_work_id VARCHAR(64) NOT NULL REFERENCES client_work(id),
    revision BIGINT NOT NULL CHECK (revision > 0),
    actor VARCHAR(256) NOT NULL,
    change_kind VARCHAR(20) NOT NULL CHECK (change_kind IN ('DRAFT','FOLLOW_UP','CONFIRM','WITHDRAW','PAUSE','RESUME')),
    snapshot_json TEXT NOT NULL,
    paused BOOLEAN NOT NULL,
    next_date_ms BIGINT,
    created_ms BIGINT NOT NULL,
    PRIMARY KEY (client_work_id, revision)
);

CREATE INDEX client_work_follow_up ON client_work_revision(actor,paused,next_date_ms,client_work_id);

-- 客户业务 · 客户委托与实际交付任务的关联。
CREATE TABLE client_work_delivery (
    client_work_id VARCHAR(64) NOT NULL,
    entry_no INTEGER NOT NULL CHECK (entry_no > 0),
    business_revision BIGINT NOT NULL,
    entry_json TEXT NOT NULL,
    PRIMARY KEY (client_work_id, entry_no),
    FOREIGN KEY (client_work_id, business_revision) REFERENCES client_work_revision(client_work_id, revision)
);

-- 员工角色 · 普通任务冻结的角色及版本。
CREATE TABLE task_member_assignment (
    task_id VARCHAR(128) PRIMARY KEY REFERENCES work_task(id) ON DELETE CASCADE,
    member_id VARCHAR(80) NOT NULL REFERENCES worker_team_member(id),
    profile_json TEXT NOT NULL
);

CREATE INDEX idx_task_member_assignment_member ON task_member_assignment(member_id);

-- 秘书派工 · 普通任务提交的幂等请求与回执。
CREATE TABLE agent_task_receipt (
    instance_id VARCHAR(64) NOT NULL,
    owner_id VARCHAR(64) NOT NULL,
    agent_id VARCHAR(128) NOT NULL,
    request_id VARCHAR(36) NOT NULL,
    request_digest VARCHAR(64) NOT NULL,
    task_id VARCHAR(128) NOT NULL UNIQUE,
    created_ms BIGINT NOT NULL,
    PRIMARY KEY (instance_id, owner_id, agent_id, request_id)
);

-- 定时任务 · 文字任务排程、时区和下次触发。
CREATE TABLE ordinary_task_schedule (
    id VARCHAR(36) PRIMARY KEY,
    actor VARCHAR(256) NOT NULL,
    owner_authority VARCHAR(64) NOT NULL,
    name VARCHAR(160) NOT NULL,
    prompt TEXT NOT NULL,
    skill_ref VARCHAR(96),
    frequency VARCHAR(8) NOT NULL CHECK (frequency IN ('ONCE', 'DAILY', 'WEEKLY', 'MONTHLY')),
    weekday INTEGER,
    month_day INTEGER,
    local_time VARCHAR(32) NOT NULL,
    time_zone VARCHAR(100) NOT NULL,
    state VARCHAR(12) NOT NULL CHECK (state IN ('ACTIVE', 'COMPLETED', 'CANCELLED', 'BLOCKED')),
    next_run_ms BIGINT,
    last_run_ms BIGINT,
    last_task_id VARCHAR(128),
    blocked_reason VARCHAR(48),
    created_ms BIGINT NOT NULL,
    CHECK ((frequency = 'WEEKLY' AND weekday IS NOT NULL AND weekday BETWEEN 1 AND 7)
        OR (frequency <> 'WEEKLY' AND weekday IS NULL)),
    CHECK ((frequency = 'MONTHLY' AND month_day IS NOT NULL AND month_day BETWEEN 1 AND 31)
        OR (frequency <> 'MONTHLY' AND month_day IS NULL)),
    CHECK ((state = 'ACTIVE' AND next_run_ms IS NOT NULL) OR (state <> 'ACTIVE' AND next_run_ms IS NULL))
);

CREATE INDEX ordinary_task_schedule_due ON ordinary_task_schedule (state, next_run_ms, id);
CREATE INDEX ordinary_task_schedule_owner ON ordinary_task_schedule (actor, created_ms, id);
