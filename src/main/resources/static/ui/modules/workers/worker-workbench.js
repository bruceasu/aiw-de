'use strict';
(() => {
  const $=id=>document.getElementById(id),owner=document.querySelector('meta[name="configuration-owner"]').content;
  const csrf=document.querySelector('meta[name="csrf-token"]').content,initial=new URLSearchParams(location.search);
  const inputField=$('wb-input-text'),inputImages=window.aiwImageInput(inputField);
  inputField.addEventListener('aiw:image-change',()=>{inputField.required=!inputImages.has();});
  let deferGuarded=initial.get('source')==='native';
  const labels={RUNNING:'执行中',CLAIMED:'已领取',COMPLETED:'已完成',SUCCEEDED:'成功',FAILED:'失败',EXPIRED:'已过期',CANCELLED:'已撤回',WAITING_INPUT:'等待人工',UNKNOWN:'结果未知',STARTED:'进行中',REJECTED:'未获准',QUEUED:'等待领取',RESERVED:'已领取，等待模型结果确认',DELIVERED:'已递交模型',FINALIZING:'正在收尾'};
  const label=value=>labels[value]||value||'未记录';
  const interruptedLabel='执行中断，结果待核对';
  const node=(tag,text,cls)=>{const n=document.createElement(tag);if(text!=null)n.textContent=text;if(cls)n.className=cls;return n;};
  let state=null,epoch=0,loading=false,busy=false,pending=null,task=initial.get('source')==='native'?null:initial.get('task')||null,attempt=initial.get('source')==='native'?null:initial.get('attempt')||null;
  function feedback(text,tone='info'){const n=$('wb-feedback');n.textContent=text;n.dataset.tone=tone;n.hidden=!text;}
  function entry(){return state?.attempts.find(e=>e.attemptId===state.attemptId);}
  function session(){return state?.sessions.find(s=>s.attempt_id===state.attemptId);}
  function canInput(){const e=entry(),s=session(),b=state?.basis;return e&&s&&s.phase==='RUNNING'&&e.taskState==='RUNNING'&&e.attemptState==='RUNNING'&&b.live&&!b.stopRequested&&b.instructionRevision===b.currentInstructionRevision;}
  function sync(){
    const locked=loading||busy||Boolean(pending);$('wb-task').disabled=locked||!state?.attempts.length;$('wb-attempt').disabled=locked||!entry();
    $('wb-refresh').disabled=loading||busy;$('wb-input-fields').disabled=locked||!canInput();
    $('wb-retry').disabled=loading||busy||!pending?.checked;$('wb-pending').hidden=!pending;
    for(const b of document.querySelectorAll('[data-wb-action]'))b.disabled=locked;
  }
  async function request(path,body,mutation=false){
    let response,data;
    try{response=await fetch('/api/r1/authority/execution-configurations/'+path,{method:'POST',credentials:'same-origin',headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},body:JSON.stringify(body)});if(response.redirected||!response.headers.get('content-type')?.includes('application/json'))throw new Error();data=await response.json();}
    catch(_){const e=new Error('连接或响应未确认，请先刷新核对原记录。');e.uncertain=mutation;throw e;}
    if(!response.ok){const e=new Error(response.status===401||response.status===403?'请重新登录并确认当前操作身份。':response.status===409?'任务或原请求状态已变化，请刷新核对；已领取的输入不能撤回。':'暂时无法完成请求（'+response.status+'）。请检查填写内容与当前任务。');e.uncertain=mutation&&response.status>=500;throw e;}
    return data;
  }
  function command(action,extra={}){
    if(!entry()||!state.basis)throw new Error('请先选择一个有记录的执行尝试。');
    return {requestId:'work-'+crypto.randomUUID(),action,taskId:state.taskId,attemptId:state.attemptId,instructionRevision:state.basis.instructionRevision,
      mode:null,text:null,messageId:null,...extra};
  }
  function clearSubmitted(action){
    if(action==='SEND'){inputImages.clear();$('wb-input-text').value='';}
  }
  async function submit(body){
    if(busy||pending||loading)return;busy=true;sync();
    try{await request('candidates?kind=workbench',body,true);
      clearSubmitted(body.action);
      feedback('请求已记录，请按收据确认实际处理状态。');await refresh(true);}
    catch(e){if(e.uncertain){pending={body,checked:false};$('wb-pending-text').textContent='提交结果未知。先刷新核对原收据，再按需要重试同一个请求；不会另换标识重复提交。';}feedback(e.message,'error');}
    finally{busy=false;sync();}
  }
  async function reconcile(){
    if(!pending)return;const captured=pending,result=await request('state?kind=workbench-receipt',{requestId:captured.body.requestId});
    if(pending!==captured)return;
    if(result.found){clearSubmitted(captured.body.action);pending=null;feedback('已核对原请求有记录，没有重复提交。');}
    else{captured.checked=true;$('wb-pending-text').textContent='暂未找到原收据。可显式重试同一个原请求，服务器将按原标识核对。';}
  }
  function options(select,items,value){select.replaceChildren();for(const [id,text] of items)select.add(new Option(text,id));select.value=value||'';}
  function render(){
    const tasks=new Map();for(const e of state.attempts)if(!tasks.has(e.taskId))tasks.set(e.taskId,e.title);
    options($('wb-task'),state.taskId?[...tasks]:[['','请选择已有记录的任务'],...tasks],state.taskId);
    options($('wb-attempt'),state.attempts.filter(e=>e.taskId===state.taskId).map(e=>[e.attemptId,'第 '+e.attemptNo+' 次 · '+(e.interrupted?interruptedLabel:label(e.attemptState))]),state.attemptId);
    const summary=$('wb-summary');summary.replaceChildren();const e=entry(),s=session();
    if(!e){summary.append(node('p',state.notice||'当前账号没有可展示的计量记录。无记录不代表没有执行。','muted'));}
    else{
      const active=state.operations.filter(o=>o.state==='STARTED');let phase=label(e.attemptState);
      if(e.interrupted)phase=interruptedLabel;
      else if(e.attemptState==='RUNNING')phase=state.basis.stopRequested?'已请求停止，等待确认':s?.phase==='FINALIZING'?'正在收尾':active.some(o=>o.tool_id==='MODEL')?'模型处理中':active.length?'工具处理中':'执行中，等待下一步记录';
      for(const [title,lines] of [[phase,[e.interrupted?'租约已到期，等待核对原执行结果':'任务：'+label(e.taskState),'输入版本：'+state.basis.instructionRevision]],['实际模型',[e.model||'未记录',e.runtime||'后端未记录']],[s?'工作台已开启':'沿用原任务控制',[s?'执行中输入：Python API':'本次尝试未开启执行中输入',e.methodName||e.primarySkill||'工作方法未记录']]]){
        const block=node('div');block.append(node('strong',title));for(const line of lines)block.append(node('small',line));summary.append(block);
      }
      const detail=node('details'),facts=node('p',e.taskId+' / '+e.attemptId,'help');detail.append(node('summary','内部引用'),facts);summary.append(detail);
      if(e.interrupted){
        const review=node('a','核对中断的执行','btn ghost');
        review.href='/ui/authority?'+new URLSearchParams({stopTask:e.taskId})+'#execution-recovery';
        summary.append(review);
      }
    }
    $('wb-updated').textContent='读取时间：'+new Date(state.observedAt).toLocaleString(window.aiwI18n?.locale || 'en')+' · 阶段是当时记录，未刷新时不能代表当前状态。';
    $('wb-input-availability').textContent=e?.interrupted?'租约已到期。请到个人授权核对原执行。':canInput()?'这次尝试已开启输入，可选择处理时机。':s?'本次尝试正在停止、收尾或已结束，不能再添加输入。':'本次尝试没有开启实时输入能力。可使用原任务问答、指令修订与停止流程。';
    renderOperations();renderMessages();sync();
  }
  function renderOperations(){
    const host=$('wb-operations');host.replaceChildren();
    for(const op of state.operations){const card=node('article',null,'workbench-record');card.append(node('h3',op.tool_id+' · '+label(op.state)),node('p',op.resource,'muted'));
      const detail=node('details');detail.append(node('summary','查看记录依据'),node('p','操作：'+op.operation_id),node('p','结果摘要：'+(op.result_digest||'未记录')),node('p','证据位置：'+(op.evidence_ref||'未记录')),node('p','开始：'+new Date(op.started_ms).toLocaleString(window.aiwI18n?.locale || 'en')));card.append(detail);host.append(card);}
    if(!host.childElementCount)host.append(node('p','此尝试暂无工具操作记录。','empty'));
  }
  function renderMessages(){
    const host=$('wb-messages');host.replaceChildren();
    for(const message of state.messages){const batch=state.batches.find(b=>b.batch_id===message.batch_id),e=entry();
      const unknown=message.state==='RESERVED'&&(batch?.operation_state==='UNKNOWN'||!['RUNNING','CLAIMED'].includes(e?.attemptState));
      const card=node('article',null,'workbench-record');card.append(node('h3',(message.mode==='STEER'?'当前补充':'后续排队')+' · '+(unknown?'递交结果待核对':label(message.state))),node('pre',message.body));
      showImages(card,message.id);
      if(message.state==='QUEUED'&&!['RUNNING','CLAIMED'].includes(e?.attemptState))card.append(node('p','原尝试已结束，此项没有执行；不会自动转移或重新派发。','help'));
      if(message.state==='QUEUED'){const cancel=node('button','撤回未领取内容','btn ghost');cancel.type='button';cancel.dataset.wbAction='true';cancel.addEventListener('click',()=>submit(command('CANCEL',{messageId:message.id})));card.append(cancel);}host.append(card);}
    if(!host.childElementCount)host.append(node('p','尚无补充或排队内容。','empty'));
  }
  function readImages(id){
    return state.imageRefs?.includes(id)?request('state?kind=workbench-images',{taskId:state.taskId,messageId:id}):Promise.resolve([]);
  }
  function showImages(card,id){
    if(!state.imageRefs?.includes(id))return;
    const button=node('button','查看附图','btn ghost');button.type='button';card.append(button);
    button.onclick=async()=>{try{button.replaceWith(window.aiwImageList(await readImages(id)));}catch(e){feedback(e.message,'error');}};
  }
  async function refresh(internal=false){
    if(deferGuarded){
      const message=({zh:'当前查看指定的原生执行。只有明确切换到专业任务来源后，才读取专业任务区；不会自动选择其它工作。'})[window.aiwI18n?.locale]||'Viewing the requested native execution. Switch explicitly to professional tasks to load that area; no other work is selected automatically.';
      $('wb-task').replaceChildren(new Option(message,''));$('wb-attempt').replaceChildren(new Option('—',''));feedback(message);sync();return;
    }
    if(loading||busy&&!internal)return;const generation=++epoch;loading=true;sync();
    for(const id of ['wb-summary','wb-operations','wb-messages'])$(id).replaceChildren();
    try{
      if(!owner)throw new Error('请先到个人授权页绑定当前身份。');await reconcile();
      const snapshot=await request('state?kind=workbench',{taskId:task,attemptId:attempt});if(generation!==epoch)return;
      if(snapshot.protocol!=='aiw.worker.workbench.v1'||snapshot.ownerId!==owner||document.querySelector('meta[name="configuration-owner"]').content!==owner)throw new Error('当前身份或数据版本已变化，请重新打开页面。');
      state=snapshot;task=state.taskId||task;attempt=state.attemptId;render();
    }catch(e){if(generation===epoch){state=null;feedback(e.message,'error');}}
    finally{if(generation===epoch){loading=false;sync();}}
  }
  function tab(name){
    for(const key of ['progress','inputs']){const button=$('wb-tab-'+key);button.setAttribute('aria-selected',String(key===name));button.tabIndex=key===name?0:-1;$('wb-panel-'+key).hidden=key!==name;}
  }
  for(const name of ['progress','inputs'])$('wb-tab-'+name).addEventListener('click',()=>tab(name));
  const tabs=[...document.querySelectorAll('[role=tab]')];for(const button of tabs)button.addEventListener('keydown',event=>{let index=tabs.indexOf(button);if(event.key==='ArrowRight')index=(index+1)%tabs.length;else if(event.key==='ArrowLeft')index=(index+tabs.length-1)%tabs.length;else if(event.key==='Home')index=0;else if(event.key==='End')index=tabs.length-1;else return;event.preventDefault();tabs[index].click();tabs[index].focus();});
  $('wb-refresh').addEventListener('click',()=>refresh());
  $('wb-task').addEventListener('change',()=>{task=$('wb-task').value;attempt=null;$('wb-input-text').value='';refresh();});
  $('wb-attempt').addEventListener('change',()=>{attempt=$('wb-attempt').value;refresh();});
  $('wr-source').addEventListener('change',()=>{if(deferGuarded&&$('wr-source').value==='guarded'){deferGuarded=false;refresh();}});
  for(const field of [$('wb-task'),$('wb-attempt')])field.addEventListener('change',()=>{inputImages.clear();});
  $('wb-input-form').addEventListener('submit',async event=>{
    event.preventDefault();const text=$('wb-input-text').value;
    if(!canInput()||(!text.trim()&&!inputImages.has())||text.length>4000){feedback('请核对当前尝试，并填写补充内容或选择图片。','warn');return;}
    const body=command('SEND',{mode:$('wb-mode').value,text:text.trim()||'见附图。'});
    try{body.images=await inputImages.images();await submit(body);}catch(e){feedback(e.message,'error');}
  });
  $('wb-retry').addEventListener('click',async()=>{if(!pending?.checked||busy||loading)return;const captured=pending;busy=true;sync();try{await request('candidates?kind=workbench',captured.body,true);if(pending===captured){clearSubmitted(captured.body.action);pending=null;}feedback('原请求已确认。');await refresh(true);}catch(e){feedback(e.message,'error');}finally{busy=false;sync();}});
  window.addEventListener('pagehide',()=>{epoch++;state=null;for(const id of ['wb-summary','wb-operations','wb-messages','wb-task','wb-attempt'])$(id).replaceChildren();inputImages.clear();inputField.value='';});
  window.addEventListener('pageshow',event=>{if(event.persisted){loading=false;busy=false;refresh();}});refresh();
})();
