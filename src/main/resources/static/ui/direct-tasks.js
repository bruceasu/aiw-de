(() => {
  const $ = id => document.getElementById(id);
  const status = $('direct-status'), create = $('direct-create'), control = $('direct-control');
  const goalId = new URLSearchParams(location.search).get('goalId');
  const endpoint = '/api/tasks';
  const csrf = document.querySelector('meta[name="csrf-token"]').content;
  let selected = null;
  let pending = false;
  let requestId = null;
  function node(tag, text) {
    const element = document.createElement(tag);
    element.textContent = text;
    return element;
  }
  async function api(path, body) {
    const response = await fetch(path, body ? {method:'POST', headers:{'Content-Type':'application/json','X-CSRF-Token':csrf}, body:JSON.stringify(body)}
      : {cache:'no-store'});
    if (!response.ok) throw Error('请求失败（HTTP ' + response.status + '）。请刷新核对任务状态。');
    return response.json();
  }
  const path = id => endpoint + '/' + encodeURIComponent(id);
  async function show(id) {
    const {task, attempts, dependsOn} = await api(path(id));
    selected = task;
    $('direct-detail').hidden = false;
    const latest = attempts[0];
    const result = $('direct-result');
    result.replaceChildren(node('p', task.id.value + ' · ' + task.state), node('pre', task.instruction));
    result.lastChild.className = 'task-report';
    if (dependsOn.length) result.append(node('p', '前置任务 · ' + dependsOn.map(item => item.value).join(', ')));
    for (const attempt of attempts) {
      const record = node('details', '');
      record.open = attempt === latest;
      record.append(node('summary', '#' + attempt.number + ' · ' + attempt.worker + ' · ' + (attempt.stopAcknowledged ? '已确认停止' : attempt.state)));
      if (attempt.summary) record.append(node('p', attempt.verdict + ' · ' + attempt.summary));
      if (attempt.stopRequested && ['CLAIMED','RUNNING'].includes(attempt.state)) record.append(node('p','已请求停止，等待员工确认。'));
      if (attempt.error || attempt.failureCategory) record.append(node('p', attempt.error || attempt.failureCategory));
      if (attempt.handoff) record.append(node('p', attempt.handoff.manifest + ' · SHA-256 ' + attempt.handoff.sha256));
      result.append(record);
    }
    const retry = task.state === 'FAILED' && latest?.state === 'FAILED';
    const cancel = ['READY','BLOCKED','CLAIMED','RUNNING'].includes(task.state) && !latest?.stopRequested;
    control.hidden = !retry && !cancel;
    control.dataset.action = retry ? 'retry' : 'cancel';
    control.querySelector('button').textContent = retry ? '重试' : '取消任务';
  }
  async function refresh() {
    const tasks = await api(endpoint + (goalId ? '?' + new URLSearchParams({goalId}) : ''));
    const list = $('direct-list');
    const select = create.elements.dependsOn;
    const chosen = new Set([...select.selectedOptions].map(option => option.value));
    select.replaceChildren();
    list.replaceChildren(...tasks.map(task => {
      const item = node('li', '');
      const title = task.instruction.split('\n')[0].slice(0, 100);
      const button = node('button', title + ' · ' + task.state);
      button.className = 'btn ghost';
      button.onclick = () => perform(() => show(task.id.value));
      item.append(button);
      const option = new Option(title + ' · ' + task.state, task.id.value, false, chosen.has(task.id.value));
      select.append(option);
      return item;
    }));
    if (!tasks.length) list.append(node('li','尚无任务。'));
    if (selected) await show(selected.id.value);
  }
  async function perform(action) {
    if (pending) return;
    pending = true;
    status.textContent = '';
    try { await action(); }
    catch (error) { status.textContent = error.message; }
    finally { pending = false; }
  }
  create.addEventListener('input', () => { requestId = null; });
  create.onsubmit = event => {
    event.preventDefault();
    perform(async () => {
      requestId ??= crypto.randomUUID();
      const data = new FormData(create);
      const task = await api(endpoint, {requestId, goalId, instruction:data.get('instruction'), acceptance:data.get('acceptance'),
        dependsOn:data.getAll('dependsOn').map(value => ({value}))});
      create.reset();
      requestId = null;
      await show(task.id.value);
      await refresh();
    });
  };
  control.onsubmit = event => {
    event.preventDefault();
    perform(async () => {
      if (!selected) return;
      await api(path(selected.id.value) + '/' + control.dataset.action, {version:selected.version, reason:control.elements.reason.value});
      control.reset();
      await refresh();
    });
  };
  if (goalId) $('direct-list-title').textContent = '这个愿望的任务';
  $('direct-refresh').onclick = () => perform(refresh);
  const taskId=new URLSearchParams(location.search).get('task');
  perform(async()=>{await refresh();if(taskId)await show(taskId);});
})();
