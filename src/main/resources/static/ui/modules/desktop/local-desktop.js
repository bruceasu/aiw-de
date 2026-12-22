'use strict';
(() => {
  const desktop = window.aiwDesktopWindow;
  const shell = document.querySelector('[data-desktop-csrf]');
  if (!desktop || !shell?.dataset.desktopCsrf) return;
  const csrf = shell.dataset.desktopCsrf;
  const api = '/api/r1/local-desktop';
  const terminalEnabled = Boolean(shell.querySelector('[data-local-terminal]'));
  const systemTerminalEnabled = shell.dataset.systemTerminal === 'true';
  const assets = new Map();
  const t = key => window.aiwI18n.t(key);
  const div = (cls, text) => node('div', cls, text);
  function node(tag, cls, text) {
    const element = document.createElement(tag);
    if (cls) element.className = cls;
    if (text !== undefined) element.textContent = text;
    return element;
  }
  function raw(tag, text, cls) {
    const element = node(tag, cls, text);
    element.dataset.i18nSkip = '';
    return element;
  }
  function button(text, activate, shortcut) {
    const control = node('button', 'btn ghost', text);
    control.type = 'button';
    if (shortcut) control.setAttribute('aria-keyshortcuts', shortcut);
    control.addEventListener('click', activate);
    return control;
  }
  function frame(kind) {
    const panel = node('section', 'local-desktop ' + kind);
    panel.hidden = true;
    const bar = div('local-desktop-bar');
    const status = node('p', 'local-desktop-status');
    status.setAttribute('role', 'status');
    panel.append(bar, status);
    document.body.append(panel);
    return {panel, bar, status};
  }
  function script(src) {
    if (!assets.has(src)) assets.set(src, new Promise((resolve, reject) => {
      const element = node('script');
      element.src = src;
      element.onload = resolve;
      element.onerror = () => { assets.delete(src); element.remove(); reject(new Error('desktop.error.asset')); };
      document.head.append(element);
    }));
    return assets.get(src);
  }
  async function request(route, {method = 'GET', data, file, keepalive = false} = {}) {
    const headers = {'X-CSRF-Token':csrf};
    if (data !== undefined) headers['Content-Type'] = 'application/json';
    if (file !== undefined) headers['Content-Type'] = 'application/octet-stream';
    const response = await fetch(api + route, {method, headers, credentials:'same-origin', cache:'no-store',
      keepalive, body:file ?? (data === undefined ? undefined : JSON.stringify(data))});
    if (!response.ok || response.redirected) {
      const result = await response.json().catch(() => null);
      throw new Error(result?.message?.startsWith('desktop.') ? result.message : 'desktop.error.io');
    }
    return response.status === 204 ? null : response.json();
  }
  const failure = (status, error) => { status.textContent = error.message.startsWith('desktop.') ? error.message : 'desktop.error.io'; };
  const join = (directory, name) => `${directory === '/' ? '' : directory}/${name}`;
  const parent = path => path.slice(0, path.lastIndexOf('/')) || '/';
  const basename = path => path.slice(path.lastIndexOf('/') + 1);
  const query = path => '?path=' + encodeURIComponent(path);

  function askName(caption, value = '') {
    const dialog = node('dialog', 'workspace-confirm console-confirm local-desktop-name');
    const form = node('form');
    const label = node('label', 'field', caption);
    const input = node('input');
    input.required = true;
    input.maxLength = 255;
    input.value = value;
    label.append(input);
    const body = node('div', 'workspace-confirm__body');
    body.append(label);
    const actions = div('workspace-confirm__footer');
    const submit = node('button', 'btn primary', 'Confirm');
    submit.type = 'submit';
    actions.append(button('Cancel', () => dialog.close()), submit);
    form.append(body, actions);
    dialog.append(form);
    document.body.append(dialog);
    return new Promise(resolve => {
      form.addEventListener('submit', event => {
        event.preventDefault();
        if (input.value.trim() && !/[\\/]/.test(input.value)) dialog.close('accept');
        else { input.setCustomValidity(t('desktop.error.path')); input.reportValidity(); }
      });
      input.addEventListener('input', () => input.setCustomValidity(''));
      dialog.addEventListener('close', () => {
        resolve(dialog.returnValue === 'accept' ? input.value : null);
        dialog.remove();
      }, {once:true});
      dialog.showModal();
      input.select();
    });
  }

  let fileWindow;
  function openFiles() {
    if (!fileWindow) fileWindow = createFileWindow();
    const {panel, refresh} = fileWindow;
    panel.hidden = false;
    desktop.open(panel, {title:'desktop.files', icon:'tasks', maxWidth:1120, onClose:() => { panel.hidden = true; }});
    refresh();
  }
  function createFileWindow() {
    const {panel, bar, status} = frame('local-desktop-files');
    const grid = div('local-desktop-panes');
    panel.append(grid, node('p', 'local-desktop-status', 'desktop.dragHint'));
    let active = 0;
    let dragging = null, highlight = null, changing = false;
    const panes = ['/workspace','/share'].map(directory => ({directory, selection:null, generation:0}));
    const selected = () => panes[active];
    const filePath = pane => pane.selection && join(pane.directory, pane.selection.name);
    const writable = directory => directory !== '/' && directory !== '/proc';
    const canChange = pane => writable(pane.directory);
    const validProgram = name => /\.(?:sh|ps1|bat|cmd|py|mjs|js|cjs|java)$/i.test(name);
    const bindings = new Map();
    const commands = [];
    const dragType = 'application/x-aiw-desktop-file';
    function clearHighlight() {
      highlight?.removeAttribute('data-file-drop');
      highlight = null;
    }
    function stopDragging() {
      dragging?.row.removeAttribute('data-file-dragging');
      dragging = null;
      clearHighlight();
    }
    function destination(pane, event) {
      if (changing || !dragging?.row.isConnected || !event.dataTransfer?.types.includes(dragType)) return null;
      const folder = event.target.closest('[data-file-directory]');
      const directory = folder?.dataset.fileDirectory || pane.directory;
      const path = join(directory, basename(dragging.path));
      if (!writable(directory) || path === dragging.path || dragging.directory &&
          (directory === dragging.path || directory.startsWith(dragging.path + '/'))) return null;
      return {path, element:folder || pane.element, action:event.ctrlKey || event.altKey ? 'copy' : 'move'};
    }
    function tool(label, run, allowed, key) {
      const control = button(label, () => {
        if (!changing && allowed()) void Promise.resolve().then(run).catch(error => failure(status, error));
      }, key);
      commands.push({control, allowed});
      if (key) {
        bindings.set(key, control);
        const shortcut = node('kbd', '', `(${key})`);
        shortcut.setAttribute('aria-hidden', 'true');
        control.append(shortcut);
      }
      bar.append(control);
    }
    function sync() {
      panes.forEach((pane, i) => { pane.element.dataset.active = String(i === active); });
      for (const {control, allowed} of commands) control.disabled = changing || !allowed();
    }
    async function browse(pane, directory) {
      const version = ++pane.generation;
      try {
        const entries = await request('/files' + query(directory));
        if (version !== pane.generation) return;
        pane.directory = directory;
        pane.input.value = directory;
        pane.selection = null;
        pane.list.replaceChildren();
        for (const entry of entries) {
          const row = button('', () => {
            pane.selection = entry;
            pane.list.querySelector('[aria-pressed=true]')?.setAttribute('aria-pressed', 'false');
            row.setAttribute('aria-pressed', 'true');
            sync();
          });
          row.className = 'local-desktop-row';
          row.setAttribute('aria-pressed', 'false');
          row.append(raw('span', entry.directory ? '▸' : '·'), raw('span', entry.name),
            raw('small', entry.directory ? '' : new Intl.NumberFormat(window.aiwI18n.locale).format(entry.size)));
          const path = join(directory, entry.name);
          if (entry.directory) row.dataset.fileDirectory = path;
          if (writable(directory)) {
            row.draggable = true;
            row.addEventListener('dragstart', event => {
              if (changing || !event.dataTransfer) { event.preventDefault(); return; }
              stopDragging();
              dragging = {path, row, directory:entry.directory};
              row.dataset.fileDragging = '';
              event.dataTransfer.effectAllowed = 'copyMove';
              event.dataTransfer.setData(dragType, '1');
            });
            row.addEventListener('dragend', stopDragging);
          }
          const open = () => entry.directory ? browse(pane, path) : openEditor(path);
          row.addEventListener('dblclick', open);
          row.addEventListener('keydown', event => { if (event.key === 'Enter') { event.preventDefault(); open(); } });
          const item = node('li');
          item.append(row);
          pane.list.append(item);
        }
        status.textContent = entries.length ? '' : 'desktop.emptyDirectory';
        sync();
      } catch (error) { if (version === pane.generation) failure(status, error); }
    }
    for (const [i,pane] of panes.entries()) {
      pane.element = node('section', 'local-desktop-pane');
      pane.element.setAttribute('aria-label', i === 0 ? 'desktop.leftPane' : 'desktop.rightPane');
      const location = node('form', 'local-desktop-bar');
      pane.input = node('input', 'local-desktop-location');
      pane.input.value = pane.directory;
      pane.input.setAttribute('aria-label', 'desktop.path');
      const up = button('desktop.up', () => browse(pane, parent(pane.directory)));
      location.append(up, pane.input);
      location.addEventListener('submit', event => { event.preventDefault(); browse(pane, pane.input.value); });
      pane.list = node('ul', 'local-desktop-list');
      pane.element.append(location, pane.list);
      for (const type of ['focusin','pointerdown']) pane.element.addEventListener(type, () => { active = i; sync(); });
      pane.element.addEventListener('dragover', event => {
        const target = destination(pane, event);
        if (highlight !== target?.element) clearHighlight();
        if (!target) return;
        event.preventDefault();
        event.dataTransfer.dropEffect = target.action;
        highlight = target.element;
        highlight.dataset.fileDrop = target.action;
      });
      pane.element.addEventListener('dragleave', event => {
        if (highlight && pane.element.contains(highlight) && !pane.element.contains(event.relatedTarget)) clearHighlight();
      });
      pane.element.addEventListener('drop', event => {
        const target = destination(pane, event);
        if (!target) return;
        event.preventDefault();
        const source = dragging.path;
        stopDragging();
        void change(target.action, source, target.path).catch(error => failure(status, error));
      });
      grid.append(pane.element);
    }
    const refresh = () => Promise.all(panes.map(pane => browse(pane, pane.directory)));
    const change = async (action, source, target) => {
      if (changing) return;
      changing = true;
      sync();
      if (action === 'copy' || action === 'move') status.textContent = action === 'copy' ? 'desktop.copying' : 'desktop.moving';
      try {
        await request('/files/change', {method:'POST', data:{action,source,target}});
        await refresh();
      } finally {
        changing = false;
        sync();
      }
    };
    const isFile = () => selected().selection && !selected().selection.directory;
    const canTransfer = () => Boolean(selected().selection) && canChange(selected()) && canChange(panes[1-active])
      && selected().directory !== panes[1-active].directory;
    tool('Refresh', refresh, () => true);
    tool('desktop.edit', () => openEditor(filePath(selected())), () => isFile() && canChange(selected()), 'F4');
    tool('desktop.copy', () => {
      const pane = selected();
      return change('copy', filePath(pane), join(panes[1-active].directory, pane.selection.name));
    }, canTransfer, 'F5');
    tool('desktop.move', () => {
      const pane = selected();
      return change('move', filePath(pane), join(panes[1-active].directory, pane.selection.name));
    }, canTransfer, 'F6');
    tool('desktop.mkdir', async () => {
      const directory = selected().directory;
      const name = await askName('desktop.mkdir');
      if (name !== null) await change('mkdir', null, join(directory, name));
    }, () => canChange(selected()), 'F7');
    tool('desktop.delete', async () => {
      const source = filePath(selected());
      if (await window.aiwConfirm('desktop.confirmDelete', {danger:true, target:source, acceptLabel:'desktop.delete'})) {
        await change('delete', source);
      }
    }, () => Boolean(selected().selection) && canChange(selected()), 'F8');
    tool('desktop.rename', async () => {
      const source = filePath(selected());
      const name = await askName('desktop.rename', basename(source));
      if (name !== null && name !== basename(source)) await change('move', source, join(parent(source), name));
    }, () => Boolean(selected().selection) && canChange(selected()), 'F2');
    tool('desktop.newText', async () => {
      const directory = selected().directory;
      const name = await askName('desktop.newText');
      if (name === null) return;
      const path = join(directory,name);
      await request('/files/upload' + query(path), {method:'POST', file:new Blob()});
      refresh();
      await openEditor(path);
    }, () => canChange(selected()));
    tool('desktop.upload', () => {
      const directory = selected().directory;
      const picker = node('input');
      picker.type = 'file';
      picker.multiple = true;
      picker.addEventListener('change', async () => {
        try {
          for (const file of picker.files) await request('/files/upload' + query(join(directory,file.name)), {method:'POST', file});
          refresh();
        } catch (error) { failure(status, error); }
      }, {once:true});
      picker.click();
    }, () => canChange(selected()));
    tool('desktop.download', () => {
      const link = node('a');
      link.href = api + '/download' + query(filePath(selected()));
      link.download = selected().selection.name;
      link.click();
    }, isFile);
    if (systemTerminalEnabled) {
      tool('desktop.run', async () => {
        const program = filePath(selected());
        if (await window.aiwConfirm('desktop.confirmRun', {target:program, acceptLabel:'desktop.run'})) {
          openTerminal({program,directory:parent(program)});
        }
      }, () => isFile() && validProgram(selected().selection.name));
    }
    if (terminalEnabled) {
      tool('desktop.openTerminal', () => openTerminal({directory:selected().directory}), () => canChange(selected()));
    }
    panel.addEventListener('keydown', event => {
      const control = bindings.get(event.key);
      if (control) { event.preventDefault(); if (!control.disabled) control.click(); }
    });
    window.addEventListener('aiw:locale-changed', () => { if (!panel.hidden) refresh(); });
    sync();
    return {panel, refresh, status};
  }

  let editor, editorModule;
  async function openEditor(path) {
    if (path?.startsWith('/proc/')) return;
    editorModule ||= script('/ui/modules/editor/file-editor.js?v=editor-ui-4').catch(error => {
      editorModule = null;
      throw error;
    });
    try {
      await editorModule;
      editor ||= window.aiwFileEditor({desktop, frame, button, div, node, raw, script, request, query, basename, parent, join, askName, failure});
      await editor.open(path);
    } catch (error) {
      if (fileWindow) failure(fileWindow.status, error);
      else console.error(error);
    }
  }

  const terminalGroups = new Set();
  const browserCommands = new Map([
    ['echo', text => text],
    ['date', () => new Intl.DateTimeFormat(window.aiwI18n.locale, {dateStyle:'full', timeStyle:'long'}).format(new Date())],
    ['json', text => JSON.stringify(JSON.parse(text), null, 2)],
    ['clear', (_, terminal) => terminal.clear()],
    ['help', () => [...browserCommands.keys()].join('  ')]
  ]);
  let terminalWindow, quakeWindow, availableProfiles;
  function profiles() {
    if (!systemTerminalEnabled) return Promise.resolve([]);
    return availableProfiles ||= request('/terminals/profiles').catch(error => { availableProfiles = null; throw error; });
  }
  async function loadTerminal() {
    if (!document.querySelector('link[data-local-xterm]')) {
      const css = node('link');
      css.rel = 'stylesheet';
      css.href = '/ui/vendor/xterm-6.0.0/xterm.css';
      css.dataset.localXterm = '';
      document.head.append(css);
    }
    await script('/ui/vendor/xterm-6.0.0/xterm.js');
    await script('/ui/vendor/xterm-addon-fit-0.11.0/addon-fit.js');
  }
  function openTerminal(options = {}) {
    if (options.quake) {
      if (quakeWindow && desktop.visible(quakeWindow.panel)) { desktop.minimize(quakeWindow.panel); return; }
      if (!quakeWindow) quakeWindow = createTerminalWindow(true);
      quakeWindow.open(options);
    } else {
      if (!terminalWindow || options.newWindow) terminalWindow = createTerminalWindow(false);
      terminalWindow.open(options);
    }
  }
  function createTerminalWindow(quake) {
    const {panel,bar,status} = frame('local-desktop-shell');
    if (!systemTerminalEnabled) panel.append(node('p','local-desktop-status','desktop.systemTerminalDisabled'));
    const tabs = div('local-desktop-tabs');
    tabs.setAttribute('role','tablist');
    const content = div('local-desktop-content');
    panel.append(tabs,content);
    const items = [];
    const chooser = node('select');
    chooser.setAttribute('aria-label','desktop.profile');
    const name = quake ? 'desktop.quake' : 'desktop.terminal';
    let current, startCount = 0, generation = 0, directory = '/workspace';
    const group = {panel, closeAll};
    terminalGroups.add(group);
    function control(label, icon, activate, shortcut) {
      const element = button(quake ? '' : label,activate,shortcut);
      if (quake) {
        element.dataset.consoleIcon = icon;
        element.classList.add('desktop-icon-button');
        element.setAttribute('aria-label',label);
        element.title = label;
      }
      return element;
    }
    const newTab = control('desktop.newTab','terminal-add-tab', () => add({profile:chooser.value,directory}));
    newTab.disabled = true;
    bar.append(chooser,newTab,control('desktop.newWindow','terminal-add-window', () => openTerminal({newWindow:true,directory})),
      control(quake ? 'Hide window' : 'desktop.quake','quake-hide', () => openTerminal({quake:true,directory}), 'Control+`'));
    panel.addEventListener('keydown', event => { if (event.key === 'Escape') event.stopPropagation(); });
    const resize = new ResizeObserver(() => adjust(current));
    resize.observe(content);
    function adjust(tab) {
      if (!tab || tab.host.hidden || !tab.host.getClientRects().length) return;
      tab.fit.fit();
    }
    function choose(tab) {
      current = tab;
      for (const item of items) {
        item.host.hidden = item !== tab;
        item.label.setAttribute('aria-selected', String(item === tab));
      }
      adjust(tab);
      tab.terminal.focus();
    }
    function release(tab) {
      tab.stream?.close();
      if (tab.id) void request('/terminals/' + tab.id, {method:'DELETE',keepalive:true}).catch(() => {});
      tab.disposed = true;
      tab.terminal.dispose();
      tab.host.remove();
      tab.controls.remove();
    }
    function close(tab) {
      const index = items.indexOf(tab);
      if (index < 0) return;
      items.splice(index,1);
      release(tab);
      if (current === tab) {
        current = null;
        const next = items[index] || items.at(-1);
        if (next) choose(next);
      }
    }
    function closeAll() {
      generation++;
      for (const tab of items.splice(0)) release(tab);
      current = null;
    }
    function disconnected(tab) {
      if (tab.disposed || tab.closed) return;
      tab.closed = true;
      tab.stream?.close();
      status.textContent = 'desktop.terminalClosed';
      tab.terminal.options.disableStdin = true;
    }
    function browser(tab) {
      let line = '';
      const prompt = () => tab.terminal.write('\r\njs> ');
      tab.terminal.options.disableStdin = false;
      tab.terminal.write('js> ');
      tab.terminal.onData(async text => {
        if (text.startsWith('\x1b')) return;
        for (const char of text) {
          if (char === '\x7f') {
            if (line) { line = Array.from(line).slice(0,-1).join(''); tab.terminal.write('\b \b'); }
          } else if (char === '\r' || char === '\n') {
            const [command = '', args = ''] = line.trim().match(/^(\S+)(?:\s+(.*))?$/)?.slice(1) || [];
            line = '';
            if (command === 'exit') { close(tab); return; }
            if (command) {
              try {
                if (!browserCommands.has(command)) throw new Error('desktop.error.browserCommand');
                const result = await browserCommands.get(command)(args,tab.terminal);
                if (result !== undefined) tab.terminal.write('\r\n' + String(result).replace(/\r?\n/g,'\r\n'));
              } catch (error) { tab.terminal.write('\r\n' + t(error.message === 'desktop.error.browserCommand' ? error.message : 'desktop.error.arguments')); }
            }
            prompt();
          } else if (char >= ' ' && line.length < 4096) { line += char; tab.terminal.write(char); }
        }
      });
    }
    async function remote(tab, options) {
      const result = await request('/terminals', {method:'POST',data:{profile:options.profile, directory:options.directory,
        program:options.program, columns:Math.min(400,tab.terminal.cols), rows:Math.min(200,tab.terminal.rows)}});
      if (tab.disposed) { void request('/terminals/' + result.id, {method:'DELETE',keepalive:true}).catch(() => {}); return; }
      tab.id = result.id;
      const base = '/terminals/' + tab.id;
      tab.stream = new EventSource(api + base + '/stream');
      tab.stream.addEventListener('output', event => tab.terminal.write(Uint8Array.from(atob(event.data), char => char.charCodeAt(0))));
      tab.stream.addEventListener('exit', () => disconnected(tab));
      tab.stream.onerror = () => disconnected(tab);
      let queue = Promise.resolve();
      tab.terminal.onData(text => {
        queue = queue.then(async () => {
          for (let i = 0; i < text.length && !tab.disposed && !tab.closed;) {
            let end = Math.min(text.length,i + 4096);
            if (end < text.length && /[\uD800-\uDBFF]/.test(text[end-1])) end--;
            await request(base + '/input',{method:'POST',data:{text:text.slice(i,end)}});
            i = end;
          }
        }).catch(() => disconnected(tab));
      });
      let resizing;
      const sendSize = () => {
        clearTimeout(resizing);
        resizing = setTimeout(() => {
          if (tab.disposed || tab.closed) return;
          const {cols,rows} = tab.terminal;
          void request(base + '/size',{method:'POST',data:{columns:Math.min(400,cols),rows:Math.min(200,rows)}}).catch(() => {});
        },120);
      };
      tab.terminal.onResize(sendSize);
      tab.terminal.options.disableStdin = false;
      sendSize();
    }
    async function add(options) {
      const opening = generation;
      startCount++;
      let tab;
      try {
        await loadTerminal();
        if (opening !== generation) return;
        if (items.length >= 8) throw new Error('desktop.error.terminalLimit');
        const host = div('local-desktop-terminal');
        host.dataset.i18nSkip = '';
        const terminal = new window.Terminal({disableStdin:true, cursorBlink:true, scrollback:4000, theme:{background:'#101521', foreground:'#e5efff'}});
        const fit = new window.FitAddon.FitAddon();
        terminal.loadAddon(fit);
        const controls = div('local-desktop-tab');
        const caption = options.program ? basename(options.program) : options.profile === 'Browser JavaScript' ? 'desktop.browserJs' : options.profile || 'Shell';
        const label = button(caption, () => choose(tab));
        if (options.program) label.dataset.i18nSkip = '';
        label.setAttribute('role','tab');
        const dismiss = quake ? control('desktop.closeTab','terminal-close', () => close(tab)) : button('×', () => close(tab));
        dismiss.setAttribute('aria-label','desktop.closeTab');
        controls.append(label,dismiss);
        tabs.append(controls);
        content.append(host);
        tab = {host,terminal,fit,controls,label};
        items.push(tab);
        terminal.open(host);
        choose(tab);
        if (options.profile === 'Browser JavaScript' && !options.program) browser(tab);
        else await remote(tab,options);
        status.textContent = '';
      } catch (error) { if (tab && !tab.disposed) close(tab); if (opening === generation) failure(status,error); }
      finally { startCount--; }
    }
    return {...group, async open(options) {
      const opening = generation;
      directory = options.directory || directory;
      panel.hidden = false;
      desktop.open(panel,{title:name,quake,icon:'tools',maxWidth:1180,
        onRestore:() => adjust(current), onClose:() => {
          closeAll(); resize.disconnect(); panel.remove(); terminalGroups.delete(group);
          if (terminalWindow?.panel === panel) terminalWindow = null;
          if (quakeWindow?.panel === panel) quakeWindow = null;
        }});
      try {
        const installed = await profiles();
        if (opening !== generation) return;
        const previous = chooser.value;
        const entries = [...installed,'Browser JavaScript'];
        chooser.replaceChildren(...entries.map(profile => new Option(profile === 'Browser JavaScript' ? 'desktop.browserJs' : profile,profile)));
        if (entries.includes(previous)) chooser.value = previous;
        newTab.disabled = false;
        if (options.program || (!items.length && !startCount)) await add({directory, program:options.program, profile:
          options.program && chooser.value === 'Browser JavaScript' ? '' : chooser.value});
        else if (current) choose(current);
      } catch (error) { if (opening === generation) failure(status,error); }
    }};
  }

  for (const button of shell.querySelectorAll('[data-local-files]')) button.addEventListener('click',openFiles);
  for (const button of shell.querySelectorAll('[data-local-editor]')) button.addEventListener('click',() => openEditor());
  for (const button of shell.querySelectorAll('[data-local-terminal]')) button.addEventListener('click',() => openTerminal());
  if (terminalEnabled) document.addEventListener('keydown',event => {
    if (event.code === 'Backquote' && event.ctrlKey && !event.shiftKey && !event.altKey && !event.repeat) {
      event.preventDefault();
      openTerminal({quake:true});
    }
  });
  if (terminalEnabled) window.aiwLocalDesktop = Object.freeze({
    registerBrowserCommand(name, run) {
      if (!/^[a-z][a-z0-9-]*$/.test(name) || name === 'exit' || browserCommands.has(name) || typeof run !== 'function') {
        throw new TypeError('Invalid or duplicate browser command');
      }
      browserCommands.set(name, text => run(text));
    }
  });
  window.addEventListener('pagehide', () => terminalGroups.forEach(group => group.closeAll()));
})();
