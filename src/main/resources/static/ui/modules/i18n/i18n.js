
(() => {
  const assets = new URL('locales/', document.currentScript.src);
  const version = new URL(document.currentScript.src).search;
  const builtInLocales = {
    en: {tag:'en', name:'English'},
    zh: {tag:'zh-CN', name:'简体中文', aliases:['zh-Hans', 'zh-Hans-CN']}
  };
  const normalizeText = value => value.trim().replace(/\s+/g, ' ');
  const localeKey = 'aiw-locale';
  let available = builtInLocales;
  let translations = {};
  let aliases = {};
  let scopes = {};
  let patterns = [];
  let fallback = {};
  let initialized = false;
  let requested = 0;
  const packs = new Map();
  const groups = new Map();

  function normalizeLocale(value) {
    let tag;
    try { [tag] = Intl.getCanonicalLocales(value || 'en'); }
    catch (_) { return 'en'; }
    const entry = Object.entries(available).find(([key, pack]) =>
      key === tag || pack.tag === tag || pack.aliases?.includes(tag));
    return entry?.[0] ?? (initialized || available !== builtInLocales ? 'en' : tag);
  }

  function savedLocale() {
    try {
      return window.aiwPreferences?.get().language
        || JSON.parse(localStorage.getItem('aiw-preferences'))?.language
        || localStorage.getItem(localeKey) || 'en';
    } catch (_) { return 'en'; }
  }
  let locale = normalizeLocale(savedLocale());
  window.aiwNormalizeConsoleLocale = normalizeLocale;

  async function read(name) {
    const url = new URL(name, assets);
    url.search = version;
    const response = await fetch(url);
    if (!response.ok || response.redirected) throw new Error('Could not load locale asset ' + name);
    return response.json();
  }

  function pack(code) {
    if (!packs.has(code)) {
      const tag = available[code].tag;
      const request = code === 'en' ? english : read(encodeURIComponent(tag) + '.json');
      packs.set(code, request.catch(error => {
        packs.delete(code);
        throw error;
      }));
    }
    return packs.get(code);
  }
  function message(key) {
    const result = Object.hasOwn(translations, key) ? translations[key] : fallback[key];
    return typeof result === 'string' ? result : undefined;
  }
  const substitute = (text, values) => text.replace(/\{(\w+)\}/g, (placeholder, key) =>
    Object.hasOwn(values, key) ? String(values[key]) : placeholder);

  function translateText(value, scope) {
    if (typeof value !== 'string') return value;
    const normalized = normalizeText(value);
    const key = (scope && Object.hasOwn(scopes[scope] || {}, normalized) && scopes[scope][normalized])
      || (Object.hasOwn(aliases, normalized) && aliases[normalized]) || normalized;
    const translated = message(key);
    if (translated !== undefined) return translated === normalized ? value : translated;

    const brand = value.match(/ · AIW(?::DE)?$/)?.[0];
    if (brand) return translateText(value.slice(0, -brand.length), scope) + brand;
    for (const [pattern, id] of patterns) {
      const parts = pattern.exec(value);
      const template = parts && message(id);
      if (template !== undefined && template !== null) return substitute(template, parts);
    }
    // Text appended to known field labels can be a name, identifier, or path.
    const prefix = value.match(/^([^：]+：)([\s\S]+)$/)
      || value.match(/^(A changed file uses a Git filter and requires a manual merge:)( [\s\S]+)$/);
    if (prefix) {
      const label = message(aliases[prefix[1]]);
      if (label !== undefined) return label + prefix[2];
    }
    return value;
  }

  function group(prefix) {
    if (!groups.has(prefix)) {
      const start = prefix + '.';
      const entries = Object.keys(fallback).filter(key => key.startsWith(start))
        .map(key => [key.slice(start.length), message(key)]);
      groups.set(prefix, Object.freeze(Object.fromEntries(entries)));
    }
    return groups.get(prefix);
  }

  const attrNames = ['placeholder', 'aria-label', 'aria-description', 'aria-roledescription', 'aria-valuetext',
    'title', 'alt', 'data-confirm', 'label', 'value'];
  const skipContent = '[data-i18n-skip],script,style,pre,code';
  const editable = 'textarea,[contenteditable]:not([contenteditable="false"])';
  const originals = new WeakMap();
  const rendered = new WeakMap();
  const attrOriginals = new WeakMap();

  function visit(node) {
    if (node.parentElement?.closest(skipContent + ',' + editable)) return;
    if (node.nodeType === Node.TEXT_NODE) {
      if (!node.nodeValue.trim()) return;
      if (!originals.has(node) || (rendered.has(node) && rendered.get(node) !== node.nodeValue)) originals.set(node, node.nodeValue);
      const original = originals.get(node);
      const leading = original.match(/^\s*/)?.[0] || '';
      const trailing = original.match(/\s*$/)?.[0] || '';
      const core = original.slice(leading.length, original.length - trailing.length || undefined);
      const key = node.parentElement?.dataset.i18nKey;
      const translated = key ? (message(key) ?? core) : translateText(core);
      const output = leading + translated + trailing;
      rendered.set(node, output);
      if (node.nodeValue !== output) node.nodeValue = output;
      return;
    }
    if (node.nodeType !== Node.ELEMENT_NODE || node.matches(skipContent)) return;
    for (const name of attrNames) {
      if (!node.hasAttribute(name)) continue;
      if (name === 'value' && !node.matches('input:not([name]):is([type="button"],[type="submit"],[type="reset"])')) continue;
      let saved = attrOriginals.get(node);
      if (!saved) { saved = {}; attrOriginals.set(node, saved); }
      if (!(name in saved) || node.getAttribute(name) !== saved[name].rendered) saved[name] = {original:node.getAttribute(name)};
      const translated = translateText(saved[name].original);
      saved[name].rendered = translated;
      if (node.getAttribute(name) !== translated) node.setAttribute(name, translated);
    }
    if (!node.matches(editable)) for (const child of node.childNodes) visit(child);
  }

  const selector = document.querySelector('#console-locale');
  function apply() {
    groups.clear();
    document.documentElement.lang = available[locale].tag;
    visit(document.documentElement);
    if (selector) selector.value = locale;
  }
  const notify = () => window.dispatchEvent(new CustomEvent('aiw:locale-changed', {detail:{locale}}));
  const english = read('en.json');
  async function initialize() {
    const [registry, source, defaults] = await Promise.allSettled([read('index.json'), read('aliases.json'), english]);
    if (registry.status === 'fulfilled') available = registry.value;
    if (source.status === 'fulfilled') {
      aliases = source.value.exact;
      scopes = source.value.scopes;
      patterns = source.value.patterns.map(({match,id}) => [new RegExp(match), id]);
    }
    if (defaults.status === 'fulfilled') fallback = defaults.value;
    try {
      const selected = normalizeLocale(savedLocale());
      translations = await pack(selected);
      locale = selected;
    } catch (_) {
      translations = fallback;
      locale = 'en';
    }
    selector?.replaceChildren(...Object.entries(available).map(([value, metadata]) => {
      const option = new Option(metadata.name, value);
      option.lang = metadata.tag;
      return option;
    }));
    apply();
    new MutationObserver(records => {
      for (const record of records) {
        if (record.type === 'childList') record.addedNodes.forEach(visit);
        else visit(record.target);
      }
    }).observe(document.documentElement, {
      subtree:true, childList:true, characterData:true, attributes:true,
      attributeFilter:[...attrNames,'data-i18n-key']
    });
    initialized = true;
    window.dispatchEvent(new Event('aiw:i18n-ready'));
    notify();
  }

  const whenReady = initialize();
  async function switchLocale(value, persist) {
    const request = ++requested;
    await whenReady;
    const next = normalizeLocale(value);
    try {
      const selected = await pack(next);
      if (request !== requested) return;
      if (next !== locale) {
        locale = next;
        translations = selected;
        apply();
        notify();
      } else if (selector) selector.value = locale;
      if (persist && window.aiwPreferences) window.aiwPreferences.update({language:next});
      else if (persist) {
        try { localStorage.setItem(localeKey, next); } catch (_) { /* Use this page's locale. */ }
      }
    } catch (_) {
      if (request === requested && selector) selector.value = locale;
    }
  }

  window.aiwI18n = Object.freeze({
    get locale() { return locale; },
    get ready() { return initialized; },
    whenReady, t:translateText, group, setLocale:value=>switchLocale(value,true),
    format:(key, values = {}) => substitute(translateText(key), values)
  });
  selector?.addEventListener('change', () => switchLocale(selector.value, true));
  window.addEventListener('aiw:preferences-changed', event => switchLocale(event.detail?.language, false));
  window.addEventListener('storage', event => {
    if (!window.aiwPreferences && event.key === localeKey) switchLocale(event.newValue, false);
  });
})();
