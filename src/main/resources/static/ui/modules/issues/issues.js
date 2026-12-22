(() => {
  const $ = id => document.getElementById(id);
  const results = $('issue-results');
  const filter = $('issue-filter'), list = $('issue-list');
  const previous = $('issue-prev'), next = $('issue-next');
  const search = $('issue-search'), status = $('issue-status'), detailStatus = $('issue-detail-status');
  const create = $('issue-create'), detail = $('issue-detail'), edit = $('issue-edit-form');
  const createStatus = $('issue-create-status') || document.createElement('p');
  createStatus.className = 'task-feedback';
  createStatus.setAttribute('role', 'status');
  if (!createStatus.isConnected) create.prepend(createStatus);
  const comment = $('issue-comment-form'), taskPicker = $('issue-task-picker');
  const background = $('issue-background-input');
  const {loadMarkdown, mountEditor, addEditorModes, preview} = window.aiwMarkdown;
  const headers = {'Content-Type':'application/json', 'X-CSRF-Token':document.querySelector('meta[name="csrf-token"]').content};
  const states = {NEEDS_DECISION:'待你决定', OPEN:'跟进中', DONE:'已完成'};
  const badgeStates = {NEEDS_DECISION:'WAITING_APPROVAL', OPEN:'RUNNING', DONE:'COMPLETED'};
  const taskStates = {READY:'待领取', BLOCKED:'等待前置任务', CLAIMED:'已领取', RUNNING:'执行中',
    WAITING_INPUT:'待补充或审批', YIELDING:'等待停止', CONTINUED:'已接续', COMPLETED:'已完成',
    FAILED:'失败', INTERRUPTED:'中断', CANCELLED:'已取消'};
  const author = {USER:'你', SECRETARY:'秘书', MANAGER:'经理', EMPLOYEE:'员工'};
  const dateOptions = {dateStyle:'medium', timeStyle:'short'};
  let issuePage = 0;
  let showing = null, pending = false, requestId = null, searchRevision = 0, searchTimer;
  let editorLoad, backgroundEditor, disposeBackground;
  const issuePath = id => '/api/issues/' + encodeURIComponent(id);
  const taskPath = (taskId, issueId) => '/ui/tasks?' + new URLSearchParams({task:taskId, issue:issueId});

  function node(element, text, classes) {
    const result = document.createElement(element);
    if (text) result.textContent = text;
    if (classes) result.className = classes;
    return result;
  }

  function rawText(element, value, classes) {
    const result = node(element, value, classes);
    result.dataset.i18nSkip = '';
    return result;
  }

  async function api(path, body) {
    const response = await fetch(path, body === undefined ? {cache:'no-store'} :
      {method:'POST', headers, body:JSON.stringify(body)});
    if (!response.ok) {
      const error = await response.json().catch(() => null);
      throw Error(error?.error || '请求失败（HTTP ' + response.status + '）。');
    }
    return response.json();
  }

  function feedback() {
    if (detail.open) return detailStatus;
    return window.aiwDesktopWindow?.visible(create) ? createStatus : status;
  }

  async function perform(action) {
    if (pending) return;
    feedback().textContent = '';
    pending = true;
    try { await action(); }
    catch (error) { feedback().textContent = error.message; }
    finally { pending = false; }
  }

  function row(item) {
    const button = node('button', null, 'task-row');
    button.type = 'button';
    button.setAttribute('aria-haspopup', 'dialog');
    button.dataset.issue = item.id;
    button.setAttribute('aria-current', String(showing?.id === item.id));
    const title = node('span', null, 'issue-row-title');
    title.append(rawText('strong', item.title));
    if (item.nextStep) title.append(rawText('small', item.nextStep, 'muted'));
    const badge = node('span', states[item.state], 'badge');
    badge.dataset.status = badgeStates[item.state];
    const updated = node('time', null, 'task-row-date');
    showDate(updated, item.updatedMs);
    button.append(title, badge, updated);
    button.onclick = () => perform(() => openIssue(item.id));
    return button;
  }

  async function loadPage(page, revision) {
    results.setAttribute('aria-busy', 'true');
    const query = new URLSearchParams({state:filter.value, q:search.value.trim(), page});
    try {
      const data = await api('/api/issues?' + query);
      if (revision !== searchRevision) return;
      if (!data.items.length && page > 0) return await loadPage(0, revision);
      list.replaceChildren(...data.items.map(row));
      if (!list.children.length) list.append(node('p', search.value.trim() ? '没有符合条件的 Issue。' : '这个状态下暂无 Issue。', 'muted'));
      issuePage = page;
      $('issue-pagination').hidden = page === 0 && !data.hasMore;
      previous.disabled = page === 0;
      next.disabled = !data.hasMore;
      $('issue-page-label').textContent = '第 ' + (page + 1) + ' 页';
    } catch (error) {
      if (revision === searchRevision) throw error;
    } finally {
      if (revision === searchRevision) results.removeAttribute('aria-busy');
    }
  }

  function refresh() {
    list.replaceChildren();
    $('issue-pagination').hidden = true;
    return loadPage(0, ++searchRevision);
  }

  function showDate(element, timestamp) {
    const date = new Date(timestamp);
    element.dateTime = date.toISOString();
    element.textContent = date.toLocaleString(window.aiwI18n?.locale || 'en', dateOptions);
  }

  function highlight() {
    for (const item of document.querySelectorAll('[data-issue]'))
      item.setAttribute('aria-current', String(item.dataset.issue === showing?.id));
  }

  function display(value) {
    const {issue, posts, tasks} = value;
    showing = issue;
    $('issue-title').textContent = issue.title;
    const badge = $('issue-state');
    badge.textContent = states[issue.state];
    badge.dataset.status = badgeStates[issue.state];
    showDate($('issue-updated'), issue.updatedMs);
    const nextStep = $('issue-next-step');
    nextStep.toggleAttribute('data-i18n-skip', Boolean(issue.nextStep));
    nextStep.textContent = issue.nextStep || '未设置';
    $('issue-decision').textContent = issue.decision || '';
    $('issue-decision-box').hidden = !issue.decision;
    $('issue-new-task').href = '/ui/tasks?' + new URLSearchParams({issue:issue.id}) + '#task-create';
    const items = $('issue-tasks');
    items.replaceChildren();
    for (const task of tasks) {
      const entry = node('div', null, 'issue-task-row');
      const head = node('div', null, 'issue-task-heading');
      const link = rawText('a', task.title);
      link.href = taskPath(task.id, issue.id);
      const taskStatus = node('span', taskStates[task.state] || task.state, 'badge');
      taskStatus.dataset.status = task.state;
      head.append(link, taskStatus);
      entry.append(head);
      if (task.summary) {
        const summary = node('p', null, 'issue-copy');
        if (task.verdict) summary.append(node('span', task.verdict), ' · ');
        summary.append(rawText('span', task.summary));
        entry.append(summary);
      }
      items.append(entry);
    }
    if (!tasks.length) items.append(node('p', '尚未关联任务。', 'muted'));
    disposeBackground?.();
    disposeBackground = preview($('issue-background'), posts.find(post => post.id === issue.id)?.body || '');
    const thread = $('issue-thread');
    thread.replaceChildren();
    for (const post of posts) {
      if (post.id === issue.id) continue;
      const article = node('article', null, 'issue-note');
      const meta = node('div', null, 'issue-note-meta');
      const time = node('time');
      showDate(time, post.createdMs);
      meta.append(node('strong', author[post.role] || post.role), time);
      article.append(meta, rawText('p', post.body, 'issue-copy'));
      thread.append(article);
    }
    edit.elements.state.value = issue.state;
    edit.elements.nextStep.value = issue.nextStep || '';
    edit.elements.decision.value = issue.decision || '';
    highlight();
  }

  window.addEventListener('aiw:locale-changed', () => {
    for (const container of [list, detail]) {
      for (const time of container.querySelectorAll('time[datetime]')) showDate(time, time.dateTime);
    }
  });

  async function openIssue(id, followState = false) {
    const value = await api(issuePath(id));
    $('issue-link-task').open = false;
    $('issue-edit').open = false;
    comment.reset();
    display(value);
    if (followState) filter.value = value.issue.state;
    history.replaceState(null, '', '/ui/issues?' + new URLSearchParams({issue:id}));
    detailStatus.textContent = '';
    if (!detail.open) detail.showModal();
    detail.scrollTop = 0;
  }

  function backgroundMarkdown() {
    return backgroundEditor?.getMarkdown() ?? background.value;
  }

  function canDiscardDraft() {
    const edited = [create.elements.title.value, backgroundMarkdown(), create.elements.nextStep.value]
      .some(value => value.trim());
    return !edited || window.aiwConfirm('放弃尚未保存的 Issue 草稿？');
  }

  function closeComposer() {
    create.hidden = true;
    create.reset();
    backgroundEditor?.setMarkdown('');
    createStatus.textContent = '';
    requestId = null;
  }

  function activateBackgroundEditor() {
    if (editorLoad) return;
    const rich = $('issue-background-editor');
    editorLoad = loadMarkdown().then(() => {
      rich.hidden = false;
      backgroundEditor = mountEditor(rich, background.value, '360px', () => { requestId = null; });
      const content = rich.querySelector('[contenteditable=true]');
      content?.setAttribute('aria-label', '背景');
      const toolbar = addEditorModes(rich, backgroundEditor, $('issue-background-modes'));
      if (toolbar) new ResizeObserver(() => {
        if (toolbar.offsetHeight) rich.style.setProperty('--task-toolbar-height', toolbar.offsetHeight + 'px');
      }).observe(toolbar);
      window.aiwTaskDiagram.observePreview(rich, openBackgroundDiagram);
      if (document.activeElement === background && !create.hidden) content?.focus();
      background.required = false;
      background.parentElement.hidden = true;
    }).catch(() => {
      rich.hidden = true;
      backgroundEditor = undefined;
      if (!create.hidden) createStatus.textContent = '无法加载 Markdown 编辑器，可继续使用文字输入。';
    });
  }

  function openBackgroundDiagram(code) {
    const markdown = backgroundEditor.getMarkdown();
    window.aiwTaskDiagram.open(markdown, updated => {
      if (backgroundEditor.getMarkdown() !== markdown) throw Error('草稿已变更，请重新打开图块。');
      if (updated.length > background.maxLength) throw Error('写回后会超过此字段字数上限。');
      backgroundEditor.setMarkdown(updated);
      requestId = null;
    }, code);
  }

  $('issue-background-diagram').onclick = () => openBackgroundDiagram();
  $('issue-new').onclick = () => {
    create.hidden = false;
    window.aiwDesktopWindow.open(create, {
      title: '新建 Issue', icon: 'goals', focus: create.elements.title,
      canClose: () => !pending, canMinimize: () => !pending, beforeClose: canDiscardDraft, onClose: closeComposer
    });
    activateBackgroundEditor();
  };
  $('issue-cancel').onclick = async () => {
    if (!pending && await canDiscardDraft()) window.aiwDesktopWindow.close(create);
  };
  detail.addEventListener('close', () => {
    disposeBackground?.();
    disposeBackground = undefined;
    history.replaceState(null, '', '/ui/issues');
    (list.querySelector('[aria-current="true"]') || $('issue-inbox-heading')).focus();
  });
  $('issue-refresh').onclick = () => perform(() => loadPage(issuePage, ++searchRevision));
  create.oninput = () => { requestId = null; };
  create.onsubmit = event => {
    event.preventDefault();
    perform(async () => {
      const markdown = backgroundMarkdown().trim();
      if (!markdown || markdown.length > background.maxLength) throw Error('背景不能为空，且最多 8000 字符。');
      requestId ??= crypto.randomUUID();
      const value = await api('/api/issues', {...Object.fromEntries(new FormData(create)), background:markdown, requestId});
      await openIssue(value.id, true);
      window.aiwDesktopWindow.close(create);
      await refresh();
    });
  };
  edit.onsubmit = event => {
    event.preventDefault();
    perform(async () => {
      display(await api(issuePath(showing.id), {...Object.fromEntries(new FormData(edit)), revision:showing.revision}));
      $('issue-edit').open = false;
      filter.value = showing.state;
      await refresh();
    });
  };
  comment.onsubmit = event => {
    event.preventDefault();
    perform(async () => {
      display(await api(issuePath(showing.id)+'/comments', {body:comment.elements.body.value}));
      comment.reset();
      await refresh();
    });
  };
  $('issue-link-task').ontoggle = () => {
    if (!$('issue-link-task').open || !showing) return;
    perform(async () => {
      const tasks = await api('/api/tasks');
      taskPicker.replaceChildren(new Option('请选择任务', ''));
      for (const task of tasks) taskPicker.add(new Option(
        (task.instruction.split('\n')[0].slice(0, 100) || task.id.value) + ' · ' + (taskStates[task.state] || task.state),
        task.id.value));
    });
  };
  $('issue-link-form').onsubmit = event => {
    event.preventDefault();
    perform(async () => {
      display(await api(issuePath(showing.id)+'/tasks', {taskId:taskPicker.value}));
      $('issue-link-task').open = false;
      await refresh();
    });
  };
  previous.onclick = () => perform(() => loadPage(issuePage - 1, searchRevision));
  next.onclick = () => perform(() => loadPage(issuePage + 1, searchRevision));
  filter.onchange = () => {
    clearTimeout(searchTimer);
    status.textContent = '';
    refresh().catch(error => { status.textContent = error.message; });
  };
  search.oninput = () => {
    clearTimeout(searchTimer);
    ++searchRevision;
    $('issue-pagination').hidden = true;
    searchTimer = setTimeout(() => refresh().catch(error => {status.textContent = error.message;}), 250);
  };
  perform(async () => {
    const id = new URLSearchParams(location.search).get('issue');
    if (id) {
      try { await openIssue(id, true); }
      finally { await refresh(); }
    } else await refresh();
  });
})();
