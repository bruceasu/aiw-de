"use strict";
const result = document.getElementById("authority-result");
function feedback(message, tone = "success", needsLogin = false) {
  result.hidden = false;
  result.dataset.tone = tone;
  result.textContent = message;
  if (needsLogin) {
    const link = document.createElement("a");
    link.href = "/ui/login?next=%2Fui%2Fauthority";
    link.textContent = "重新登录";
    result.append(link);
  }
}

const stateLabels = {
  ENABLED: "已启用", REVOKED: "已撤销", DISABLED: "已禁用", EXPIRED: "已到期",
  ADMITTED: "已准入", IN_PROGRESS: "进行中", UNKNOWN: "结果未知", REJECTED: "已拒绝",
  SUCCEEDED: "已成功", FAILED: "已失败", NOT_STARTED: "未开始"
};
const auditLabels = {
  AGENT_PAIRING_INVITATION_CREATED: "生成配对码", AGENT_PAIRED: "收到配对请求",
  AGENT_PAIRING_APPROVED: "确认秘书配对", LOCAL_AGENT_REGISTERED: "收到本机配对请求",
  AGENT_ENABLED: "启用秘书", AGENT_DISABLED: "停用秘书", AGENT_CREDENTIAL_REVOKED: "撤销秘书凭据",
  SECRETARY_TASK_CREATED: "秘书建立任务", SECRETARY_API_REQUEST: "秘书代办",
  EXECUTION_POLICY_CONFIRMED: "确认执行策略", EXECUTION_POLICY_PAUSE: "暂停执行",
  EXECUTION_POLICY_RESUME: "恢复执行", EXECUTION_POLICY_REVOKE: "撤销执行策略",
  EXECUTION_EFFECT_RECONCILED: "核对操作结果",
  GUARDED_PROCESS_STOP_CONFIRMED: "确认停止", WORKER_UNREGISTERED: "撤下员工"
};
const recordTables = {
  audit: { title: "最近操作", empty: "暂无操作记录。", columns: [["created_ms","时间","date"],["actor","所属账号"],["secretary_id","代办秘书"],["event","操作","audit"],["target_key","对象"],["outcome","结果"]] },
  effects: { title: "待核对操作", empty: "暂无待核对操作。", columns: [["operation_id","操作 ID"],["task_id","任务"],["tool_id","工具"],["state","状态","state"]] },
  meters: { title: "待核对用量", empty: "暂无待核对用量。", columns: [["task_id","任务"],["attempt_id","执行尝试"],["usage_unknown","用量未知","boolean"],["cost_unknown","费用待核对","boolean"],["time_unknown","时间未知","boolean"]] }
};
const recordValue = (row, path) => path.split(".").reduce((value, key) => value?.[key], row);
function recordCell(row, column) {
  const [path, , format] = column;
  const value = recordValue(row, path);
  const cell = document.createElement("td");
  if (value === null || value === undefined || value === "") {
    cell.textContent = "—";
  } else if (format === "state") {
    const badge = document.createElement("span");
    badge.className = "authority-state";
    if (["ENABLED", "SUCCEEDED"].includes(value)) badge.classList.add("authority-state--ok");
    if (["UNKNOWN", "IN_PROGRESS"].includes(value)) badge.classList.add("authority-state--warn");
    if (["FAILED", "REJECTED"].includes(value)) badge.classList.add("authority-state--bad");
    if (["REVOKED", "DISABLED", "EXPIRED"].includes(value)) badge.classList.add("authority-state--muted");
    badge.textContent = stateLabels[value] || String(value);
    badge.title = String(value);
    cell.append(badge);
  } else if (format === "date") {
    const date = new Date(Number(value));
    cell.textContent = Number.isNaN(date.getTime()) ? String(value) : date.toLocaleString(window.aiwI18n?.locale || 'en', { hour12: false });
  } else if (format === "boolean") {
    cell.textContent = value === true || value === 1 ? "是" : "否";
  } else if (path === "task_id") {
    const link = document.createElement("a");
    link.href = "/ui/tasks?" + new URLSearchParams({task: value});
    link.textContent = value;
    cell.append(link);
  } else if (format === "audit") {
    cell.textContent = auditLabels[value] || String(value).replaceAll("_", " ");
  } else {
    cell.textContent = typeof value === "object" ? JSON.stringify(value) : String(value);
    if (path !== "dimension") cell.className = "mono";
  }
  return cell;
}
for (const host of document.querySelectorAll("[data-authority-record-table]")) {
  const key = host.dataset.authorityRecordTable;
  const schema = recordTables[key];
  const source = document.getElementById(`authority-records-${key}`);
  let rows;
  try {
    rows = JSON.parse(source.textContent);
    if (!Array.isArray(rows)) throw new Error("Expected record array");
  } catch (_) {
    host.className = "authority-empty";
    host.textContent = "记录读取失败，请刷新。";
    continue;
  }
  if (!rows.length) {
    host.className = "authority-empty";
    host.textContent = schema.empty;
    continue;
  }
  const table = document.createElement("table");
  table.className = "authority-table";
  table.setAttribute("aria-label", schema.title);
  const heading = table.createTHead().insertRow();
  for (const [, label] of schema.columns) {
    const cell = document.createElement("th");
    cell.scope = "col";
    cell.textContent = label;
    heading.append(cell);
  }
  const body = table.createTBody();
  for (const row of rows) {
    const tr = body.insertRow();
    for (const column of schema.columns) tr.append(recordCell(row, column));
  }
  host.className = "table-wrap";
  host.append(table);
}

