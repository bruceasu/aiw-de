(() => {
  'use strict';
  const $=s=>document.querySelector(s),dialog=$('[data-workers-detail]');
  const t=value=>window.aiwI18n?.t(value,'workers') ?? value;
  const text=(tag,value,cls)=>{const n=document.createElement(tag);if(value!=null)n.textContent=value;if(cls)n.className=cls;return n;};
  const date=x=>x?new Date(x).toLocaleString(window.aiwI18n?.locale||undefined):t('Not recorded');
  const number=x=>Number.isSafeInteger(x)?x.toLocaleString(window.aiwI18n?.locale||undefined):t('Not recorded');
  let snapshot=null,busy=false,selected=null,selectedAttempt=null,loadFailed=false,unregistering=false;
  const stale=m=>snapshot.observedAt-Date.parse(m.worker.lastHeartbeatAt)>90000;
  const category=m=>m.pendingCount>0?'PENDING':stale(m)?'DISCONNECTED':m.managementStatus==='OFFLINE'?'OFFLINE':m.worker.activeLeases>0||m.visibleWorkCount>0||m.work.length>0?'RUNNING':'IDLE';
  const label={PENDING:'Needs attention',DISCONNECTED:'Connection issue',RUNNING:'Working',IDLE:'Idle',OFFLINE:'Marked offline',FACTORY:'Factory generated',EXTERNAL:'External connection',UNKNOWN:'Unknown'};
  function translate(){document.querySelectorAll('[data-workers-label]').forEach(n=>n.textContent=t(n.dataset.workersLabel));}
  function render(){
    if(!snapshot)return;
    $('[data-workers-ready]').textContent=number(snapshot.readyTasks)+' '+t('Tasks not started');
    const counts=$('[data-workers-counts]');counts.replaceChildren();
    for(const kind of ['RUNNING','IDLE','PENDING','DISCONNECTED']){const card=text('div',null,'card');card.append(text('div',t(label[kind]),'metric-label'),text('div',snapshot.members.filter(m=>category(m)===kind).length,'metric'));counts.append(card);}
    $('[data-workers-scope]').textContent=t('Loaded Workers')+': '+snapshot.members.length+' / '+snapshot.totalWorkers+' · '+t('Linked work')+': '+snapshot.members.reduce((n,m)=>n+m.work.length,0)+' / '+snapshot.totalVisibleWork+' · '+t('Overview and filters cover loaded Workers only.')+' '+t(document.body.dataset.canOperate==='true'?'Other accounts work is hidden.':'Work details require an operator account.');
    const term=$('[data-workers-search]').value.toLocaleLowerCase(),filter=$('[data-workers-status]').value,source=$('[data-workers-source]').value;
    const priority={PENDING:0,DISCONNECTED:1,RUNNING:2,IDLE:3,OFFLINE:4};
    const members=snapshot.members.filter(m=>(!filter||category(m)===filter)&&(!source||m.source===source)&&(!term||[m.mark,m.worker.workerId,m.worker.runtimeType,...m.work.flatMap(w=>[w.title,w.task_id,w.plan_id,w.plan_title,w.skill_ref,w.ai_model,w.member_name])].filter(Boolean).join(' ').toLocaleLowerCase().includes(term)))
      .sort((a,b)=>priority[category(a)]-priority[category(b)]||a.worker.workerId.localeCompare(b.worker.workerId));
    const list=$('[data-workers-list]');list.replaceChildren();
    for(const m of members){
      const tr=text('tr'),name=text('td'),person=text('div',null,'workers-person');
      const workerName=text('strong',m.worker.workerId);workerName.dataset.i18nSkip='';
      person.append(text('span',m.mark,'workers-mark'),workerName);
      name.append(person,text('small',t(label[m.source]||'Unknown')));
      const work=text('td');for(const w of m.work.slice(0,3)){work.append(text('strong',w.title),text('small',(w.plan_title||w.plan_id||t('Not recorded'))+' · '+(w.skill_ref||t('Not recorded'))),text('small',w.ai_model||t('Not recorded')));if(w.display_state==='INTERRUPTED')work.append(text('small',t(w.display_state)));if(w.member_name)work.append(text('small',t('Team member')+': '+w.member_name));}
      if(!m.work.length)work.append(text('span',t('No visible current work')));
      if(m.visibleWorkCount>3||m.visibleWorkCount>m.work.length)work.append(text('small',t('Active work shown')+': '+m.work.length+' / '+m.visibleWorkCount));
      const events=m.work.flatMap(w=>w.events||[]).sort((a,b)=>b.time-a.time),recent=text('td');recent.append(text('span',events.length?t(events[0].toolName||events[0].runtimeEvent||events[0].type):t('Last heartbeat')),text('small',date(events[0]?.time||m.worker.lastHeartbeatAt)));
      const state=text('td'),badge=text('span',t(label[category(m)]),'badge');
      badge.dataset.status=category(m)==='IDLE'?'ACTIVE':category(m);
      state.append(badge,text('small',t(m.managementStatus)));
      if(stale(m))state.append(text('small',t('A connection issue does not confirm the remote process has stopped.')));
      const actions=text('td'),open=text('button',t(category(m)==='PENDING'?'Handle':'View'),'btn ghost');open.type='button';open.dataset.workerId=m.worker.workerId;open.onclick=()=>openDetail(m.worker.workerId);actions.append(open);tr.append(name,work,recent,state,actions);list.append(tr);
    }
    if(!members.length){const cell=text('td',t('No matching Workers'),'empty');cell.colSpan=5;const row=text('tr');row.append(cell);list.append(row);}
    if(selected)renderDetail();
  }
  function facts(host,rows){const dl=text('dl');for(const [key,value] of rows){dl.append(text('dt',t(key)),text('dd',value==null||value===''?t('Not recorded'):value));}host.append(dl);}
  function link(host,label,url){const a=text('a',t(label),'btn ghost');a.href=url;a.dataset.focus=label;host.append(a);}
  function workerForm(host,m,action,label,help){
    if(document.body.dataset.canOperate!=='true')return;
    const form=text('form');form.method='post';form.action='/ui/workers/'+encodeURIComponent(m.worker.workerId)+'/'+action;
    const csrf=document.createElement('input');csrf.type='hidden';csrf.name='_csrf';csrf.value=$('meta[name="csrf-token"]').content;
    const button=text('button',t(label),'btn ghost');button.type='submit';button.dataset.focus=action;button.disabled=action==='drain'?m.managementStatus!=='ACTIVE':m.managementStatus==='OFFLINE'||m.worker.activeLeases>0;
    form.append(csrf,button,text('p',t(help),'help'));
    form.onsubmit=async event=>{
      event.preventDefault();
      if (await window.aiwConfirm(help,{title:label,target:m.worker.workerId})) HTMLFormElement.prototype.submit.call(form);
    };
    host.append(form);
  }
  function unregisterControl(host, member) {
    if (document.body.dataset.canAdmin !== 'true') return;
    const worker = member.worker;
    const allowed = (member.managementStatus === 'OFFLINE' || stale(member))
      && worker.activeLeases === 0 && member.visibleWorkCount === 0;
    const button = text('button', t('Unregister Worker'), 'btn danger');
    button.type = 'button';
    button.dataset.focus = 'unregister';
    button.disabled = !allowed || unregistering;
    host.append(button);
    if (!allowed) host.append(text('p', t('Only offline or disconnected Workers without active work can be removed.'), 'help'));
    button.onclick = async () => {
      if (unregistering || !await window.aiwConfirm('Remove this registration from the list? Task history is kept.', {
        danger:true, title:'Unregister Worker', target:worker.workerId
      })) return;
      unregistering = true;
      button.disabled = true;
      const notice = $('[data-workers-detail-notice]');
      notice.textContent = '';
      try {
        const response = await fetch('/api/r1/worker-registrations/' + encodeURIComponent(worker.workerId) + '/unregister', {
          method:'POST',
          headers:{'Content-Type':'application/json','X-CSRF-Token':$('meta[name="csrf-token"]').content},
          body:JSON.stringify({
            expectedHeartbeatMs:Date.parse(worker.lastHeartbeatAt),
            reason:'Removed inactive Worker registration from the Workers page'
          })
        });
        const result = await response.json().catch(() => null);
        if (!response.ok || result?.state !== 'UNREGISTERED') throw Error(result?.error || t('Could not remove the Worker.'));
        if (selected === worker.workerId) $('[data-workers-close]').click();
        snapshot.members = snapshot.members.filter(m => m.worker.workerId !== worker.workerId);
        snapshot.totalWorkers = Math.max(0, snapshot.totalWorkers - 1);
        render();
        $('[data-workers-feedback]').textContent = t('Worker removed') + ' · ' + worker.workerId;
      } catch (error) {
        notice.textContent = error.message;
      } finally {
        unregistering = false;
        button.disabled = false;
      }
    };
  }
  function closeDetail(){
    const id=selected;selected=null;dialog.hidden=true;
    ([...document.querySelectorAll('[data-worker-id]')].find(n=>n.dataset.workerId===id)||$('[data-workers-search]')).focus();
  }
  function openDetail(id){
    selected=id;selectedAttempt=null;
    const member=snapshot.members.find(item=>item.worker.workerId===id);
    if(member?.work.length===1)selectedAttempt=member.work[0].attempt_id;
    renderDetail();
    dialog.hidden=false;
    window.aiwDesktopWindow?.open(dialog,{title:$('#workers-detail-title').textContent||id,icon:'workers',onClose:closeDetail});
  }
  function renderDetail(){
    const m=snapshot.members.find(m=>m.worker.workerId===selected),host=$('[data-workers-detail-body]'),notice=$('[data-workers-detail-notice]'),select=$('[data-workers-work]');
    const focused=host.contains(document.activeElement)?document.activeElement.dataset.focus:null;
    $('[id="workers-detail-title"]').textContent=m?'Worker '+m.mark:t('Worker');notice.textContent=loadFailed?t('Refresh failed; the previous snapshot is retained.'):'';
    if(!m){notice.textContent=t('Worker is outside the loaded snapshot.');host.replaceChildren();select.replaceChildren();return;}
    select.replaceChildren(new Option(t('Choose an execution'),''));for(const w of m.work)select.add(new Option(w.title+' · '+w.attempt_no,w.attempt_id));
    const current=m.work.find(w=>w.attempt_id===selectedAttempt);select.value=current?.attempt_id||'';select.disabled=m.work.length===0;
    if(selectedAttempt&&!current)notice.textContent=t('The selected execution changed. No command was sent.');
    const opened=new Set([...host.querySelectorAll('details[open]')].map(n=>n.dataset.section));host.replaceChildren();
    if(current){
      const interrupted=current.display_state==='INTERRUPTED';
      host.append(text('h3',t('Current work')));facts(host,[['Team member',current.member_name],['Task',current.title],['Plan',current.plan_title||current.plan_id],['Status',t(current.display_state||current.phase||current.task_state)]]);
      if(interrupted)host.append(text('p',t('Lease expired')+' · '+date(current.lease_expires_at),'help'));
      const instruction=text('details');instruction.dataset.section='instruction';instruction.open=opened.has('instruction');instruction.append(text('summary',t('Task')),text('pre',current.instruction));if(current.instruction_truncated)instruction.append(text('p',t('Instruction truncated for this view.'),'help'));host.append(instruction);
      const links=text('div',null,'workers-links'),params=new URLSearchParams({view:'workbench',source:current.workbench_source,plan:current.plan_id,task:current.task_id,attempt:current.attempt_id});
      link(links,'Open full workbench','/ui/configurations?'+params);
      if(interrupted)link(links,'Review interrupted execution','/ui/authority?'+new URLSearchParams({stopTask:current.task_id})+'#execution-recovery');
      else if(current.phase)link(links,'Execution controls in workbench','/ui/configurations?'+params+'#worker-run');else host.append(text('p',t('No live control channel recorded.'),'help'));
      link(links,'View execution history','/ui/tasks?execution='+encodeURIComponent(current.plan_id));
      if(current.pending)link(links,'Open questions and approvals','/ui/questions?planId='+encodeURIComponent(current.plan_id));host.append(links);
      host.append(text('h3',t('Process')));for(const e of current.events||[])host.append(text('p',date(e.time)+' · '+t(e.toolName||e.runtimeEvent||e.type)+(e.status?' · '+t(e.status):'')));
      if(!current.events?.length)host.append(text('p',t('Not recorded'),'help'));
      facts(host,[['Runtime',current.ai_runtime],['Provider',current.ai_provider],['Model',current.ai_model],['Effort',current.ai_effort],['Method',current.skill_ref]]);
      host.append(text('h3',t('Recorded usage')),text('p',t('Estimates are not invoices; cached tokens are part of input.'),'help'));
      const usage=current.usage;facts(host,[['Round count',null],['Model calls',usage?number(usage.calls):null],...['input','cached','output'].map((key,i)=>[['Input tokens','Cached tokens','Output tokens'][i],usage?number(usage[key+'_tokens'])+(usage['missing_'+key]>0?' · '+usage['missing_'+key]+' '+t('Missing values in calls'):''):null])]);
      for(const price of current.prices||[])facts(host,[['Known estimates',Number.isSafeInteger(price.cost_micros)?(price.cost_micros/1000000).toLocaleString(window.aiwI18n?.locale||undefined,{maximumFractionDigits:6})+' '+price.currency:null]]);
      if(!current.prices?.length)facts(host,[['Known estimates',null]]);
      if(usage)facts(host,[['Unpriced calls',number(Math.max(0,usage.calls-(current.prices||[]).reduce((n,p)=>n+p.priced_calls,0)))]]);
    }else{host.append(text('p',t(m.work.length?'Choose an execution':'No visible current work'),'help'));if(m.pendingCount>0)link(host,'Open questions and approvals','/ui/questions');}
    if(m.visibleWorkCount>m.work.length)host.append(text('p',t('More work may exist outside this snapshot.'),'help'));
    const diagnostics=text('details');diagnostics.dataset.section='diagnostics';diagnostics.open=opened.has('diagnostics');diagnostics.append(text('summary',t('Connection diagnostics')));
    facts(diagnostics,[['Internal references',m.worker.workerId],['Management status',t(m.managementStatus)],['Registered at',date(m.registeredAt)],['Last heartbeat',date(m.worker.lastHeartbeatAt)],['Concurrency and active leases',m.worker.maxConcurrency+' / '+m.worker.activeLeases],['Capabilities',m.worker.capabilities.join(', ')],['Source',t(label[m.source]||'Unknown')]]);
    if(m.source==='UNKNOWN')diagnostics.append(text('p',t('Source is unknown without a formal origin record.'),'help'));
    if(current)facts(diagnostics,[['Task',current.task_id],['Internal references',current.attempt_id]]);host.append(diagnostics);
    workerForm(host,m,'drain','Stop accepting new tasks','Current tasks continue.');workerForm(host,m,'offline','Mark offline','This does not terminate the remote process.');
    unregisterControl(host,m);
    if(focused)[...host.querySelectorAll('[data-focus]')].find(n=>n.dataset.focus===focused)?.focus();
  }
  async function refresh(){
    if(busy||unregistering)return;busy=true;$('[data-workers-refresh]').disabled=true;
    try{const response=await fetch('/api/r1/fleet/workers',{credentials:'same-origin'});if(!response.ok||response.redirected||!response.headers.get('content-type')?.includes('application/json'))throw new Error();snapshot=await response.json();loadFailed=false;render();$('[data-workers-feedback]').textContent=t('Updated')+': '+date(snapshot.observedAt);}
    catch(_){loadFailed=true;$('[data-workers-feedback]').textContent=t('Refresh failed; the previous snapshot is retained.');if(selected)renderDetail();}
    finally{busy=false;$('[data-workers-refresh]').disabled=false;}
  }
  $('[data-workers-close]').onclick=()=>{
    if(window.aiwDesktopWindow?.has(dialog))window.aiwDesktopWindow.close(dialog);else closeDetail();
  };
  $('[data-workers-work]').onchange=e=>{selectedAttempt=e.target.value||null;renderDetail();};
  for(const key of ['search','status','source'])$('[data-workers-'+key+']').addEventListener(key==='search'?'input':'change',render);
  $('[data-workers-refresh]').onclick=refresh;window.addEventListener('aiw:locale-changed',()=>{translate();render();});
  translate();$('[data-workers-feedback]').textContent=t('Loading');refresh();
  const timer=setInterval(()=>{if(!document.hidden)refresh();},8000);window.addEventListener('pagehide',()=>clearInterval(timer));
  window.addEventListener('pageshow',event=>{if(event.persisted)location.reload();});
})();
