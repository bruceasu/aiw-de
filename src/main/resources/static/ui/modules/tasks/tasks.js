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
  const execution=params.get('execution');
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
  let correctionTarget = null;
  let awaitingAcceptance = false;
  let retryTarget;
  let retryCherry;
  const detailPreviews = [];
  let pending = false;
  let requestId = null, originalDraft = '';
  let tasks=[];
  let taskProgress = {};
  let reworkTaskIds = new Set();
  let refreshGeneration = 0;
  let polling = false;
  const pageSize = $('task-page-size'), jump = $('task-page-number');
  let taskPage = 1, totalPages = 1, total = 0;
  let searchTimer, browsing = 0;
  let dependencyTasks = [], dependencyPage = 1, dependencyGeneration = 0, dependencyTimer;
  const dependencySearch = $('task-dependency-search');
  const dependencies = new Map();
  const page = $('task-page'), picker = $('task-dependency-picker'), view = $('task-view');
  const statusLabels = Object.fromEntries([...state.options].map(option => [option.value, option.textContent]));
  statusLabels.YIELDING = '等待停止';
  statusLabels.INTERRUPTED = '中断，待核对';
  const statusNames = value => statusLabels[value] || value;
  const displayedState = (task, progress = taskProgress[task.id.value], rework = reworkTaskIds) =>
    task.state === 'COMPLETED' && rework.has(task.id.value) ? 'REWORK' : progress?.interrupted ? 'INTERRUPTED'
    : ['PAUSING','PAUSED'].includes(progress?.phase) ? progress.phase : task.state;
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
    if (execution && create.elements.confirmCopy.disabled) return;
    if (!desktop.has(create)) {
      originalDraft = composerSnapshot();
      create.hidden = false;
    }
    desktop.open(create, {
      title: correctionTarget ? '新建修正任务' : '新建任务', icon: 'tasks', maxWidth: 1080,
      canClose: () => !pending, canMinimize: () => !pending,
      beforeClose: canDiscardComposer, onClose: closeComposer
    });
    if ($('task-advanced').open) loadDependencies(1);
    focusInstruction();
    activateEditor();
  }

  function closeComposer() {
    create.hidden = true;
    expandEditor(null);
    create.reset();
    $('task-copy-confirm').hidden = true;
    create.elements.confirmCopy.disabled = true;
    correctionTarget = null;
    $('task-correction').hidden = true;
    create.elements.correctionReason.disabled = true;
    for (const {cherry} of richEditors.values()) cherry.setMarkdown('');
    for (const edit of create.querySelectorAll('[data-mode=editOnly]')) edit.click();
    checks?.replaceChildren();
    clearTimeout(dependencyTimer);
    dependencyGeneration++;
    dependencyTasks = [];
    $('task-dependency-pages').hidden = true;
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
  const controllable=task=>task && task.subjectType==='user-task';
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
      if (response.status === 404 && path.endsWith('/resolve-rework') && (!failure?.error || failure.error === 'Not Found'))
        throw Error('找不到结束返工接口。请确认服务已更新，刷新后再核对任务。');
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
    const phases = {INTERRUPTED:'租约已过期，等待原员工重连或核对中断', MODEL:'等待模型回复', TOOL:'正在执行工具操作',
      PAUSING:'已请求暂停，正在等待员工完成当前操作并确认。',
      PAUSED:progress.attemptId ? '已暂停。继续时沿用本次执行，暂停期间仍占用员工名额，原期限继续计时。' : '已暂停领取。继续后仍需满足前置条件。',
      DELIVERING:'正在提交交付', STOPPING:'等待员工确认停止', CLAIMED:'已领取，等待开始', RUNNING:'执行中', YIELDING:'正在保存进度'};
    section.append(node('p', phases[progress.phase] || statusNames(task.state)));
    if (!progress.attemptId) return;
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
    const {task, attempts, dependsOn, role, successorTaskId} = detail;
    const changedTask = selected?.id.value !== id;
    if (changedTask || selected.version !== task.version) $('task-rework-reason').value = '';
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
    if (task.state === 'COMPLETED' && !detail.correctionTaskId && !detail.reworkResolution
        && ['CHANGES_REQUIRED','INSUFFICIENT_EVIDENCE'].includes(detail.managerAcceptance?.verdict)) reworkTaskIds.add(id);
    else reworkTaskIds.delete(id);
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
    if (successorTaskId) {
      const link = node('a','打开接续任务');
      link.href = '/ui/tasks?task='+encodeURIComponent(successorTaskId);
      result.append(link);
    }
    if (controllable(task) && task.state === 'CANCELLED' && detail.editableInstruction != null) {
      const copy = node('button','复制为新任务');
      copy.type = 'button';
      copy.className = 'btn primary';
      copy.onclick = () => {
        if (desktop.has(create)) {
          detailStatus.textContent = '请先保存或关闭已打开的任务草稿。';
          return;
        }
        const heading = '\n\nAcceptance criteria:\n';
        const content = detail.editableInstruction;
        const pos = content.lastIndexOf(heading);
        const instruction = pos < 0 ? content : content.slice(0, pos);
        const acceptance = pos < 0 ? '' : content.slice(pos + heading.length);
        for (const [key, value] of Object.entries({instruction, acceptance})) {
          create.elements[key].value = value;
          richEditors.get(key)?.cherry.setMarkdown(value);
        }
        $('task-role').value = '';
        $('task-role').dispatchEvent(new Event('change'));
        create.elements.reviewerId.value = '';
        dependencies.clear();
        renderDependencies();
        $('task-copy-confirm').hidden = false;
        create.elements.confirmCopy.disabled = false;
        create.elements.confirmCopy.checked = false;
        $('task-advanced').open = true;
        requestId = null;
        openComposer();
      };
      result.append(copy);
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
    awaitingAcceptance = false;
    if (controllable(task) && !detail.reviewTask && task.state === 'COMPLETED' && latest?.state === 'COMPLETED') {
      const acceptance = node('section','');
      acceptance.append(node('h3',detail.reviewTaskId ? '交付验收' : '经理验收'));
      if (detail.reviewTaskId) {
        const link = node('a', '打开验收任务');
        link.href = '/ui/tasks?task=' + encodeURIComponent(detail.reviewTaskId);
        acceptance.append(link);
      }
      const decision = detail.managerAcceptance;
      const verdicts = {ACCEPTED:'已验收', CHANGES_REQUIRED:'需要修正', INSUFFICIENT_EVIDENCE:'证据不足'};
      if (decision) {
        acceptance.append(node('p', verdicts[decision.verdict]), node('p', decision.reason));
        if (detail.reworkResolution) {
          const resolution = detail.reworkResolution;
          const confirmed = resolution.outcome === 'CONFIRMED';
          const heading = node('h4', confirmed ? '已人工确认完成' : '已取消返工');
          heading.dataset.i18nKey = confirmed ? 'tasks.resolve.confirmed' : 'tasks.resolve.cancelled';
          const date = new Date(resolution.createdAt).toLocaleString(window.aiwI18n?.locale || 'en');
          const record = node('p', [resolution.actor, date, resolution.reason].filter(Boolean).join(' · '));
          record.dataset.i18nSkip = '';
          acceptance.append(heading, record);
        } else if (detail.correctionTaskId) {
          const correction = node('a','打开修正任务');
          correction.href = '/ui/tasks?task=' + encodeURIComponent(detail.correctionTaskId);
          acceptance.append(correction);
        } else if (['CHANGES_REQUIRED','INSUFFICIENT_EVIDENCE'].includes(decision.verdict)) {
          editableInstruction += '\n\nReview feedback for this attempt (keep the original scope):\n' + decision.reason;
          if (detail.correctionRequired) {
            acceptance.append(node('p','工作区输入已锁定或已有下游任务，如需继续修正，请新建关联修正任务。'));
          } else {
            const edit = node('button','补充资料并返工');
            edit.type = 'button';
            edit.className = 'btn primary';
            edit.onclick = () => $('task-retry-edit').click();
            acceptance.append(edit);
          }
          if (!execution) {
            const fix = node('button','新建修正任务');
            fix.type = 'button';
            fix.className = 'btn ghost';
            fix.onclick = () => {
              if (desktop.has(create)) {
                detailStatus.textContent = '请先保存或关闭已打开的任务草稿。';
                return;
              }
              correctionTarget = {id, version:task.version};
              $('task-correction').hidden = false;
              create.elements.correctionReason.disabled = false;
              create.elements.correctionReason.value = verdicts[decision.verdict];
              create.elements.instruction.value = editableInstruction;
              richEditors.get('instruction')?.cherry.setMarkdown(editableInstruction);
              dependencies.set(id, summary(task));
              renderDependencies();
              $('task-advanced').open = true;
              openComposer();
            };
            acceptance.append(fix);
          } else {
            const open = node('a','前往任务页新建修正任务');
            open.href = '/ui/tasks?task=' + encodeURIComponent(id);
            acceptance.append(open);
          }
        }
      } else {
        awaitingAcceptance = detail.acceptancePending || !!detail.reviewTaskId;
        acceptance.append(node('p', detail.reviewTaskId ? '待验收员工提交结论。如验收任务失败，可交给经理验收。'
          : detail.acceptancePending ? '正在安排验收，请稍候。' : '暂无验收结论，请检查经理配置后手动验收。'));
        const review = node('button','交给经理验收');
        review.type = 'button';
        review.disabled = detail.acceptancePending;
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
          await refresh();
        });
        acceptance.append(review);
      }
      result.append(acceptance);
    }
    if (detail.progress?.interrupted && controllable(task)) {
      const recover = node('a', window.aiwI18n?.t('execution.recovery.open') || '核对中断');
      recover.className = 'btn ghost';
      recover.href = '/ui/authority?' + new URLSearchParams({stopTask:task.id.value}) + '#execution-recovery';
      result.append(recover);
    }
    const retry = controllable(task) && task.state === 'FAILED' && latest?.state === 'FAILED';
    const rework = controllable(task) && task.state === 'COMPLETED' && latest?.state === 'COMPLETED'
      && !detail.reviewTask && !detail.reworkResolution && !detail.correctionTaskId
      && ['CHANGES_REQUIRED','INSUFFICIENT_EVIDENCE'].includes(detail.managerAcceptance?.verdict);
    $('task-rework-close').hidden = !rework;
    const cancel = controllable(task) && !detail.progress?.interrupted
      && ['READY','BLOCKED','CLAIMED','RUNNING','WAITING_INPUT'].includes(task.state) && !latest?.stopRequested;
    control.hidden = !retry && !cancel;
    control.dataset.action = retry ? 'retry' : 'cancel';
    const pause = $('task-pause');
    pause.hidden = pause.disabled = !cancel || !(['READY','BLOCKED'].includes(task.state) || detail.progress?.canPause);
    const resuming = ['PAUSED','PAUSING'].includes(detail.progress?.phase);
    pause.dataset.action = resuming ? 'resume' : 'pause';
    pause.textContent = detail.progress?.phase === 'PAUSING' ? '撤回暂停请求' : resuming ? '继续执行' : '暂停执行';
    $('task-control-submit').textContent = retry ? '重试' : '取消任务';
    $('task-retry-edit').hidden = !(rework && !detail.correctionRequired)
      && !(retry && !detail.reviewTask && task.skillRef !== 'workspace-work');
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
  function pageLabel(page, pages, count) {
    const values = {page, pages, count:count.toLocaleString(window.aiwI18n?.locale || 'zh-CN')};
    return window.aiwI18n?.format('tasks.page.summary', values) || `第 ${page} / ${pages} 页，共 ${values.count} 条`;
  }
  function renderPagination() {
    $('task-pagination').hidden = false;
    $('task-first').disabled = $('task-prev').disabled = taskPage <= 1;
    $('task-last').disabled = $('task-next').disabled = taskPage >= totalPages;
    $('task-page-label').textContent = pageLabel(taskPage, totalPages, total);
    jump.max = totalPages;
    if (document.activeElement !== jump) jump.value = taskPage;
  }
  function render() {
    const list = $('task-list');
    renderPagination();
    const layout = create.hidden ? view.querySelector(':checked').value : 'list';
    list.dataset.view = layout;
    list.replaceChildren();
    if (!tasks.length) {
      list.append(node('p', state.value || search.value.trim() ? '没有符合筛选条件的任务。' : '尚无任务。'));
      return;
    }
    if (layout !== 'board') {
      for (const task of tasks) list.append(taskRow(task));
      return;
    }
    const groups = [
      ['待开始', ['READY','BLOCKED']],
      ['进行中或待处理', ['CLAIMED','RUNNING','YIELDING','WAITING_INPUT','INTERRUPTED','PAUSING','PAUSED','REWORK']],
      ['已结束', ['COMPLETED','CONTINUED','FAILED','CANCELLED']]
    ];
    for (const [title, states] of groups) {
      const column = node('section', '');
      const rows = tasks.filter(task => states.includes(displayedState(task)));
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
    for (const task of dependencyTasks) {
      if (task.subjectType !== 'user-task' || dependencies.has(task.id.value)) continue;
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
  async function fetchPage(page, size, q, filterState, scope) {
    const filter = new URLSearchParams({view:'console', page, pageSize:size});
    if (q.trim()) filter.set('q', q.trim());
    if (filterState) filter.set('state', filterState);
    if (scope) filter.set('execution', scope);
    const snapshot = await api(endpoint + '?' + filter);
    if (!Number.isInteger(snapshot.totalPages)) throw Error('服务尚未支持任务分页，请更新服务后刷新。');
    return snapshot;
  }
  async function loadDependencies(page) {
    const generation = ++dependencyGeneration;
    try {
      const result = await fetchPage(page, 20, dependencySearch.value, '', null);
      if (generation !== dependencyGeneration) return;
      dependencyPage = result.page;
      dependencyTasks = result.tasks;
      $('task-dependency-pages').hidden = false;
      $('task-dependency-prev').disabled = result.page === 1;
      $('task-dependency-next').disabled = result.page === result.totalPages;
      $('task-dependency-label').textContent = pageLabel(result.page, result.totalPages, result.total);
      renderDependencies();
    } catch (error) {
      if (generation === dependencyGeneration) createStatus.textContent = error.message;
    }
  }
  $('task-advanced').addEventListener('toggle', () => {
    if ($('task-advanced').open && !create.hidden) loadDependencies(1);
  });
  dependencySearch.oninput = () => {
    clearTimeout(dependencyTimer);
    dependencyGeneration++;
    dependencyTimer = setTimeout(() => loadDependencies(1), 250);
  };
  dependencySearch.onkeydown = event => {
    if (event.key !== 'Enter') return;
    event.preventDefault();
    clearTimeout(dependencyTimer);
    loadDependencies(1);
  };
  $('task-dependency-prev').onclick = () => loadDependencies(dependencyPage - 1);
  $('task-dependency-next').onclick = () => loadDependencies(dependencyPage + 1);

  async function refresh(background = false, requested = taskPage, listOnly = false) {
    const generation = ++refreshGeneration;
    const snapshot = await fetchPage(requested, pageSize.value, search.value, state.value, execution);
    if (generation !== refreshGeneration || background && pending) return;
    const rework = new Set(snapshot.reworkTaskIds);
    const changed = !background || taskPage !== snapshot.page || total !== snapshot.total
      || snapshot.tasks.length !== tasks.length || snapshot.tasks.some((task, index) => {
      const old = tasks[index];
      return old.id.value !== task.id.value || displayedState(old) !== displayedState(task, snapshot.progress[task.id.value] ?? {}, rework)
        || old.instruction !== task.instruction || old.updatedAt !== task.updatedAt;
    });
    taskPage = snapshot.page;
    totalPages = snapshot.totalPages;
    total = snapshot.total;
    const previousState = selected && displayedState(selected);
    const current = selected && snapshot.tasks.find(task => task.id.value === selected.id.value);
    if (selected && !current) {
      const id = selected.id.value;
      if (reworkTaskIds.has(id)) rework.add(id);
      if (taskProgress[id]) snapshot.progress[id] = taskProgress[id];
    }
    taskProgress = snapshot.progress;
    reworkTaskIds = rework;
    tasks = snapshot.tasks;
    if (changed) render();
    if (listOnly) return;
    if (selected && detailVisible()) {
      const currentProgress = taskProgress[selected.id.value];
      const newAttempt = currentProgress?.attemptId && currentProgress.attemptId !== detailAttempts[0]?.id;
      if (!background || awaitingAcceptance || !current && (activeTask(selected) || previousState === 'REWORK')
          || current && (displayedState(current) !== previousState || current.state !== selected.state
              || current.instructionRevision !== selected.instructionRevision || newAttempt))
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
    if ((correctionTarget || !create.elements.confirmCopy.disabled) && desktop.visible(create)) return createStatus;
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
  function updateApprovalHelp() {
    $('task-command-approval-help').textContent = {
      always:'每次运行固定命令前都需要批准。',
      risk:'已知的工具版本查询可直接运行。测试、构建和其他命令仍需批准。',
      never:'创建任务即授权运行下列固定命令。Windows 命令使用 Worker 账号的主机权限。',
    }[create.elements.approvalProfile.value];
  }
  function syncWorkspace() {
    if (!create.elements.workspace || !checks) return;
    const enabled = create.elements.workspace.value === 'write';
    if (create.elements.workingDirectory) {
      $('task-directory-field').hidden = !enabled;
      create.elements.workingDirectory.disabled = !enabled;
    }
    $('task-workspace-options').hidden = !enabled;
    for (const input of $('task-price-fields').querySelectorAll('input')) input.disabled = !enabled;
    for (const input of checks.querySelectorAll('input,textarea')) input.disabled = !enabled;
    updateApprovalHelp();
  }
  if (checks) {
    for (const choice of create.elements.workspace) {
      choice.onchange = () => {
        if (create.elements.workspace.value === 'write') $('task-advanced').open = true;
        syncWorkspace();
      };
    }
    for (const choice of create.elements.approvalProfile) choice.onchange = updateApprovalHelp;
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
        updateApprovalHelp();
        $('task-add-check').focus();
      };
      checks.append(row);
      updateApprovalHelp();
      row.querySelector('input').focus();
      requestId = null;
    };
    syncWorkspace();
  }
  function readPrice(data) {
    if (data.get('workspace') !== 'write') return null;
    const rates = ['inputRate','cacheRate','outputRate'].map(name => data.get(name)?.trim() || '');
    if (rates.every(value => !value)) return null;
    const unit = data.get('priceUnit')?.trim();
    if (!unit || rates.some(value => !value)) {
      $('task-advanced').open = true;
      $('task-price-fields').open = true;
      throw Error(window.aiwI18n?.t('execution.price.required-fields') || '请填写计价单位和三项单价。');
    }
    const [inputPerMillion,cachedPerMillion,outputPerMillion] = rates.map(value => Math.round(Number(value) * 1_000_000));
    return {unit, inputPerMillion, cachedPerMillion, outputPerMillion};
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
      const price = readPrice(data);
      const instruction = editorValue(create.elements.instruction).trim();
      const acceptance = editorValue(create.elements.acceptance).trim();
      if (!instruction) {
        focusInstruction();
        throw Error('请填写任务说明。');
      }
      if (!taskContentFits(instruction, acceptance)) throw Error(taskContentLimitMessage);
      const draft = {requestId, instruction, acceptance, reviewerId:data.get('reviewerId') || null,
        dependsOn:[...dependencies.keys()].map(value => ({value})), memberId:data.get('memberId') || null,
        workspace:writable, workingDirectory:data.get('workingDirectory')?.trim() || null,
        requiredChecks, price, commandApprovalMode:writable ? data.get('approvalProfile').toUpperCase() : null};
      const task = correctionTarget
        ? await api(path(correctionTarget.id) + '/corrections', {version:correctionTarget.version, reason:data.get('correctionReason'), task:draft})
        : await api(endpoint, draft);
      desktop.close(create);
      if (execution) {
        location.assign('/ui/tasks?' + new URLSearchParams({task:task.id.value}));
        return;
      }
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
  function resolveRework(outcome) {
    const task = selected;
    if (!task || $('task-rework-close').hidden) return;
    const reason = $('task-rework-reason').value.trim();
    const message = outcome === 'CONFIRMED'
      ? window.aiwI18n?.t('tasks.resolve.confirmPrompt') || '确认问题已解决并人工通过验收？提交后将结束本次返工。'
      : window.aiwI18n?.t('tasks.resolve.cancelPrompt') || '确认不再跟进本次返工？原任务保持执行完成，验收不会标记为通过。';
    perform(async () => {
      if (!await window.aiwConfirm(message, {title:summary(task)}) || selected !== task) return;
      await api(path(task.id.value) + '/resolve-rework', {version:task.version, outcome, reason});
      await refresh();
    }, detailStatus);
  }
  $('task-rework-confirm').onclick = () => resolveRework('CONFIRMED');
  $('task-rework-cancel').onclick = () => resolveRework('CANCELLED');
  control.onsubmit = event => {
    event.preventDefault();
    perform(async () => {
      if (!selected) return;
      const target = selected;
      const id = target.id.value;
      const body = {version:target.version, reason:control.elements.reason.value};
      const action = event.submitter === $('task-pause') ? event.submitter.dataset.action : control.dataset.action;
      if (activeTask(target)) {
        // A heartbeat changes the version even when the same attempt is still running.
        const current = await api(path(id));
        if (current.task.state !== target.state || current.progress?.attemptId !== detailAttempts[0]?.id
            || displayedState(current.task, current.progress ?? {}) !== displayedState(target)
            || current.progress?.interrupted || current.attempts[0]?.stopRequested) {
          await refresh();
          throw Error('执行状态已变化，请核对后再操作。');
        }
        body.version = current.task.version;
      }
      await api(path(id) + '/' + action, body);
      control.reset();
      await refresh();
    });
  };
  if(execution)$('task-list-title').textContent='此执行的任务记录';
  if (execution) $('task-open-compose').hidden = true;
  if (!execution && (location.hash === '#task-create' || params.has('member'))) openComposer();
  window.addEventListener('hashchange', () => {
    if (location.hash === '#task-create') openComposer();
  });
  view.onchange = event => {
    try { localStorage.setItem('aiw.task-list-view', event.target.value); } catch {}
    render();
  };
  window.addEventListener('aiw:locale-changed', () => {
    renderPagination();
    for (const time of $('task-list').querySelectorAll('time[datetime]'))
      time.textContent = new Date(time.dateTime).toLocaleString(window.aiwI18n.locale);
  });
  async function browse(requested, scroll = false) {
    clearTimeout(searchTimer);
    searchTimer = null;
    browsing++;
    status.textContent = '';
    const request = refresh(false, requested, true);
    const generation = refreshGeneration;
    try {
      await request;
      if (generation === refreshGeneration && scroll) {
        jump.value = taskPage;
        $('task-list').scrollIntoView({block:'start'});
      }
    } catch (error) {
      if (generation === refreshGeneration) status.textContent = error.message;
    } finally {
      browsing--;
    }
  }
  search.oninput = () => {
    clearTimeout(searchTimer);
    refreshGeneration++;
    searchTimer = setTimeout(() => browse(1), 250);
  };
  state.onchange = pageSize.onchange = () => browse(1);
  $('task-first').onclick = () => browse(1, true);
  $('task-prev').onclick = () => browse(taskPage - 1, true);
  $('task-next').onclick = () => browse(taskPage + 1, true);
  $('task-last').onclick = () => browse(totalPages, true);
  $('task-jump').onsubmit = event => {
    event.preventDefault();
    browse(jump.valueAsNumber, true);
  };
  $('task-refresh').onclick = () => perform(refresh);
  const progressTimer = setInterval(async () => {
    if (document.hidden || pending || polling || browsing || searchTimer || retryEditor.open) return;
    polling = true;
    try { await refresh(true); }
    catch { /* Keep the last confirmed snapshot until the next refresh. */ }
    finally { polling = false; }
  }, 8000);
  window.addEventListener('pagehide', () => clearInterval(progressTimer));
  window.addEventListener('pageshow', event => { if (event.persisted) location.reload(); });
  const taskId=params.get('task');
  perform(async () => {
    await refresh();
    if (taskId) await show(taskId, true);
  });
})();