async function post(path, body = {}) {
  const response = await fetch("/api/r1/authority" + path, { method: "POST", credentials: "same-origin", headers: { "Content-Type": "application/json", "X-CSRF-Token": document.querySelector('meta[name="csrf-token"]').content }, body: JSON.stringify(body) });
  if (response.status === 401) {
    const error = new Error("登录已失效，请重新登录后再提交。");
    error.needsLogin = true;
    throw error;
  }
  if (!response.ok) {
    let problem;
    try { problem = await response.json(); } catch (_) { /* The server may return an HTML error page. */ }
    const fallback = response.status === 422 ? "输入或请求格式不符合要求（422）。" : response.status === 403 ? "当前身份没有执行此操作的权限（403）。" : response.status === 409 ? "当前状态或版本已变化，请刷新后核对（409）。" : "操作未完成（" + response.status + "）。请核对当前状态。";
    const genericMessages = {
      "Invalid or unavailable action input": path === "/workers" ? "登记输入或请求格式不符合要求（422）。Worker ID、凭证或读取范围未通过校验；若使用生成的凭证且读取范围留空，请确认服务端已加载最新版本。" : fallback,
      "Current owner, identity and action authority required": "当前登录身份、所有者或操作权限不匹配（403）。请核对身份绑定。",
      "Reload authoritative state or query the original request receipt": "状态或版本已变化（409）。请刷新状态或查看原请求回执。"
    };
    const message = typeof problem?.message === "string" ? genericMessages[problem.message] || problem.message : fallback;
    const error = new Error(message);
    if (typeof problem?.field === "string") error.field = problem.field;
    throw error;
  }
  const payload = await response.json();
  feedback("操作已记录。请刷新当前状态，核对实际结果。");
  return payload;
}
function form(id, submit) {
  const node = document.getElementById(id);
  if (!node) return;
  node.addEventListener("submit", async event => {
    event.preventDefault();
    const current = event.currentTarget;
    if (current.dataset.submitting === "true") return;
    const fields = Object.fromEntries(new FormData(current));
    const button = current.querySelector('button[type="submit"], button:not([type])');
    current.dataset.submitting = "true";
    current.setAttribute("aria-busy", "true");
    if (button) button.disabled = true;
    try { await submit(fields); }
    catch (error) {
      feedback(error.message, "error", error.needsLogin);
      const field = error.field && current.elements.namedItem(error.field);
      if (field && typeof field.focus === "function") {
        field.setAttribute("aria-invalid", "true");
        field.addEventListener("input", () => field.removeAttribute("aria-invalid"), { once: true });
        field.focus();
      }
    }
    finally {
      delete current.dataset.submitting;
      current.removeAttribute("aria-busy");
      if (button) button.disabled = false;
    }
  });
}
const recoveryText = (key, fallback) => window.aiwI18n?.t(key) || fallback;

form("execution-control", async value => {
  const revision = document.getElementById("execution-control").elements.planId.selectedOptions[0].dataset.revision;
  if (value.action === "revoke" && !await window.aiwConfirm(recoveryText("execution.control.confirm-revoke", "撤销这个任务的执行权限？"), {danger:true})) return;
  await post("/execution-policies/" + encodeURIComponent(value.planId) + "/" + value.action, { revision: Number(revision) });
});

function setEvidence(form, ref, digest, message) {
  form.elements.evidenceRef.value = ref;
  form.elements.evidenceDigest.value = digest;
  form.querySelector("[data-evidence-status]").textContent = message;
}

function resetEvidence(form, message) {
  form.querySelector("[data-evidence-file]").value = "";
  setEvidence(form, "", "", message);
}

