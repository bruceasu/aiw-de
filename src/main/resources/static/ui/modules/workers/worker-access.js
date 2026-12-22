(() => {
  'use strict';
  const host=document.querySelector('[data-worker-access]');if(!host)return;
  const $=s=>host.querySelector(s),form=$('[data-access-form]'),status=$('[data-access-status]');
  const t=value=>window.aiwI18n?.t(value,'workerAccess') ?? value;
  const node=(tag,text)=>{const n=document.createElement(tag);n.textContent=text;return n;};
  let rows=[],pending=null,busy=false;
  function translate(){host.querySelectorAll('[data-w-text]').forEach(n=>n.textContent=t(n.dataset.wText));render();}
  async function request(path='',body){
    const response=await fetch(host.dataset.endpoint+path,{method:body?'POST':'GET',credentials:'same-origin',redirect:'error',headers:body?{'Content-Type':'application/json','X-CSRF-Token':document.querySelector('meta[name="csrf-token"]').content}:{},body:body?JSON.stringify(body):undefined});
    const value=await response.json().catch(()=>null);if(!response.ok)throw Error(value?.error||`${t('Request failed')} (${response.status})`);return value;
  }
  async function load(){rows=await request();render();}
  async function act(work){if(busy)return;busy=true;host.querySelectorAll('button').forEach(b=>b.disabled=true);try{await work();}catch(e){status.textContent=e.message;}finally{busy=false;host.querySelectorAll('button').forEach(b=>b.disabled=false);}}
  function render(){
    const list=$('[data-access-list]');list.replaceChildren();if(!rows.length)list.append(node('p',t('No credentials yet')));
    for(const row of rows){const card=node('div','');card.className='callout';card.append(node('strong',`${row.label} · ${row.workerId}`),node('p',`${t(row.state)} · ${row.id} · ${row.lastUsedAt?new Date(row.lastUsedAt).toLocaleString(window.aiwI18n?.locale || 'en'):t('Unrecorded')}`));
      for(const [state,label] of row.state==='REVOKED'?[]:[[row.state==='ACTIVE'?'DRAINING':'ACTIVE',row.state==='ACTIVE'?'Stop new work':'Resume new work'],['REVOKED','Revoke']]){const button=node('button',t(label));button.type='button';button.className='btn ghost';button.disabled=busy;button.onclick=async()=>{if(state==='REVOKED'&&!await window.aiwConfirm('Revoke this credential? The remote process may still be running.',{danger:true,title:'Revoke',target:row.label}))return;act(async()=>{await request('/'+encodeURIComponent(row.id),{revision:row.revision,state});await load();});};card.append(button);}list.append(card);}
  }
  form.addEventListener('submit',event=>{event.preventDefault();act(async()=>{const workerId=form.elements.workerId.value.trim(),label=form.elements.label.value.trim();if(!pending||pending.workerId!==workerId||pending.label!==label)pending={requestId:crypto.randomUUID(),workerId,label};const result=await request('',pending);pending=null;$('[data-access-token]').value=result.token||'';$('[data-access-token]').type='password';$('[data-access-secret]').hidden=!result.token;status.textContent=t(result.token?'Credential created':'This request was already accepted. Its token cannot be displayed again. Revoke it and create a new credential if the first reply was lost.');await load();});});
  $('[data-access-reveal]').onclick=()=>{const input=$('[data-access-token]');input.type=input.type==='password'?'text':'password';};
  $('[data-access-refresh]').onclick=()=>act(load);window.addEventListener('aiw:locale-changed',translate);translate();act(load);
})();
