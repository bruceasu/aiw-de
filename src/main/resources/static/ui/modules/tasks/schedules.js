(() => {
  const byId = id => document.getElementById(id);
  const ordinaryEndpoint = '/api/r1/task-schedules';
  const scriptEndpoint = '/api/r1/tools/os-schedules';
  const status = byId('schedule-status'), add = byId('schedule-new'), refresh = byId('schedule-refresh');
  const form = byId('schedule-form'), host = byId('schedule-dialog');
  const submit = byId('schedule-submit'), formStatus = byId('schedule-form-status');
  const kind = byId('schedule-kind');
  const ordinaryFields = byId('ordinary-schedule-fields'), scriptFields = byId('script-schedule-fields');
  const ordinary = name => ordinaryFields.querySelector(`[name="${name}"]`);
  const script = name => scriptFields.querySelector(`[name="${name}"]`);
  const previous = byId('schedule-previous'), next = byId('schedule-next');
  const desktop = () => window.aiwDesktopWindow;
  const t = text => window.aiwI18n?.t(text) ?? text;
  const format = (message, values) => window.aiwI18n?.format(message, values)
    ?? message.replace(/\{(\w+)\}/g, (_, name) => values[name]);
  const csrf = document.querySelector('meta[name="csrf-token"]').content;
  const weekdays = ['星期一', '星期二', '星期三', '星期四', '星期五', '星期六', '星期日'];
  const states = {ACTIVE:'已启用', COMPLETED:'已完成', CANCELLED:'已取消', BLOCKED:'已暂停'};
  const reasons = {OWNER_AUTHORITY_CHANGED:'登记账号的权限已变更', SKILL_UNAVAILABLE:'所选 Skill 已停用或不可用'};
  let busy = false, available = false, hasMore = false, page = 0;
  let scripts = [], skills = [], ordinaryItems = [], initialDraft = '', submittedDraft = '', requestId;

  async function api(url, body) {
    const options = {cache:'no-store'};
    if (body !== undefined) {
      options.method = 'POST';
      options.headers = {'Content-Type':'application/json', 'X-CSRF-Token':csrf};
      options.body = JSON.stringify(body);
    }
    const response = await fetch(url, options);
    const result = await response.json().catch(() => null);
    if (!response.ok || !result) {
      const error = Error(result?.error || result?.detail || result?.message || format('Scheduling request failed (HTTP {status}).', {status:response.status}));
      error.status = response.status;
      throw error;
    }
    return result;
  }

  function updateControls() {
    add.disabled = busy || (!available && !scripts.length);
    refresh.disabled = busy;
    submit.disabled = busy || (kind.value === 'ordinary' ? !available : !scripts.length);
    previous.disabled = busy || !page;
    next.disabled = busy || !hasMore;
  }

  async function perform(action, feedback = status) {
    if (busy) return;
    busy = true;
    updateControls();
    feedback.textContent = '';
    try { await action(); }
    catch (error) { feedback.textContent = error.message; }
    finally {
      busy = false;
      updateControls();
    }
  }

  function cancelButton(name, url) {
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'btn ghost small-btn';
    button.textContent = '取消排程';
    button.onclick = async () => {
      if (busy) return;
      const confirmed = await window.aiwConfirm(format('Cancel the schedule “{name}”?', {name}), {
        danger:true, title:'取消排程', acceptLabel:'确认取消'
      });
      if (!confirmed) return;
      await perform(async () => {
        await api(url, {});
        await load(page);
        status.textContent = '排程已取消。';
      });
    };
    return button;
  }

  function localDateTime(ms, timeZone) {
    const date = new Date(ms);
    try { return date.toLocaleString(window.aiwI18n?.locale || 'en', {dateStyle:'short', timeStyle:'short', timeZone}); }
    catch { return date.toISOString(); }
  }

  function ordinaryRow(schedule) {
    const row = document.createElement('tr');
    const name = row.insertCell();
    name.dataset.i18nSkip = '';
    name.textContent = schedule.name;
    const frequency = {
      ONCE:t('仅一次'), DAILY:t('每天'),
      WEEKLY:format('Weekly on {day}', {day:t(weekdays[schedule.weekday - 1])}),
      MONTHLY:format('Monthly on day {day}', {day:schedule.monthDay})
    };
    const time = row.insertCell();
    time.textContent = `${frequency[schedule.frequency]} · ${schedule.localTime.replace('T', ' ')} (${schedule.timeZone})`;
    if (schedule.nextRunMs != null) {
      const nextRun = document.createElement('div');
      nextRun.textContent = format('Next run: {time}', {time:localDateTime(schedule.nextRunMs, schedule.timeZone)});
      time.append(nextRun);
    }
    row.insertCell().textContent = reasons[schedule.blockedReason]
      ? `${t(states[schedule.state])} · ${t(reasons[schedule.blockedReason])}` : states[schedule.state];
    const last = row.insertCell();
    if (schedule.lastTaskId) {
      const link = document.createElement('a');
      link.href = '/ui/tasks?' + new URLSearchParams({task:schedule.lastTaskId});
      link.textContent = schedule.lastRunMs == null ? '查看任务' : localDateTime(schedule.lastRunMs, schedule.timeZone);
      last.append(link);
    } else last.textContent = '—';
    const actions = row.insertCell();
    if (schedule.state === 'ACTIVE' || schedule.state === 'BLOCKED') {
      actions.append(cancelButton(schedule.name, `${ordinaryEndpoint}/${encodeURIComponent(schedule.id)}/cancel`));
    }
    return row;
  }

  function scriptRow(line) {
    const [name, ...description] = line.split(' · ');
    const row = document.createElement('tr');
    const title = row.insertCell();
    title.dataset.i18nSkip = '';
    title.textContent = name;
    row.insertCell().textContent = description.join(' · ') || '—';
    row.insertCell().append(cancelButton(name, `${scriptEndpoint}/${encodeURIComponent(name)}/delete`));
    return row;
  }

  function render(prefix, rows, message) {
    byId(`${prefix}-list`).replaceChildren(...rows);
    byId(`${prefix}-table`).hidden = !rows.length;
    const empty = byId(`${prefix}-empty`);
    empty.textContent = message;
    empty.hidden = !message;
  }

  async function load(targetPage = 0) {
    const [tasks, system] = await Promise.allSettled([
      api(`${ordinaryEndpoint}?page=${targetPage}`), api(scriptEndpoint)
    ]);
    available = tasks.status === 'fulfilled';
    if (available) {
      const data = tasks.value;
      page = targetPage;
      hasMore = data.hasMore;
      skills = data.skills;
      ordinaryItems = data.items;
      renderOrdinary();
    } else {
      hasMore = false;
      skills = [];
      render('ordinary-schedule', [], tasks.reason.status === 404 ? '当前 Plane 版本暂未提供普通任务排程。' : tasks.reason.message);
    }
    byId('ordinary-schedule-pager').hidden = !available || (!page && !hasMore);
    scripts = [];
    if (system.status === 'fulfilled') {
      const data = system.value;
      scripts = data.enabled ? data.scripts : [];
      const lines = data.enabled ? data.tasks.split(/\r?\n/).filter(Boolean) : [];
      const message = data.virtualDirectory && (!data.enabled || !scripts.length) ? 'schedules.virtualDirectory'
        : !data.enabled ? '尚未配置服务器脚本目录。'
        : !scripts.length ? '当前目录没有可排程的脚本。'
        : !lines.length ? '暂无已登记的服务器脚本。' : '';
      render('schedule', lines.map(scriptRow), message);
    } else render('schedule', [], system.reason.message);
    kind.options[0].disabled = !available;
    kind.options[1].disabled = !scripts.length;
  }

  function renderOrdinary() {
    if (available) render('ordinary-schedule', ordinaryItems.map(ordinaryRow), ordinaryItems.length ? '' : '暂无普通任务排程。');
  }

  function updateFrequency() {
    const frequency = ordinary('frequency').value;
    byId('schedule-weekday').hidden = frequency !== 'WEEKLY';
    ordinary('weekday').disabled = frequency !== 'WEEKLY';
    byId('schedule-month-day').hidden = frequency !== 'MONTHLY';
    ordinary('monthDay').disabled = frequency !== 'MONTHLY';
    ordinary('localTime').type = frequency === 'ONCE' ? 'datetime-local' : 'time';
    script('time').type = script('frequency').value === 'once' ? 'datetime-local' : 'time';
  }

  function updateKind() {
    ordinaryFields.hidden = ordinaryFields.disabled = kind.value !== 'ordinary';
    scriptFields.hidden = scriptFields.disabled = kind.value !== 'script';
    updateControls();
  }

  function draft() {
    return new URLSearchParams(new FormData(form)).toString();
  }

  function discard() {
    return initialDraft === draft() || window.aiwConfirm('放弃尚未保存的定时任务？');
  }

  kind.onchange = updateKind;
  ordinary('frequency').onchange = script('frequency').onchange = updateFrequency;
  add.onclick = () => {
    if (desktop().has(form)) { desktop().open(form); return; }
    form.reset();
    requestId = undefined;
    submittedDraft = '';
    kind.value = available ? 'ordinary' : 'script';
    ordinary('timeZone').value = Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
    ordinary('skillRef').replaceChildren(new Option('不指定', ''), ...skills.map(skill => rawOption(skill.label, skill.ref)));
    script('script').replaceChildren(...scripts.map(name => rawOption(name, name)));
    updateFrequency();
    updateKind();
    formStatus.textContent = '';
    initialDraft = draft();
    desktop().open(form, {
      title:'新建定时任务', icon:'tasks', container:host.parentElement,
      focus:kind, maxWidth:740,
      canClose:() => !busy, canMinimize:() => !busy, beforeClose:discard
    });
  };
  function rawOption(label, value) {
    const option = new Option(label, value);
    option.dataset.i18nSkip = '';
    return option;
  }
  byId('schedule-close').onclick = async () => {
    if (!busy && await discard()) desktop().close(form);
  };
  form.onsubmit = event => {
    event.preventDefault();
    perform(async () => {
      const data = Object.fromEntries(new FormData(form));
      if (kind.value === 'ordinary') {
        const current = draft();
        if (!requestId || current !== submittedDraft) requestId = crypto.randomUUID();
        submittedDraft = current;
        await api(ordinaryEndpoint, {
          ...data, requestId,
          weekday:data.weekday ? Number(data.weekday) : null,
          monthDay:data.monthDay ? Number(data.monthDay) : null
        });
      } else await api(scriptEndpoint, data);
      desktop().close(form);
      await load();
      status.textContent = '排程已保存。';
    }, formStatus);
  };
  refresh.onclick = () => perform(() => load(page));
  previous.onclick = () => perform(() => load(page - 1));
  next.onclick = () => perform(() => load(page + 1));
  window.addEventListener('aiw:locale-changed', renderOrdinary);
  window.addEventListener('aiw:i18n-ready', renderOrdinary);
  perform(load);
})();
