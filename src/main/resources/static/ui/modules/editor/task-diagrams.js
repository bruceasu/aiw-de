(() => {
  const $ = id => document.getElementById(id);
  const dialog = $('task-diagram-dialog'), picker = $('task-diagram-block');
  const container = $('task-diagram-frame'), status = $('task-diagram-status');
  const open = $('task-diagram-open'), apply = $('task-diagram-apply');
  const mermaidTemplates = {
    flowchart: 'flowchart LR\n  A[开始] --> B[完成]',
    sequence: 'sequenceDiagram\n  participant A as 请求方\n  participant B as 服务\n  A->>B: 提交请求\n  B-->>A: 返回结果',
    state: 'stateDiagram-v2\n  [*] --> Pending\n  Pending --> Complete: 确认\n  Complete --> [*]',
    class: 'classDiagram\n  class Order {\n    +String id\n  }\n  class Item {\n    +String name\n  }\n  Order "1" *-- "*" Item',
    er: 'erDiagram\n  CUSTOMER ||--o{ ORDER : places\n  CUSTOMER {\n    string id PK\n  }\n  ORDER {\n    string id PK\n  }',
    architecture: 'architecture-beta\n  service api(server)[API]\n  service db(database)[Database]\n  api:R -- L:db',
    gantt: 'gantt\n  dateFormat YYYY-MM-DD\n  section 实施\n  开始 :a, 2026-01-01, 2d\n  验收 :after a, 1d',
    mindmap: 'mindmap\n  root((项目))\n    目标\n    交付'
  };

  const sample = 'flowchart LR\n  A[开始] --> B[完成]';
  let frame, timeout, phase, baseline, selected, draft;

  function diagrams(markdown) {
    const blocks = [];
    let fence = null, offset = 0;
    for (const line of markdown.split('\n')) {
      const match = /^( {0,3})(\x60{3,}|~{3,})(.*)$/.exec(line);
      if (match) {
        const [, indent, marks, info] = match;
        if (!fence && (marks[0] !== '\x60' || !info.includes('\x60'))) {
          fence = {indent, marks, mermaid: /^mermaid(?:\s|$)/i.test(info.trim()), start: offset + line.length + 1};
        } else if (fence && marks[0] === fence.marks[0] && marks.length >= fence.marks.length && !info.trim()) {
          if (fence.mermaid) {
            const code = markdown.slice(fence.start, offset).replace(/\n$/, '').split('\n')
              .map(text => text.startsWith(fence.indent) ? text.slice(fence.indent.length) : text).join('\n');
            blocks.push({...fence, end: offset, code});
          }
          fence = null;
        }
      }
      offset += line.length + 1;
    }
    return {blocks, incomplete: !!fence};
  }

  function archyneFrame(title) {
    const url = new URL('/ui/vendor/archyne/index.html', location.origin);
    url.searchParams.set('embed', '1');
    url.searchParams.set('origin', location.origin);
    const embedded = document.createElement('iframe');
    embedded.title = title;
    embedded.setAttribute('sandbox', 'allow-scripts');
    embedded.referrerPolicy = 'no-referrer';
    embedded.src = url.href;
    return embedded;
  }

  function message(payload) {
    frame.contentWindow.postMessage(payload, '*');
  }

  function clearFrame() {
    clearTimeout(timeout);
    phase = null;
    apply.disabled = true;
    frame?.remove();
    frame = null;
  }

  function waitForReply(text, action) {
    clearTimeout(timeout);
    status.textContent = text;
    timeout = setTimeout(action, 15000);
  }

  open.onclick = () => {
    clearFrame();
    selected = draft.blocks[Number(picker.value)];
    frame = archyneFrame('Archyne Mermaid 编辑画布');
    phase = 'starting';
    waitForReply('正在打开画布…', () => {
      clearFrame();
      status.textContent = '画布未能启动，请重新打开。';
    });
    container.append(frame);
  };

  picker.onchange = () => {
    clearFrame();
    status.textContent = '点击「打开图块」继续。';
  };

  function replaceBlock(code) {
    if (!selected) {
      const fence = '\x60\x60\x60';
      return draft.markdown + (draft.markdown ? (draft.markdown.endsWith('\n') ? '\n' : '\n\n') : '')
        + fence + 'mermaid\n' + code + '\n' + fence + '\n';
    }
    const indented = code.split('\n').map(line => selected.indent + line).join('\n');
    return draft.markdown.slice(0, selected.start) + indented + '\n' + draft.markdown.slice(selected.end);
  }

  window.addEventListener('message', event => {
    if (!dialog.open || !frame || event.source !== frame.contentWindow || event.origin !== 'null') return;
    const result = event.data;
    if (result?.type === 'ready' && phase === 'starting') {
      phase = 'loading';
      message({type:'load', code:selected?.code.trim() ? selected.code : sample});
      return;
    }
    if (result?.type === 'loaded' && phase === 'loading') {
      phase = 'baseline';
      message({type:'getCode'});
      return;
    }
    if (result?.type === 'error') {
      clearTimeout(timeout);
      status.textContent = typeof result.message === 'string' ? result.message : '画布无法读取此图块。';
      if (phase === 'saving') { phase = 'ready'; apply.disabled = false; }
      return;
    }
    if (result?.type !== 'code' || typeof result.code !== 'string') return;
    if (phase === 'baseline') {
      clearTimeout(timeout);
      baseline = result.code;
      phase = 'ready';
      apply.disabled = false;
      status.textContent = '';
      return;
    }
    if (phase !== 'saving') return;
    clearTimeout(timeout);
    try {
      if (!selected || result.code !== baseline) {
        const code = result.code.trimEnd();
        const fence = selected?.marks || '\x60\x60\x60';
        if (!code.trim() || new RegExp('^ {0,3}' + fence[0] + '{' + fence.length + ',}[ \\t]*$', 'm').test(code)) {
          throw Error('图码为空或包含会截断此 Mermaid 图块的围栏。');
        }
        draft.write(replaceBlock(code));
      }
      dialog.close();
    } catch (error) {
      phase = 'ready';
      apply.disabled = false;
      status.textContent = error.message;
    }
  });

  apply.onclick = () => {
    if (phase !== 'ready' || !draft?.write) return;
    phase = 'saving';
    apply.disabled = true;
    waitForReply('正在读取图码…', () => {
      phase = 'ready';
      apply.disabled = false;
      status.textContent = '读取图码超时，请重试。';
    });
    message({type:'getCode'});
  };
  $('task-diagram-close').onclick = () => dialog.close();
  dialog.addEventListener('close', () => {
    clearFrame();
    draft = null;
  });

  const previews = new Map();
  const diagramCode = new WeakMap();
  const manualLayout = /^\s*%%\s*graph:(?:positions|waypoints|edges)\s+\{/m;

  function showLayoutFailure(figure) {
    const message = figure.querySelector('.task-archyne-layout-note span');
    if (message) message.textContent = '手动布局预览未能生成。请打开 Archyne 查看原来位置。';
  }
  const pending = [];
  let rendering = false;

  function exportPreview(code) {
    return new Promise(resolve => {
      const embedded = archyneFrame('生成 Mermaid 图形预览');
      embedded.className = 'task-archyne-renderer';
      embedded.setAttribute('aria-hidden', 'true');
      embedded.tabIndex = -1;
      let phase = 'starting';
      const timer = setTimeout(() => finish(null), 12000);
      function finish(url) {
        clearTimeout(timer);
        window.removeEventListener('message', receive);
        embedded.remove();
        resolve(url);
      }
      function receive(event) {
        if (event.origin !== 'null' || event.source !== embedded.contentWindow) return;
        const data = event.data;
        if (data?.type === 'ready' && phase === 'starting') {
          phase = 'loading';
          embedded.contentWindow.postMessage({type:'load',code}, '*');
        } else if (data?.type === 'loaded' && phase === 'loading') {
          phase = 'exporting';
          embedded.contentWindow.postMessage({
            type:'export', options:{format:'svg', source:'canvas', background:'light'}
          }, '*');
        } else if (data?.type === 'exported' && phase === 'exporting') {
          const url = data.dataUrl;
          finish(typeof url === 'string' && url.length <= 2_000_000
            && /^data:image\/(?:svg\+xml|png)[;,]/i.test(url) ? url : null);
        } else if (data?.type === 'error') finish(null);
      }
      window.addEventListener('message', receive);
      document.body.append(embedded);
    });
  }

  async function renderPreviews() {
    if (rendering) return;
    rendering = true;
    while (pending.length) {
      const {figure, code} = pending.shift();
      if (!figure.isConnected || diagramCode.get(figure) !== code) continue;
      if (!previews.has(code)) {
        const url = await exportPreview(code);
        if (previews.size >= 10) previews.delete(previews.keys().next().value);
        previews.set(code, url);
      }
      const url = previews.get(code);
      if (!figure.isConnected || diagramCode.get(figure) !== code) continue;
      if (!url) {
        showLayoutFailure(figure);
        continue;
      }
      const image = new Image();
      image.className = 'task-archyne-preview';
      image.alt = 'Archyne Mermaid 预览';
      image.onload = () => {
        if (diagramCode.get(figure) === code) figure.classList.add('task-archyne-ready');
      };
      image.onerror = () => {
        if (diagramCode.get(figure) === code) showLayoutFailure(figure);
        image.remove();
      };
      image.src = url;
      figure.append(image);
    }
    rendering = false;
  }

  const visible = new IntersectionObserver(entries => {
    for (const entry of entries) {
      if (!entry.isIntersecting) continue;
      visible.unobserve(entry.target);
      const code = diagramCode.get(entry.target);
      if (code) pending.push({figure:entry.target, code});
    }
    renderPreviews();
  });

  window.aiwTaskDiagram = {
    templates: mermaidTemplates,
    observePreview(container, openInCanvas) {
      const observed = new Set();
      const scan = () => {
        for (const figure of observed) {
          if (container.contains(figure)) continue;
          visible.unobserve(figure);
          observed.delete(figure);
        }
        for (const figure of container.querySelectorAll('figure[data-type=mermaid]')) {
          const code = figure.querySelector('[data-mode=source] code')?.textContent.trim();
          if (!code || diagramCode.get(figure) === code) continue;
          diagramCode.set(figure, code);
          figure.querySelector('.task-archyne-preview')?.remove();
          figure.querySelector('.task-archyne-layout-note')?.remove();
          figure.classList.remove('task-archyne-ready');
          const positioned = manualLayout.test(code);
          figure.classList.toggle('task-archyne-manual', positioned);
          if (positioned) {
            const note = document.createElement('div');
            note.className = 'task-archyne-layout-note';
            const message = document.createElement('span');
            message.textContent = '正在载入 Archyne 手动布局…';
            const openCanvas = document.createElement('button');
            openCanvas.type = 'button';
            openCanvas.className = 'btn ghost';
            openCanvas.textContent = '在 Archyne 打开';
            openCanvas.onclick = () => openInCanvas(code);
            note.append(message, openCanvas);
            figure.append(note);
          }
          observed.add(figure);
          visible.unobserve(figure);
          visible.observe(figure);
        }
      };
      const observer = new MutationObserver(scan);
      observer.observe(container, {childList:true, subtree:true});
      scan();
      return () => {
        observer.disconnect();
        for (const figure of observed) visible.unobserve(figure);
        observed.clear();
      };
    },
    open(markdown, write, code) {
      const {blocks, incomplete} = diagrams(markdown);
      draft = {markdown, write, blocks};
      picker.replaceChildren(...blocks.map(({code}, index) =>
        new Option((index + 1) + '. ' + (code.trim().split('\n')[0] || '空白图块').slice(0, 65), String(index))));
      apply.hidden = !write;
      if (write && !incomplete) picker.add(new Option('新建 Mermaid 图', String(blocks.length)));
      open.disabled = !picker.options.length;
      status.textContent = incomplete ? '草稿中有未闭合的代码围栏。补全后才能新建图块。'
        : '选择一个 Mermaid 图块。';
      dialog.showModal();
      const matches = code ? blocks.flatMap((block, index) => block.code.trim() === code ? [index] : []) : [];
      if (matches.length === 1) {
        picker.value = String(matches[0]);
        open.click();
      } else if (!code && !incomplete && blocks.length <= 1) open.click();
    }
  };
})();
