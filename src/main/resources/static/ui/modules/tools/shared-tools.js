(() => {
  'use strict';
  const byId = id => document.getElementById(id);
  const search = byId('tool-search'), form = byId('tool-edit');
  const list = byId('tool-results'), status = byId('tool-status');
  const prev = byId('tools-prev'), next = byId('tools-next');
  const csrf = document.querySelector('meta[name="csrf-token"]').content;
  let filters = new FormData(search), pages = [''], after = null, loadVersion = 0;
  const editor = byId('tool-editor'), editorStatus = byId('tool-editor-status');
  const submit = form?.querySelector('button[type="submit"]');
  const desktop = () => window.aiwDesktopWindow;
  let current = null, editorVersion = 0, initialDraft = '';

  function draft() {
    return new URLSearchParams(new FormData(form)).toString();
  }

  function discard() {
    return initialDraft === draft() || window.aiwConfirm('放弃尚未保存的工具配置？');
  }

  function restoreEditor() {
    if (!desktop().has(form)) return false;
    desktop().open(form);
    return true;
  }

  async function api(path, body) {
    const options = { credentials: 'same-origin', cache: 'no-store' };
    if (body !== undefined) {
      Object.assign(options, { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': csrf },
        body: JSON.stringify(body) });
    }
    const response = await fetch('/api/r1/tools' + path, options);
    const value = await response.json().catch(() => null);
    if (!response.ok || !value) throw new Error(value?.detail || value?.message || value?.error || '工具目录请求失败。');
    return value;
  }

  function cell(row, value) {
    const cell = row.insertCell();
    cell.textContent = value;
    return cell;
  }

  async function load(cursors = pages) {
    const revision = ++loadVersion;
    prev.disabled = next.disabled = true;
    const parameters = new URLSearchParams(filters);
    if (!parameters.get('kind')) parameters.delete('kind');
    if (cursors.at(-1)) parameters.set('after', cursors.at(-1));
    try {
      const page = await api('?' + parameters);
      if (revision !== loadVersion) return;
      pages = cursors;
      after = page.next;
      byId('tools-page').textContent = '第 ' + pages.length + ' 页';
      byId('tools-pagination').hidden = pages.length === 1 && !after;
      list.replaceChildren();
      byId('tools-empty').hidden = Boolean(page.items.length);
      for (const tool of page.items) {
        const row = list.insertRow();
        const name = cell(row, ''), title = document.createElement('strong'), identity = document.createElement('small');
        title.dataset.consoleIcon = 'tools';
        title.dataset.i18nSkip = '';
        title.textContent = tool.title;
        identity.textContent = tool.id + ' · v' + tool.revision;
        name.append(title, identity);
        cell(row, tool.kind);
        cell(row, [tool.httpMethod, tool.operation].filter(Boolean).join(' '));
        const badge = document.createElement('span');
        badge.className = 'badge';
        badge.dataset.status = tool.enabled ? 'ACTIVE' : 'OFFLINE';
        badge.textContent = tool.enabled ? '已启用' : '已停用';
        cell(row, '').append(badge);
        const details = document.createElement('button');
        details.type = 'button';
        details.className = 'btn ghost small-btn';
        details.textContent = '查看详情';
        details.onclick = () => {
          byId('tool-detail-title').textContent = tool.title;
          byId('tool-detail-description').textContent = tool.description || '';
          byId('tool-detail-schema').textContent = JSON.stringify(tool.inputSchema, null, 2);
          byId('tool-detail').showModal();
        };
        cell(row, '').append(details);
        if (form) {
          const edit = document.createElement('button');
          edit.type = 'button';
          edit.className = 'btn ghost';
          edit.textContent = '编辑';
          edit.setAttribute('aria-haspopup', 'dialog');
          edit.onclick = async () => {
            if (restoreEditor()) return;
            const request = ++editorVersion;
            try {
              const entry = await api('/' + encodeURIComponent(tool.id));
              if (request === editorVersion) showEditor(entry);
            } catch (error) { if (request === editorVersion) status.textContent = error.message; }
          };
          cell(row, '').append(edit);
        }
      }
    } catch (error) {
      if (revision === loadVersion) status.textContent = error.message;
    } finally {
      if (revision === loadVersion) {
        prev.disabled = pages.length <= 1;
        next.disabled = !after;
      }
    }
  }

  function showEditor(entry) {
    const fields = form.elements, tool = entry?.tool;
    current = entry;
    fields.id.value = tool?.id || '';
    fields.id.readOnly = Boolean(tool);
    fields.title.value = tool?.title || '';
    fields.description.value = tool?.description || '';
    fields.kind.value = tool?.kind || 'MCP';
    fields.endpoint.value = entry?.endpoint || '';
    fields.operation.value = tool?.operation || '';
    fields.httpMethod.value = tool?.httpMethod || 'GET';
    fields.inputSchema.value = JSON.stringify(tool?.inputSchema || { type: 'object' }, null, 2);
    fields.enabled.checked = tool?.enabled ?? false;
    fields.kind.onchange();
    initialDraft = draft();
    editorStatus.textContent = '';
    desktop().open(form, {
      title: tool ? '编辑 ' + tool.title : '登记工具', recordTitle: Boolean(tool), icon: 'tools',
      container: editor.parentElement, maxWidth: 800, focus: tool ? fields.title : fields.id,
      canClose: () => !submit.disabled, canMinimize: () => !submit.disabled, beforeClose: discard,
      onClose: () => { ++editorVersion; current = null; form.reset(); editorStatus.textContent = ''; }
    });
  }

  search.onsubmit = event => {
    event.preventDefault();
    filters = new FormData(search);
    status.textContent = '';
    load(['']);
  };
  prev.onclick = () => load(pages.slice(0, -1));
  next.onclick = () => { if (after) load([...pages, after]); };
  if (form) {
    const cancel = byId('tool-cancel');
    // Cached tool pages place these controls in the old dialog, outside the form.
    if (!form.contains(editorStatus)) form.prepend(editorStatus);
    if (!form.contains(cancel)) form.querySelector('.form-actions').append(cancel);
    form.elements.kind.onchange = () => {
      const http = form.elements.kind.value === 'HTTP';
      byId('tool-http-method').hidden = !http;
      byId('tool-operation-label').textContent = http ? 'HTTP 操作标识' : 'MCP 工具名称';
    };
    byId('new-tool').onclick = () => {
      if (!restoreEditor()) { ++editorVersion; showEditor(null); }
    };
    cancel.onclick = async () => {
      if (!submit.disabled && await discard()) desktop().close(form);
    };
    form.onsubmit = async event => {
      event.preventDefault();
      if (submit.disabled) return;
      const fields = form.elements, revision = editorVersion;
      submit.disabled = true;
      try {
        let inputSchema;
        try { inputSchema = JSON.parse(fields.inputSchema.value); }
        catch { throw new Error('请输入有效的 JSON 入参结构。'); }
        const entry = await api('', {
          id: fields.id.value, expectedRevision: current?.tool.revision || 0, kind: fields.kind.value,
          title: fields.title.value, description: fields.description.value, endpoint: fields.endpoint.value,
          operation: fields.operation.value, httpMethod: fields.kind.value === 'HTTP' ? fields.httpMethod.value : null,
          inputSchema, enabled: fields.enabled.checked
        });
        status.textContent = '已保存 ' + entry.tool.id + ' v' + entry.tool.revision;
        if (revision === editorVersion) desktop().close(form);
        await load(['']);
      } catch (error) { editorStatus.textContent = error.message; }
      finally { submit.disabled = false; }
    };
  }
  load();
})();
