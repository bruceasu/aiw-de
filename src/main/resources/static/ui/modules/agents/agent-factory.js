(() => {
  "use strict";
  const form = document.getElementById("factory-settings");
  if (!form) return;
  const byId = id => document.getElementById(id);
  const fields = byId("factory-fields"), save = byId("factory-save"), status = byId("factory-status");
  const profileDetail = byId("factory-profile-detail"), edit = byId("factory-profile-edit");
  let configuration = {};
  const runtime = form.elements.runtime;
  const apiProvider = form.elements.apiProvider, apiProtocol = form.elements.apiProtocol;
  const modelChoice = byId("factory-model-choice"), modelInput = form.elements.model, modelStatus = byId("factory-model-status");
  const t = text => window.aiwI18n?.t(text) || text;
  const factoryRoot = "/api/r1/authority/agent-factory/";
  const errors = {
    MODEL_DIRECTORY_API_KEY_NOT_CONFIGURED: "manager.openai-key-missing",
    MODEL_DIRECTORY_DEEPSEEK_KEY_NOT_CONFIGURED: "manager.deepseek-key-missing",
    MODEL_DIRECTORY_LOGIN_REQUIRED: "manager.codex-login-required",
    MODEL_DIRECTORY_CODEX_UNAVAILABLE: "本机找不到 Codex。请核对已保存的程序路径；也可先手动填写模型。",
    MODEL_DIRECTORY_HELPER_NOT_FOUND: "模型目录查询程序缺失，请核对本机 Worker 安装目录。",
    MODEL_DIRECTORY_PROBE_FAILED: "Codex 模型目录读取失败，请检查安装版本、登录状态及已保存的程序路径。",
    MODEL_DIRECTORY_TIMEOUT: "读取 Codex 模型目录超时，可以稍后重试或手动填写。",
    MODEL_DIRECTORY_BUSY: "已有模型目录查询正在执行，请稍后重新读取。",
    MODEL_DIRECTORY_SOURCE_CHANGED: "已保存的运行环境刚刚变化，旧目录结果已丢弃，请重新读取模型目录。",
    MODEL_DIRECTORY_FORMAT_UNSUPPORTED: "目录返回格式暂不支持，请手动填写模型。",
    MODEL_AUTH_REMOTE_REJECTED_401: "目录接口未接受当前凭证，请重新登录、更新凭证或检查 API Key。",
    MODEL_AUTH_REMOTE_REJECTED_403: "当前凭证无权读取模型目录，请检查账户授权或 API Key 权限。",
    MODEL_AUTH_REMOTE_REJECTED_429: "模型目录查询受到限流，请稍后重新读取。"
  };
  let environment = null;
  let models = [], manual = false, contextKey = null, readyBefore = false;
  let catalogEpoch = 0, catalogController = null, catalogTimer = null;
  async function call(path, body = {}, signal) {
    const csrf = document.querySelector('meta[name="csrf-token"]').content;
    const response = await fetch(factoryRoot + path + "?_csrf=" + encodeURIComponent(csrf), { method: "POST", credentials: "same-origin", cache: "no-store", signal,
      headers: { "Content-Type": "application/json", "X-CSRF-Token": csrf }, body: JSON.stringify(body) });
    const result = await response.json().catch(() => null);
    if (result === null || typeof result !== "object") throw new Error(t("接口返回格式异常，请重新登录或刷新页面。"));
    if (!response.ok) throw new Error(t(errors[result.code || result.message] || result.message || "操作未完成，请检查登录状态和权限。"));
    return result;
  }
  function showModel(id = "", asManual = false) {
    manual = asManual;modelInput.value = id;
    modelChoice.replaceChildren(new Option(t("请选择模型"), ""));
    for (const item of models) modelChoice.add(new Option(item.name === item.id ? item.id : item.name + " · " + item.id, item.id));
    if (id && !asManual && !models.some(item => item.id === id)) modelChoice.add(new Option(id + t("（当前配置，目录待核对）"), id));
    modelChoice.add(new Option(t("手动填写模型名称…"), "__manual__"));
    modelChoice.value = asManual ? "__manual__" : id;
    byId("factory-manual-model").hidden = !asManual;modelInput.required = asManual;
    efforts();
  }
  function efforts() {
    const item = models.find(value => value.id === modelInput.value), current = form.elements.effort.value;
    const python = runtime.value === "openai-agents", deepseek = python && apiProvider.value === "deepseek";
    const allowed = runtime.value === "codex-app-server" ? item?.efforts?.length ? item.efforts : ["none", "minimal", "low", "medium", "high", "xhigh"]
      : deepseek ? ["default", "none", ...(item?.efforts?.length ? item.efforts : ["low", "high", "max"])]
      : ["default", ...(item?.efforts?.length ? item.efforts : ["none", "minimal", "low", "medium", "high", "xhigh", "max"])];
    form.elements.effort.replaceChildren(...allowed.map(value => new Option(value === "default" ? t("Use model default (do not set reasoning effort)") : value, value)));
    form.elements.effort.value = allowed.includes(current) ? current : allowed.includes(item?.defaultEffort) ? item.defaultEffort : allowed.includes("default") ? "default" : allowed.includes("medium") ? "medium" : allowed[0];
    byId("factory-effort-help").textContent = deepseek
      ? t("DeepSeek model metadata is used when it lists model-specific effort values. Otherwise these are generic overrides and may be rejected; model default defers to the API.")
      : python ? t("The selected model catalog does not report reasoning support per model. Use model default to omit the parameter; explicit values follow the API enum, but support varies by model. Check the selected model's documentation.")
      : item?.efforts?.length ? t("推理强度来自所选模型的目录信息。") : t("目录未提供此模型的推理强度信息；这里显示执行方式的通用选项。实际支持情况以模型响应为准。");
  }
  function sourceReady() {
    return runtime.value === "codex-app-server" || (runtime.value === "openai-agents" && Boolean(apiProvider.value));
  }
  function synchronize({preserveModel = false} = {}) {
    const codex = runtime.value === "codex-app-server";
    const api = runtime.value === "openai-agents";
    const deepseek = api && apiProvider.value === "deepseek";
    byId("factory-api-provider-field").hidden = !api;
    apiProvider.disabled = !api;apiProvider.required = api;
    byId("factory-api-protocol-field").hidden = !api;
    apiProtocol.disabled = !api;
    byId("factory-api-protocol-help").hidden = !deepseek;
    byId("factory-local-settings").hidden = !codex;
    byId("factory-codex-options").hidden = !codex;
    byId("factory-codex-executable").hidden = !codex;form.elements.executable.disabled = !codex;
    byId("factory-codex-home").hidden = !codex;form.elements.guardHome.disabled = !codex;
    const apiStatus = byId("factory-api-settings");
    apiStatus.hidden = !api || !apiProvider.value;
    if (api && apiProvider.value) {
      if (environment === null) apiStatus.textContent = t("manager.api-key-status-unavailable");
      else if (deepseek) apiStatus.textContent = t(environment.deepseekKeyConfigured
        ? "本机已配置 DEEPSEEK_API_KEY。将使用 DeepSeek 官方接口，页面不显示密钥。"
        : "manager.deepseek-key-missing");
      else apiStatus.textContent = t(environment.apiKeyConfigured
        ? (environment.customEndpoint ? "本机运行环境已配置 API Key 和自定义 API 地址。密钥不会显示在页面中。" : "本机运行环境已配置 OPENAI_API_KEY。密钥不会显示在页面中。")
        : "manager.openai-key-missing");
    }
    const next = [runtime.value, apiProvider.value, apiProtocol.value].join("|");
    const changed = contextKey !== next, ready = sourceReady();
    if (changed) {
      contextKey = next;catalogEpoch++;catalogController?.abort();clearTimeout(catalogTimer);models = [];
      showModel(preserveModel ? modelInput.value : "", preserveModel && manual);
      modelStatus.textContent = t(ready ? "正在准备读取当前登录来源的模型目录…" : "manager.catalog-help");
    }
    byId("factory-model-refresh").disabled = !ready;
    if (ready && !profileDetail.hidden && (changed || !readyBefore)) catalogTimer = setTimeout(() => loadModels(false), 250);
    readyBefore = ready;
  }
  async function loadModels(force) {
    if (!sourceReady() || profileDetail.hidden) return;
    const epoch = ++catalogEpoch, expected = contextKey;catalogController?.abort();catalogController = new AbortController();
    modelStatus.textContent = t("正在读取当前登录来源的模型目录…");
    try {
      const codex = runtime.value === "codex-app-server";
      const result = await call("models", { runtime: runtime.value, apiProvider: codex ? "openai" : apiProvider.value, force }, catalogController.signal);
      if (epoch !== catalogEpoch || expected !== contextKey) return;
      models = result.models;const id = modelInput.value;
      showModel(id, manual || Boolean(id && !models.some(item => item.id === id)));
      const notice = result.source === "CODEX_RPC" ? "Codex 返回的目录可能来自内置或缓存信息，不代表逐个模型已验证账户权限。"
        : "这是所选服务商 API Key 账户的模型目录；尚未逐项验证所选协议与工具调用支持。";
      modelStatus.textContent = t("已读取模型目录：") + models.length + t(" 个。") + t(notice) + (result.cached ? t("（目录缓存，60 秒内有效）") : "");
    } catch (error) {
      if (error.name === "AbortError" || epoch !== catalogEpoch || expected !== contextKey) return;
      modelStatus.textContent = error.message + t(" 可以手动填写模型名称。");
    }
  }
  function openProfile(params = new URLSearchParams()) {
    const desktop = window.aiwDesktopWindow;
    if (desktop.has(profileDetail)) {desktop.open(profileDetail);return;}
    const marker = document.createComment("factory status");
    status.before(marker);profileDetail.prepend(status);
    profileDetail.hidden = false;
    loadForm(configuration.settings, params);
    desktop.open(profileDetail, {title: t("manager.runtime-configuration"), icon: "agent-factory", focus: runtime,
      canClose: () => !fields.disabled, canMinimize: () => !fields.disabled, onClose: () => {
        clearTimeout(catalogTimer);catalogEpoch++;catalogController?.abort();
        marker.replaceWith(status);profileDetail.hidden = true;
      }});
  }
  function renderProfile() {
    const current = byId("factory-current-runtime");
    const config = configuration.settings;
    current.hidden = !config;
    if (config) {
      const caption = [...runtime.options].find(option => option.value === config.runtime)?.textContent || config.runtime;
      current.textContent = [caption, config.model, config.effort].join(" · ");
    }
  }
  function profileInput() {
    const codex = runtime.value === "codex-app-server";
    return {expectedRevision: configuration.revision, settings: {
        runtime: runtime.value, model: modelInput.value.trim(), effort: form.elements.effort.value,
        apiProvider: codex ? "openai" : apiProvider.value, apiProtocol: codex ? "responses" : apiProtocol.value,
        automaticWorkers: false, python: "python",
        executable: codex ? form.elements.executable.value : "", guardHome: codex ? form.elements.guardHome.value : "",
        credentialRef: null, credentialVersion: null
      }};
  }

  edit.addEventListener("click", () => openProfile());
  window.addEventListener("aiw:locale-changed", renderProfile);
  runtime.addEventListener("change", () => {apiProvider.value = "";apiProtocol.value = "responses";synchronize();});
  apiProvider.addEventListener("change", () => {apiProtocol.value = "responses";synchronize();});
  apiProtocol.addEventListener("change", () => synchronize());
  modelChoice.addEventListener("change", () => showModel(modelChoice.value === "__manual__" ? modelInput.value : modelChoice.value, modelChoice.value === "__manual__"));
  modelInput.addEventListener("input", efforts);
  byId("factory-model-refresh").addEventListener("click", () => loadModels(true));
  byId("factory-model-manual").addEventListener("click", () => {showModel(modelInput.value, true);modelInput.focus();});
  form.addEventListener("submit", async event => {
    event.preventDefault();
    if (save.disabled || !form.reportValidity()) return;
    const change = profileInput(), input = change.settings, snapshot = JSON.stringify(change);
    save.disabled = true;fields.disabled = true;
    try {
      const title = runtime.selectedOptions[0].textContent;
      const detail = title + (input.runtime === "openai-agents" ? " · " + input.apiProvider + " / " + input.apiProtocol : "")
        + "\n" + input.model + " / " + input.effort;
      if (!await window.aiwConfirm(t("manager.confirm-runtime") + "\n" + detail)) return;
      if (JSON.stringify(profileInput()) !== snapshot) throw new Error(t("设置在确认期间发生变化，请重新核对后保存。"));
      configuration = await call("manager-runtime", change);
      renderProfile();
      status.hidden = false;status.textContent = t("manager.runtime-saved");
      contextKey = null;synchronize({preserveModel: true});
    } catch (error) { status.hidden = false;status.textContent = error.message; }
    finally { save.disabled = false;fields.disabled = false; }
  });

  call("catalog-context").then(result => {
    environment = result;
    if (!profileDetail.hidden) synchronize({preserveModel: true});
  }).catch(() => {});

  (async () => {
    configuration = await call("state");
    renderProfile();
    fields.disabled = false;save.disabled = false;edit.disabled = false;
    status.textContent = configuration.settings ? "" : t("manager.runtime-empty");
    if (configuration.settings?.credentialRef) status.textContent = t("Select a manager profile that uses local Codex or a local API key.");
    status.hidden = !status.textContent;
    const params = new URLSearchParams(location.search);
    if (["runtime","model","effort"].some(name => params.has(name))) openProfile(params);
  })().catch(error => {status.textContent = error.message;});
  function loadForm(settings, params) {
    form.reset();
    models = [];
    contextKey = null;
    for (const name of ["runtime","model","effort","executable","guardHome"]) {
      const value = settings?.[name] ?? (["runtime","model","effort"].includes(name) ? params.get(name) : null);
      const control = form.elements[name];
      if (name === "effort" && value && ![...control.options].some(option => option.value === value))
        control.add(new Option(value,value));
      if (value != null) control.value = value;
    }
    apiProvider.value = settings?.apiProvider || (runtime.value === "openai-agents" ? "openai" : "");
    apiProtocol.value = settings?.apiProtocol || "responses";
    showModel(modelInput.value);
    synchronize({preserveModel: true});
  }
})();
