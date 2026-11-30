"use strict";
let csrf = "";
const status = document.getElementById("status");
const chatForm = document.querySelector('form[data-route="chat"]');
const workForm = document.querySelector('form[data-route="work"]');
const pickers = {
  chat: window.aiwImageInput(chatForm.elements.text, {label:"粘贴图片或选择图片文件"}),
  work: window.aiwImageInput(workForm.elements.body, {label:"粘贴图片或选择工作参考图"})
};
let privateState;
chatForm.elements.text.addEventListener("aiw:image-change", () => { chatForm.elements.text.required=!pickers.chat.has(); });
function showChat() {
  const history = document.getElementById("chat-history");
  const workId = chatForm.elements.workId.value;
  history.replaceChildren();
  if (!privateState || !workId) return;
  function showImages(kind, row) {
    for (const image of row?.imageManifest || []) {
      const img = document.createElement("img");
      img.src = "/api/private-image?" + new URLSearchParams({kind,record:row.id,id:image.id});
      img.alt = kind === "work" ? "私人工作参考图" : "消息图片";
      img.loading = "lazy";
      const link = document.createElement("a");
      link.href=img.src;link.target="_blank";link.rel="noopener";
      link.append(img); history.append(link);
    }
  }
  showImages("work", privateState.work.find(item => item.id === workId));
  for (const message of privateState.messages.filter(item => item.workId === workId).sort((a,b) => a.createdAt-b.createdAt)) {
    const user = document.createElement("p"), answer = document.createElement("p");
    user.textContent = "你 · " + message.text; answer.textContent = "秘书 · " + message.reply;
    history.append(user); showImages("message",message); history.append(answer);
  }
}
chatForm.elements.workId.addEventListener("input", showChat);
async function refresh() {
  const response = await fetch("/api/state", { credentials: "same-origin", cache: "no-store" });
  if (!response.ok) throw new Error("请使用本服务控制台的一次性配对码登录。");
  const state = await response.json(); csrf = state.csrf; delete state.csrf;
  privateState = state; showChat();
  document.getElementById("state").textContent = JSON.stringify(state, null, 2);
}
async function post(route, data) {
  const response = await fetch("/api/" + route, { method: "POST", credentials: "same-origin", headers: { "Content-Type": "application/json", "X-CSRF-Token": csrf }, body: JSON.stringify(data) });
  const result = await response.json();
  if (!response.ok) throw new Error(result.error || "操作未确认，请刷新状态并核对原请求回执。");
  status.textContent = "私人操作已记录。"; await refresh(); return result;
}
document.querySelectorAll("form[data-route]").forEach(form => form.addEventListener("submit", async event => {
  event.preventDefault(); const data = Object.fromEntries(new FormData(form)); const route = form.dataset.route;
  const submit=form.querySelector('button:not([type="button"])');
  if (submit.disabled) return;
  submit.disabled = true;
  try {
    if (pickers[route]?.has()) data.images=await pickers[route].images();
    if ("revision" in data) data.revision = Number(data.revision);
    if ("expiresAt" in data) { if (data.expiresAt) data.expiresAt = new Date(data.expiresAt).getTime(); else delete data.expiresAt; }
    if ("dueMs" in data) { data.dueMs = new Date(data.dueMs).getTime(); data.timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone; }
    if (route === "policy") { data.confirmed = data.confirmed === "on"; if (data.deny.trim()) data.deny = JSON.parse(data.deny); else delete data.deny; }
    if (route === "record") data.data = JSON.parse(data.data);
    const result=await post(route, data);
    pickers[route]?.clear();
    if (route==="chat") form.elements.text.value="";
    if (route==="work") {chatForm.elements.workId.value=result.id; showChat();}
  } catch (error) { status.textContent = error.message; }
  finally { submit.disabled = false; }
}));
document.getElementById("enable").addEventListener("click", () => post("enable", { enabled: true }).catch(error => status.textContent = error.message));
document.getElementById("pause").addEventListener("click", () => post("enable", { enabled: false }).catch(error => status.textContent = error.message));
document.getElementById("refresh").addEventListener("click", () => refresh().catch(error => status.textContent = error.message));
refresh().catch(() => {});
