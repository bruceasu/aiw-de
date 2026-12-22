(() => {
  const t = (key, values) => window.aiwI18n.format(key, values);
  const byId = id => document.getElementById(id);
  const storageKey = 'aiw.desktop.editor.macros';
  const maxSteps = 500;
  const maxDocumentLength = 2 * 1024 * 1024;

  function mountMacros({getView, getDocument, ensureEditing, showDialog, confirm, textPlugins = []}) {
    const tools = [...window.asuTextTools.createTools(), ...textPlugins];
    const toolMap = new Map(tools.map(tool => [tool.id, tool]));
    const toolDialog = byId('text-tools-dialog'), action = byId('text-tool-action');
    const option = byId('text-tool-parameter'), value = byId('text-tool-value'), choice = byId('text-tool-choice');
    const manager = byId('macro-dialog'), list = byId('macro-list'), name = byId('macro-name');
    const repeat = byId('macro-repeat'), status = byId('macro-status');
    let named = [];
    let last = [];
    let recording;
    let playing = false;
    let applying = false;

    try {
      const saved = JSON.parse(localStorage.getItem(storageKey));
      if (Array.isArray(saved?.named)) named = saved.named.filter(item => typeof item?.id === 'string' && typeof item.name === 'string' && validSteps(item.steps));
      if (validSteps(saved?.last)) last = saved.last;
    } catch {}

    function validSteps(steps) {
      return Array.isArray(steps) && steps.length <= maxSteps && steps.every(step => step && ['edit', 'move', 'tool'].includes(step.type));
    }

    function report(message) {
      status.textContent = message;
      status.hidden = !message;
    }

    function save() {
      try { localStorage.setItem(storageKey, JSON.stringify({named, last})); }
      catch { report(t('editor.macro.storage-failed')); }
    }

    function controls() {
      byId('macro-record').disabled = Boolean(recording) || playing || applying;
      byId('macro-stop').disabled = !recording || applying;
      byId('macro-play-last').disabled = !last.length || Boolean(recording) || playing || applying;
      byId('macro-manage').disabled = Boolean(recording) || playing || applying;
      byId('open-text-tools').disabled = playing || applying;
      status.classList.toggle('macro-recording', Boolean(recording));
    }

    function addStep(step) {
      if (!recording) return;
      if (recording.steps.length >= maxSteps) {
        finish(t('editor.macro.recording-limit'));
        return;
      }
      recording.steps.push(step);
    }

    function movement(doc, origin, target, key) {
      const source = doc.lineAt(origin), destination = doc.lineAt(target);
      const col = origin - source.from;
      const destinationCol = target - destination.from;
      const lines = destination.number - source.number;
      if ((key?.key === 'Home' || key?.key === 'End') && (key.ctrlKey || key.metaKey)) {
        return {documentEdge:key.key === 'Home' ? 'start' : 'end'};
      }
      if (key?.key === 'ArrowLeft' || key?.key === 'ArrowRight') return {offset:target - origin};
      if (lines && destinationCol === Math.min(col, destination.length)) return {lines, keepColumn:true};
      if (target === destination.from) return {lines, edge:'start'};
      if (target === destination.to) return {lines, edge:'end'};
      return lines ? {lines, column:destinationCol} : {lines, delta:target - origin};
    }

    function resolveMovement(doc, origin, step) {
      if (step.documentEdge) return step.documentEdge === 'start' ? 0 : doc.length;
      if (Number.isInteger(step.offset)) return Math.max(0, Math.min(doc.length, origin + step.offset));
      const source = doc.lineAt(origin);
      const destination = doc.line(Math.max(1, Math.min(doc.lines, source.number + step.lines)));
      if (step.edge === 'start') return destination.from;
      if (step.edge === 'end') return destination.to;
      const col = origin - source.from;
      const nextCol = step.keepColumn ? col : step.column ?? col + step.delta;
      return destination.from + Math.max(0, Math.min(destination.length, nextCol));
    }

    function editStep(before, after, changes, mappedHead) {
      const selection = before.selection.main;
      const next = after.selection.main;
      const replace = changes.length === 1 && changes[0].from === selection.from && changes[0].to === selection.to;
      const origin = replace ? changes[0].from + changes[0].insert.length : mappedHead;
      return {
        type:'edit', replace,
        changes:changes.map(change => ({from:change.from - selection.head, to:change.to - selection.head, insert:change.insert})),
        anchor:next.anchor - origin, head:next.head - origin,
      };
    }

    function recordTransaction(transaction) {
      if (transaction.isUserEvent('input.transform')) return;
      const before = transaction.startState;
      const after = transaction.state;
      if (before.selection.ranges.length !== 1 || after.selection.ranges.length !== 1 ||
          transaction.isUserEvent('undo') || transaction.isUserEvent('redo')) {
        cancelRecording(t('editor.macro.unsupported-recording'));
        return;
      }
      if (transaction.docChanged) {
        const changes = [];
        transaction.changes.iterChanges((from, to, _start, _end, inserted) => {
          changes.push({from, to, insert:inserted.toString()});
        });
        addStep(editStep(before, after, changes, transaction.changes.mapPos(before.selection.main.head, 1)));
      } else if (transaction.selection && !before.selection.eq(after.selection)) {
        const origin = before.selection.main.head;
        const next = after.selection.main;
        const key = recording.key;
        if (key?.key.toLowerCase() === 'a' && (key.ctrlKey || key.metaKey) && next.from === 0 && next.to === after.doc.length) {
          addStep({type:'move', anchor:{documentEdge:'start'}, head:{documentEdge:'end'}});
          return;
        }
        addStep({
          type:'move', head:movement(before.doc, origin, next.head, key),
          anchor:next.empty ? null : next.anchor === before.selection.main.anchor ? 'keep' : movement(before.doc, origin, next.anchor),
        });
      }
    }

    function finishComposition() {
      const before = recording?.composition;
      if (!before) return;
      recording.composition = undefined;
      const after = recording.view.state;
      if (before.doc.eq(after.doc)) return;
      const oldText = before.doc.toString(), newText = after.doc.toString();
      let start = Math.min(before.selection.main.from, oldText.length, newText.length);
      for (let i = 0; i < start; i++) {
        if (oldText[i] !== newText[i]) { start = i; break; }
      }
      let oldEnd = oldText.length, newEnd = newText.length;
      while (oldEnd > before.selection.main.to && newEnd > start && oldText[oldEnd - 1] === newText[newEnd - 1]) {
        oldEnd--; newEnd--;
      }
      addStep(editStep(before, after, [{from:start, to:oldEnd, insert:newText.slice(start, newEnd)}], newEnd));
    }

    function start() {
      if (recording || playing || applying) return;
      const view = ensureEditing();
      if (view.state.selection.ranges.length !== 1) {
        report(t('editor.macro.single-cursor'));
        return;
      }
      const previous = view.dispatchTransactions;
      const record = {view, document:getDocument(), steps:[], previous};
      record.compositionStart = () => { if (!record.composition) record.composition = view.state; };
      record.compositionEnd = () => queueMicrotask(() => { if (recording === record) finishComposition(); });
      record.keydown = event => {
        record.key = event;
        queueMicrotask(() => { if (record.key === event) record.key = undefined; });
      };
      view.dom.addEventListener('compositionstart', record.compositionStart, true);
      view.dom.addEventListener('compositionend', record.compositionEnd, true);
      view.dom.addEventListener('keydown', record.keydown, true);
      view.dispatchTransactions = (transactions, source) => {
        previous.call(view, transactions, source);
        if (recording !== record || record.composition || getDocument() !== record.document) return;
        for (const transaction of transactions) {
          if (!recording) break;
          recordTransaction(transaction);
        }
      };
      recording = record;
      report(t('editor.macro.recording'));
      controls();
    }

    function detach() {
      const {view, previous, compositionStart, compositionEnd, keydown} = recording;
      view.dispatchTransactions = previous;
      view.dom.removeEventListener('compositionstart', compositionStart, true);
      view.dom.removeEventListener('compositionend', compositionEnd, true);
      view.dom.removeEventListener('keydown', keydown, true);
      recording = undefined;
      controls();
    }

    function finish(message) {
      if (!recording) return;
      finishComposition();
      if (!recording) return;
      const steps = recording.steps;
      detach();
      if (steps.length) {
        last = steps;
        report(typeof message === 'string' ? message : t('editor.macro.recorded', {count:steps.length}));
        save();
      } else report(t('editor.macro.recording-empty'));
      controls();
    }

    function cancelRecording(message) {
      detach();
      report(message);
    }

    function beforeSwitch(next, changesView) {
      if (recording && (changesView || next !== recording.document)) finish(t('editor.macro.recording-held'));
    }

    function assertCurrent(view, initial, document) {
      if (getDocument() !== document || getView() !== view || view.state.doc !== initial.doc || !view.state.selection.eq(initial.selection)) {
        throw Error(t('editor.macro.selection-changed'));
      }
    }

    async function transform(state, toolID, parameter, tabSize) {
      const tool = toolMap.get(toolID);
      if (!tool) throw Error(t('editor.macro.tool-unavailable'));
      const selection = state.selection.main;
      const from = selection.empty ? 0 : selection.from;
      const to = selection.empty ? state.doc.length : selection.to;
      const text = state.doc.sliceString(from, to);
      const insert = await tool.transform(text, parameter, tabSize);
      if (typeof insert !== 'string' || state.doc.length - (to - from) + insert.length > maxDocumentLength) {
        throw Error(t('editor.macro.size-limit'));
      }
      if (insert === text) return {};
      const end = from + insert.length;
      return {
        changes:{from, to, insert},
        selection:selection.empty ? {anchor:Math.min(selection.head, end)} : {anchor:from, head:end},
      };
    }

    async function runTool(id, parameter) {
      if (playing || applying) return;
      const view = ensureEditing(), initial = view.state, document = getDocument();
      if (initial.selection.ranges.length !== 1) {
        report(t('editor.macro.single-tool-selection'));
        return;
      }
      applying = true;
      controls();
      try {
        const change = await transform(initial, id, parameter, initial.tabSize);
        assertCurrent(view, initial, document);
        if (change.changes) {
          const expected = initial.changes(change.changes).apply(initial.doc);
          view.dispatch({...change, userEvent:'input.transform', scrollIntoView:true});
          if (!view.state.doc.eq(expected)) throw Error(t('editor.macro.edit-rejected'));
        }
        if (recording) addStep({type:'tool', id, parameter});
        report(recording ? t('editor.macro.recording') : t('editor.macro.tool-done'));
      } catch (error) { report(t('editor.macro.tool-failed', {error:error.message})); }
      finally { applying = false; controls(); }
    }

    function replayEdit(state, step) {
      const selection = state.selection.main;
      const clamp = position => Math.max(0, Math.min(state.doc.length, position));
      const changes = step.replace ? [{from:selection.from, to:selection.to, insert:step.changes[0].insert}] :
        step.changes.map(change => ({from:clamp(selection.head + change.from), to:clamp(selection.head + change.to), insert:change.insert}));
      const set = state.changes(changes);
      if (set.newLength > maxDocumentLength) throw Error(t('editor.macro.result-too-large'));
      const origin = step.replace ? selection.from + changes[0].insert.length : set.mapPos(selection.head, 1);
      const limit = offset => Math.max(0, Math.min(set.newLength, origin + offset));
      return {changes:set, selection:{anchor:limit(step.anchor), head:limit(step.head)}};
    }

    async function replay(steps, count = 1) {
      if (!steps.length || recording || playing || applying) return;
      if (!Number.isInteger(count) || count < 1 || count > 100 || count * steps.length > 5000) {
        report(t('editor.macro.replay-limit'));
        return;
      }
      const view = ensureEditing(), initial = view.state, document = getDocument();
      if (initial.selection.ranges.length !== 1) {
        report(t('editor.macro.single-macro-selection'));
        return;
      }
      // Build and validate the result off-screen. Commit the sequence as one undoable transaction.
      let stage = initial.constructor.create({doc:initial.doc, selection:initial.selection});
      let edits = initial.changes([]);
      let completed = 0;
      playing = true;
      controls();
      report(t('editor.macro.replaying'));
      try {
        for (let n = 0; n < count; n++) {
          for (const step of steps) {
            let spec;
            switch (step.type) {
              case 'tool': spec = await transform(stage, step.id, step.parameter, initial.tabSize); break;
              case 'edit': spec = replayEdit(stage, step); break;
              case 'move': {
                const selection = stage.selection.main;
                const head = resolveMovement(stage.doc, selection.head, step.head);
                const anchor = step.anchor === 'keep' ? selection.anchor : step.anchor ? resolveMovement(stage.doc, selection.head, step.anchor) : head;
                spec = {selection:{anchor, head}};
                break;
              }
              default: throw Error(t('editor.macro.step-unknown'));
            }
            const transaction = stage.update(spec);
            if (transaction.docChanged) edits = edits.compose(transaction.changes);
            stage = transaction.state;
            if (++completed % 50 === 0) await new Promise(resolve => setTimeout(resolve, 0));
            assertCurrent(view, initial, document);
          }
        }
        view.dispatch({changes:edits, selection:stage.selection, userEvent:'input.macro', scrollIntoView:true});
        if (!view.state.doc.eq(stage.doc)) throw Error(t('editor.macro.edit-rejected'));
        report(t('editor.macro.replayed', {count}));
      } catch (error) { report(t('editor.macro.replay-failed', {error:error.message})); }
      finally { playing = false; controls(); }
    }

    function showTool(id) {
      if (applying || playing) return;
      if (id && !toolMap.get(id).option) { runTool(id); return; }
      if (id) action.value = id;
      updateParameter();
      showDialog(toolDialog, () => runTool(action.value, choice.hidden ? value.value : choice.value));
    }

    function updateParameter() {
      const parameter = toolMap.get(action.value).option;
      option.hidden = !parameter;
      value.hidden = !parameter || Boolean(parameter.choices);
      choice.hidden = !parameter?.choices;
      option.querySelector('span').textContent = parameter ? t(parameter.label) : '';
      value.value = parameter?.value || '';
      choice.replaceChildren(...Object.entries(parameter?.choices || {}).map(([id, title]) => new Option(t(title), id)));
      byId('text-tool-scope').textContent = getView().state.selection.main.empty ? t('editor.macro.whole-file') : t('editor.macro.selection-only');
    }

    function updateManager(selected = list.value) {
      list.replaceChildren(...(last.length ? [new Option(t('editor.macro.last-recording'), 'last')] : []), ...named.map(macro => new Option(macro.name, macro.id)));
      if ([...list.options].some(item => item.value === selected)) list.value = selected;
      const macro = named.find(item => item.id === list.value);
      name.value = macro?.name || '';
      byId('macro-play').disabled = !list.value;
      byId('macro-save').disabled = !list.value;
      byId('macro-remove').disabled = !macro;
    }

    const selectedSteps = () => list.value === 'last' ? last : named.find(item => item.id === list.value)?.steps;
    byId('macro-manage').onclick = () => {
      updateManager();
      showDialog(manager, () => replay(selectedSteps() || [], Number(repeat.value)));
    };
    list.onchange = () => updateManager();
    byId('macro-save').onclick = () => {
      const title = name.value.trim();
      if (!title) { name.focus(); report(t('editor.macro.enter-name')); return; }
      const macro = named.find(item => item.id === list.value);
      const id = macro?.id || crypto.randomUUID();
      if (macro) macro.name = title;
      else named.push({id, name:title, steps:selectedSteps()});
      save();
      updateManager(id);
    };
    byId('macro-remove').onclick = () => {
      const macro = named.find(item => item.id === list.value);
      if (!macro) return;
      manager.close();
      confirm(t('editor.macro.delete-macro'), t('editor.macro.delete-recording', {name:macro.name}), t('editor.macro.delete'), () => {
        named = named.filter(item => item !== macro);
        save();
      });
    };
    byId('macro-record').onclick = start;
    byId('macro-stop').onclick = () => finish();
    byId('macro-play-last').onclick = () => replay(last);
    byId('open-text-tools').onclick = () => showTool();
    function toolLabels() {
      const selected = action.value;
      action.replaceChildren(...tools.map(tool => new Option(t(tool.label), tool.id)));
      if (toolMap.has(selected)) action.value = selected;
      if (toolDialog.open) updateParameter();
    }
    toolLabels();
    window.addEventListener('aiw:locale-changed', toolLabels);
    action.onchange = updateParameter;
    controls();

    return {
      beforeSwitch,
      commands: (all = false) => !all && (playing || applying) ? [] : [
        ...tools.map(tool => ({id:"text-tool." + tool.id, label:t(tool.label), category:t('editor.macro.text-tools'), keywords:tool.keywords, run:() => showTool(tool.id)})),
        ...(all || !recording ? named.map(macro => ({id:"macro." + macro.id, label:macro.name, category:'Macro', keywords:'replay 巨集 重播', run:() => replay(macro.steps)})) : []),
      ],
    };
  }

  window.asuMacros = {mountMacros};
})();
