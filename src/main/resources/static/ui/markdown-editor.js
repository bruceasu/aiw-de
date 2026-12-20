(() => {
  let markdownLoad;
  function asset(tag, property, url) {
    return new Promise((resolve, reject) => {
      const element = document.createElement(tag);
      if (tag === 'link') element.rel = 'stylesheet';
      element[property] = url;
      element.onload = resolve;
      element.onerror = () => { element.remove(); reject(Error('无法加载 Markdown 编辑器。')); };
      document.head.append(element);
    });
  }
  function loadMarkdown() {
    if (markdownLoad) return markdownLoad;
    const vendor = '/ui/vendor/cherry-0.11.15/';
    markdownLoad = Promise.all([
      asset('link', 'href', vendor + 'cherry-markdown.min.css'),
      asset('script', 'src', vendor + 'cherry-markdown.core.js'),
      asset('script', 'src', vendor + 'cherry-code-block-mermaid-plugin.js'),
      asset('script', 'src', '/ui/vendor/mermaid-12.4.1/mermaid.min.js'),
      asset('script', 'src', '/ui/vendor/katex-0.19.1/katex.min.js').catch(() => null),
      asset('link', 'href', '/ui/vendor/katex-0.19.1/katex.min.css').catch(() => null)
    ]).then(() => {
      window.Cherry.usePlugin(window.CherryCodeBlockMermaidPlugin, {
        mermaid: window.mermaid, securityLevel: 'strict', startOnLoad: false
      });
    });
    return markdownLoad;
  }

  function markdownOptions(readOnly = false) {
    return {
      locale: 'zh_CN',
      themeSettings: {mainTheme:'dark'},
      externals: {katex:window.katex},
      engine: {
        syntax: {
          htmlBlock:false, image:false, mathBlock:{engine:'katex'}, inlineMath:{engine:'katex'},
          codeBlock:{mermaid:{showSourceToolbar:true}, ...(readOnly ? {editCode:false, changeLang:false} : {})}
        },
        ...(readOnly ? {global:{htmlBlackList:'img|audio|video|source|iframe|object|embed'}} : {})
      }
    };
  }

  function mountEditor(rich, value, height, afterChange) {
    return new window.Cherry({
      id: rich.id,
      value,
      ...markdownOptions(),
      editor: {height, defaultModel: 'editOnly'},
      toolbars: {
        toolbar: [
          'undo', 'redo', '|',
          {bold:['bold','italic','underline','strikethrough','sub','sup','ruby','color','size']},
          'header', 'list', 'quote', 'detail', 'panel', 'timeline', '|',
          {insert:['link','hr','br','code','formula','toc','table','graph']}
        ],
        toolbarRight: ['fullScreen','shortcutKey','search'],
        bubble: ['bold','italic','strikethrough','quote'],
        float: ['table','code','graph'],
        toc: false
      },
      callback: {afterChange}
    });
  }

  function addEditorModes(rich, cherry, modes) {
    const toolbar = rich.querySelector('.cherry-toolbar');
    (toolbar?.querySelector('.toolbar-right') || toolbar)?.append(modes);
    modes.hidden = false;
    for (const button of modes.querySelectorAll('[data-mode]')) {
      button.onclick = () => {
        cherry.switchModel(button.dataset.mode);
        if (button.dataset.mode !== 'editOnly') cherry.refreshPreviewer();
        for (const item of modes.querySelectorAll('[data-mode]')) {
          item.setAttribute('aria-pressed', String(item === button));
        }
      };
    }
    return toolbar;
  }

  function preview(container, markdown) {
    const fallback = document.createElement('pre');
    fallback.textContent = markdown;
    fallback.className = 'task-report';
    container.append(fallback);
    const mount = document.createElement('div');
    mount.className = 'task-rich-editor task-markdown-preview';
    let cherry, unobserve, disposed = false;
    loadMarkdown().then(() => {
      if (disposed || !fallback.isConnected) return;
      fallback.after(mount);
      try {
        cherry = new window.Cherry({
          ...markdownOptions(true),
          el: mount,
          value: markdown,
          isPreviewOnly:true,
          editor:{height:'auto', defaultModel:'previewOnly'},
          toolbars:{showToolbar:false, toolbar:[], toolbarRight:[], bubble:false, float:false, toc:false},
          previewer:{enablePreviewerBubble:false}
        });
        unobserve = window.aiwTaskDiagram.observePreview(mount, code => window.aiwTaskDiagram.open(markdown, null, code));
        fallback.remove();
      } catch (error) {
        cherry?.destroy();
        cherry = undefined;
        mount.remove();
        throw error;
      }
    }).catch(() => { /* Keep the original Markdown visible if rendering is unavailable. */ });
    return () => {
      disposed = true;
      unobserve?.();
      cherry?.destroy();
      mount.remove();
      fallback.remove();
    };
  }
  window.aiwMarkdown = {loadMarkdown, mountEditor, addEditorModes, preview};
})();