function bindEvidenceFile(form) {
  const input = form.querySelector("[data-evidence-file]");
  input.onchange = async () => {
    const file = input.files[0];
    setEvidence(form, "", "", "");
    if (!file) return;
    try {
      const hash = await crypto.subtle.digest("SHA-256", await file.arrayBuffer());
      if (input.files[0] !== file) return;
      const digest = Array.from(new Uint8Array(hash), byte => byte.toString(16).padStart(2, "0")).join("");
      setEvidence(form, file.name, digest, recoveryText("execution.recovery.file-ready", "已读取证据文件。") + " " + file.name);
    } catch (_) {
      if (input.files[0] === file)
        setEvidence(form, "", "", recoveryText("execution.recovery.file-error", "无法读取证据。请重新选择文件。"));
    }
  };
}

function requireEvidence(value) {
  if (!value.evidenceRef || !/^[0-9a-f]{64}$/.test(value.evidenceDigest))
    throw new Error(recoveryText("execution.recovery.file-required", "请先选择已核对的证据文件。"));
}

const stopTask = new URLSearchParams(location.search).get("stopTask");
const stopForm = document.getElementById("execution-stopped");
if (stopTask) document.getElementById("execution-stop-panel").open = true;
if (stopForm) {
  bindEvidenceFile(stopForm);
  const choice = stopForm.elements.attemptId;
  const evidence = document.getElementById("execution-stop-evidence");
  const back = document.getElementById("execution-stop-return");
  const updateEvidence = () => {
    const selected = choice.selectedOptions[0].dataset;
    const automatic = Boolean(selected.evidenceRef && selected.evidenceDigest);
    evidence.hidden = !selected.task;
    evidence.open = Boolean(selected.task);
    stopForm.querySelector("[data-external-evidence]").hidden = automatic;
    stopForm.elements.allProcessesQuiescent.checked = false;
    resetEvidence(stopForm, selected.task && !automatic
      ? recoveryText("execution.recovery.remote-evidence", "请在员工所在设备确认进程已停止，再选择退出证据。") : "");
    if (automatic)
      setEvidence(stopForm, selected.evidenceRef, selected.evidenceDigest,
        recoveryText("execution.recovery.local-evidence", "已找到本机执行记录，请核对后确认。") + " " + selected.evidenceRef);
  };
  const preselected = [...choice.options].find(option => stopTask && option.dataset.task === stopTask);
  if (preselected) choice.value = preselected.value;
  choice.addEventListener("change", updateEvidence);
  updateEvidence();
  form("execution-stopped", async value => {
    const option = choice.selectedOptions[0];
    requireEvidence(value);
    await post("/execution-tasks/" + encodeURIComponent(option.dataset.task) + "/stopped", {
      attemptId: value.attemptId, evidenceRef: value.evidenceRef, evidenceDigest: value.evidenceDigest,
      allProcessesQuiescent: value.allProcessesQuiescent === "on"
    });
    option.remove();
    choice.value = "";
    updateEvidence();
    back.href = "/ui/tasks?" + new URLSearchParams({task: option.dataset.task});
    back.hidden = false;
  });
}
const effectForm = document.getElementById("execution-reconcile");
if (effectForm) {
  bindEvidenceFile(effectForm);
  const choice = effectForm.elements.operationId;
  const picker = effectForm.querySelector("[data-external-evidence]");
  let lookup = 0;
  const updateEvidence = async () => {
    const current = ++lookup;
    const option = choice.selectedOptions[0];
    picker.hidden = !option.value;
    resetEvidence(effectForm, option.value ? recoveryText("execution.recovery.verify-result",
      "请先到原工作区检查实际结果，再选择证据。") : "");
    if (!option.value) return;
    try {
      const url = "/api/r1/authority/execution-tasks/" + encodeURIComponent(option.dataset.task) + "/recovery";
      const response = await fetch(url, { credentials: "same-origin", cache: "no-store" });
      if (!response.ok) return;
      const {effects} = await response.json();
      const found = effects?.find(effect => effect.id === option.value);
      if (current !== lookup || effectForm.querySelector("[data-evidence-file]").files.length
          || !found?.evidenceRef || !found.evidenceDigest) return;
      picker.hidden = true;
      setEvidence(effectForm, found.evidenceRef, found.evidenceDigest,
        recoveryText("execution.recovery.local-evidence", "已找到本机执行记录，请核对后确认。") + " " + found.evidenceRef);
    } catch (_) { /* The local file picker is available when no server evidence can be loaded. */ }
  };
  const matching = [...choice.options].filter(option => stopTask && option.dataset.task === stopTask);
  if (matching.length) {
    document.getElementById("execution-unknown-panel").open = true;
    if (matching.length === 1) choice.value = matching[0].value;
  }
  choice.addEventListener("change", updateEvidence);
  updateEvidence();
  form("execution-reconcile", async value => {
    requireEvidence(value);
    await post("/execution-effects/reconcile", value);
    choice.selectedOptions[0].remove();
    choice.value = "";
    effectForm.elements.conclusion.value = "";
    updateEvidence();
  });
}
