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
  const routes = new Set([...menu.querySelectorAll('.desktop-menu-group > a')].map(link => link.pathname));
  const area = shell.dataset.desktopArea;
  const storageKey = 'aiw.desktop.pages.v1.' + (shell.dataset.desktopUser || '');
  const identifier = /^[A-Za-z0-9][A-Za-z0-9._~-]{0,127}$/;

  function page(input) {
    const url = new URL(input, location.origin);
    if (url.origin !== location.origin) return null;
    let path = url.pathname;
    let section = path;
    let key = path;
    const search = new URLSearchParams();
    if (path === '/ui/tasks' || path.startsWith('/ui/tasks/')) {
      section = '/ui/tasks';
      if (path !== section && !identifier.test(path.slice(section.length + 1))) return null;
      key = path = section;
      for (const name of ['q', 'state', 'view', 'page']) {
        const value = url.searchParams.get(name);
        if (value) search.set(name, value.slice(0, 160));
      }
    } else if (path === '/ui/direct-tasks') {
      for (const name of ['goalId','task']) {
        const value = url.searchParams.get(name);
        if (identifier.test(value || '')) search.set(name, value);
      }
      if (search.size) key += '?' + search;
    } else if (path === '/ui/workflows') {
      for (const name of ['definition', 'execution']) {
        const value = url.searchParams.get(name);
        if (identifier.test(value || '')) {
          search.set(name, value);
          key += '?' + search;
          break;
        }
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
  }

  const currentPage = page(location.href);
  const areaLink = menu.querySelector('.active');
  const primary = shell.querySelector('.desktop-dock');
  const currentLink = primary.querySelector('[aria-current="page"]');
  if (currentLink) primary.scrollLeft = Math.max(0, currentLink.offsetLeft - primary.offsetLeft - 12);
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

  document.addEventListener('click', event => {
    if (menu.open && !menu.contains(event.target)) menu.open = false;
    const link = event.target.closest('.desktop-dock a,[data-desktop-menu] a');
    if (!link || event.button !== 0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
    const saved = pages.find(entry => entry.key === link.pathname);
    if (saved && saved.url !== link.getAttribute('href')) {
      event.preventDefault();
      location.assign(saved.url);
    }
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
    if (entry && (entry.section !== '/ui/tasks' || document.body.dataset.wfTaskPage === 'list')) {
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
  document.querySelector('form[action$="/ui/logout"]')?.addEventListener('submit', () => {
    closing = true;
    pages = [];
    save();
  });
})();
