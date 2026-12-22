(() => {
  const shell = document.querySelector('.desktop-shell');
  if (!shell) return;
  const clock = document.querySelector('[data-sidebar-clock]');
  if (clock) {
    const date = document.querySelector('[data-sidebar-date]');
    const container = clock.closest('[data-clock-container]');
    let clockPreferences = window.aiwPreferences?.get() || { showTime: true, showDate: true };
    const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
    const pad = value => String(value).padStart(2, '0');
    const updateClock = () => {
      const now = new Date();
      clock.hidden = !clockPreferences.showTime;
      if (date) date.hidden = !clockPreferences.showDate;
      if (container) container.hidden = !clockPreferences.showTime && !clockPreferences.showDate;
      clock.textContent = `${pad(now.getHours())}:${pad(now.getMinutes())}:${pad(now.getSeconds())}`;
      clock.dateTime = now.toISOString();
      clock.title = zone;
      if (date) {
        date.textContent = `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())} · ${zone}`;
        date.title = date.textContent;
      }
    };
    let clockTimer = null;
    const stopClock = () => { clearInterval(clockTimer); clockTimer = null; };
    const startClock = () => {
      updateClock();
      if (!document.hidden && clockTimer === null && (clockPreferences.showTime || clockPreferences.showDate)) clockTimer = setInterval(updateClock, clockPreferences.showTime ? 1000 : 60000);
    };
    document.addEventListener('visibilitychange', () => { if (document.hidden) stopClock(); else startClock(); });
    window.addEventListener('aiw:preferences-changed', event => { clockPreferences = event.detail; stopClock(); startClock(); });
    window.addEventListener('pagehide', stopClock);
    window.addEventListener('pageshow', startClock);
    startClock();
  }
  const menu = shell.querySelector('[data-desktop-menu]');
  const routes = new Map([...menu.querySelectorAll('.desktop-menu-group > a')].map(link => [link.pathname, link]));
  const apps = shell.querySelector('[data-desktop-apps]');
  const dock = shell.querySelector('[data-desktop-dock]');
  const dockLinks = dock.querySelector('[data-dock-links]');
  const dockToggle = dock.querySelector('[data-dock-toggle]');
  const translate = text => window.aiwI18n?.t(text) || text;
  const area = shell.dataset.desktopArea;
  const storageKey = 'aiw.desktop.pages.v2.' + (shell.dataset.desktopUser || '');
  const identifier = /^[A-Za-z0-9][A-Za-z0-9._~-]{0,127}$/;

  function page(input) {
    const url = new URL(input, location.origin);
    if (url.origin !== location.origin) return null;
    let path = url.pathname;
    let section = path;
    let key = path;
    const search = new URLSearchParams();
    if (path === '/ui/tasks' || path === '/ui/direct-tasks' || path.startsWith('/ui/tasks/')) {
      section = '/ui/tasks';
      const id=path.startsWith('/ui/tasks/')?path.slice('/ui/tasks/'.length):null;
      if (id && !identifier.test(id)) return null;
      key = path = section;
      for (const name of ['goalId', 'execution', 'issue']) {
        const value = url.searchParams.get(name);
        if (identifier.test(value || '')) search.set(name, value);
      }
      for (const name of ['q', 'state']) {
        const value = url.searchParams.get(name);
        if (value) search.set(name, value.slice(0, 160));
      }
    } else if (path === '/ui/skills' || path === '/ui/discussions/goal' || path === '/ui/discussions') {
      if (path === '/ui/discussions/goal') section = '/ui/discussions';
      const name = path === '/ui/skills' ? 'skill' : path === '/ui/discussions/goal' ? 'goal' : 'wish';
      const value = url.searchParams.get(name);
      if (identifier.test(value || '')) {
        search.set(name, value);
        const version = url.searchParams.get('version');
        if (name === 'skill' && /^[1-9][0-9]{0,9}$/.test(version || '')) search.set('version', version);
        key += '?' + search;
      }
    }
    if (!routes.has(section)) return null;
    return { key, section, url: path + (search.size ? '?' + search : '') };
  }

  function readPages() {
    try {
      const saved = JSON.parse(sessionStorage.getItem(storageKey) || '[]');
      if (!Array.isArray(saved)) return [];
      const valid = saved.slice(-12).filter(entry => typeof entry?.url === 'string');
      return valid.flatMap(entry => {
        try {
          const route = page(entry.url);
          if (route?.section === '/ui/tasks' && entry.key !== route.key) return [];
          return route ? [{ ...route, scroll: Number.isFinite(entry.scroll) ? entry.scroll : 0 }] : [];
        } catch (_) { return []; }
      });
    } catch (_) { return []; }
  }

  let pages = readPages();
  let active = null;
  let closing = false;
  let restoring = 0;
  let windowActive = false;
  let dockTimer;
  let atBottom = false;
  const save = () => {
    try { sessionStorage.setItem(storageKey, JSON.stringify(pages)); }
    catch (_) { /* Current page links still work when storage is disabled. */ }
  };

  function remember(route) {
    const existing = pages.find(entry => entry.key === route.key);
    if (existing) Object.assign(existing, route);
    else {
      if (pages.length === 12) pages.splice(pages.findIndex(entry=>entry.key!==active),1);
      pages.push({ ...route, scroll: 0 });
    }
  }

  function rememberCurrent(input) {
    const route = page(input);
    if (!route) return;
    remember(route);
    active = route.key;
    save();
    renderApps();
  }

  function renderApps() {
    apps.replaceChildren(...pages.filter(entry => entry.section !== '/ui').map(entry => {
      const source = routes.get(entry.section);
      const item = document.createElement('div');
      item.className = 'desktop-app-task';
      const app = document.createElement('a');
      app.className = 'desktop-task';
      app.href = entry.url;
      app.dataset.consoleIcon = source.dataset.consoleIcon;
      app.textContent = source.textContent;
      if (entry.key === active && !windowActive) app.setAttribute('aria-current', 'page');
      const close = document.createElement('button');
      close.type = 'button';
      close.className = 'desktop-app-close';
      close.textContent = '×';
      close.title = translate('Close app') + ' · ' + app.textContent;
      close.setAttribute('aria-label', close.title);
      close.onclick = async () => {
        if (entry.key === active && !await canLeave()) return;
        pages = pages.filter(page => page.key !== entry.key);
        save();
        if (entry.key === active) location.assign('/ui');
        else {
          renderApps();
          (apps.querySelector('a') || menu.querySelector('summary')).focus();
        }
      };
      item.append(app, close);
      return item;
    }));
  }

  async function canLeave() {
    if (closing) return false;
    closing = true;
    try { return (await window.aiwDesktopWindow?.canLeave()) !== false; }
    finally { closing = false; }
  }

  function canAutoHide() {
    return area !== 'desktop' || windowActive;
  }

  function showDock(visible) {
    dockLinks.hidden = !visible;
    dockToggle.hidden = visible;
    dockToggle.setAttribute('aria-expanded', String(visible));
  }

  function resetDock() {
    clearTimeout(dockTimer);
    atBottom = false;
    showDock(!canAutoHide());
  }

  window.addEventListener('aiw:desktop-windows', event => {
    windowActive = event.detail;
    for (const link of apps.querySelectorAll('.desktop-task')) {
      if (!windowActive && page(link.href)?.key === active) link.setAttribute('aria-current', 'page');
      else link.removeAttribute('aria-current');
    }
    resetDock();
  });
  window.addEventListener('aiw:locale-changed', renderApps);
  document.addEventListener('pointermove', event => {
    if (!canAutoHide() || event.pointerType === 'touch') return;
    const bottom = event.clientY >= innerHeight - 12;
    if (bottom && !atBottom && dockLinks.hidden) {
      dockTimer = setTimeout(() => showDock(true), 3000);
    } else if (!bottom) {
      clearTimeout(dockTimer);
      if (!dock.contains(event.target) && !dockLinks.contains(document.activeElement)) showDock(false);
    }
    atBottom = bottom;
  }, {passive:true});
  document.documentElement.addEventListener('pointerleave', () => {
    if (!dockLinks.contains(document.activeElement)) resetDock();
  });
  dockToggle.addEventListener('click', () => {
    showDock(true);
    dockLinks.querySelector('a').focus();
  });
  dock.addEventListener('focusout', event => {
    if (canAutoHide() && !dock.contains(event.relatedTarget) && !dock.matches(':hover')) resetDock();
  });
  resetDock();

  const currentPage = page(location.href);
  const areaLink = menu.querySelector('.active');
  if (areaLink) areaLink.setAttribute('aria-current', 'page');
  if (currentPage && areaLink?.pathname === currentPage.section) {
    restoring = pages.find(entry => entry.key === currentPage.key)?.scroll || 0;
    rememberCurrent(location.href);
    if (area !== 'tasks' || document.body.dataset.wfTaskPage === 'new') {
      requestAnimationFrame(() => {
        if (restoring) window.scrollTo(0, restoring);
        restoring = 0;
      });
    }
  }

  document.addEventListener('click', async event => {
    if (menu.open && !menu.contains(event.target)) menu.open = false;
    const link = event.target.closest('[data-desktop-home],[data-desktop-apps] a,[data-dock-links] a,[data-desktop-menu] a');
    if (!link || event.defaultPrevented || event.button !== 0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
    if (link.hasAttribute('data-desktop-home')) {
      event.preventDefault();
      await returnHome();
      return;
    }
    if (!routes.has(link.pathname)) return;
    const saved = pages.find(entry => entry.section === link.pathname);
    const next = apps.contains(link) ? link.href : saved?.url || link.href;
    event.preventDefault();
    if (new URL(next, location.origin).href === location.href) return;
    if (await canLeave()) location.assign(next);
  });
  menu.addEventListener('keydown', event => {
    if (event.key !== 'Escape' || !menu.open) return;
    event.preventDefault();
    menu.open = false;
    menu.querySelector('summary').focus();
  });
  window.addEventListener('aiw:desktop-location', () => {
    // The Wish Pool clears its detail selection in place when the window closes.
    if (page(location.href)?.key === '/ui/discussions/goal' && active?.startsWith('/ui/discussions/goal?goal=')) {
      pages = pages.filter(entry => entry.key !== active);
    }
    rememberCurrent(location.href);
  });
  window.addEventListener('aiw:desktop-content', () => {
    if (restoring) {
      window.scrollTo(0, restoring);
      restoring = 0;
    }
  });
  window.addEventListener('pagehide', () => {
    if (closing) return;
    const entry = pages.find(item => item.key === active);
    if (entry) {
      entry.scroll = window.scrollY;
      save();
    }
  });
  window.addEventListener('pageshow', event => {
    if (!event.persisted) return;
    pages = readPages();
    closing = false;
    if (active) rememberCurrent(location.href);
  });
  document.querySelector('form[action$="/ui/logout"]')?.addEventListener('submit', async event => {
    event.preventDefault();
    const form = event.currentTarget;
    if (!await canLeave()) return;
    closing = true;
    pages = [];
    save();
    HTMLFormElement.prototype.submit.call(form);
  });

  const exit = shell.querySelector('[data-desktop-exit]');
  const exited = shell.querySelector('[data-desktop-exited]');
  const fullscreen = shell.querySelector('[data-desktop-fullscreen]');

  async function returnHome() {
    if (area === 'desktop') {
      window.aiwDesktopWindow?.minimizeAll();
      return;
    }
    if (await canLeave()) location.assign('/ui');
  }

  async function toggleFullscreen() {
    try {
      if (window.aiwDesktopHost?.toggleFullscreen?.()) return;
      if (await window.pywebview?.api?.toggle_fullscreen?.()) return;
      if (document.fullscreenElement) await document.exitFullscreen();
      else await document.documentElement.requestFullscreen();
    } catch (_) {
      await window.aiwConfirm('Use the browser full-screen shortcut (F11).', {title:'Toggle full screen', acceptLabel:'Done'});
    }
  }

  fullscreen.addEventListener('click', toggleFullscreen);
  document.addEventListener('keydown', event => {
    if (event.defaultPrevented || event.repeat || !event.altKey || !event.shiftKey || event.ctrlKey || event.metaKey
        || document.querySelector(':modal')) return;
    if (event.code === 'KeyH' || event.code === 'KeyF') {
      event.preventDefault();
      if (event.code === 'KeyH') void returnHome();
      else void toggleFullscreen();
    }
  });
  exit.addEventListener('click', async () => {
    if (!await canLeave()) return;
    if (!await window.aiwConfirm('Exit the desktop? The Plane service will continue running.', {
      title:'Exit desktop', acceptLabel:'Exit desktop'
    })) return;
    if (window.aiwDesktopHost?.close()) return;
    if (window.pywebview?.api?.close_desktop && await window.pywebview.api.close_desktop().catch(() => false)) return;
    window.close();
    if (!window.closed) exited.showModal();
  });
  exited.querySelector('[data-desktop-return]').addEventListener('click', () => exited.close());

  const overview = document.querySelector('[data-desktop-overview]');
  if (!overview) return;
  const readings = overview.querySelectorAll('[data-reading]');
  const crew = overview.querySelector('[data-desktop-crew]');
  const captured = overview.querySelector('[data-desktop-captured]');
  const update = overview.querySelector('[data-desktop-update]');
  const refresh = overview.querySelector('[data-desktop-refresh]');
  const refreshInterval = 30000;
  let refreshTimer;
  let loading = false;

  function showCapture(value) {
    const date = new Date(value);
    if (Number.isNaN(date.getTime())) return;
    captured.dateTime = date.toISOString();
    const locale = window.aiwI18n?.locale || 'en';
    captured.textContent = date.toLocaleTimeString(locale, {hour:'2-digit', minute:'2-digit', second:'2-digit'});
    captured.title = date.toLocaleString(locale);
  }

  function showFleet({workers, backlog, capturedAt}) {
    const values = {
      ready:backlog.ready, running:backlog.running, blocked:backlog.blocked,
      active:workers.active, capacity:workers.availableClaimCapacity
    };
    for (const reading of readings) reading.textContent = values[reading.dataset.reading];
    const roster = (workers.workers || []).slice(0, 4).map(worker => {
      const entry = document.createElement('li');
      const name = document.createElement('strong');
      name.dataset.i18nSkip = '';
      name.textContent = worker.workerId;
      const status = document.createElement('span');
      status.dataset.workerStatus = worker.status;
      status.textContent = worker.status === 'ACTIVE' ? (worker.activeLeases > 0 ? 'Working' : 'On duty')
        : worker.status === 'DRAINING' ? 'Draining' : 'Offline';
      entry.append(name, status);
      return entry;
    });
    crew.replaceChildren(...roster);
    showCapture(capturedAt);
  }

  async function refreshFleet() {
    clearTimeout(refreshTimer);
    if (loading || document.hidden) return;
    loading = refresh.disabled = true;
    try {
      const response = await fetch('/api/r1/fleet/dashboard?detailLimit=4', {
        cache:'no-store', signal:AbortSignal.timeout(10000)
      });
      if (!response.ok || response.redirected) throw Error();
      showFleet(await response.json());
      if (update.dataset.stale === 'true') update.textContent = 'Last updated';
      update.dataset.stale = 'false';
    } catch (_) {
      if (update.dataset.stale !== 'true') update.textContent = 'Update unavailable. Showing last reading.';
      update.dataset.stale = 'true';
    } finally {
      loading = refresh.disabled = false;
      if (!document.hidden) refreshTimer = setTimeout(refreshFleet, refreshInterval);
    }
  }

  showCapture(captured.dateTime);
  window.addEventListener('aiw:locale-changed', () => showCapture(captured.dateTime));
  refresh.addEventListener('click', refreshFleet);
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) clearTimeout(refreshTimer);
    else refreshFleet();
  });
  window.addEventListener('pagehide', () => clearTimeout(refreshTimer));
  window.addEventListener('pageshow', event => { if (event.persisted) refreshFleet(); });
  if (!document.hidden) refreshTimer = setTimeout(refreshFleet, refreshInterval);
})();
