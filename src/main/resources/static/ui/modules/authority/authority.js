"use strict";
const authorityTabs = [...document.querySelectorAll(".authority-tabs [role=tab]")];
function showAuthorityTab(active) {
  for (const tab of authorityTabs) {
    const selected = tab === active;
    tab.setAttribute("aria-selected", String(selected));
    tab.tabIndex = selected ? 0 : -1;
    document.getElementById(tab.getAttribute("aria-controls")).hidden = !selected;
  }
}
function restoreAuthorityTab() {
  const panel = location.hash.slice(1);
  showAuthorityTab(authorityTabs.find(tab => tab.getAttribute("aria-controls") === panel) || authorityTabs[0]);
}
for (const [index, tab] of authorityTabs.entries()) {
  tab.onclick = () => {
    showAuthorityTab(tab);
    history.replaceState(history.state, "", "#" + tab.getAttribute("aria-controls"));
  };
  tab.onkeydown = event => {
    const count = authorityTabs.length;
    const next = {ArrowLeft:(index + count - 1) % count, ArrowRight:(index + 1) % count, Home:0, End:count - 1}[event.key];
    if (next === undefined) return;
    event.preventDefault();
    authorityTabs[next].focus();
    authorityTabs[next].click();
  };
}
restoreAuthorityTab();
window.addEventListener("hashchange", restoreAuthorityTab);
document.getElementById("authority-refresh").onclick = () => location.reload();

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
    if (key === "effects") tr.dataset.operation = row.operation_id;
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
    const message = response.status === 409 && path.endsWith("/stopped")
      ? "未取消任务。原执行可能已恢复，或仍有操作未核对。请刷新后核对当前状态。"
      : typeof problem?.message === "string" ? genericMessages[problem.message] || problem.message : fallback;
    const error = new Error(message);
    if (typeof problem?.field === "string") error.field = problem.field;
    throw error;
  }
  return response.json();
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
    current.after(result);
    result.hidden = true;
    current.dataset.submitting = "true";
    current.setAttribute("aria-busy", "true");
    if (button) button.disabled = true;
    const controls = [...current.querySelectorAll("select, input, button[type=button]")].filter(item => !item.disabled);
    controls.forEach(item => item.disabled = true);
    try {
      const message = await submit(fields);
      if (message) feedback(message);
    }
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
      controls.forEach(item => item.disabled = false);
      if (button) button.disabled = false;
    }
  });
}
const recoveryText = (key, fallback) => window.aiwI18n?.t(key) || fallback;

form("execution-control", async value => {
  const revision = document.getElementById("execution-control").elements.planId.selectedOptions[0].dataset.revision;
  if (value.action === "revoke" && !await window.aiwConfirm(recoveryText("execution.control.confirm-revoke", "撤销这个任务的执行权限？"), {danger:true})) return;
  await post("/execution-policies/" + encodeURIComponent(value.planId) + "/" + value.action, { revision: Number(revision) });
  return "操作已记录。请刷新当前状态，核对实际结果。";
});

