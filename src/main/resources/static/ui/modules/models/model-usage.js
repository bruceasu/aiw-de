'use strict';
(() => {
  const $=id=>document.getElementById(id), owner=document.querySelector('meta[name="configuration-owner"]').content;
  const csrf=document.querySelector('meta[name="csrf-token"]').content;
  const params=new URLSearchParams(window.location.search),filter={planId:params.get('planId')||null,taskId:params.get('taskId')||null};
  const words=()=>window.aiwI18n?.group('modelUsage.requests') ?? {};
  const summaryWords=()=>window.aiwI18n?.group('modelUsage.summary') ?? {};
  const sourceWords=()=>window.aiwI18n?.group('modelUsage.source') ?? {};
  const node=(tag,text,cls)=>{const n=document.createElement(tag);if(text!=null)n.textContent=text;if(cls)n.className=cls;return n;};
  const repairWords=()=>window.aiwI18n?.group('modelUsage.repair') ?? {};
  const reviewStageWords=()=>window.aiwI18n?.group('modelUsage.review') ?? {};
  const number=value=>value==null?words().unknown:Number.isSafeInteger(value)?value.toLocaleString(window.aiwI18n?.locale||'en'):words().unknown;
  const amount=(value,currency)=>Number.isSafeInteger(value)?(value/1000000).toLocaleString(window.aiwI18n?.locale||'en',{maximumFractionDigits:6})+' '+currency:null;
  const actionWords=()=>window.aiwI18n?.group('modelUsage.actions') ?? {};
  const linkedTaskWords=()=>window.aiwI18n?.t('modelUsage.linkedTask');
  let snapshot=null, generation=0, busy=false, sources=null, sourceError=false, sourceGeneration=0, actionBusy=false, actionResult=null, actionTask=null;
  function renderActionResult(host){
    const a=actionWords();
    if(actionResult)host.append(node('p',actionResult==='REPAIR_REQUESTED'?(linkedTaskWords()):(a[actionResult]||a.failed)));
    if(actionTask)host.append(node('code',actionTask));
  }
  function renderSources(){
    const w=sourceWords(),host=$('model-price-status');
    if(sourceError){host.textContent=w.title+' · '+w.unavailable;renderActionResult(host);return;}
    if(!sources){host.textContent=w.title+' · '+w.pending;return;}
    const a=actionWords();
    host.replaceChildren();
    for(const row of sources.length?sources:[{provider:'openai',status:'PENDING'},{provider:'deepseek',status:'PENDING'}]){
      const locale=window.aiwI18n?.locale||'en';
      const repair=(repairWords())[row.repair_stage]
        ||(reviewStageWords())[row.repair_stage];
      const repairStatus=['VERIFYING','INSTALLING','INSTALLED','VERIFICATION_FAILED','AWAITING_ADMIN','APPROVED_BY_ADMIN','REJECTED_BY_ADMIN','REVIEW_AGAIN'].includes(row.repair_stage);
      const status=row.repair_needed||repairStatus?(repair||w.repair):({PENDING:w.pending,RUNNING:w.running,OBSERVED_INCOMPLETE:w.observed,FAILED:w.failed}[row.status]||w.unavailable);
      const last=row.last_success_ms?' · '+w.last+': '+new Date(row.last_success_ms).toLocaleString(window.aiwI18n?.locale||'en'):'';
      const published=Number.isSafeInteger(row.published_rule_count)&&row.published_rule_count>0?w.published.replace('{count}',number(row.published_rule_count)):'';
      const line=node('div',null,'observations-heading'),label=node('span',row.provider+' · '+status+published+last);
      if(row.status==='FAILED'&&row.failure_code)label.append(node('small',' · '+a.reason+': '+(row.structure_reason||row.failure_code)));
      line.append(label);
      for(const action of ['retry','repair']){
        if(action==='repair'&&row.status!=='FAILED')continue;
        const button=node('button',a[action],'btn ghost');button.type='button';button.disabled=actionBusy||row.status==='RUNNING';
        button.addEventListener('click',()=>priceAction(row.provider,action));line.append(button);
      }
      host.append(line);
    }
    renderActionResult(host);
  }
  async function priceAction(provider,action){
    if(actionBusy)return;actionBusy=true;actionResult=null;actionTask=null;renderSources();
    try{
      const response=await fetch('/api/r1/authority/execution-configurations/price-action',{method:'POST',credentials:'same-origin',headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},body:JSON.stringify({provider,action})});
      if(!response.ok)throw new Error('failed');const result=await response.json();actionResult=result.state;actionTask=typeof result.taskId==='string'?result.taskId:null;
    }catch(error){actionResult='failed';}
    finally{actionBusy=false;await loadSources();renderSources();}
  }
  async function loadSources(){
    const current=++sourceGeneration;
    try{
      const response=await fetch('/api/r1/authority/execution-configurations/state?kind=model-price-status',{method:'POST',credentials:'same-origin',headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},body:'{}'});
      if(!response.ok)throw new Error('unavailable');const data=await response.json();
      if(data.protocol!=='aiw.model-price-status.v1'||!Array.isArray(data.sources))throw new Error('invalid');
      if(current===sourceGeneration){sources=data.sources;sourceError=false;renderSources();}
    }catch(error){if(current===sourceGeneration){sourceError=true;renderSources();}}
  }
  function render(){
    const t=words(),host=$('model-usage-records');$('model-usage-title').textContent=t.title;
    $('model-usage-caption').textContent=t.caption+(filter.planId?' · '+t.plan+': '+filter.planId:'')+(filter.taskId?' · '+t.task+': '+filter.taskId:'');$('model-usage-refresh').textContent=t.refresh;
    host.replaceChildren();if(!snapshot){host.append(node('p',busy?t.loading:t.empty,'empty'));return;}
    if(!snapshot.calls.length){host.append(node('p',t.empty,'empty'));return;}
    const s=summaryWords(), totals=snapshot.totals;
    const overview=node('div',null,'observations-detail');overview.append(node('strong',s.heading),node('p',s.coverage,'muted'),node('p',s.calls+': '+number(totals.calls)));
    for(const [name,key,missing] of [[t.input,'known_input','missing_input'],[t.cached,'known_cached','missing_cached'],[t.output,'known_output','missing_output']])
      overview.append(node('p',name+' · '+s.known+': '+number(totals[key])+' ('+number(totals[missing])+' '+s.missing+')'));
    for(const currency of snapshot.currencies)overview.append(node('p',s.estimated+': '+(amount(currency.known_cost_micros,currency.currency)||t.unknown)));
    overview.append(node('p',number(totals.without_estimate)+' '+s.unpriced));host.append(overview);
    const wrap=node('div',null,'observations-table-wrap'),table=node('table',null,'observations-table'),head=node('thead'),hr=node('tr');
    for(const label of [t.request,t.model,t.tokens,t.cost]){const th=node('th',label);th.scope='col';hr.append(th);}head.append(hr);table.append(head);
    const body=node('tbody');for(const row of snapshot.calls){
      const tr=node('tr'),task=node('td'),model=node('td'),tokens=node('td'),cost=node('td');
      task.append(node('strong',row.task_id),node('small',new Date(row.started_ms).toLocaleString(window.aiwI18n?.locale||'en')),
        node('small',t.worker+': '+row.worker_id),node('small',row.purpose==='history-summary'?t.summary:t.task));
      if(row.plan_id)task.append(node('small',t.plan+': '+row.plan_id));
      model.append(node('strong',row.model),node('small',row.provider+' · '+row.protocol));
      tokens.append(node('strong',t.input+' '+number(row.input_tokens)),node('small',t.cached+' '+number(row.cached_tokens)),node('small',t.output+' '+number(row.output_tokens)));
      const estimate=amount(row.cost_micros,row.currency);
      const text=row.connection_kind==='CHATGPT'?t.subscription:row.price_scope!=='TEXT_ONLY'?t.unsupported:estimate||t.pending;
      cost.append(node('strong',text));if(row.state!=='COMPLETED')cost.append(node('small',t.started));
      if(row.snapshot_id)cost.append(node('small',row.snapshot_id+' / '+row.rule_id));
      tr.append(task,model,tokens,cost);body.append(tr);
    }
    table.append(body);wrap.append(table);host.append(wrap);
  }
  async function refresh(){
    if(busy||!owner)return;busy=true;const current=++generation;render();loadSources();
    try{
      const response=await fetch('/api/r1/authority/execution-configurations/state?kind=model-usage',{method:'POST',credentials:'same-origin',headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},body:JSON.stringify(filter)});
      if(!response.ok)throw new Error(words().failed);const data=await response.json();
      if(current!==generation)return;if(data.protocol!=='aiw.model-usage.v1'||data.ownerId!==owner)throw new Error(words().failed);
      snapshot=data;
    }catch(error){if(current===generation){snapshot=null;$('model-usage-records').replaceChildren(node('p',words().failed,'empty'));}}
    finally{if(current===generation){busy=false;if(snapshot)render();}}
  }
  $('model-usage-refresh').addEventListener('click',refresh);
  window.addEventListener('aiw:locale-changed',()=>{render();renderSources();});
  window.addEventListener('pagehide',()=>{++generation;++sourceGeneration;snapshot=null;sources=null;$('model-usage-records').replaceChildren();});
  window.addEventListener('pageshow',event=>{if(event.persisted){busy=false;refresh();}});
  if(window.aiwI18n?.ready)refresh();
  else window.addEventListener('aiw:i18n-ready',refresh,{once:true});
})();
