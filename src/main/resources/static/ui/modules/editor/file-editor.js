'use strict';
(() => {
  const modes = {
    text:'editor.modeText', markdown:'Markdown', cpp:'C / C++', java:'Java', javascript:'JavaScript',
    typescript:'TypeScript', jsx:'JSX', tsx:'TSX', python:'Python', json:'JSON', sql:'SQL'
  };
  const extensions = {
    md:'markdown', markdown:'markdown', c:'cpp', cc:'cpp', cpp:'cpp', h:'cpp', hpp:'cpp', java:'java', js:'javascript',
    mjs:'javascript', cjs:'javascript', ts:'typescript', jsx:'jsx', tsx:'tsx', py:'python', json:'json', sql:'sql'
  };
  const recentKey = 'aiw.desktop.editor.recent';
  const markdownViews = {source:'editOnly', split:'edit&preview', preview:'previewOnly'};
  const mermaidKinds = {flowchart:'Flowchart', sequence:'Sequence diagram', state:'State diagram', class:'Class diagram',
    er:'Entity relationship diagram', architecture:'Architecture diagram', gantt:'Gantt chart', mindmap:'Mind map'};
  const t = (key, values) => window.aiwI18n.format(key, values);

  window.aiwFileEditor = ({desktop,frame,button,div,node,raw,script,request,query,basename,parent,join,askName,failure}) => {
    const {panel,bar,status} = frame('local-desktop-editor');
    const tabs = div('local-desktop-tabs');
    tabs.setAttribute('role','tablist');
    const content = div('local-editor-body');
    const outline = node('aside','local-editor-outline');
    outline.hidden = true;
    outline.setAttribute('aria-label','editor.outline');
    const views = div('local-editor-views');
    const source = div('local-desktop-source');
    const markdown = div('task-rich-editor local-editor-markdown');
    markdown.id = 'local-file-markdown';
    markdown.hidden = true;
    const comparison = div('local-editor-comparison');
    views.append(source,markdown,comparison);
    content.append(views,outline);
    const position = div('local-editor-position');
    const location = raw('span','');
    const macroStatus = node('p','local-desktop-status');
    macroStatus.id = 'macro-status';
    macroStatus.setAttribute('role','status');
    macroStatus.hidden = true;
    const footer = div('local-editor-footer');
    footer.append(status,macroStatus,position);
    panel.append(tabs,content,footer);

    const documents = new Map();
    let current, controller, macros, initialization, diffView, outlineTimer;
    let cherry, cherryFile, previewObserver, markdownLoad;
    let view = 'source', showOutline = true, zoom = 100, nextId = 0, navigation = 0, recent = [];
    try {
      const saved = JSON.parse(localStorage.getItem(recentKey));
      if (Array.isArray(saved)) recent = saved.filter(path => typeof path === 'string' && path.startsWith('/')).slice(0,30);
      const scale = Number(localStorage.getItem('aiw.desktop.editor.zoom'));
      if (scale >= 70 && scale <= 200) zoom = scale;
    } catch (_) { /* Editor remains usable without browser storage. */ }
    panel.style.setProperty('--editor-zoom',`${zoom}%`);

    const find = path => [...documents.values()].find(file => file.path === path);
    const title = file => file.path ? basename(file.path)
      : t('editor.untitled',{number:file.id}) + (file.mode === 'markdown' ? '.md' : '');
    const unsaved = () => {
      syncMarkdown();
      return [...documents.values()].some(file => file.dirty);
    };
    const saving = () => [...documents.values()].some(file => file.saving);
    const canDiscard = file => !file.dirty || window.aiwConfirm('desktop.discard', {target:file.path || title(file)});
    function remember(path) {
      recent = [path,...recent.filter(item => item !== path)].slice(0,30);
      try { localStorage.setItem(recentKey,JSON.stringify(recent)); } catch (_) { /* Use in-page history. */ }
    }

    function setDirty(file) {
      file.dirty = file.state.doc.toString() !== file.baseline || file.eol !== file.savedEol;
    }
    function stateFrom(file, data) {
      file.version = data.version;
      file.bom = data.text.startsWith('\ufeff');
      const text = file.bom ? data.text.slice(1) : data.text;
      file.eol = file.savedEol = text.includes('\r\n') && !/(^|[^\r])\n/.test(text) ? 'CRLF'
        : !text.includes('\n') && text.includes('\r') ? 'CR' : 'LF';
      file.state = controller.state(text, file.mode);
      file.baseline = file.state.doc.toString();
      file.dirty = false;
    }
    function add(path, data) {
      const mode = path ? extensions[basename(path).split('.').at(-1).toLowerCase()] || 'text' : 'markdown';
      const file = {id:++nextId,path,mode,saving:false};
      stateFrom(file,data);
      documents.set(file.id,file);
      if (path) remember(path);
      return file;
    }
    function select(file) {
      syncMarkdown();
      macros?.beforeSwitch(file);
      if (current) current.state = controller.view.state;
      current = file;
      controller.view.setState(file.state);
      setView(file.view || 'source');
      status.textContent = '';
      refreshTabs();
      if (!source.hidden) controller.view.focus();
    }
    function refreshTabs() {
      tabs.replaceChildren();
      for (const file of documents.values()) {
        const item = div('local-desktop-tab');
        const tab = button(title(file) + (file.dirty ? ' *' : ''), () => select(file));
        tab.dataset.i18nSkip = '';
        tab.setAttribute('role','tab');
        tab.setAttribute('aria-selected',String(file === current));
        const close = button('×', () => closeFile(file));
        close.setAttribute('aria-label','desktop.closeTab');
        item.append(tab,close);
        tabs.append(item);
      }
      saveButton.disabled = !current || current.saving || Boolean(current.path && !current.dirty);
      modeSelector.value = current?.mode || 'text';
      eolSelector.value = current?.eol || 'LF';
      updatePosition();
    }
    function updatePosition() {
      if (!current || !controller) return;
      const {doc,selection} = activeView().state;
      const line = doc.lineAt(selection.main.head);
      location.textContent = `${current.path || title(current)} · ${t('editor.position',{
        line:line.number,column:selection.main.head - line.from + 1, lines:doc.lines})} · UTF-8`;
    }
    function addBlank() { select(add(null,{text:'',version:null})); }
    async function closeFile(file) {
      if (file === current) syncMarkdown();
      if (file.saving || !await canDiscard(file)) return;
      documents.delete(file.id);
      if (file === current) {
        const next = documents.values().next().value;
        if (next) select(next);
        else desktop.close(panel);
      }
      refreshTabs();
    }

    function pickPath(caption, initial, savingFile = false) {
      const dialog = node('dialog','workspace-confirm console-confirm local-editor-modal');
      const form = node('form');
      const body = div('workspace-confirm__body');
      const label = node('label','field',caption);
      const input = node('input');
      input.value = initial;
      input.required = true;
      input.autocomplete = 'off';
      input.spellcheck = false;
      label.append(input);
      const list = node('ul','local-editor-file-list');
      const feedback = node('p','local-desktop-status');
      feedback.setAttribute('role','status');
      const directory = raw('span','');
      const up = button('desktop.up', () => browse(parent(opened)));
      const toolbar = div('local-desktop-bar');
      toolbar.append(up,directory);
      body.append(label,toolbar,list,feedback);
      const footer = div('workspace-confirm__footer');
      const accept = node('button','btn primary',savingFile ? 'common.save' : 'editor.openFile');
      accept.type = 'submit';
      footer.append(button('common.cancel', () => dialog.close()),accept);
      form.append(body,footer);
      dialog.append(form);
      document.body.append(dialog);
      let opened = parent(initial), generation = 0;
      async function browse(path) {
        const expected = ++generation;
        try {
          const entries = await request('/files' + query(path));
          if (generation !== expected || !dialog.open) return;
          opened = path;
          directory.textContent = path;
          feedback.textContent = '';
          list.replaceChildren(...entries.map(entry => {
            const item = node('li');
            const target = join(path,entry.name);
            const control = button((entry.directory ? '▸ ' : '· ') + entry.name, () => {
              if (entry.directory) {
                if (savingFile) input.value = join(target,basename(input.value) || 'untitled.txt');
                browse(target);
              } else {
                input.value = target;
                if (!savingFile && !target.startsWith('/proc/')) dialog.close('accept');
              }
            });
            control.dataset.i18nSkip = '';
            item.append(control);
            return item;
          }));
        } catch (error) { if (generation === expected && dialog.open) failure(feedback,error); }
      }
      return new Promise(resolve => {
        form.addEventListener('submit',event => {
          event.preventDefault();
          if (!input.value.startsWith('/') || input.value.endsWith('/') || input.value.startsWith('/proc/')) {
            feedback.textContent = 'desktop.error.path';
          } else dialog.close('accept');
        });
        dialog.addEventListener('close',() => {
          resolve(dialog.returnValue === 'accept' ? input.value : null);
          dialog.remove();
        },{once:true});
        dialog.showModal();
        input.select();
        browse(opened);
      });
    }

    async function pickAndOpen() {
      const path = await pickPath('editor.openFile', current?.path || '/workspace/');
      if (path) await open(path);
    }
    async function save(asCopy = false) {
      syncMarkdown();
      if (!current || current.saving || current.path && !current.dirty && !asCopy) return;
      const file = current;
      let target = file.path;
      const create = !file.path || asCopy;
      if (create) {
        const suggested = file.mode === 'markdown' ? 'untitled.md' : 'untitled.txt';
        target = await pickPath('editor.saveAs',file.path || join('/workspace',suggested),true);
        if (!target || current !== file || file.saving) return;
        if (find(target)) { status.textContent = 'desktop.error.exists'; return; }
        syncMarkdown();
      }
      const text = controller.view.state.doc.toString();
      const lineBreak = file.eol === 'CRLF' ? '\r\n' : file.eol === 'CR' ? '\r' : '\n';
      const data = {path:target, text:(file.bom ? '\ufeff' : '') + text.replace(/\n/g,lineBreak)};
      if (!create) data.version = file.version;
      const savedEol = file.eol;
      file.saving = true;
      refreshTabs();
      try {
        const saved = await request(create ? '/files/text/new' : '/files/text',{method:'POST',data});
        const inferred = !file.path && !file.manualMode && extensions[basename(target).split('.').at(-1).toLowerCase()];
        file.path = target;
        file.version = saved.version;
        file.baseline = text;
        file.savedEol = savedEol;
        if (inferred && current === file) {
          file.mode = inferred;
          controller.setLanguage(inferred);
          file.state = controller.view.state;
          setView('source');
        }
        setDirty(file);
        remember(target);
        status.textContent = 'desktop.saved';
      } catch (error) { failure(status,error); }
      finally { file.saving = false; refreshTabs(); }
    }
    async function reload() {
      syncMarkdown();
      const file = current;
      if (!file?.path || file.saving || !await canDiscard(file)) return;
      const before = file.state;
      try {
        const data = await request('/files/text'+query(file.path));
        if (current !== file || before.doc !== controller.view.state.doc) return;
        macros?.beforeSwitch(file,true);
        cherryFile = null;
        stateFrom(file,data);
        controller.view.setState(file.state);
        setView('source');
        refreshTabs();
        status.textContent = 'editor.reloaded';
      } catch (error) { failure(status,error); }
    }

    async function compare() {
      syncMarkdown();
      const file = current;
      if (!file?.path) return;
      try {
        const disk = await request('/files/text'+query(file.path));
        if (current !== file) return;
        setView('compare');
        diffView = window.asuSourceEditor.mountDiff(comparison,{
          baseline:disk.text.replace(/^\ufeff/,'').replace(/\r\n?/g,'\n'), current:controller.view.state.doc.toString(), language:file.mode,
          baselineLabel:t('editor.onDisk'), currentLabel:t('editor.workingCopy'), applyLabel:t('editor.useDiskChange'),
          apply(before, changes) {
            const editorView = controller.view;
            if (current === file && editorView.state.doc.toString() === before) editorView.dispatch({changes});
          }
        });
        status.textContent = 'editor.diffLabels';
      } catch (error) { failure(status,error); }
    }
    async function goto() {
      if (!current) return;
      const {doc,selection} = activeView().state;
      const input = await askName('editor.goToLine',String(doc.lineAt(selection.main.head).number));
      if (input === null) return;
      if (!/^\d+(?::\d+)?$/.test(input)) { status.textContent = 'editor.invalidLine'; return; }
      const [row,column = 1] = input.split(':').map(Number);
      const surface = editView();
      const line = surface.state.doc.line(Math.max(1,Math.min(surface.state.doc.lines,row)));
      surface.dispatch({selection:{anchor:Math.min(line.to,line.from + Math.max(0,column-1))},scrollIntoView:true});
      updatePosition();
    }

    function drawOutline() {
      outline.hidden = !(showOutline && current?.mode === 'markdown');
      if (outline.hidden || !controller) return;
      const headings = [];
      const doc = controller.view.state.doc;
      let fenced = '';
      for (let i = 1; i <= doc.lines; i++) {
        const line = doc.line(i);
        const fence = line.text.match(/^ {0,3}(\x60{3,}|~{3,})/);
        if (fence) {
          if (!fenced) fenced = fence[1];
          else if (fence[1][0] === fenced[0] && fence[1].length >= fenced.length) fenced = '';
          continue;
        }
        const match = !fenced && line.text.match(/^ {0,3}(#{1,6})\s+(.+?)\s*#*$/);
        if (!match) continue;
        const heading = button(match[2], () => {
          editView().dispatch({selection:{anchor:line.from},scrollIntoView:true});
          updatePosition();
        });
        heading.dataset.i18nSkip = '';
        heading.style.paddingInlineStart = `${match[1].length / 2}rem`;
        headings.push(heading);
      }
      outline.replaceChildren(node('h2','local-editor-side-title','editor.outline'),
        ...(headings.length ? headings : [node('p','help','editor.noHeadings')]));
    }
    function richActive() { return cherry && cherryFile === current && !markdown.hidden; }
    function activeView() { return richActive() ? cherry.getCodeMirror() : controller.view; }

    function syncMarkdown() {
      if (!richActive()) return;
      const companion = controller.view;
      const fromText = companion.state.doc.toString();
      const toText = cherry.getMarkdown();
      if (fromText === toText) return;
      let from = 0, end = fromText.length, nextEnd = toText.length;
      while (from < end && from < nextEnd && fromText[from] === toText[from]) from++;
      while (end > from && nextEnd > from && fromText[end-1] === toText[nextEnd-1]) { end--; nextEnd--; }
      companion.dispatch({changes:{from,to:end,insert:toText.slice(from,nextEnd)}});
    }

    async function loadCanvas() {
      if (!window.aiwTaskDiagram) await script('/ui/modules/editor/task-diagrams.js?v=preview-5');
    }

    async function renderMarkdown(file, model) {
      try {
        const markdownModule = window.aiwMarkdown ? Promise.resolve() : script('/ui/modules/editor/markdown-editor.js?v=live-file-1');
        markdownLoad ||= Promise.all([loadCanvas(),markdownModule])
          .then(() => window.aiwMarkdown.loadMarkdown()).catch(error => { markdownLoad = null; throw error; });
        await markdownLoad;
        if (current !== file || markdown.hidden || markdownViews[view] !== model || panel.hidden) return;
        const text = controller.view.state.doc.toString();
        if (!cherry) {
          cherry = window.aiwMarkdown.mountEditor(markdown,text,'100%',syncMarkdown,['search']);
          markdown.querySelector('.cherry-previewer')?.setAttribute('data-i18n-skip','');
          previewObserver = window.aiwTaskDiagram.observePreview(markdown,diagram);
        } else if (cherryFile !== file || cherry.getMarkdown() !== text) {
          cherryFile = null;
          cherry.setMarkdown(text,false);
          cherry.clearUndoRedo();
        }
        cherryFile = file;
        applyMarkdownModel(model);
      } catch (error) {
        if (current === file && !markdown.hidden && markdownViews[view] === model) {
          setView('raw');
          failure(status,error);
        }
      }
    }

    function applyMarkdownModel(model) {
      cherry.switchModel(model);
      mountMarkdownControls();
      if (model !== 'editOnly') cherry.refreshPreviewer();
      if (model !== 'previewOnly') cherry.getCodeMirror().focus();
      updatePosition();
    }

    function setView(next) {
      syncMarkdown();
      diffView?.destroy();
      diffView = null;
      const model = current?.mode === 'markdown' ? markdownViews[next] : undefined;
      if (next !== view) macros?.beforeSwitch(current,true);
      view = next;
      if (current && next !== 'compare') current.view = next;
      markdown.hidden = !model;
      source.hidden = Boolean(model) || next === 'compare';
      comparison.hidden = next !== 'compare';
      for (const item of markdownControls.querySelectorAll('[data-editor-view]')) {
        item.setAttribute('aria-pressed',String(item.dataset.editorView === next));
      }
      if (model) {
        if (richActive() && cherry.getMarkdown() === controller.view.state.doc.toString()) applyMarkdownModel(model);
        else void renderMarkdown(current,model);
      }
      drawOutline();
    }
    function editView() {
      if (view === 'preview' || view === 'compare') setView('source');
      if (source.hidden && !richActive()) setView('raw');
      const surface = activeView();
      surface.focus();
      return surface;
    }
    function search(text) {
      if (editView() === controller.view) { controller.search(text); return; }
      const find = '.cherry-searcher__search-row .cherry-searcher__input';
      if (!markdown.querySelector(find)?.getClientRects().length) cherry.toolbarRight.onClick(undefined,'search');
      const input = markdown.querySelector(find);
      if (text && input) {
        input.value = text;
        input.dispatchEvent(new Event('input',{bubbles:true}));
      }
      input?.focus();
    }
    function history(action) {
      if (editView() === controller.view) controller[action]();
      else cherry.toolbar.onClick(undefined,action);
    }
    async function diagram(code) {
      if (current?.mode !== 'markdown') return;
      const file = current;
      await loadCanvas();
      if (file !== current) return;
      syncMarkdown();
      const surface = activeView();
      const doc = surface.state.doc;
      window.aiwTaskDiagram.open(doc.toString(), text => {
        if (current !== file || activeView() !== surface || surface.state.doc !== doc) throw new Error(t('editor.macro.selection-changed'));
        surface.dispatch({changes:{from:0,to:doc.length,insert:text}});
        syncMarkdown();
      },code);
    }
    function adjustZoom(change) {
      zoom = Math.min(200,Math.max(70,zoom + change));
      panel.style.setProperty('--editor-zoom',`${zoom}%`);
      try { localStorage.setItem('aiw.desktop.editor.zoom',String(zoom)); } catch (_) { /* Keep the current zoom. */ }
      activeView().requestMeasure();
    }

    function insertTemplate(code) {
      if (!code) return;
      const surface = editView();
      const {from,to} = surface.state.selection.main;
      const fence = '\x60\x60\x60';
      const block = `\n\n${fence}mermaid\n${code}\n${fence}\n`;
      surface.dispatch({changes:{from,to,insert:block},scrollIntoView:true});
      syncMarkdown();
    }

    const markdownControls = div('local-editor-markdown-controls');
    markdownControls.setAttribute('role','group');
    markdownControls.setAttribute('aria-label','editor.view');
    for (const [key,label] of Object.entries({source:'editor.markdownEdit',preview:'editor.previewOnly',split:'editor.split'})) {
      const control = button('',() => setView(key));
      control.dataset.editorView = key;
      control.setAttribute('aria-label',label);
      control.setAttribute('aria-pressed','false');
      control.title = label;
      markdownControls.append(control);
    }
    const templatePicker = node('select');
    templatePicker.setAttribute('aria-label','editor.mermaidTemplate');
    templatePicker.append(new Option('editor.mermaidTemplate',''),...Object.entries(mermaidKinds).map(([value,label]) => new Option(label,value)));
    function mountMarkdownControls() {
      markdown.querySelector('.cherry-toolbar .toolbar-right')?.prepend(markdownControls);
      for (const item of markdownControls.querySelectorAll('[data-editor-view]')) {
        item.setAttribute('aria-pressed',String(item.dataset.editorView === view));
      }
    }
    window.addEventListener('aiw:locale-changed',() => {
      if (cherry) queueMicrotask(mountMarkdownControls);
    });

    function showShortcuts() {
      const dialog = node('dialog','workspace-confirm console-confirm local-editor-modal');
      const body = div('workspace-confirm__body');
      const list = node('dl','kv');
      for (const [key,label] of [['Ctrl+N','editor.newFile'],['Ctrl+O','editor.openFile'],['Ctrl+S','common.save'],
        ['Ctrl+Shift+S','editor.saveAs'],['Ctrl+E','editor.palette.quick-open'],['Ctrl+Shift+P','editor.palette.commands'],['Ctrl+G','editor.goToLine']]) {
        list.append(node('dt','',key),node('dd','',label));
      }
      body.append(node('h2','','editor.shortcuts'),list);
      const actions = div('workspace-confirm__footer');
      actions.append(button('common.close',() => dialog.close()));
      dialog.append(body,actions);
      document.body.append(dialog);
      dialog.addEventListener('close',() => dialog.remove(),{once:true});
      dialog.showModal();
    }

    const paletteButton = button('editor.palette.commands', () => {}, 'Control+Shift+P');
    const quickButton = button('editor.palette.quick-open', () => {}, 'Control+E');
    const optionSelect = (name, options, onChange) => {
      const select = node('select');
      select.setAttribute('aria-label',name);
      select.replaceChildren(...Object.entries(options).map(([name,caption]) => new Option(caption,name)));
      select.addEventListener('change',() => onChange(select.value));
      return select;
    };
    const modeSelector = optionSelect('editor.syntaxMode',modes,mode => {
      if (!current) return;
      syncMarkdown();
      macros?.beforeSwitch(current,true);
      current.manualMode = true;
      current.mode = mode;
      controller.setLanguage(mode);
      current.state = controller.view.state;
      setView('source');
      refreshTabs();
      drawOutline();
    });
    const eolSelector = optionSelect('editor.lineEndings',{LF:'LF',CRLF:'CRLF',CR:'CR'},eol => {
      if (!current) return;
      current.eol = eol;
      setDirty(current);
      refreshTabs();
    });
    position.append(location,modeSelector,eolSelector);
    const actions = {
      'editor.newFile':addBlank, 'editor.openFile':pickAndOpen, 'common.save':() => save(), 'editor.saveAs':() => save(true),
      'editor.reload':reload, 'desktop.closeTab':() => current && closeFile(current), 'editor.compare':compare,
      'editor.palette.search':() => search(), 'editor.goToLine':goto, 'editor.undo':() => history('undo'), 'editor.redo':() => history('redo'),
      'editor.markdownEdit':() => setView('source'), 'editor.previewOnly':() => current?.mode === 'markdown' && setView('preview'),
      'editor.split':() => current?.mode === 'markdown' && setView('split'), 'editor.rawSource':() => setView('raw'),
      'editor.outline':() => { showOutline = !showOutline; drawOutline(); }, 'editor.diagram':() => diagram(),
      'editor.zoomIn':() => adjustZoom(10), 'editor.zoomOut':() => adjustZoom(-10), 'editor.zoomReset':() => adjustZoom(100 - zoom),
      'editor.shortcuts':showShortcuts
    };
    const shortcuts = {'editor.newFile':'N','editor.openFile':'O','common.save':'S','editor.saveAs':'Shift+S','editor.goToLine':'G'};
    const action = key => {
      const shortcut = shortcuts[key];
      const control = button(key,() => {
        if (controller) void Promise.resolve().then(actions[key]).catch(error => failure(status,error));
      },shortcut && `Control+${shortcut}`);
      if (shortcut) control.append(node('kbd','',`Ctrl+${shortcut}`));
      return control;
    };
    const saveButton = action('common.save');
    saveButton.disabled = true;
    const macroActions = [];
    for (const [id,label] of [['open-text-tools','editor.macro.text-tools'],['macro-record','editor.record'],['macro-stop','editor.stopRecord'],
      ['macro-play-last','editor.replayLast'],['macro-manage','editor.macros']]) {
      const control = button(label,() => {});
      control.id = id;
      macroActions.push(control);
    }
    const menuBar = node('nav','local-editor-menubar');
    menuBar.setAttribute('aria-label','editor.menu');
    const menus = {
      'editor.menu.file':['editor.newFile','editor.openFile',quickButton,saveButton,'editor.saveAs','editor.reload','editor.compare','desktop.closeTab'],
      'editor.menu.edit':['editor.undo','editor.redo','editor.palette.search','editor.goToLine'],
      'editor.menu.view':['editor.markdownEdit','editor.rawSource','editor.outline','editor.zoomIn','editor.zoomOut','editor.zoomReset'],
      'editor.menu.tools':[paletteButton,templatePicker,'editor.diagram',...macroActions,'editor.shortcuts']
    };
    for (const [label,items] of Object.entries(menus)) {
      const menu = node('details','local-editor-menu');
      menu.setAttribute('name','local-editor-menubar');
      const menuItems = div('local-editor-menu-items');
      for (const item of items) menuItems.append(typeof item === 'string' ? action(item) : item);
      menu.append(node('summary','btn ghost',label),menuItems);
      menuBar.append(menu);
    }
    function dismissMenu(restoreFocus = false) {
      const menu = menuBar.querySelector('details[open]');
      if (!menu) return false;
      menu.open = false;
      if (restoreFocus) menu.querySelector('summary').focus();
      return true;
    }
    menuBar.addEventListener('click',event => {
      if (event.target.closest('details[open] button')) dismissMenu(true);
    },true);
    templatePicker.addEventListener('change',async () => {
      const choice = templatePicker.value;
      templatePicker.value = '';
      if (!choice || current?.mode !== 'markdown') return;
      dismissMenu(true);
      try {
        const file = current;
        await loadCanvas();
        if (current === file) insertTemplate(window.aiwTaskDiagram.templates[choice]);
      } catch (error) { failure(status,error); }
    });
    menuBar.addEventListener('toggle',() => {
      templatePicker.disabled = current?.mode !== 'markdown';
    },true);
    menuBar.addEventListener('focusout',event => {
      if (!menuBar.contains(event.relatedTarget)) dismissMenu();
    });
    document.addEventListener('pointerdown',event => {
      if (!menuBar.contains(event.target)) dismissMenu();
    });
    bar.append(raw('strong','ASU Editor','local-editor-brand'),menuBar);
    panel.addEventListener('keydown',event => {
      if (event.key === 'Escape' && dismissMenu(true)) {
        event.preventDefault();
        event.stopPropagation();
        return;
      }
      if (event.isComposing || !(event.ctrlKey || event.metaKey) || !current) return;
      let invoke;
      switch (event.key.toLowerCase()) {
        case 's': invoke = () => save(event.shiftKey); break;
        case 'e': invoke = () => quickButton.click(); break;
        case 'p': if (event.shiftKey) invoke = () => paletteButton.click(); break;
        case 'g': invoke = goto; break;
        case 'n': invoke = addBlank; break;
        case 'o': invoke = pickAndOpen; break;
      }
      if (invoke) { event.preventDefault(); invoke(); }
    });

    const mount = () => initialization ||= Promise.all([
      script('/ui/vendor/source-editor/source-editor.js'), script('/ui/modules/editor/command-palette.js?v=1'),
      script('/ui/modules/editor/text-tools.js?v=1'), window.aiwI18n.whenReady
    ]).then(() => script('/ui/modules/editor/macros.js?v=1')).then(() => {
      const words = window.aiwI18n.group('editor.codeMirror');
      controller = window.asuSourceEditor.mount(source,() => {
        if (!current) return;
        const previous = current.dirty;
        current.state = controller.view.state;
        setDirty(current);
        if (previous !== current.dirty) refreshTabs();
        else updatePosition();
        if (showOutline) {
          clearTimeout(outlineTimer);
          outlineTimer = setTimeout(drawOutline,120);
        }
      }, {contentLabel:t('desktop.editor'),phrases:{
        Find:words.find, Replace:words.replaceLabel, next:words.next, previous:words.previous, all:words.all,
        'match case':words.matchCase, regexp:words.regexp, 'by word':words.byWord, replace:words.replaceButton,
        'replace all':words.replaceAll, close:words.close
      }});
      for (const event of ['keyup','pointerup']) views.addEventListener(event, updatePosition);
      const showDialog = (dialog, submit) => {
        dialog.querySelector('form').onsubmit = event => { event.preventDefault(); dialog.close(); submit(); };
        dialog.querySelector('[data-editor-dialog-cancel]').onclick = () => dialog.close();
        dialog.showModal();
      };
      macros = window.asuMacros.mountMacros({getView:activeView, getDocument:() => current,
        ensureEditing:editView, showDialog,
        confirm:async (title, message, accept, run) => { if (await window.aiwConfirm(message,{title,acceptLabel:accept,danger:true})) run(); }});
      window.asuCommands.mountCommandPalette({launcher:paletteButton,quickLauncher:quickButton,
        commands:() => [...Object.entries(actions).map(([key,run]) => ({label:t(key),category:t('desktop.editor'),run})),...macros.commands()],
        documents:() => [...documents.values()].map(file => ({label:title(file),detail:file.path,category:t('editor.openFiles'),run:() => select(file)})),
        recentDocuments:() => [...documents.values()].map(file => ({label:title(file),detail:file.path,category:t('editor.openFiles'),run:() => select(file)}))
          .concat(recent.filter(path => !find(path)).map(path => ({label:basename(path),detail:path,category:t('editor.recentFiles'),run:() => open(path)}))),
        refreshRecentFiles:() => Promise.resolve(), searchDocument:search
      });
    }).catch(error => { initialization = null; throw error; });

    async function open(path) {
      const ticket = ++navigation;
      panel.hidden = false;
      desktop.open(panel,{title:'desktop.editor',icon:'tasks',maxWidth:1250,
        beforeClose:() => saving() ? false : !unsaved() || window.aiwConfirm('desktop.discard'),
        onClose:() => {
          macros?.beforeSwitch(null,true);
          clearTimeout(outlineTimer);
          diffView?.destroy();
          diffView = null;
          previewObserver?.();
          previewObserver = null;
          cherryFile = null;
          if (cherry) window.aiwMarkdown.destroyEditor(markdown);
          cherry = null;
          markdown.hidden = true;
          navigation++;
          panel.hidden = true;
          dismissMenu();
          documents.clear();
          current = null;
        }
      });
      try {
        await mount();
        if (panel.hidden || navigation !== ticket) return;
        if (!path) { if (!current) addBlank(); else editView(); return; }
        if (find(path)) { select(find(path)); return; }
        status.textContent = 'desktop.loading';
        const data = await request('/files/text'+query(path));
        if (!panel.hidden && navigation === ticket) select(find(path) || add(path,data));
      } catch (error) {
        if (!panel.hidden && navigation === ticket) {
          if (controller && !current) addBlank();
          failure(status,error);
        }
      }
    }
    return {open};
  };
})();