const stopTask = new URLSearchParams(location.search).get("stopTask");
const stopForm = document.getElementById("execution-stopped");
const effectForm = document.getElementById("execution-reconcile");
const backToStop = document.getElementById("execution-back-to-stop");
const selectedStopTask = () => stopForm?.elements.attemptId.selectedOptions[0]?.dataset.task;
function pendingEffects(task) {
  if (!task || !effectForm) return [];
  return [...effectForm.elements.operationId.options].filter(option => option.dataset.task === task);
}
function showStopRequirements() {
  if (!stopForm) return;
  const task = selectedStopTask();
  const count = pendingEffects(task).length;
  document.getElementById("execution-stop-note").textContent = count
    ? "此任务还有 " + count + " 项操作未核对。请逐项记录实际结果，再确认停止。"
    : task ? "确认进程和工具已停止后，请勾选并提交。" : "";
  document.getElementById("execution-check-effects").hidden = !count;
  stopForm.querySelector('button[type="submit"]').disabled = count > 0;
  backToStop.hidden = !task || count > 0;
}
backToStop.onclick = () => {
  document.getElementById("execution-stop-panel").open = true;
  stopForm.scrollIntoView({block:"center"});
  stopForm.elements.allProcessesQuiescent.focus({preventScroll:true});
};
if (stopTask) document.getElementById("execution-stop-panel").open = true;
if (stopForm) {
  const choice = stopForm.elements.attemptId;
  const back = document.getElementById("execution-stop-return");
  document.getElementById("execution-check-effects").onclick = () => {
    const next = pendingEffects(selectedStopTask())[0];
    if (!next || effectForm.dataset.submitting === "true") return;
    document.getElementById("execution-unknown-panel").open = true;
    const picker = effectForm.elements.operationId;
    if (picker.value !== next.value) {
      picker.value = next.value;
      picker.dispatchEvent(new Event("change"));
    }
    effectForm.scrollIntoView({block:"center"});
    picker.focus({preventScroll:true});
  };
  const updateStop = () => {
    showStopRequirements();
    back.hidden = !selectedStopTask();
    if (!back.hidden) back.href = "/ui/tasks?" + new URLSearchParams({task: selectedStopTask()});
    stopForm.elements.allProcessesQuiescent.checked = false;
  };
  const preselected = [...choice.options].find(option => stopTask && option.dataset.task === stopTask);
  if (preselected) choice.value = preselected.value;
  choice.addEventListener("change", updateStop);
  updateStop();
  // A matching task heartbeat can make the open stop form stale without changing the attempt ID.
  let checking = false;
  setInterval(async () => {
    const task = selectedStopTask();
    const attempt = choice.value;
    if (!task || checking || document.hidden || document.getElementById("execution-recovery").hidden
        || !document.getElementById("execution-stop-panel").open) return;
    checking = true;
    try {
      const response = await fetch("/api/tasks/" + encodeURIComponent(task), {cache:"no-store"});
      if (!response.ok) return;
      const {progress} = await response.json();
      if (choice.value !== attempt || stopForm.dataset.submitting || effectForm?.dataset.submitting
          || progress?.attemptId !== attempt || progress.interrupted || progress.phase === "STOPPING") return;
      for (const option of pendingEffects(task)) option.remove();
      choice.selectedOptions[0].remove();
      choice.value = "";
      updateStop();
      stopForm.hidden = choice.options.length === 1;
      stopForm.after(result);
      feedback("原员工已恢复连接，正在接续本次执行。无需确认停止。");
      back.href = "/ui/tasks?" + new URLSearchParams({task});
      back.hidden = false;
    } catch (_) { /* The server checks the current lease again on submission. */ }
    finally { checking = false; }
  }, 8000);
  form("execution-stopped", async value => {
    const option = choice.selectedOptions[0];
    const response = await post("/execution-tasks/" + encodeURIComponent(option.dataset.task) + "/stopped", {
      attemptId: value.attemptId,
      allProcessesQuiescent: value.allProcessesQuiescent === "on"
    });
    if (response?.state !== "CANCELLED") throw new Error("未收到任务取消确认，请刷新并核对任务状态。");
    option.remove();
    choice.value = "";
    updateStop();
    back.href = "/ui/tasks?" + new URLSearchParams({task: option.dataset.task});
    back.hidden = false;
    stopForm.hidden = choice.options.length === 1;
    return "已确认停止，任务已取消。可点击「查看任务」核对状态。";
  });
}
if (effectForm) {
  const choice = effectForm.elements.operationId;
  const matching = pendingEffects(stopTask);
  if (matching.length) {
    document.getElementById("execution-unknown-panel").open = true;
    if (matching.length === 1) choice.value = matching[0].value;
  }
  choice.addEventListener("change", () => { effectForm.elements.conclusion.value = ""; });
  form("execution-reconcile", async value => {
    const task = choice.selectedOptions[0].dataset.task;
    await post("/execution-effects/reconcile", value);
    const table = document.querySelector('[data-authority-record-table="effects"]');
    for (const row of table.querySelectorAll("tr[data-operation]")) {
      if (row.dataset.operation === value.operationId) row.remove();
    }
    if (!table.querySelector("tr[data-operation]")) table.textContent = recordTables.effects.empty;
    choice.selectedOptions[0].remove();
    const remaining = pendingEffects(task);
    choice.value = remaining[0]?.value || "";
    effectForm.elements.conclusion.value = "";
    effectForm.hidden = choice.options.length === 1;
    showStopRequirements();
    if (remaining.length) return "已记录实际结果。此任务还有 " + remaining.length + " 项操作待核对。";
    return task === selectedStopTask() ? "该任务的操作已核对。请返回确认停止。" : "已记录实际结果。";
  });
}
