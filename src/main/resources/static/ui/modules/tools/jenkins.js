(() => {
  'use strict';
  const $ = selector => document.querySelector(selector);
  const $$ = selector => [...document.querySelectorAll(selector)];
  const zh = {
    'Back to tasks':'返回任务', Refresh:'刷新', 'Register Job':'登记已有 Job',
    'Create Pipeline Job':'建立 Pipeline Job', 'Release to test environment':'发布到测试环境',
    'Jenkins operations':'Jenkins 操作记录', Operation:'操作', Status:'状态', Updated:'更新时间',
    'Job name':'Job 名称', 'Registered Job':'已登记 Job', 'Full Git commit SHA':'完整 Git 提交 SHA',
    Close:'关闭', Continue:'继续', 'Confirm and record':'确认并记录',
    'Observed deployed Git commit SHA':'环境实际运行版本的 Git SHA',
    'Evidence reference and observation':'证据引用与核实结果', 'Queue ID':'队列编号',
    'Build number':'Build 编号', 'Build result':'构建结果', Task:'任务', Version:'确认版本',
    Evidence:'核实证据', Target:'目标 Job', 'No operations recorded.':'尚无操作记录。',
    'Jenkins test connection is not configured':'尚未配置 Jenkins 测试环境连接。',
    'Refresh operation':'更新状态', 'Find the original queue':'核对原队列',
    'Confirm no effect':'确认原请求未生效', 'Verify deployment':'核对测试环境发布',
    'Record the observed version and successful health check.':'请记录测试环境观察到的版本，以及健康检查通过的证据。',
    'Confirm in Jenkins that this operation did not take effect.':'请先在 Jenkins 核实这次操作没有生效。',
    'The result is unknown. Check Jenkins before starting another operation.':'结果待核对，请先检查 Jenkins 再发起下一次操作。',
    'A completed task is required':'请选择已完成的任务。',
    'The task must be completed before release':'任务完成后才可以发布。',
    'This Jenkins Job already has an unsettled operation':'这个 Job 还有未结算的操作。',
    'Job, task or operation not found':'找不到指定 Job、任务或操作。',
    'Jenkins operation not authorized':'当前角色无权执行该 Jenkins 操作。',
    'Could not verify the Jenkins Job':'无法核对 Jenkins Job。',
    'Could not refresh the Jenkins operation':'无法更新 Jenkins 操作，请检查连接。',
    'Could not verify whether the Jenkins Job exists':'无法核对 Jenkins Job 是否存在。',
    'Jenkins Job needs RELEASE_REF and AIW_OPERATION_ID parameters':'Jenkins Job 需要定义 RELEASE_REF 和 AIW_OPERATION_ID 参数。',
    'Build does not match the original Job, queue and version':'这次构建与原 Job、队列或版本不匹配。',
    'Wait for the queue item to identify a build and its version':'请等待队列项产生可核对版本的 Build。',
    'Verify the successful build and its exact deployed revision':'请核对构建成功，并填写相同的已部署版本。',
    'Confirm this Jenkins operation?':'确认执行这项 Jenkins 操作？',
    'Jenkins settings loaded':'Jenkins 设置已读取。',
    CREATE:'建立 Job', BUILD:'测试环境发布', SUBMITTING:'正在提交', UNKNOWN:'待核对',
    CREATED:'Job 已建立', REJECTED:'请求已拒绝', QUEUED:'排队中', BUILDING:'构建中',
    CANCELLED:'队列已取消', BUILD_SUCCEEDED:'构建成功，发布待核对',
    BUILD_FAILED:'构建未通过', DEPLOYMENT_VERIFIED:'发布已核实', NO_EFFECT:'已核实未生效',
    JOB_ALREADY_EXISTS:'已存在同名 Job', QUEUE_ALREADY_RECORDED:'队列已有记录',
    JOB_PARAMETERS_MISSING:'Job 已移除或缺少发布参数'
  };
  const t = text => (window.aiwI18n?.locale || document.documentElement.lang).startsWith('zh')
    ? zh[text] || window.aiwI18n?.t(text) || text : text;
  const task = new URLSearchParams(location.search).get('task');
  const intro = $('[data-jenkins-settings]');
  const formDialog = $('[data-jenkins-form-dialog]');
  const detail = $('[data-jenkins-detail]');
  const apiRoot = '/api/r1/jenkins';
  const labels = {register:'Register Job', create:'Create Pipeline Job', release:'Release to test environment'};
  const resolutionLabels = {'recover-queue':'Find the original queue', 'confirm-no-effect':'Confirm no effect',
    'verify-deployment':'Verify deployment'};
  let data, busy = false, selected = null, action = null, resolution = null, pendingRequest = null;

  function node(tag, text) {
    const element = document.createElement(tag);
    if (text != null) element.textContent = text;
    return element;
  }

  async function api(path = '', payload) {
    const options = payload === undefined ? {} : {method:'POST', headers:{
      'Content-Type':'application/json', 'X-CSRF-Token':$('meta[name="csrf-token"]').content
    }, body:JSON.stringify(payload)};
    const response = await fetch(apiRoot + path, options);
    const result = await response.json().catch(() => ({}));
    if (!response.ok || response.redirected) throw new Error(result.error || response.statusText || 'Request failed');
    return result;
  }

  async function act(work, message = $('[data-jenkins-message]')) {
    if (busy) return;
    busy = true;
    message.textContent = '';
    try { await work(); }
    catch (error) { message.textContent = t(error.message); }
    finally { busy = false; }
  }

  function refresh() { return act(load); }

  async function load() {
    data = await api(task ? '?'+new URLSearchParams({task}) : '');
    const {enabled, folder, repository, branch, scriptPath} = data.settings;
    intro.hidden = false;
    $('[data-jenkins-context]').textContent = enabled ? [folder, repository, branch, scriptPath,
      data.jobs.length ? t('Registered Job')+' · '+data.jobs.join(', ') : ''].filter(Boolean).join(' · ')
      : t('Jenkins test connection is not configured');
    $$('[data-jenkins-open]').forEach(button => {
      button.hidden = !enabled || (button.dataset.jenkinsOpen === 'release' && (!task || !data.jobs.length));
    });
    const list = $('[data-jenkins-operations]');
    list.replaceChildren();
    for (const operation of data.operations) {
      const row = node('tr'), cell = node('td'), open = node('button', operation.job);
      open.type = 'button';
      open.className = 'btn ghost';
      open.dataset.i18nSkip = '';
      open.onclick = () => showOperation(operation);
      cell.append(open);
      row.append(cell, node('td', t(operation.kind)), node('td', t(operation.state)),
        node('td', new Date(operation.updatedAt).toLocaleString(window.aiwI18n?.locale || 'en')));
      list.append(row);
    }
    if (!list.childElementCount) {
      const row = node('tr'), cell = node('td', t('No operations recorded.'));
      cell.colSpan = 4;
      row.append(cell);
      list.append(row);
    }
  }

  function openForm(kind) {
    action = kind;
    const form = $('[data-jenkins-form]');
    form.reset();
    $('[data-jenkins-form-title]').textContent = t(labels[kind]);
    $('[data-jenkins-form-error]').textContent = '';
    const settings = data.settings;
    $('[data-jenkins-preview]').textContent = kind === 'create'
      ? [settings.folder, settings.repository, settings.branch, settings.scriptPath].join(' · ')
      : kind === 'release' ? t('Task')+' '+task : settings.folder;
    for (const label of $$('[data-jenkins-field]')) {
      const field = label.dataset.jenkinsField;
      label.hidden = (kind === 'release') === (field === 'name');
      form.elements[field].required = !label.hidden;
    }
    form.elements.job.replaceChildren(...data.jobs.map(job => new Option(job)));
    formDialog.showModal();
  }

  function confirmed(prompt, target) {
    return window.aiwConfirm(t(prompt), {title:t('Confirm and record'), target});
  }

  function requestId() {
    if (typeof crypto.randomUUID === 'function') return crypto.randomUUID();
    const bytes = crypto.getRandomValues(new Uint8Array(16));
    bytes[6] = (bytes[6] & 15) | 64;
    bytes[8] = (bytes[8] & 63) | 128;
    const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
    return hex.replace(/^(........)(....)(....)(....)(............)$/, '$1-$2-$3-$4-$5');
  }

  function showOperation(op) {
    selected = op;
    $('[data-jenkins-detail-title]').textContent = op.job;
    $('[data-jenkins-detail-error]').textContent = '';
    const facts = $('[data-jenkins-facts]');
    facts.replaceChildren();
    if (op.jobUrl) {
      const value = node('dd'), link = node('a', op.job);
      link.href = op.buildNumber ? op.jobUrl+op.buildNumber+'/' : op.jobUrl;
      link.target = '_blank';
      link.rel = 'noopener noreferrer';
      value.append(link);
      facts.append(node('dt', t('Target')), value);
    }
    for (const [label, value, translate] of [
      ['Operation',op.kind,true], ['Status',op.state,true], ['Task',op.taskId,false],
      ['Version',op.revision,false], ['Queue ID',op.queueId,false], ['Build number',op.buildNumber,false],
      ['Build result',op.buildResult,true], ['Evidence',op.evidence,false]
    ]) {
      if (value == null) continue;
      const fact = node('dd', translate ? t(value) : value);
      fact.dataset.i18nSkip = '';
      facts.append(node('dt', t(label)), fact);
    }
    const controls = $('[data-jenkins-actions]');
    controls.replaceChildren();
    $('[data-jenkins-resolution]').hidden = true;
    function button(label, handler) {
      const control = node('button', t(label));
      control.type = 'button';
      control.className = 'btn ghost';
      control.onclick = handler;
      controls.append(control);
    }
    if (data.settings.enabled && ['SUBMITTING','QUEUED','BUILDING','UNKNOWN'].includes(op.state))
      button('Refresh operation', () => act(() => updateOperation('refresh', {}), $('[data-jenkins-detail-error]')));
    if (data.settings.enabled && op.state === 'UNKNOWN') {
      if (op.kind === 'BUILD' && op.queueId == null)
        button('Find the original queue', () => openResolution('recover-queue'));
      if (document.body.dataset.jenkinsAdmin === 'true')
        button('Confirm no effect', () => openResolution('confirm-no-effect'));
    }
    if (data.settings.enabled && op.state === 'BUILD_SUCCEEDED')
      button('Verify deployment', () => openResolution('verify-deployment'));
    if (!detail.open) detail.showModal();
  }

  function openResolution(kind) {
    resolution = kind;
    const form = $('[data-jenkins-resolution]');
    form.reset();
    form.hidden = false;
    $('[data-jenkins-resolution-title]').textContent = t(resolutionLabels[kind]);
    for (const label of $$('[data-jenkins-resolution-field]')) {
      const field = label.dataset.jenkinsResolutionField;
      label.hidden = field === 'queueId' ? kind !== 'recover-queue'
        : field === 'deployedRevision' ? kind !== 'verify-deployment' : kind === 'recover-queue';
      form.elements[field].required = !label.hidden;
    }
  }

  async function updateOperation(kind, payload) {
    const next = await api('/operations/'+encodeURIComponent(selected.id)+'/'+kind, payload);
    showOperation(next);
    await load();
  }

  $('[data-jenkins-form]').onsubmit = event => {
    event.preventDefault();
    const form = event.currentTarget;
    const kind = action;
    const job = form.elements[kind === 'release' ? 'job' : 'name'].value.trim();
    const revision = kind === 'release' ? form.elements.revision.value.trim() : null;
    const input = JSON.stringify([kind,job,task,revision]);
    const error = $('[data-jenkins-form-error]');
    act(async () => {
      if (kind === 'register') {
        await api('/jobs', {job});
        formDialog.close();
        await load();
        return;
      }
      if (!await confirmed('Confirm this Jenkins operation?', [job, revision].filter(Boolean).join(' · '))) return;
      if (pendingRequest?.input !== input) pendingRequest = {input, id:requestId()};
      const result = await api(kind === 'release' ? '/releases' : '/jobs/create',
        {job, taskId:task, revision, requestId:pendingRequest.id, confirmed:true});
      pendingRequest = null;
      formDialog.close();
      await load();
      showOperation(result);
    }, error);
  };

  $('[data-jenkins-resolution]').onsubmit = event => {
    event.preventDefault();
    const form = event.currentTarget;
    const kind = resolution;
    const prompt = kind === 'verify-deployment' ? 'Record the observed version and successful health check.'
      : kind === 'confirm-no-effect' ? 'Confirm in Jenkins that this operation did not take effect.' : 'Confirm this Jenkins operation?';
    act(async () => {
      if (await confirmed(prompt, selected.job)) {
        await updateOperation(kind, {confirmed:true, queueId:form.elements.queueId.valueAsNumber || null,
          deployedRevision:form.elements.deployedRevision.value.trim(), evidence:form.elements.evidence.value.trim()});
      }
    }, $('[data-jenkins-detail-error]'));
  };

  if (task) $('[data-jenkins-back]').href = '/ui/tasks?execution='+encodeURIComponent(task);
  $('[data-jenkins-refresh]').onclick = refresh;
  $$('[data-jenkins-open]').forEach(button => { button.onclick = () => openForm(button.dataset.jenkinsOpen); });
  $$('[data-jenkins-close]').forEach(button => { button.onclick = () => button.closest('dialog').close(); });
  function translate() { $$('[data-jenkins-label]').forEach(element => {
    element.dataset.originalLabel ||= element.textContent;
    element.textContent = t(element.dataset.originalLabel);
  }); }
  window.addEventListener('aiw:i18n-ready', translate);
  translate();
  refresh();
})();
