(() => {
  const byId = id => document.getElementById(id);
  const endpoint = '/api/r1/tools/os-schedules';
  const status = byId('schedule-status'), empty = byId('schedule-empty');
  const list = byId('schedule-list'), table = byId('schedule-table');
  const add = byId('schedule-new'), refresh = byId('schedule-refresh');
  const form = byId('schedule-form'), dialog = byId('schedule-dialog');
  const submit = byId('schedule-submit'), formStatus = byId('schedule-form-status');
  const csrf = document.querySelector('meta[name="csrf-token"]').content;
  let busy = false;
  let scripts = [];

  async function api(path = '', body) {
    const options = {cache:'no-store'};
    if (body !== undefined) {
      options.method = 'POST';
      options.headers = {'Content-Type':'application/json', 'X-CSRF-Token':csrf};
      options.body = JSON.stringify(body);
    }
    const response = await fetch(endpoint + path, options);
    const result = await response.json().catch(() => null);
    if (!response.ok || !result)
      throw Error(result?.detail || result?.message || '系统调度请求失败（HTTP ' + response.status + '）。');
    return result;
  }

  async function perform(action, feedback = status) {
    if (busy) return;
    busy = refresh.disabled = submit.disabled = add.disabled = true;
    feedback.textContent = '';
    try { await action(); }
    catch (error) { feedback.textContent = error.message; }
    finally {
      busy = refresh.disabled = submit.disabled = false;
      add.disabled = scripts.length === 0;
    }
  }

  function row(line) {
    const [name, ...description] = line.split(' · ');
    const entry = document.createElement('tr');
    entry.insertCell().textContent = name;
    entry.insertCell().textContent = description.join(' · ') || '—';
    const remove = document.createElement('button');
    remove.type = 'button';
    remove.className = 'btn ghost small-btn';
    remove.textContent = '取消任务';
    remove.onclick = async () => {
      if (busy) return;
      const prompt = '取消服务器计划任务 ' + name + '？';
      const confirmed = window.aiwConfirm
        ? await window.aiwConfirm(prompt, {danger:true, title:'取消任务', acceptLabel:'确认取消'})
        : window.confirm(prompt);
      if (!confirmed) return;
      await perform(async () => {
        await api('/' + encodeURIComponent(name) + '/delete', {});
        await load();
      });
    };
    entry.insertCell().append(remove);
    return entry;
  }

  async function load() {
    scripts = [];
    table.hidden = empty.hidden = true;
    const data = await api();
    scripts = data.enabled ? data.scripts : [];
    const lines = data.enabled ? data.tasks.split(/\r?\n/).filter(Boolean) : [];
    list.replaceChildren(...lines.map(row));
    table.hidden = !lines.length;
    empty.hidden = Boolean(lines.length && scripts.length);
    if (!data.enabled) empty.textContent = '尚未配置服务器脚本目录。由管理员设置可排程的脚本位置。';
    else if (!scripts.length) empty.textContent = '当前目录没有可排程的脚本。';
    else empty.textContent = '暂无已登记的系统任务。';
  }

  function updateTimeType() {
    form.elements.time.type = form.elements.frequency.value === 'once' ? 'datetime-local' : 'time';
  }
  form.elements.frequency.onchange = updateTimeType;
  add.onclick = () => {
    form.reset();
    form.elements.script.replaceChildren(...scripts.map(name => new Option(name, name)));
    updateTimeType();
    formStatus.textContent = '';
    dialog.showModal();
    form.elements.name.focus();
  };
  byId('schedule-close').onclick = () => { if (!busy) dialog.close(); };
  dialog.addEventListener('cancel', event => { if (busy) event.preventDefault(); });
  form.onsubmit = event => {
    event.preventDefault();
    perform(async () => {
      await api('', Object.fromEntries(new FormData(form)));
      dialog.close();
      try { await load(); }
      catch (error) { status.textContent = '任务已登记，刷新列表失败：' + error.message; }
    }, formStatus);
  };
  refresh.onclick = () => perform(load);
  perform(load);
})();
