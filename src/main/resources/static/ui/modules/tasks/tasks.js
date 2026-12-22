(() => {
  const $ = id => document.getElementById(id);
  const status = $('task-status'), create = $('task-create'), control = $('task-control');
  const taskWindow = $('task-detail'), detailStatus = $('task-detail-status');
  const desktop = window.aiwDesktopWindow;
  const createStatus = $('task-create-status') || document.createElement('p');
  createStatus.className = 'task-feedback';
  createStatus.setAttribute('role', 'status');
  if (!createStatus.isConnected) create.prepend(createStatus);
  const detailVisible = () => desktop.visible(taskWindow);
  const detailTabs = [$('task-overview-tab'), $('task-events-tab')];
  const eventsPanel = $('task-events-panel'), eventsAttempt = $('task-events-attempt');
  const eventsStatus = $('task-events-status'), eventsList = $('task-events-list');
  let detailAttempts = [], eventsRequest = 0, eventsSnapshot = '';
  let detailRequest = 0;
  const retryEditor = $('task-retry-editor'), retryInput = $('task-retry-instruction');
  const retryForm = $('task-retry-form'), retryStatus = $('task-retry-status');
  const params=new URLSearchParams(location.search);
  const goalId=params.get('goalId'), execution=params.get('execution');
  const issueId = params.get('issue');
  const search=$('task-search'), state=$('task-state');
  state.value=params.get('state')||'';
  search.value=params.get('q')||'';
  const endpoint = '/api/tasks';
  const csrf = document.querySelector('meta[name="csrf-token"]').content;
  const taskContentLimit = 64 * 1024;
  const taskContentLimitMessage = '任务说明和验收条件合计最多 64 KB（UTF-8）。';
  const utf8 = new TextEncoder();
  let selected = null;
  let editableInstruction = '';
  let retryTarget;
  let retryCherry;
  const detailPreviews = [];
  let pending = false;
  let requestId = null, originalDraft = '', issueInstruction = '';
  let tasks=[];
  let taskProgress = {};
  let refreshGeneration = 0;
  let polling = false;
  const taskPageSize = 40;
  let taskPage = 0;
  const dependencies = new Map();
  const page = $('task-page'), picker = $('task-dependency-picker'), view = $('task-view');
  const statusLabels = Object.fromEntries([...state.options].map(option => [option.value, option.textContent]));
  statusLabels.YIELDING = '等待停止';
  statusLabels.INTERRUPTED = '中断，待核对';
  const statusNames = value => statusLabels[value] || value;
  const displayedState = (task, progress = taskProgress[task.id.value]) => progress?.interrupted ? 'INTERRUPTED' : task.state;
  const activeTask = task => ['CLAIMED','RUNNING','YIELDING'].includes(task.state);
  try {
    const saved = localStorage.getItem('aiw.task-list-view');
    for (const option of view.querySelectorAll('input')) {
      if (option.value === saved) option.checked = true;
    }
  } catch {}
  const summary = task => task.instruction.split('\n').find(line => line.trim())?.trim().slice(0, 120) || task.id.value;

  function expandEditor(editor) {
    create.classList.toggle('is-editor-focused', !!editor);
    for (const item of create.querySelectorAll('[data-editor]')) {
      const expanded = item === editor;
      item.classList.toggle('is-expanded', expanded);
      const button = item.querySelector('[data-expand-editor]');
      button.setAttribute('aria-pressed', String(expanded));
      button.firstElementChild.textContent = expanded ? '❐' : '⛶';
      button.title = expanded ? '还原' : '放大编辑';
      const title = item.dataset.editor === 'instruction' ? '任务说明' : '验收条件';
      button.setAttribute('aria-label', (expanded ? '还原' : '放大') + title + '编辑区');
    }
    if (editor) editor.scrollIntoView({block:'nearest'});
  }

  for (const editor of create.querySelectorAll('[data-editor]')) {
    editor.querySelector('[data-expand-editor]').onclick = () =>
      expandEditor(editor.classList.contains('is-expanded') ? null : editor);
  }
  $('task-advanced').querySelector('summary').addEventListener('click', event => {
    if (!create.classList.contains('is-editor-focused')) return;
    event.preventDefault();
    expandEditor(null);
    $('task-advanced').open = true;
  });

  function composerSnapshot() {
    const fields = [...new FormData(create)].filter(([key, value]) =>
      typeof value === 'string' && key !== 'instruction' && key !== 'acceptance');
    return JSON.stringify({
      fields,
      instruction: editorValue(create.elements.instruction),
      acceptance: editorValue(create.elements.acceptance),
      dependencies: [...dependencies.keys()],
      checks: [...create.querySelectorAll('[data-command]')].map(input => input.value)
    });
  }

  function canDiscardComposer() {
    return composerSnapshot() === originalDraft || window.aiwConfirm('放弃尚未保存的任务草稿？');
  }

  function openComposer() {
    if (execution) return;
    if (!desktop.has(create)) {
      const input = create.elements.instruction;
      if (issueInstruction && !editorValue(input).trim()) {
        input.value = issueInstruction;
        richEditors.get(input.name)?.cherry.setMarkdown(issueInstruction);
      }
      originalDraft = composerSnapshot();
      create.hidden = false;
      if (create.elements.workspace?.value === 'write' && $('task-budget-config')?.dataset.required === 'true')
        $('task-advanced').open = true;
    }
    desktop.open(create, {
      title: '新建任务', icon: 'tasks', maxWidth: 1080,
      canClose: () => !pending, canMinimize: () => !pending,
      beforeClose: canDiscardComposer, onClose: closeComposer
    });
    focusInstruction();
    activateEditor();
  }

  function closeComposer() {
    create.hidden = true;
    expandEditor(null);
    create.reset();
    for (const {cherry} of richEditors.values()) cherry.setMarkdown('');
    for (const edit of create.querySelectorAll('[data-mode=editOnly]')) edit.click();
    checks?.replaceChildren();
    dependencies.clear();
    syncWorkspace();
    renderDependencies();
    requestId = null;
    createStatus.textContent = '';
    $('task-advanced').open = false;
    const url = new URL(location.href);
    if (url.hash === '#task-create') url.hash = '';
    url.searchParams.delete('member');
    if (!url.searchParams.has('task')) url.searchParams.delete('issue');
    history.replaceState(history.state, '', url);
  }

  $('task-open-compose').onclick = openComposer;
  $('task-close-compose').onclick = async () => {
    if (!pending && await canDiscardComposer()) desktop.close(create);
  };
  const controllable=task=>task && (task.subjectType==='user-task' || task.subjectType==='goal-task');
  function node(tag, text) {
    const element = document.createElement(tag);
    element.textContent = text;
    return element;
  }
  async function api(path, body) {
    const response = await fetch(path, body ? {method:'POST', headers:{'Content-Type':'application/json','X-CSRF-Token':csrf}, body:JSON.stringify(body)}
      : {cache:'no-store'});
    if (!response.ok) {
      const failure = await response.json().catch(() => null);
      throw Error(failure?.error || ('请求失败（HTTP ' + response.status + '）。请刷新核对任务状态。'));
    }
    return response.json();
  }
  const path = id => endpoint + '/' + encodeURIComponent(id);
  function showDetailTab(index) {
    detailTabs.forEach((tab, position) => {
      tab.setAttribute('aria-selected', String(position === index));
      tab.tabIndex = position === index ? 0 : -1;
      $(tab.getAttribute('aria-controls')).hidden = position !== index;
    });
    if (index === 1) void loadTaskEvents();
    else eventsRequest++;
  }
  detailTabs.forEach((tab, index) => {
    tab.onclick = () => showDetailTab(index);
    tab.onkeydown = event => {
      if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
      event.preventDefault();
      const next = event.key === 'Home' ? 0 : event.key === 'End' ? 1 : 1 - index;
      showDetailTab(next);
      detailTabs[next].focus();
    };
  });
  function setEventAttempts(attempts, reset) {
    detailAttempts = attempts;
    const previous = reset ? '' : eventsAttempt.value;
    eventsAttempt.replaceChildren(new Option('最新一次', ''), ...attempts.map(attempt =>
      new Option(`#${attempt.number} · ${attempt.worker}`, attempt.id)));
    eventsAttempt.value = attempts.some(attempt => attempt.id === previous) ? previous : '';
    $('task-events-picker').hidden = attempts.length < 2;
  }
  eventsAttempt.onchange = () => {
    eventsList.replaceChildren();
    eventsSnapshot = '';
    eventsPanel.scrollTop = 0;
    void loadTaskEvents();
  };
  const eventLabels = {
    'workspace-lock':'工作目录', 'model-request':'请求模型', 'native-turn-started':'开始模型回合',
    'model-terminal':'模型请求结束', 'tool-proposed':'准备调用工具', 'guard-start':'开始执行操作',
    'guard-finished':'操作结束', 'validation-failed':'验证失败', 'validation-passed':'验证通过',
    'execution-quiescent':'进程已结束', 'delivery-pending':'正在交付', 'progress-stalled':'进展停滞',
    'progress-review':'核对执行进展', 'runtime-event':'运行状态',
  };
  const stageLabels = {'preparing-workspace':'准备工作目录', 'preparing-context':'准备任务资料',
    'running-model':'开始模型和工具执行', 'final-report-only':'整理报告', 'delivering-result':'提交结果'};
  const eventStatusLabels = {pending:'等待', running:'进行中', authorized:'已授权', completed:'已完成',
    correctable:'等待修正', failed:'失败', error:'错误', unknown:'结果未知', succeeded:'成功', valid:'通过'};
  async function loadTaskEvents() {
    if (!detailVisible() || eventsPanel.hidden || !selected) return;
    const request = ++eventsRequest;
    const taskId = selected.id.value;
    const attempt = detailAttempts.find(item => item.id === eventsAttempt.value) ?? detailAttempts[0];
    if (!attempt) {
      eventsList.replaceChildren();
      eventsStatus.textContent = '任务尚未被领取。';
      return;
    }
    if (!eventsSnapshot) eventsStatus.textContent = '正在读取执行日志…';
    try {
      const events = await api(path(taskId) + '/attempts/' + encodeURIComponent(attempt.id) + '/events');
      if (request !== eventsRequest || !detailVisible() || eventsPanel.hidden || selected?.id.value !== taskId) return;
      eventsStatus.textContent = events.length === 0 ? '此 Worker 暂未上报详细事件。'
        : events.length === 200 ? '显示最近 200 条事件。' : '';
      const snapshot = JSON.stringify([attempt.id, attempt.startedAt, attempt.finishedAt, attempt.state, attempt.failureCategory, events]);
      if (snapshot === eventsSnapshot) return;
      eventsSnapshot = snapshot;
      const rows = events.map(event => ({
        at:event.occurred_ms, title:stageLabels[event.stage] ?? eventLabels[event.event_type] ?? event.event_type,
        details:[event.tool, eventStatusLabels[event.status] ?? event.status, event.code].filter(Boolean).join(' · '),
      }));
      if (attempt.finishedAt != null) rows.unshift({at:attempt.finishedAt, title:statusNames(attempt.state), details:attempt.failureCategory});
      if (attempt.startedAt != null) rows.push({at:attempt.startedAt, title:'员工开始执行', details:attempt.worker});
      eventsList.replaceChildren(...rows.map(({at, title, details}) => {
        const row = node('li', '');
        row.append(node('strong', title));
        if (at != null) {
          const date = new Date(at);
          const time = node('time', date.toLocaleString(window.aiwI18n?.locale || 'en'));
          time.dateTime = date.toISOString();
          row.append(time);
        }
        if (details) row.append(node('small', details));
        return row;
      }));
    } catch (error) {
      if (request === eventsRequest && detailVisible() && !eventsPanel.hidden) eventsStatus.textContent = error.message;
    }
  }
  function renderTaskProgress(task, progress) {
    $('task-detail-state').textContent = task.id.value + ' · ' + statusNames(displayedState(task, progress ?? {}));
    const section = $('task-progress');
    section.replaceChildren();
    section.hidden = !progress;
    if (!progress) return;
    const phases = {INTERRUPTED:'租约已过期，经理正在核对执行证据', MODEL:'等待模型回复', TOOL:'正在执行工具操作',
      DELIVERING:'正在提交交付', STOPPING:'等待员工确认停止', CLAIMED:'已领取，等待开始', RUNNING:'执行中', YIELDING:'正在保存进度'};
    section.append(node('p', phases[progress.phase] || statusNames(task.state)));
    const facts = node('dl','');
    for (const [label, when] of [['最后心跳', progress.heartbeatAt], ['最后记录的进展', progress.lastProgressAt],
      ['当前操作开始', progress.operationStartedAt], ['租约到期', progress.leaseExpiresAt]]) {
      if (when == null && label === '当前操作开始') continue;
      facts.append(node('dt', label), node('dd', when == null ? '尚无记录' : new Date(when).toLocaleString(window.aiwI18n?.locale || 'en')));
    }
    section.append(facts);
    if (progress.interrupted && control.dataset.action === 'cancel') control.hidden = true;
  }
  async function show(id, open = false) {
    if (!open && (!detailVisible() || selected?.id.value !== id)) return;
    const request = ++detailRequest;
    const detail = await api(path(id));
    if (request !== detailRequest) return;
    const {task, attempts, dependsOn, role, successorTaskId, sharedTools, budgets} = detail;
    const changedTask = selected?.id.value !== id;
    if (changedTask) {
      control.reset();
    }
    if (changedTask || open && !detailVisible()) {
      showDetailTab(0);
      eventsSnapshot = '';
      eventsStatus.textContent = '';
      eventsList.replaceChildren();
      eventsPanel.scrollTop = 0;
    }
    setEventAttempts(attempts, changedTask || !detailVisible());
    selected = task;
    if (detail.progress) taskProgress[id] = detail.progress;
    else delete taskProgress[id];
    renderTaskProgress(task, detail.progress);
    editableInstruction = detail.editableInstruction ?? task.instruction;
    const latest = attempts[0];
    const result = $('task-result');
    for (const dispose of detailPreviews.splice(0)) dispose();
    result.replaceChildren();
    if (latest?.stopAcknowledged && latest.error === 'ATTEMPT_DEADLINE_EXCEEDED') {
      result.append(node('p', '经理已确认超时执行结束。模型用量仍记为未知。'));
    }
    if (controllable(task)) {
      const mode = task.skillRef === 'workspace-work' ? '读写工作目录' : '只读，提交报告';
      result.append(node('p', '执行方式 · ' + mode));
    }
    if (detail.workingDirectory) {
      const directory = node('p', '工作目录 · ');
      directory.append(node('code', detail.workingDirectory));
      if (create.dataset.openDirectory === 'true') {
        const button = node('button', '打开工作目录');
        button.type = 'button';
        button.className = 'btn ghost';
        button.onclick = () => perform(() => api(path(id) + '/open-working-directory', {}));
        directory.append(' ', button);
      }
      result.append(directory);
    }
    if (role) result.append(node('p', '员工角色 · ' + role.name + ' · v' + role.revision));
    const instruction = node('section','');
    instruction.setAttribute('aria-label','任务说明及验收条件');
    result.append(instruction);
    showMarkdown(instruction, task.instruction);
    if (dependsOn.length) result.append(node('p', '前置任务 · ' + dependsOn.map(item => item.value).join(', ')));
    if (controllable(task) && task.requiredCapabilities.includes('shared-http-tools-v1')) {
      const tools = node('details','');
      tools.append(node('summary','共享工具与操作凭据'));
      const endpoint = '/api/r1/tools/tasks/' + encodeURIComponent(task.id.value);
      const admin = create.dataset.admin === 'true';
      for (const ref of sharedTools) {
        const row = node('p',ref.id + ' · v' + ref.revision);
        if (admin) {
          const revoke = node('button','撤销授权');
          revoke.type = 'button';
          revoke.className = 'btn ghost';
          revoke.onclick = () => perform(async () => {
            if (!await window.aiwConfirm('撤销后，员工无法用当前任务领取此工具的新操作。', {title:'撤销工具授权'})) return;
            await api(endpoint + '/revoke',ref);
            await show(task.id.value);
          });
          row.append(' ',revoke);
        }
        tools.append(row);
      }
      const view = node('div','');
      const load = node('button','读取操作回执');
      load.type = 'button';
      load.className = 'btn ghost';
      load.onclick = () => perform(async () => {
        const operations = await api(endpoint + '/operations');
        view.replaceChildren();
        for (const item of operations) {
          const row = node('p',item.toolId + ' · ' + item.operationId + ' · ' + item.state);
          view.append(row);
          if (admin && ['UNKNOWN','STARTED'].includes(item.state)) {
            const form = node('form',''), reason = node('input',''), reconcile = node('button','确认已核对');
            reason.required = true;
            reason.maxLength = 1000;
            reason.setAttribute('aria-label','所核对的外部结果或凭据');
            reason.placeholder = '填写所核对的凭据';
            reconcile.type = 'submit';
            reconcile.className = 'btn ghost';
            form.append(reason,reconcile);
            form.onsubmit = event => {
              event.preventDefault();
              perform(async () => {
                await api(endpoint + '/reconcile',{operationId:item.operationId,reason:reason.value});
                form.remove();
                row.textContent = item.toolId + ' · ' + item.operationId + ' · RECONCILED';
              });
            };
            view.append(form);
          }
        }
        if (!operations.length) view.append(node('p','尚无操作回执。'));
      });
      tools.append(load,view);
      result.append(tools);
    }
    const dimensions = {TASKS:'任务数', TIME_MS:'时间（毫秒）', COST_MICROS:'费用（百万分之一计价单位）'};
    for (const budget of budgets || []) {
      if (budget.limit_value == null) continue;
      const label = dimensions[budget.dimension] || budget.dimension;
      result.append(node('p', label + ' · 已用 ' + budget.used_value + ' / ' + budget.limit_value
        + ' · 已预留 ' + budget.reserved_value + (budget.unknown_count ? ' · 有待核对用量' : '')));
    }
    if (successorTaskId) {
      const link = node('a','打开接续任务');
      link.href = '/ui/tasks?task='+encodeURIComponent(successorTaskId);
      result.append(link);
    }
    if (controllable(task) && task.state==='WAITING_INPUT') {
      const link = node('a','打开待处理审批');
      link.href = '/ui/questions';
      result.append(link);
    }
    for (const attempt of attempts) {
      const record = node('details', '');
      record.open = attempt === latest;
      record.append(node('summary', '#' + attempt.number + ' · ' + attempt.worker + ' · ' + (attempt.stopAcknowledged ? '已确认停止' : attempt.state)));
      if (attempt.summary) {
        if (attempt.verdict) record.append(node('p', '员工报告判定 · ' + attempt.verdict));
        const report = node('div','');
        record.append(report);
        if (record.open) showMarkdown(report, attempt.summary);
        else record.addEventListener('toggle', function previewReport() {
          if (!record.open) return;
          record.removeEventListener('toggle', previewReport);
          showMarkdown(report, attempt.summary);
        });
      }
      if (attempt.stopRequested && ['CLAIMED','RUNNING'].includes(attempt.state)) record.append(node('p','已请求停止，等待员工确认。'));
      if (attempt.error || attempt.failureCategory) record.append(node('p', attempt.error === 'TASK_BLOCKED'
        ? '任务受阻，员工报告无法完成。' : attempt.error || attempt.failureCategory));
      if (attempt.delivery?.changes.length) record.append(node('p', '变更文件 · ' + attempt.delivery.changes.join(', ')));
      for (const check of attempt.checks || []) record.append(node('p', check.id + ' · ' + check.status));
      if (attempt.handoff) record.append(node('p', attempt.handoff.manifest + ' · SHA-256 ' + attempt.handoff.sha256));
      result.append(record);
    }
    if (controllable(task) && task.state === 'COMPLETED' && latest?.state === 'COMPLETED') {
      const acceptance = node('section','');
      acceptance.append(node('h3','经理验收'));
      const decision = detail.managerAcceptance;
      const verdicts = {ACCEPTED:'已验收', CHANGES_REQUIRED:'需要修正', INSUFFICIENT_EVIDENCE:'证据不足'};
      if (decision) {
        acceptance.append(node('p', verdicts[decision.verdict]), node('p', decision.reason));
        if (detail.correctionTaskId) {
          const correction = node('a','打开修正任务');
          correction.href = '/ui/tasks?task=' + encodeURIComponent(detail.correctionTaskId);
          acceptance.append(correction);
        }
      } else {
        acceptance.append(node('p','待经理验收'));
        const review = node('button','交给经理验收');
        review.type = 'button';
        review.className = 'btn ghost';
        review.onclick = () => perform(async () => {
          review.disabled = true;
          detailStatus.textContent = '经理正在验收…';
          try {
            await api(path(task.id.value) + '/manager-acceptance', {version:task.version});
          } finally {
            review.disabled = false;
          }
          detailStatus.textContent = '';
          if (detailVisible()) await show(task.id.value);
        });
        acceptance.append(review);
      }
      result.append(acceptance);
    }
    const retry = controllable(task) && (task.state === 'FAILED' && latest?.state === 'FAILED'
      || task.state === 'COMPLETED' && detail.managerAcceptance?.verdict === 'CHANGES_REQUIRED' && !detail.correctionTaskId);
    const cancel = controllable(task) && !detail.progress?.interrupted
      && ['READY','BLOCKED','CLAIMED','RUNNING','WAITING_INPUT'].includes(task.state) && !latest?.stopRequested;
    control.hidden = !retry && !cancel;
    control.dataset.action = retry ? 'retry' : 'cancel';
    $('task-control-submit').textContent = retry ? '重试' : '取消任务';
    $('task-retry-edit').hidden = !retry;
    render();
    if (open) {
      if (changedTask || !desktop.has(taskWindow)) {
        detailStatus.textContent = '';
        $('task-detail-preview').scrollTop = 0;
      }
      taskWindow.hidden = false;
      desktop.open(taskWindow, {
        title: summary(task), recordTitle: true, icon: 'tasks', maxWidth: 1080, onClose: closeTaskDetail,
        onRestore: () => perform(async () => {
          if (!selected) return;
          await show(selected.id.value);
          await loadTaskEvents();
        })
      });
      const url = new URL(location.href);
      url.searchParams.set('task', id);
      history.replaceState(history.state, '', url);
    }
  }
  function taskRow(task) {
    const row = node('button', '');
    row.type = 'button';
    row.className = 'task-row';
    row.dataset.taskId = task.id.value;
    row.setAttribute('aria-haspopup', 'dialog');
    row.setAttribute('aria-current', String(selected?.id.value === task.id.value));
    const title = node('strong', summary(task));
    title.dataset.i18nSkip = '';
    const display = displayedState(task);
    const badge = node('span', statusNames(display));
    badge.className = 'badge';
    badge.dataset.status = display;
    const date = new Date(task.updatedAt);
    const meta = node('time', Number.isNaN(date.valueOf()) ? '' : date.toLocaleString(window.aiwI18n?.locale || 'en'));
    if (!Number.isNaN(date.valueOf())) meta.dateTime = date.toISOString();
    meta.className = 'task-row-date';
    row.append(title, badge, meta);
    row.onclick = () => perform(() => show(task.id.value, true));
    return row;
  }
  function render() {
    const list = $('task-list');
    const query = search.value.trim().toLocaleLowerCase();
    const matches = tasks.filter(task => (!state.value || state.value === displayedState(task))
      && (!query || [task.id.value, task.instruction].some(text => text.toLocaleLowerCase().includes(query))));
    const lastPage = Math.max(0, Math.ceil(matches.length / taskPageSize) - 1);
    taskPage = Math.min(taskPage, lastPage);
    const visible = matches.slice(taskPage * taskPageSize, (taskPage + 1) * taskPageSize);
    $('task-pagination').hidden = lastPage === 0;
    $('task-prev').disabled = taskPage === 0;
    $('task-next').disabled = taskPage === lastPage;
    $('task-page-label').textContent = '第 ' + (taskPage + 1) + ' 页';
    const layout = create.hidden ? view.querySelector(':checked').value : 'list';
    list.dataset.view = layout;
    list.replaceChildren();
    if (!visible.length) {
      list.append(node('p', tasks.length ? '没有符合筛选条件的任务。' : '尚无任务。'));
      return;
    }
    if (layout !== 'board') {
      for (const task of visible) list.append(taskRow(task));
      return;
    }
    const groups = [
      ['待开始', ['READY','BLOCKED']],
      ['进行中或待处理', ['CLAIMED','RUNNING','YIELDING','WAITING_INPUT','INTERRUPTED']],
      ['已结束', ['COMPLETED','CONTINUED','FAILED','CANCELLED']]
    ];
    for (const [title, states] of groups) {
      const column = node('section', '');
      const rows = visible.filter(task => states.includes(displayedState(task)));
      column.append(node('h3', title + ' · ' + rows.length));
      for (const task of rows) column.append(taskRow(task));
      list.append(column);
    }
  }
  function renderDependencies() {
    const list = $('task-dependencies');
    list.replaceChildren();
    for (const [id, title] of dependencies) {
      const row = node('li', '');
      const remove = node('button', '移除');
      remove.type = 'button';
      remove.className = 'btn ghost';
      remove.setAttribute('aria-label', '移除前置任务 ' + title);
      remove.onclick = () => {
        dependencies.delete(id);
        requestId = null;
        renderDependencies();
        picker.focus();
      };
      row.append(node('span', title), remove);
      list.append(row);
    }
    const previous = picker.value;
    picker.replaceChildren(new Option('选择任务', ''));
    for (const task of tasks) {
      if (task.subjectType !== (goalId ? 'goal-task' : 'user-task') || dependencies.has(task.id.value)) continue;
      picker.add(new Option(summary(task) + ' · ' + statusNames(task.state), task.id.value));
    }
    if ([...picker.options].some(option => option.value === previous)) picker.value = previous;
    $('task-add-dependency').disabled = !picker.value || dependencies.size >= 32;
    $('task-clear-dependencies').hidden = !dependencies.size;
  }
  picker.onchange = () => { $('task-add-dependency').disabled = !picker.value || dependencies.size >= 32; };
  $('task-add-dependency').onclick = () => {
    if (!picker.value || dependencies.size >= 32) return;
    dependencies.set(picker.value, picker.selectedOptions[0].textContent);
    requestId = null;
    renderDependencies();
    picker.focus();
  };
  $('task-clear-dependencies').onclick = () => {
    dependencies.clear();
    requestId = null;
    renderDependencies();
    picker.focus();
  };
  async function refresh(background = false) {
    const generation = ++refreshGeneration;
    const filter = new URLSearchParams({view:'console'});
    if (goalId) filter.set('goalId', goalId);
    if (execution) filter.set('execution', execution);
    const snapshot = await api(endpoint + '?' + filter);
    if (generation !== refreshGeneration || background && pending) return;
    const previous = new Map(tasks.map(task => [task.id.value, task]));
    const changed = !background || snapshot.tasks.length !== tasks.length || snapshot.tasks.some(task => {
      const old = previous.get(task.id.value);
      return !old || displayedState(old) !== displayedState(task, snapshot.progress[task.id.value] ?? {})
        || old.instruction !== task.instruction;
    });
    taskProgress = snapshot.progress;
    const byId = new Map(snapshot.tasks.map(task => [task.id.value, task]));
    tasks = changed ? snapshot.tasks : tasks.map(task => byId.get(task.id.value));
    if (changed) {
      renderDependencies();
      render();
    }
    if (selected && detailVisible()) {
      const current = byId.get(selected.id.value);
      const currentProgress = taskProgress[selected.id.value];
      const newAttempt = currentProgress?.attemptId && currentProgress.attemptId !== detailAttempts[0]?.id;
      if (!background || current && (current.state !== selected.state || current.instructionRevision !== selected.instructionRevision || newAttempt))
        await show(selected.id.value);
      else if (current) {
        selected = current;
        renderTaskProgress(current, currentProgress);
      }
      await loadTaskEvents();
    }
  }
  function closeTaskDetail() {
    const id = selected?.id.value;
    selected = null;
    editableInstruction = '';
    detailRequest++;
    eventsRequest++;
    eventsSnapshot = '';
    detailAttempts = [];
    detailStatus.textContent = '';
    $('task-result').replaceChildren();
    eventsList.replaceChildren();
    for (const dispose of detailPreviews.splice(0)) dispose();
    taskWindow.hidden = true;
    const url = new URL(location.href);
    url.searchParams.delete('task');
    history.replaceState(history.state, '', url);
    render();
    const row = id && $('task-list').querySelector('[data-task-id="' + CSS.escape(id) + '"]');
    (row || search).focus({ preventScroll: true });
  }
  function currentFeedback() {
    if (detailVisible()) return detailStatus;
    return desktop.visible(create) ? createStatus : status;
  }

  async function perform(action, feedback = currentFeedback()) {
    if (pending) return;
    pending = true;
    feedback.textContent = '';
    try { await action(); }
    catch (error) { feedback.textContent = error.message; }
    finally { pending = false; }
  }
  create.addEventListener('input', () => { requestId = null; });
  $('task-role').addEventListener('change', () => {
    $('task-role-unavailable')?.remove();
    const options = $('task-role').options;
    if (options[0].disabled) options[0].remove();
    create.querySelector('button[type=submit]').disabled = false;
  });
  const {loadMarkdown, mountEditor, addEditorModes, preview} = window.aiwMarkdown;
  const richEditors = new Map();
  let editorLoad;
  function focusInstruction() {
    const rich = richEditors.get('instruction');
    if (rich) rich.focus();
    else create.elements.instruction.focus();
  }
  for (const help of create.querySelectorAll('[data-task-editor-help]')) {
    help.onclick = () => $('task-editor-help').showModal();
  }

  function showMarkdown(container, markdown) {
    detailPreviews.push(preview(container, markdown));
  }

  function activateEditor() {
    if (editorLoad) return;
    editorLoad = loadMarkdown().then(() => {
      for (const editor of create.querySelectorAll('.task-editor')) {
        const input = editor.querySelector('textarea');
        const rich = editor.querySelector('.task-rich-editor');
        const instruction = input.name === 'instruction';
        rich.hidden = false;
        const cherry = mountEditor(rich, input.value, instruction ? '360px' : '200px', () => { requestId = null; });
        const focus = () => rich.querySelector('[contenteditable=true], textarea')?.focus();
        richEditors.set(input.name, {cherry, focus});
        const content = rich.querySelector('[contenteditable=true], textarea');
        content?.setAttribute('aria-label', input.labels[0]?.textContent.trim() || input.name);
        if (document.activeElement === input && !create.hidden) focus();
        input.required = false;
        input.hidden = true;
        for (const button of editor.querySelectorAll('[data-fallback-format]')) button.hidden = true;
        const toolbar = addEditorModes(rich, cherry, editor.querySelector('[data-editor-modes]'));
        toolbar?.append(editor.querySelector('.task-editor-tools'));
        if (toolbar) {
          new ResizeObserver(() => {
            const height = toolbar.offsetHeight;
            if (height) rich.style.setProperty('--task-toolbar-height', height + 'px');
          }).observe(toolbar);
        }
        window.aiwTaskDiagram.observePreview(rich, code => openTaskDiagram(input, code));
      }
    }).catch(() => {
      createStatus.textContent = '无法加载 Markdown 编辑器，可继续使用文字输入。';
    });
  }
  function editorValue(input) {
    return richEditors.get(input.name)?.cherry.getMarkdown() ?? input.value;
  }
  function taskContentFits(instruction, acceptance = '') {
    const criteria = acceptance.trim();
    const content = instruction.trim() + (criteria ? '\n\nAcceptance criteria:\n' + criteria : '');
    return utf8.encode(content).length <= taskContentLimit;
  }
  function draftFits(input, value) {
    const other = editorValue(create.elements[input.name === 'instruction' ? 'acceptance' : 'instruction']);
    return input.name === 'instruction' ? taskContentFits(value, other) : taskContentFits(other, value);
  }
  function openTaskDiagram(input, code) {
    const markdown = editorValue(input);
    window.aiwTaskDiagram.open(markdown, updated => {
      if (editorValue(input) !== markdown) throw Error('草稿已变更，请重新打开图块。');
      if (!draftFits(input, updated)) throw Error(taskContentLimitMessage);
      input.value = updated;
      richEditors.get(input.name)?.cherry.setMarkdown(updated);
      requestId = null;
    }, code);
  }

  for (const editor of create.querySelectorAll('.task-editor')) {
    const input = editor.querySelector('textarea'), file = editor.querySelector('input[type=file]');
    const templates = editor.querySelector('[data-mermaid-template]');
    templates.onchange = () => {
      const diagram = window.aiwTaskDiagram.templates[templates.value];
      templates.value = '';
      if (!diagram) return;
      const rich = richEditors.get(input.name);
      const current = editorValue(input);
      const codeMirror = rich?.cherry.getCodeMirror();
      const end = codeMirror ? codeMirror.state.selection.main.to : input.selectionEnd;
      const fence = '\x60\x60\x60';
      const prefix = end && !current.slice(0,end).endsWith('\n') ? '\n\n' : '';
      const suffix = end < current.length && current[end] !== '\n' ? '\n\n' : '\n';
      const snippet = prefix + fence + 'mermaid\n' + diagram + '\n' + fence + suffix;
      if (!draftFits(input, current.slice(0,end) + snippet + current.slice(end))) {
        createStatus.textContent = taskContentLimitMessage;
        return;
      }
      if (codeMirror) {
        const edit = editor.querySelector('[data-mode=editOnly]');
        if (editor.querySelector('[data-mode=previewOnly]').getAttribute('aria-pressed') === 'true') edit.click();
        codeMirror.dispatch({changes:{from:end, insert:snippet}, selection:{anchor:end + snippet.length}});
        rich.focus();
      } else {
        input.setRangeText(snippet, end, end, 'end');
        input.focus();
      }
      requestId = null;
    };
    const formats = {
      heading: ['## ', '', '标题'], bold: ['**', '**', '重点'], list: ['- ', '', '项目'],
      code: ['\n```\n', '\n```\n', '代码']
    };
    file.onchange = () => perform(async () => {
      const source = file.files[0];
      file.value = '';
      if (!source) return;
      if (source.size > taskContentLimit + 3) throw Error(taskContentLimitMessage);
      const value = (await source.text()).replace(/\r\n?/g, '\n');
      if (!draftFits(input, value)) throw Error(taskContentLimitMessage);
      if (editorValue(input).trim() && !await window.aiwConfirm('用文件内容替换这一栏？', {title:'导入 Markdown'})) return;
      input.value = value;
      const rich = richEditors.get(input.name);
      if (rich) {
        rich.cherry.setMarkdown(value);
        rich.focus();
      } else input.focus();
      requestId = null;
    });
    for (const button of editor.querySelectorAll('[data-format]')) {
      button.onclick = () => {
        const format = button.dataset.format;
        if (format === 'import') { file.click(); return; }
        if (format === 'archyne') { openTaskDiagram(input); return; }
        if (format === 'export') {
          const url = URL.createObjectURL(new Blob([editorValue(input)], {type:'text/markdown;charset=utf-8'}));
          const link = document.createElement('a');
          link.href = url;
          link.download = 'task-' + editor.dataset.editor + '.md';
          link.click();
          setTimeout(() => URL.revokeObjectURL(url), 1000);
          return;
        }
        const [prefix, suffix, sample] = formats[format];
        const rich = richEditors.get(input.name);
        const current = editorValue(input);
        const start = rich ? current.length : input.selectionStart;
        const end = rich ? current.length : input.selectionEnd;
        const value = prefix + (current.slice(start,end) || sample) + suffix;
        if (!draftFits(input, current.slice(0,start) + value + current.slice(end))) {
          createStatus.textContent = taskContentLimitMessage;
          return;
        }
        if (rich) {
          rich.cherry.setMarkdown(current + value);
          rich.focus();
        } else {
          input.setRangeText(value, start, end, 'end');
          input.focus();
        }
        requestId = null;
      };
    }
  }
  const checks = $('task-checks');
  function reservedCheckContinuations() {
    return create.elements.approvalProfile.value === 'never' ? 0 : checks.children.length;
  }
  function updateContinuationHint() {
    if (!checks) return;
    const extra = Number(create.elements.extraContinuations.value || 0);
    const reserved = reservedCheckContinuations();
    $('task-budget-continuations').textContent = `预算覆盖起始任务及 ${reserved + extra} 次接续，其中 ${reserved} 次预留给命令审批。`;
    $('task-command-approval-help').textContent = {
      always:'每次运行固定命令前都需要批准。',
      risk:'已知的工具版本查询可直接运行。测试、构建和其他命令仍需批准。',
      never:'创建任务即授权运行下列固定命令。Windows 命令使用 Worker 账号的主机权限。',
    }[create.elements.approvalProfile.value];
  }
  function syncWorkspace() {
    if (!create.elements.workspace) return;
    const enabled = create.elements.workspace.value === 'write';
    if (create.elements.workingDirectory) {
      $('task-directory-field').hidden = !enabled;
      create.elements.workingDirectory.disabled = !enabled;
    }
    $('task-workspace-options').hidden = !enabled;
    const withBudget = enabled && ($('task-budget-config').dataset.required === 'true' || create.elements.configureBudget?.checked);
    const fields = $('task-budget-fields');
    fields.hidden = !withBudget;
    for (const input of fields.querySelectorAll('input')) input.disabled = !withBudget;
    for (const input of checks.querySelectorAll('input,textarea')) input.disabled = !enabled;
    updateContinuationHint();
  }
  if (checks) {
    for (const choice of create.elements.workspace) {
      choice.onchange = () => {
        if (create.elements.workspace.value === 'write') $('task-advanced').open = true;
        syncWorkspace();
      };
    }
    create.elements.extraContinuations.oninput = updateContinuationHint;
    for (const choice of create.elements.approvalProfile) choice.onchange = updateContinuationHint;
    if (create.elements.configureBudget) create.elements.configureBudget.onchange = syncWorkspace;
    $('task-add-check').onclick = () => {
      if (checks.children.length >= 16) {
        createStatus.textContent = '最多添加 16 项命令检查。';
        return;
      }
      const row = node('fieldset','');
      row.className = 'task-options task-command';
      row.innerHTML = `<legend>命令检查</legend><div class="task-number-grid">
        <label class="field">程序<input data-command="program" maxlength="4096" placeholder="例如 python" required></label>
        <label class="field">超时（秒）<input data-command="timeout" type="number" min="1" max="3600" step="1" value="60" required></label>
        <label class="field">参数（每行一个）<textarea data-command="args" rows="3" placeholder="-m&#10;unittest"></textarea></label>
        <label class="field">工作目录（相对路径）<input data-command="cwd" value="." required></label>
        </div><button type="button" class="btn ghost">移除命令</button>`;
      row.querySelector('button').onclick = () => {
        row.remove();
        requestId = null;
        updateContinuationHint();
        $('task-add-check').focus();
      };
      checks.append(row);
      updateContinuationHint();
      row.querySelector('input').focus();
      requestId = null;
    };
    syncWorkspace();
  }
  function readBudget(data) {
    if (data.get('workspace') !== 'write' || $('task-budget-fields').hidden) return null;
    const money = name => {
      const value = data.get(name);
      return value?.trim() ? Math.round(Number(value) * 1_000_000) : null;
    };
    const unit = data.get('priceUnit').trim(), revision = data.get('priceRevision').trim();
    const inputPerMillion = money('inputRate'), cachedPerMillion = money('cacheRate'), outputPerMillion = money('outputRate');
    if (!unit || !revision || [inputPerMillion,cachedPerMillion,outputPerMillion].includes(null)) {
      $('task-advanced').open = true;
      $('task-price-fields').open = true;
      throw Error('请填写计价单位、费率来源和三项模型单价。');
    }
    const costMicros = money('totalCost'), attemptCostMicros = money('attemptCost');
    const timeMs = Number(data.get('totalMinutes')) * 60000, attemptTimeMs = Number(data.get('attemptMinutes')) * 60000;
    if (!attemptCostMicros || !costMicros || !attemptTimeMs || !timeMs || costMicros < attemptCostMicros || timeMs < attemptTimeMs) {
      $('task-advanced').open = true;
      throw Error('请填写正数预算，并确保总时间、总费用各自不低于单次上限。');
    }
    return {timeMs, tasks:1 + reservedCheckContinuations() + Number(data.get('extraContinuations') || 0),
      costMicros, attemptTimeMs, attemptCostMicros,
      price:{unit, revision, inputPerMillion, cachedPerMillion, outputPerMillion}};
  }
  create.onsubmit = event => {
    event.preventDefault();
    perform(async () => {
      requestId ??= crypto.randomUUID();
      const data = new FormData(create);
      const writable = data.get('workspace') === 'write';
      const requiredChecks = writable ? [...checks.children].map((row, index) => {
        const value = field => row.querySelector(`[data-command="${field}"]`).value;
        const program = value('program').trim();
        if (!program) throw Error('请填写命令程序。');
        const args = value('args').split(/\r?\n/).filter(line => line.trim());
        return {id:'check-' + (index+1), argv:[program, ...args], cwd:value('cwd').trim(),
          permissionProfile:'workspace', timeoutMs:Number(value('timeout')) * 1000,
          outputBytes:65536, memoryBytes:268435456, processLimit:8};
      }) : [];
      const budget = readBudget(data);
      const sharedTools = data.getAll('sharedTools').map(value => {
        const [id, revision] = value.split('@');
        return {id, revision:Number(revision)};
      });
      const instruction = editorValue(create.elements.instruction).trim();
      const acceptance = editorValue(create.elements.acceptance).trim();
      if (!instruction) {
        focusInstruction();
        throw Error('请填写任务说明。');
      }
      if (!taskContentFits(instruction, acceptance)) throw Error(taskContentLimitMessage);
      const task = await api(endpoint, {requestId, goalId, issueId, instruction, acceptance,
        dependsOn:[...dependencies.keys()].map(value => ({value})), memberId:data.get('memberId') || null,
        workspace:writable, workingDirectory:data.get('workingDirectory')?.trim() || null,
        requiredChecks, budget, sharedTools, commandApprovalMode:writable ? data.get('approvalProfile').toUpperCase() : null});
      desktop.close(create);
      await show(task.id.value, true);
      await refresh();
    });
  };
  $('task-retry-edit').onclick = async () => {
    const target = {id:selected.id.value, version:selected.version};
    retryTarget = target;
    retryForm.reset();
    retryStatus.textContent = '';
    retryInput.value = editableInstruction;
    retryEditor.showModal();
    if (retryCherry) {
      retryCherry.setMarkdown(retryInput.value);
      $('task-retry-modes').querySelector('[data-mode=editOnly]').click();
      $('task-retry-rich').querySelector('[contenteditable=true]')?.focus();
      return;
    }
    const rich = $('task-retry-rich');
    try {
      await loadMarkdown();
      if (!retryEditor.open || retryTarget !== target || retryCherry) return;
      rich.hidden = false;
      retryCherry = mountEditor(rich, retryInput.value, '360px', () => {});
      const content = rich.querySelector('[contenteditable=true]');
      content?.setAttribute('aria-label', '任务说明及验收条件');
      addEditorModes(rich, retryCherry, $('task-retry-modes'));
      window.aiwTaskDiagram.observePreview(rich, code => {
        const markdown = retryCherry.getMarkdown();
        const draft = retryTarget;
        window.aiwTaskDiagram.open(markdown, updated => {
          if (!retryEditor.open || retryTarget !== draft || retryCherry.getMarkdown() !== markdown)
            throw Error('任务草稿已变更，请重新打开图块。');
          if (!taskContentFits(updated)) throw Error(taskContentLimitMessage);
          retryCherry.setMarkdown(updated);
        }, code);
      });
      retryInput.hidden = true;
      content?.focus();
    } catch {
      rich.hidden = true;
      retryStatus.textContent = '无法加载 Markdown 编辑器，可继续使用文字输入。';
    }
  };
  $('task-retry-close').onclick = () => retryEditor.close();
  retryForm.onsubmit = event => {
    event.preventDefault();
    perform(async () => {
      const instruction = (retryCherry?.getMarkdown() ?? retryInput.value).trim();
      if (!instruction) throw Error('任务内容不能为空。');
      if (!taskContentFits(instruction)) throw Error(taskContentLimitMessage);
      const target = retryTarget;
      await api(path(target.id) + '/retry', {version:target.version, reason:retryForm.elements.reason.value, instruction});
      if (retryTarget === target) {
        retryEditor.close();
        if (selected?.id.value === target.id) desktop.close(taskWindow);
      }
      try {
        await refresh();
      } catch {
        status.textContent = '任务已提交重试，列表刷新失败。请点击刷新查看状态。';
      }
    }, retryStatus);
  };
  control.onsubmit = event => {
    event.preventDefault();
    perform(async () => {
      if (!selected) return;
      const body = {version:selected.version, reason:control.elements.reason.value};
      await api(path(selected.id.value) + '/' + control.dataset.action, body);
      control.reset();
      await refresh();
    });
  };
  if(goalId||execution)$('task-list-title').textContent=goalId?'此目标的任务':'此执行的任务记录';
  if (execution) $('task-open-compose').hidden = true;
  const openComposerOnLoad = !execution && (location.hash === '#task-create' || params.has('member') || (issueId && !params.has('task')));
  if (openComposerOnLoad && !issueId) openComposer();
  window.addEventListener('hashchange', () => {
    if (location.hash === '#task-create') openComposer();
  });
  view.onchange = event => {
    try { localStorage.setItem('aiw.task-list-view', event.target.value); } catch {}
    render();
  };
  window.addEventListener('aiw:locale-changed', () => {
    for (const time of $('task-list').querySelectorAll('time[datetime]'))
      time.textContent = new Date(time.dateTime).toLocaleString(window.aiwI18n.locale);
  });
  function resetTaskPage() {
    taskPage = 0;
    render();
  }
  search.addEventListener('input',resetTaskPage);
  state.addEventListener('change',resetTaskPage);
  $('task-prev').onclick = () => { taskPage--; render(); };
  $('task-next').onclick = () => { taskPage++; render(); };
  $('task-refresh').onclick = () => perform(refresh);
  const progressTimer = setInterval(async () => {
    if (document.hidden || pending || polling || retryEditor.open || !tasks.some(activeTask)) return;
    polling = true;
    try { await refresh(true); }
    catch { /* Keep the last confirmed snapshot until the next refresh. */ }
    finally { polling = false; }
  }, 8000);
  window.addEventListener('pagehide', () => clearInterval(progressTimer));
  window.addEventListener('pageshow', event => { if (event.persisted) location.reload(); });
  const taskId=params.get('task');
  perform(async () => {
    if (issueId && !execution) {
      const {issue, posts} = await api('/api/issues/' + encodeURIComponent(issueId));
      const link = $('task-linked-issue');
      link.href = '/ui/issues?' + new URLSearchParams({issue:issue.id});
      link.textContent = '返回 Issue · ' + issue.title;
      link.hidden = false;
      const background = posts.find(post => post.id === issue.id)?.body || '';
      issueInstruction = [issue.title, issue.nextStep, background].filter(Boolean).join('\n\n');
      if (openComposerOnLoad) openComposer();
    }
    await refresh();
    if (taskId) await show(taskId, true);
  });
})();
