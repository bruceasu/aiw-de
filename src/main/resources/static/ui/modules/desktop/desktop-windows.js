(() => {
  const tray = document.querySelector('[data-desktop-windows]');
  if (!tray) return;
  const menu = document.querySelector('[data-desktop-menu]');
  const menuBar = tray.closest('.desktop-menu-bar');
  const layer = document.createElement('div');
  layer.className = 'desktop-window-layer';
  document.body.append(layer);
  const windows = new Map();
  const compact = matchMedia('(max-width: 760px)');
  const translate = text => window.aiwI18n?.t(text) || text;
  let nextId = 0, stacking = 0, active = null;

  new ResizeObserver(() => {
    document.documentElement.style.setProperty('--desktop-top', `${Math.ceil(menuBar.getBoundingClientRect().height)}px`);
  }).observe(menuBar);

  function label(button, text) {
    button.setAttribute('aria-label', translate(text));
    button.title = translate(text);
  }

  function button(text, symbol, action) {
    const control = document.createElement('button');
    control.type = 'button';
    control.textContent = symbol;
    label(control, text);
    control.addEventListener('click', action);
    return control;
  }

  function updateTaskbar() {
    for (const entry of windows.values()) {
      if (!entry.task) continue;
      entry.task.setAttribute('aria-pressed', String(entry === active));
      entry.task.dataset.minimized = String(!entry.host.open);
    }
    window.dispatchEvent(new CustomEvent('aiw:desktop-windows', {detail: Boolean(active)}));
  }

  function activate(entry) {
    if (entry === active) return;
    active = entry;
    entry.host.style.zIndex = String(++stacking);
    updateTaskbar();
  }

  function pickActive() {
    active = [...windows.values()].filter(entry => entry.host.open)
      .sort((left, right) => Number(right.host.style.zIndex) - Number(left.host.style.zIndex))[0] || null;
    updateTaskbar();
  }

  function close(content) {
    const entry = windows.get(content);
    if (!entry) return;
    windows.delete(content);
    entry.lifecycle.abort();
    entry.task?.remove();
    entry.anchor.replaceWith(content);
    entry.host.close();
    entry.box.close(true);
    entry.host.remove();
    const wasActive = active === entry;
    if (wasActive) pickActive();
    if (wasActive && active) active.title.focus({preventScroll: true});
    else if (wasActive && entry.trigger?.isConnected && entry.trigger.getClientRects().length)
      entry.trigger.focus({preventScroll: true});
    entry.options.onClose?.();
  }

  function show(entry) {
    const restoring = entry.minimized;
    entry.minimized = false;
    menu.open = false;
    if (!entry.host.open) entry.host.show();
    entry.box.show();
    entry.box.focus();
    activate(entry);
    (entry.options.focus || entry.title).focus({ preventScroll: true });
    if (restoring) entry.options.onRestore?.();
  }

  function labelTask(entry) {
    if (!entry.task) return;
    const caption = entry.options.recordTitle ? entry.box.title : translate(entry.box.title);
    entry.task.textContent = caption;
    entry.task.setAttribute('aria-label', caption);
    entry.task.title = caption;
  }

  function open(content, options = {}) {
    const current = windows.get(content);
    if (current) {
      if (options.title) {
        current.box.setTitle(options.title);
        current.options.recordTitle = options.recordTitle;
        current.title.toggleAttribute('data-i18n-skip', Boolean(options.recordTitle));
        labelTask(current);
      }
      show(current);
      return;
    }

    // Desktop windows share the viewport with the taskbar and Dock. Confirmations remain modal.
    const host = document.createElement('dialog');
    host.className = 'desktop-window-host';
    const anchor = document.createComment('desktop window content');
    const lifecycle = new AbortController();
    const trigger = document.activeElement;
    content.before(anchor);
    layer.append(host);

    let closing = false;
    async function requestClose() {
      if (closing || options.canClose?.() === false) return;
      closing = true;
      try {
        if (await (options.beforeClose ? options.beforeClose() : true)) close(content);
      } finally {
        closing = false;
      }
    }

    const top = Math.ceil(menuBar.getBoundingClientRect().height);
    const workspaceHeight = Math.max(0, innerHeight - top);
    const quake = Boolean(options.quake);
    const height = Math.min(940, Math.floor(workspaceHeight * (quake ? 0.52 : 0.86)));
    const box = new window.WinBox({
      title: options.title,
      root: host,
      class: quake ? ['aiw-window','aiw-quake','no-full','no-move','no-resize','no-max'] : ['aiw-window','no-full'],
      width: quake ? '100%' : '92%',
      height,
      maxwidth: quake ? undefined : options.maxWidth || 900,
      maxheight: 940,
      top,
      header: quake ? 36 : 42,
      x: quake ? 0 : 'center',
      y: quake ? top : top + Math.floor((workspaceHeight - height) / 2),
      onclose(force) {
        if (force) return false;
        void requestClose();
        return true;
      },
      onmaximize() { updateSizeControl(); },
      onrestore() { updateSizeControl(); }
    });

    const frame = host.querySelector('.winbox');
    const title = frame.querySelector('.wb-title');
    title.id = 'desktop-window-' + (++nextId);
    title.tabIndex = -1;
    title.setAttribute('role', 'heading');
    title.setAttribute('aria-level', '2');
    title.toggleAttribute('data-i18n-skip', Boolean(options.recordTitle));
    if (options.icon) title.dataset.consoleIcon = options.icon;
    host.setAttribute('aria-labelledby', title.id);
    if (options.describedBy) host.setAttribute('aria-describedby', options.describedBy);

    const task = quake ? null : button('Restore window', '', () => show(entry));
    host.id = `${title.id}-host`;
    const entry = { box, host, title, options, anchor, trigger, lifecycle, task };
    windows.set(content, entry);
    if (task) {
      task.className = 'desktop-task';
      task.dataset.i18nSkip = '';
      task.setAttribute('aria-controls', host.id);
      if (options.icon) task.dataset.consoleIcon = options.icon;
      labelTask(entry);
      tray.append(task);
    }
    box.body.classList.add('desktop-window-content');
    box.body.append(content);
    host.addEventListener('pointerdown', () => activate(entry));
    host.addEventListener('focusin', () => activate(entry));

    const minimizeLabel = quake ? 'Hide window' : 'Minimize window';
    const minimize = button(minimizeLabel, quake ? '' : '−', () => {
      if (closing || options.canMinimize?.() === false) return;
      entry.minimized = true;
      box.hide();
      host.close();
      pickActive();
      const next = task || active?.title || trigger;
      if (next?.isConnected && next.getClientRects().length) next.focus({preventScroll:true});
    });
    entry.minimize = minimize;
    const maximize = quake ? null : button('Maximize window', '□', () => {
      if (frame.classList.contains('max')) box.restore();
      else box.maximize();
    });
    const dismiss = button('Close window', quake ? '' : '×', () => box.close());
    if (quake) {
      minimize.dataset.consoleIcon = 'quake-hide';
      dismiss.dataset.consoleIcon = 'terminal-close';
      minimize.classList.add('desktop-icon-button');
      dismiss.classList.add('desktop-icon-button');
    }
    frame.querySelector('.wb-control').replaceChildren(...(maximize ? [minimize,maximize,dismiss] : [minimize,dismiss]));

    function updateSizeControl() {
      if (!maximize) return;
      const expanded = frame.classList.contains('max');
      maximize.setAttribute('aria-pressed', String(expanded));
      label(maximize, expanded ? 'Restore window size' : 'Maximize window');
      maximize.textContent = expanded ? '▣' : '□';
    }

    function updateViewportControls() {
      if (quake) return;
      maximize.hidden = compact.matches;
      frame.classList.toggle('no-move', compact.matches);
      frame.classList.toggle('no-resize', compact.matches);
    }
    compact.addEventListener('change', updateViewportControls, { signal: lifecycle.signal });
    updateViewportControls();
    updateSizeControl();

    window.addEventListener('aiw:locale-changed', () => {
      label(minimize, minimizeLabel);
      label(dismiss, 'Close window');
      updateSizeControl();
      labelTask(entry);
    }, { signal: lifecycle.signal });

    title.addEventListener('keydown', event => {
      const offset = { ArrowLeft: [-20, 0], ArrowRight: [20, 0], ArrowUp: [0, -20], ArrowDown: [0, 20] }[event.key];
      if (quake || !event.altKey || !offset || compact.matches || frame.classList.contains('max')) return;
      event.preventDefault();
      const bounds = frame.getBoundingClientRect();
      const x = Math.max(0, Math.min(bounds.left + offset[0], innerWidth - bounds.width));
      const y = Math.max(menuBar.getBoundingClientRect().height, Math.min(bounds.top + offset[1], innerHeight - bounds.height));
      box.move(x, y);
    });
    show(entry);
  }

  document.addEventListener('keydown', event => {
    if (event.key !== 'Escape' || event.defaultPrevented || menu.open || document.querySelector(':modal') || !active) return;
    event.preventDefault();
    active.box.close();
  });

  async function canLeave() {
    for (const entry of windows.values()) {
      if (entry.options.canClose?.() === false) return false;
      if (entry.options.beforeClose && !await entry.options.beforeClose()) return false;
    }
    return true;
  }

  window.aiwDesktopWindow = Object.freeze({
    open, close, canLeave,
    minimize: content => windows.get(content)?.minimize.click(),
    closeAll: () => [...windows.keys()].forEach(close),
    minimizeAll: () => [...windows.values()].filter(entry => entry.host.open).forEach(entry => entry.minimize.click()),
    has: content => windows.has(content),
    visible: content => windows.get(content)?.host.open === true
  });
})();
