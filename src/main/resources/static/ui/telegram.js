(() => {
  'use strict';
  const $=id=>document.getElementById('telegram-'+id);
  const csrf=document.querySelector('meta[name="csrf-token"]').content;
  const status=$('status');
  const controls=['save','link','unlink','refresh','verify'].map($);
  let hasToken=false;
  async function api(path='',payload){
    const headers={'X-CSRF-Token':csrf};
    if(payload!==undefined)headers['Content-Type']='application/json';
    const response=await fetch('/api/telegram'+path,{method:payload===undefined?'GET':'POST',cache:'no-store',headers,
      body:payload===undefined?undefined:JSON.stringify(payload)});
    const data=await response.json().catch(()=>null);
    if(!response.ok || !data)throw new Error(data?.error||'暂时无法读取 Telegram 状态。');
    return data;
  }
  function clearPairing(){
    $('pairing').hidden=true;
    $('command').value='';
    $('code').value='';
    $('open').removeAttribute('href');
  }
  function show({enabled,linked,hasToken:stored,connected}){
    hasToken=stored;
    $('enabled').checked=enabled;
    $('token-note').textContent=stored?'留空会保留已保存的 Token。':'使用 BotFather 发给你的 Token。';
    $('link').hidden=!connected||linked;
    $('unlink').hidden=!linked;
    if(linked||!connected)clearPairing();
    status.textContent=!enabled?'Telegram Bot 已停用。':
      !connected?'Bot 未连接，请核对凭据存储。':linked?'此账号已绑定 Telegram 私聊。':'Bot 已启用，请绑定你的私聊。';
  }
  async function run(action){
    if(controls.some(button=>button.disabled))return;
    controls.forEach(button=>button.disabled=true);
    try {await action();}
    catch(error){status.textContent=error.message;}
    finally{controls.forEach(button=>button.disabled=false);}
  }
  $('settings').onsubmit=event=>{
    event.preventDefault();
    run(async()=>{
      const token=$('token').value.trim();
      if(token&&hasToken&&!await window.aiwConfirm('更新 Bot Token？更换 Bot 后需要重新绑定私聊。'))return;
      show(await api('/settings',{enabled:$('enabled').checked,token:token||null}));
      $('token').value='';
      clearPairing();
    });
  };
  $('refresh').onclick=()=>run(async()=>show(await api()));
  $('link').onclick=()=>run(async()=>{
    const pairing=await api('/link',{});
    $('command').value=pairing.command;
    $('open').hidden=!pairing.url;
    $('fallback').hidden=!!pairing.url;
    if(pairing.url)$('open').href=pairing.url;
    $('pairing').hidden=false;
    $('code').value='';
    status.textContent='打开 Bot 私聊取得验证码，再回本页输入。';
  });
  $('verification').onsubmit=event=>{
    event.preventDefault();
    run(async()=>show(await api('/verify',{code:$('code').value.trim()})));
  };
  $('unlink').onclick=()=>run(async()=>{
    if(await window.aiwConfirm('解除此账号的 Telegram 绑定？'))show(await api('/unlink',{}));
  });
  $('command').onclick=()=>$('command').select();
  $('refresh').click();
})();
