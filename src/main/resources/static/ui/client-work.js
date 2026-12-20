(() => {
  'use strict';
  const $=id=>document.getElementById(id);
  const node=(tag,value,className)=>{
    const element=document.createElement(tag);
    if(value!=null)element.textContent=value;
    if(className)element.className=className;
    return element;
  };
  const local=(zh,en)=>window.aiwI18n?.locale==='en'?en:zh;
  const csrf=document.querySelector('meta[name="csrf-token"]').content;
  async function request(url,input,options={}){
    const response=await fetch(url,{...options,method:input===undefined?'GET':'POST',
      headers:input===undefined?undefined:{'Content-Type':'application/json','X-CSRF-Token':csrf},
      body:input===undefined?undefined:JSON.stringify(input)});
    const result=await response.json().catch(()=>null);
    if(!response.ok||!result){
      const error=new Error(result?.message||result?.error||result?.detail||'HTTP '+response.status);
      error.httpStatus=response.status;
      throw error;
    }
    return result;
  }
  const api=(path,body,options)=>request('/api/client-work'+path,body,options);
  const dialog=$('client-work-dialog'),content=$('business-content'),heading=$('business-heading');
  const launch=$('business-list'),create=$('business-create'),close=$('business-close'),notice=$('business-status');
  const path=id=>'/'+encodeURIComponent(id);
  const query=url=>api(url,undefined,{cache:'no-store',signal:AbortSignal.timeout(15000)});
  const read=id=>query(path(id));
  const help=message=>node('p',message,'help');
  const line=()=>node('div',null,'business-actions');
  const defaultZone=Intl.DateTimeFormat().resolvedOptions().timeZone||'UTC';
  const zones=[...new Set([defaultZone,'UTC',...(Intl.supportedValuesOf?.('timeZone')||[])])];
  let working=false,dirty=false,paused=false,page=0;

  function report(message){
    notice.textContent=message;
    if(message)notice.scrollIntoView({block:'nearest'});
  }
  function localizedError(err){
    const messages={
      'The business record changed. Check the latest version.':'其他窗口已更新记录，请核对最新版本。',
      'The draft version changed. Check the latest version.':'草案版本已变化，请查看最新记录。',
      'Choose a time zone such as Asia/Tokyo or UTC.':'请填写有效时区，例如 Asia/Tokyo 或 UTC。',
      'Choose a valid date in the selected time zone.':'请核对所选时区的日期。',
      'Check the business fields and their length.':'请填写必填内容，并核对字数。指定跟进日期时须填写下一步。',
      'Withdraw the pending change to keep the confirmed agreement.':'如要保留已确认的原约定，请撤回待确认的变更。',
      'Resume follow-up before editing.':'跟进已暂停，请先恢复跟进。',
      'Follow-up is already active.':'这条记录已恢复跟进。',
      'Record the agreed terms first.':'请先登记客户已确认的约定。',
      'Delivery records changed. Check the latest entries.':'交付记录已更新，请先核对最新内容。',
      'The employee report changed or is unavailable. Review the task again.':'员工报告有变或无法读取，请重新核对任务。',
      'Enter a valid time that has already passed.':'请填写已经发生的实际时间。',
      'Enter a positive amount with up to six decimal places.':'请填写大于零的金额，最多六位小数。',
      'Enter a valid currency code.':'请填写有效的三字母币种代码。',
      'Enter a positive whole number of minutes (up to 999999).':'请填写 1 至 999999 之间的整数分钟。',
      'This entry was already voided.':'这条记录已作废。',
      'The repeated capability gap is no longer confirmed.':'目前的分工记录已不能确认这项重复能力缺口。',
      'The trial evidence changed. Review a new proposal.':'试岗依据已变化，请核对新的提议。',
      'The trial state has changed.':'试岗状态已变化，请核对最新记录。',
      'There is already an open trial for this capability gap.':'这项能力缺口已有待处理的试岗。',
      'Enter a nonnegative trial amount with up to six decimals.':'请输入大于等于零的试岗金额，最多六位小数。',
      'A trial over the agreed cost cannot pass.':'试岗费用超过约定上限，不能登记为通过。',
      'Select a valid repair record.':'请选择有效的退修记录。',
      'This repair belongs to a different agreement version.':'这次退修属于另一版约定。',
      'A permission for this purpose is already recorded.':'这个用途已有授权记录。',
      'This permission was already withdrawn.':'这个授权已撤回。',
      'Record an active permission for this version and purpose first.':'请先登记这个版本和用途的有效授权。',
      'This reminder is no longer active.':'这个提醒已失效。',
      'Choose a valid reminder date from today onward and a valid time zone.':'请选择今天或之后的有效提醒日期和时区。',
      'Remove the permission reference from the case study.':'请从案例中移除授权依据编号。',
      'This receipt reference is already recorded. Recheck the original entry.':'此收款依据已登记，请核对原记录。',
      'The currency must match the verified receipts.':'已核对的收款与新应收币种不同，不能合并。',
      'A reply cannot precede the delivery.':'客户回复时间不能早于这版的发送时间。',
      'This receipt has changed.':'这笔收款记录已更新。',
      'This version was already recorded as sent.':'该版本已登记发送。',
      'This support request is already closed.':'此售后事项已关闭。',
      'Check this delivery version against the current agreement and report first.':'约定或交付物已变化，请重新核验。',
      'This business record is unavailable.':'无法访问这条业务记录。',
      'This version is no longer accepted.':'这个交付版本已不再处于客户验收通过状态，请核对最新回复。',
      'Remove client details, dates, amounts, paths and secrets from the method.':'请从工作方法中移除客户资料、日期、金额、路径和密钥。',
      'Summarize the method without copying original material or references.':'请概括通用方法，移除原文和本次依据编号。'
    };
    return local(messages[err.message]||err.message,err.message);
  }
  async function act(work){
    if(working)return;
    working=true;content.disabled=true;close.disabled=true;report('');
    try{await work();}
    catch(err){report(localizedError(err));}
    finally{working=false;content.disabled=false;close.disabled=false;}
  }
  function button(label,callback,primary=false){
    const control=node('button',label,primary?'btn primary':'btn ghost');
    control.type='button';control.onclick=()=>act(callback);
    return control;
  }
  function screen(title){
    heading.textContent=title;content.replaceChildren();report('');dirty=false;
    dialog.scrollTop=0;heading.focus({preventScroll:true});
  }
  function start(callback){
    if(dialog.open||working)return;
    dialog.showModal();screen(local('业务跟进','Business follow-up'));
    act(callback);
  }
  async function discard(){
    return !dirty||await window.aiwConfirm(local('放弃尚未保存的业务修改？','Discard unsaved business edits?'));
  }
  close.onclick=async()=>{if(!working&&await discard())dialog.close();};
  dialog.oncancel=event=>{event.preventDefault();close.click();};
  dialog.onclose=()=>{dirty=false;content.replaceChildren();};
  content.addEventListener('input',()=>{dirty=true;});
  window.addEventListener('beforeunload',e=>{
    if(dialog.open&&dirty){e.preventDefault();e.returnValue='';}
  });

  function when(date,zone,showUrgency=true){
    if(!date)return node('span',local('日期待定','Date open'),'help');
    const result=node('span',date+' · '+zone,'business-date');
    if(showUrgency){
      // An older browser may not know every IANA zone supported by the server.
      let parts;
      try{parts=new Intl.DateTimeFormat('en',{timeZone:zone,year:'numeric',month:'2-digit',day:'2-digit'}).formatToParts(new Date());}
      catch(_){return result;}
      const today=['year','month','day'].map(key=>parts.find(p=>p.type===key).value).join('-');
      if(date<=today){
        result.classList.add('business-due');
        result.textContent=(date===today?local('今天','Today'):local('已过期','Past due'))+' · '+result.textContent;
      }
    }
    return result;
  }
  function delivery(offer,confirmed,active=true){
    const row=line();
    row.append(node('strong',offer.terms.clientAlias),node('span',
      (confirmed?local('客户已确认','Client confirmed'):local('我方草案','Our draft'))+' v'+offer.version,'pill neutral'),
      node('span',confirmed?local('约定交期','Agreed delivery'):local('拟定交期','Proposed delivery'),'help'),
      when(offer.terms.deliveryDate,offer.terms.zone,active));
    return row;
  }
  function next(follow,active=true){
    const row=node('div',null,'business-next');
    row.append(node('strong',local('下一步','Next step')),node('span',follow.nextStep||local('尚未安排','Unscheduled')));
    if(follow.followDate)row.append(when(follow.followDate,follow.zone,active));
    return row;
  }
  function navigation(index,more,load){
    const nav=line();
    if(index>0)nav.append(button(local('上一页','Previous'),()=>load(index-1)));
    if(index>0||more)nav.append(node('span',local('第 '+(index+1)+' 页','Page '+(index+1)),'help'));
    if(more)nav.append(button(local('下一页','Next'),()=>load(index+1)));
    content.append(nav);
  }
  async function queue(index=0,showPaused=paused){
    const result=await query('?paused='+showPaused+'&page='+index);
    paused=showPaused;page=index;screen(local('业务跟进','Business follow-up'));
    const filters=line();
    for(const [flag,label] of [[false,local('跟进中','Active')],[true,local('已暂停','Paused')]]){
      const filter=button(label,()=>queue(0,flag),flag===paused);
      filter.setAttribute('aria-pressed',String(flag===paused));filters.append(filter);
    }
    filters.append(button(local('刷新','Refresh'),()=>queue(page)));
    content.append(filters,help(local('较早的跟进日或交期排在前面。客户尚未确认变更时，仍按原约定排序。仅供查看，不会自动联系客户。',
      'Sorted by the earlier of follow-up and delivery. A pending change keeps the agreed deadline. No clients are contacted.')));
    const rows=node('div',null,'business-queue');
    for(const item of result.items){
      const row=button('',()=>openRecord(item.id));
      const head=line();
      head.append(node('strong',item.clientAlias),node('span',item.title));
      const dates=line();
      dates.append(node('span',(item.confirmed?local('已确认','Confirmed'):local('拟定','Draft'))+' v'+item.version),
        when(item.deliveryDate,item.zone,!paused));
      if(item.confirmed&&item.pendingVersion)dates.append(node('span',local('待确认变更','Pending')+' v'+item.pendingVersion,'pill neutral'));
      row.append(head,dates,next(item.followUp,!paused));rows.append(row);
    }
    if(!result.items.length)rows.append(help(paused?local('没有已暂停的事项。','No paused records.'):
      local('还没有跟进中的事项。','No active records.')));
    content.append(rows);navigation(index,result.more,n=>queue(n));
  }
  launch.onclick=()=>start(()=>queue(0,false));
  create.onclick=()=>start(()=>edit({id:null,latest:null},false));

  function offerPanel(offer,confirmation,active){
    const section=node('section',null,'business-offer'+(confirmation?' business-confirmed':''));
    section.append(delivery(offer,!!confirmation,active),node('p',offer.terms.commitment,'business-text'));
    if(confirmation)section.append(help(local('确认依据','Confirmation reference')+' · '+confirmation.reference+
      ' · '+local('登记时间','Recorded')+' '+new Date(confirmation.recordedMs).toLocaleString()));
    return section;
  }
  function display(value,archived=false){
    const {draft,confirmed,followUp}=value.snapshot;
    const group=node('div',null,'business-snapshot'),active=!archived&&!value.paused;
    if(confirmed)group.append(offerPanel(confirmed.offer,confirmed,active));
    if(draft)group.append(offerPanel(draft,null,active));
    group.append(next(followUp,active));return group;
  }
  async function openRecord(id){overview(await read(id));}
  function source(detail){
    if(!detail.id)return;
    const heading=line();
    heading.append(node('strong',detail.title));
    if(detail.taskId){
      const link=node('a',local('查看关联任务','Open linked task'));
      link.href='/ui/tasks?task='+encodeURIComponent(detail.taskId);
      heading.append(link);
    }
    content.append(heading);
  }
  async function linkTask(detail){
    const tasks=await request('/api/tasks');
    screen(local('关联任务','Link task'));
    const form=actionForm(detail,local('保存关联','Save link'),async form=>{
      overview(await api(path(detail.id)+'/task',{taskId:form.elements.task.value,expectedTaskId:detail.taskId}));
    });
    const label=node('label',null,'field'),select=node('select');
    select.name='task';
    select.append(new Option(local('无关联任务','No linked task'),''));
    for(const task of tasks.filter(task=>task.subjectType==='user-task'||task.subjectType==='goal-task')){
      const title=task.instruction?.split('\n',1)[0]||task.id.value;
      select.append(new Option(title.slice(0,120)+' · '+task.state,task.id.value));
    }
    if(detail.taskId&&!Array.from(select.options).some(item=>item.value===detail.taskId))
      select.append(new Option(detail.taskId,detail.taskId));
    select.value=detail.taskId||'';
    label.append(node('span',local('交付任务','Delivery task')),select);
    form.prepend(label);
  }
  function overview(detail){
    const {latest}=detail;
    screen(local('业务事项','Client work'));
    const nav=line();
    nav.append(button(local('跟进清单','All follow-ups'),()=>queue(page)),
      button(local('关联任务','Link task'),()=>linkTask(detail)));
    if(latest?.snapshot.confirmed)nav.append(button(local('交付与收款','Delivery and receipts'),()=>openDelivery(detail.id),true));
    if(latest)nav.append(button(local('版本记录','History'),()=>history(detail,0)));
    content.append(nav);source(detail);
    if(!latest)return;
    const {draft,confirmed}=latest.snapshot;
    if(latest.paused)content.append(help(local('跟进已暂停。原任务和客户约定保持不变。','Follow-up paused. Tasks and agreements are unchanged.')));
    if(confirmed&&draft)content.append(help(local('新版仍是草案。确认变更前，交期按原版计算。','The proposed change does not replace the agreed delivery date.')));
    content.append(display(latest));
    const actions=line();
    if(!latest.paused){
      if(draft)actions.append(button(local('登记客户确认','Record client confirmation'),()=>confirmDraft(detail),true));
      actions.append(button(local('更新下一步','Update next step'),()=>edit(detail,true),!draft),
        button(draft?local('编辑草案','Edit draft'):local('拟定变更','Propose change'),()=>edit(detail,false)));
      if(draft&&confirmed)actions.append(button(local('撤回变更','Withdraw change'),()=>decide(detail,'WITHDRAW')));
    }
    actions.append(button(latest.paused?local('恢复跟进','Resume follow-up'):local('暂停跟进','Pause follow-up'),
      ()=>decide(detail,latest.paused?'RESUME':'PAUSE')));
    content.append(actions,help(local('登记约定不会自动派工、发送消息或记录收款。客户确认约定后，可另行登记交付和收款。',
      'Recording terms never assigns work, sends a message or records payment. After agreement, record delivery and receipts separately.')));
  }
  async function history(detail,index){
    const result=await query(path(detail.id)+'/history?page='+index);
    screen(local('版本记录','Business history'));
    content.append(button(local('返回业务事项','Back to record'),()=>openRecord(detail.id)));
    source(detail);
    const kinds={DRAFT:local('保存草案','Draft saved'),FOLLOW_UP:local('更新跟进','Follow-up updated'),
      CONFIRM:local('登记客户确认','Client confirmation recorded'),WITHDRAW:local('撤回变更','Change withdrawn'),
      PAUSE:local('暂停跟进','Follow-up paused'),RESUME:local('恢复跟进','Follow-up resumed')};
    for(const event of result.items){
      const row=node('details',null,'business-history');
      row.append(node('summary','#'+event.revision+' · '+kinds[event.kind]+' · '+new Date(event.createdMs).toLocaleString()),
        display(event,true));
      content.append(row);
    }
    navigation(index,result.more,n=>history(detail,n));
  }

  function field(label,name,value,max,options={}){
    const wrapper=node('label',null,'field'),control=node(options.rows?'textarea':'input');
    if(options.rows)control.rows=options.rows;
    else control.type=options.type||'text';
    if(max)control.maxLength=max;
    control.name=name;control.autocomplete='off';control.value=value||'';
    control.required=!!options.required;
    wrapper.append(node('span',label),control);return wrapper;
  }
  function calendar(label,name,value,zone){
    const row=node('div',null,'business-calendar');
    const timeZone=field(local('时区','Time zone'),'zone',zone,80,{required:true});
    const options=node('datalist');options.id='business-zones';
    for(const city of zones)options.append(new Option(city,city));
    timeZone.querySelector('input').setAttribute('list',options.id);
    row.append(field(label,name,value,null,{type:'date'}),timeZone,options);
    return row;
  }
  function actionForm(detail,submit,save,onCancel){
    const form=node('form');
    const controls=line(),apply=node('button',submit,'btn primary');
    apply.type='submit';
    controls.append(apply,button(local('取消','Cancel'),async()=>{
      if(!await discard())return;
      if(onCancel)return onCancel();
      if(detail.latest)overview(detail);else dialog.close();
    }));
    form.onsubmit=event=>{event.preventDefault();act(()=>save(form));};
    form.append(controls);content.append(form);return form;
  }
  function edit(detail,onlyNext){
    const prior=detail.latest?.snapshot;
    const terms=(prior?.draft||prior?.confirmed?.offer)?.terms;
    const follow=prior?.followUp;
    const label=onlyNext?local('更新下一步','Update next step'):local('保存我方草案','Save draft terms');
    screen(onlyNext?label:prior?local('拟定客户约定','Draft client terms'):local('记录业务事项','Add business record'));
    source(detail);
    content.append(help(local('单独保存在当前控制台账号。关闭登录时本机用户共用此账号。只用客户代号，不填密钥、账号或客户原件。不会自动提供给员工或模型。',
      'Saved separately in this console account. Local users share it if sign-in is off. Use aliases, no secrets or original client documents. Nothing is forwarded to employees or models.')));
    if(onlyNext)content.append(help(local('更新跟进不会更改约定版本或交期。','Updating the next step keeps the agreement version and delivery date.')));
    else if(prior?.confirmed)content.append(help(local('在客户确认新版之前，原版继续有效。','The confirmed version stays in effect until the client agrees to a change.')));
    const form=actionForm(detail,label,async form=>{
      const value=key=>form.elements.namedItem(key).value.trim();
      const nextTerms=onlyNext?terms:{clientAlias:value('clientAlias'),commitment:value('commitment'),
        deliveryDate:value('deliveryDate')||null,zone:value('zone')};
      const nextFollow=onlyNext||!prior?{nextStep:value('nextStep'),followDate:value('followDate')||null,zone:value('zone')}:follow;
      if(nextFollow.followDate&&!nextFollow.nextStep){
        report(local('选择跟进日期后，请填写下一步。','Enter a next step for the follow-up date.'));return;
      }
      if(detail.id)await write(detail,'',{terms:nextTerms,followUp:nextFollow});
      else overview(await api('',{title:value('title'),terms:nextTerms,followUp:nextFollow}));
    });
    const inputs=node('div');
    if(!detail.id)inputs.append(field(local('委托标题','Commission title'),'title','',160,{required:true}));
    if(!onlyNext){
      inputs.append(field(local('客户代号','Client alias'),'clientAlias',terms?.clientAlias,80,{required:true}),
        field(local('约定的交付物、范围和验收方法','Deliverables, scope and acceptance checks'),'commitment',terms?.commitment,3000,{rows:5,required:true}),
        calendar(local('拟定交期（可留空）','Proposed delivery date (optional)'),'deliveryDate',terms?.deliveryDate,terms?.zone||defaultZone));
    }
    if(onlyNext||!prior){
      inputs.append(field(local('下一步（选填）','Next step (optional)'),'nextStep',follow?.nextStep,500,{rows:2}));
      if(onlyNext)inputs.append(calendar(local('跟进日期（可留空）','Follow-up date (optional)'),'followDate',follow?.followDate,follow.zone));
      else inputs.append(field(local('跟进日期（使用上方时区，可留空）','Follow-up date (same time zone, optional)'),'followDate',null,null,{type:'date'}));
    }
    form.prepend(inputs);
  }
  function confirmDraft(detail){
    const draft=detail.latest.snapshot.draft;
    screen(local('登记客户确认','Record client confirmation'));
    source(detail);content.append(offerPanel(draft,null,true));
    content.append(help(local('只在客户已明确接受以上版本后登记。填写可核对的记录编号或日期，不要粘贴原信。系统不会联系客户。',
      'Record this only after the client accepted this exact version. Use a reference or date. Do not paste messages. The client will not be contacted.')));
    const form=actionForm(detail,local('确认登记','Record confirmation'),form=>decide(detail,'CONFIRM',form.elements.reference.value.trim()));
    form.prepend(field(local('确认依据','Confirmation reference'),'reference','',240,{required:true}));
  }
  async function decide(detail,action,reference){
    const {draft,confirmed}=detail.latest.snapshot;
    if(action==='CONFIRM'&&!reference){report(local('请填写确认依据。','Enter a confirmation reference.'));return;}
    const question={
      CONFIRM:local('确认客户已接受这个版本，并登记该事实？','Record that the client has accepted this version?'),
      WITHDRAW:local('撤回待确认的变更，保留原约定和历史？','Withdraw the pending change and keep the agreed terms and history?'),
      PAUSE:local('移至已暂停清单？现有承诺和执行中的任务不会改变。','Move this to the paused list? Existing commitments and tasks stay in place.'),
      RESUME:local('恢复到跟进中的清单？','Return this record to active follow-up?')
    }[action];
    const offer=draft||confirmed.offer;
    if(!await window.aiwConfirm(question,{target:offer.terms.clientAlias+' · v'+offer.version}))return;
    await write(detail,'/decision',{action,draftVersion:['CONFIRM','WITHDRAW'].includes(action)?draft.version:null,reference});
  }
  const deliveryPath=id=>path(id)+'/delivery';
  async function openDelivery(id,tab=0){
    const result=await query(deliveryPath(id));showDelivery(result,tab);
  }
  function entryLabels(){
    return {REVIEW:local('内部核验','Internal review'),SENT:local('登记已发送','Record delivery'),
      REPLY:local('登记客户回复','Record client reply'),DUE:local('登记应收','Set amount due'),
      RECEIPT:local('登记收款','Record receipt'),VOID:local('作废记录','Void entry'),
      EFFORT:local('登记本人用时','Record my time'),EXPENSE:local('登记直接费用','Record direct expense'),
      SUPPORT:local('登记售后','Open support request'),CLOSE:local('关闭售后','Close support request')};
  }
  function resultLabels(){
    return {PASS:local('核验通过','Review passed'),REPAIR:local('需修改','Changes requested'),
      ACCEPTED:local('客户已验收','Client accepted'),VERIFIED:local('已核对','Verified'),
      PENDING:local('待核对','Unverified'),DISPUTED:local('有争议','Disputed'),
      AGREED:local('原约定范围','Within scope'),NEW:local('新增需求','New request')};
  }
  const stamp=ms=>new Date(ms).toLocaleString();
  const artifact=entry=>'#'+entry.id+' · '+entry.fields.artifact;
  function evidence(item){
    const panel=node('details',null,'business-history');
    panel.append(node('summary',local('员工报告摘要','Employee report summary')+' · '+item.verdict+' · '+local('第 ','Attempt ')+item.attemptNo+local(' 次尝试','')));
    const link=node('a',local('查看员工任务 ↗','Open employee task ↗'));
    link.href='/ui/tasks?task='+encodeURIComponent(item.taskId);link.target='_blank';link.rel='noopener';
    panel.append(node('p',item.excerpt,'business-text'),link,help([item.taskId,item.attemptId,item.resultRevision].filter(Boolean).join(' · ')));
    return panel;
  }
  function entryLine(entry){
    const f=entry.fields;
    return ['#'+entry.id,entryLabels()[entry.kind],entry.target?'→ #'+entry.target:null,
      f.artifact,
      f.currency?f.currency+' '+f.amount:null,
      f.minutes?f.minutes+' '+local('分钟','min'):null,resultLabels()[f.result||f.scope],
      f.occurredAt?stamp(f.occurredAt):null,f.reference,f.feedback,f.owner,f.nextStep].filter(Boolean).join(' · ');
  }
  function showEconomics(data,action,editable){
    const {business,entries,balance}=data;
    const totals=node('div',null,'delivery-totals');
    const money=(currency,value)=>value==null?local('未知','Unknown'):currency+' '+value;
    const metric=(label,value)=>{
      const item=node('div');
      item.append(help(label),node('strong',value));totals.append(item);
    };
    const currency=balance.due?.fields.currency;
    metric(local('已核对收款','Verified receipts'),money(currency,currency?balance.verified:null));
    const excess=balance.remaining?.startsWith('-');
    metric(excess?local('多收待核对','Excess to check'):local('待收','Outstanding'),
      money(currency,excess?balance.remaining.slice(1):balance.remaining));
    content.append(totals);
    if(balance.pending)content.append(help(local('待核对收款笔数','Unverified receipt entries')+' · '+balance.pending));
    const figures=node('section',null,'business-offer');
    figures.setAttribute('aria-live','polite');
    content.append(figures);
    const load=async()=>{
      figures.replaceChildren(help(local('正在读取投入与回报…','Loading costs and receipts…')));
      try{
        const summary=await query(path(business.id)+'/economics');
        const info=(label,value)=>node('p',label+' · '+value);
        const unknown=local('未知','Unknown');
        const costs=Object.entries(summary.directExpenses).map(([unit,amount])=>money(unit,amount));
        const models=summary.modelEstimates.map(row=>money(row.currency,row.amount));
        figures.replaceChildren(
          info(local('本人已登记用时','My recorded time'),summary.recordedMinutes==null?unknown:
            summary.recordedMinutes+' '+local('分钟','min')),
          info(local('已登记直接费用','Recorded direct expenses'),costs.join(' / ')||unknown),
          info(local('模型费用估算','Estimated model charges'),models.join(' / ')||unknown),
          info(local('缺少估价的已记录调用','Recorded calls without an estimate'),summary.callsWithoutEstimate),
          info(local('内部退修记录','Internal requests for changes'),summary.internalRepairs),
          info(local('曾被客户退修的版本','Versions returned for changes by client'),summary.clientRepairs),
          help(local('合计仅使用已有记录。模型估算基于已关联派工和用量记录。',
            'Totals reflect available records. Model estimates use linked runs and recorded usage.')));
      }catch{
        figures.replaceChildren(help(local('暂时无法读取投入数据。','Could not load costs and time.')),
          button(local('重试','Retry'),load));
      }
    };
    load();
    if(editable){
      const controls=line();
      controls.append(action('EFFORT'),action('EXPENSE'));content.append(controls);
    }
    const voided=new Set(entries.filter(e=>e.kind==='VOID').map(e=>e.target));
    for(const entry of entries.filter(e=>['EFFORT','EXPENSE'].includes(e.kind)&&!voided.has(e.id)).reverse()){
      const row=node('section',null,'business-offer');
      row.append(node('p',entryLine(entry)));
      if(editable)row.append(action('VOID',entry.id));
      content.append(row);
    }
  }
  function showDelivery(data,tab){
    const {business:detail,entries,balance,source:reportSource}=data;
    const offer=detail.latest.snapshot.confirmed.offer;
    const editable=!detail.latest.paused;
    const reviews=entries.filter(e=>e.kind==='REVIEW').reverse();
    const find=(kind,id)=>entries.find(e=>e.kind===kind&&e.target===id);
    const tickets=entries.filter(e=>e.kind==='SUPPORT').reverse();
    const action=(kind,id,label,primary=false)=>button(label||entryLabels()[kind],()=>deliveryForm(data,tab,kind,id),primary);
    screen(local('交付与收款','Delivery and receipts'));
    const bar=line();
    bar.append(button(local('返回业务事项','Back to record'),()=>openRecord(detail.id)),
      button(local('刷新','Refresh'),()=>openDelivery(detail.id,tab)));
    content.append(bar);source(detail);
    const terms=node('details',null,'business-history');
    terms.append(node('summary',offer.terms.clientAlias+' · '+local('已确认约定','Agreed terms')+' v'+offer.version),
      node('p',offer.terms.commitment,'business-text'),when(offer.terms.deliveryDate,offer.terms.zone,false));
    content.append(terms);
    if(detail.latest.paused)content.append(help(local('跟进已暂停，仅可查看。','Follow-up is paused. Read only.')));
    const tabs=line();
    [local('交付与验收','Delivery and acceptance'),local('收款跟进','Receipts'),
      local('售后','Support')+' ('+tickets.filter(t=>!find('CLOSE',t.id)).length+')',local('投入与回报','Costs and receipts'),
      local('质量与返工','Quality and rework')]
      .forEach((label,index)=>{
        const item=button(label,()=>showDelivery(data,index),tab===index);
        item.setAttribute('aria-pressed',String(tab===index));tabs.append(item);
      });
    content.append(tabs);
    if(tab===0){
      if(editable&&reportSource)content.append(evidence(reportSource),action('REVIEW',null,null,true));
      else if(editable)content.append(help(local('未找到本次派工已完成的员工报告。请先核对任务。','No final employee report for this assignment. Check the task first.')));
      if(!reviews.length)content.append(help(local('尚无内部核验。员工报告不会代替本人核验或客户验收。','No internal review. Employee reports do not establish your approval or client acceptance.')));
      for(const review of reviews){
        const panel=node('section',null,'business-offer'),sent=find('SENT',review.id);
        panel.append(node('strong',artifact(review)),help(local('约定','Terms')+' v'+review.version+' · '+resultLabels()[review.fields.result]+' · '+review.fields.reference),
          evidence(review.source));
        if(sent){
          panel.append(node('p',local('已发送','Sent')+' · '+stamp(sent.fields.occurredAt)+' · '+sent.fields.reference));
          const replies=entries.filter(e=>e.kind==='REPLY'&&e.target===review.id)
            .sort((a,b)=>Date.parse(b.fields.occurredAt)-Date.parse(a.fields.occurredAt)||b.id-a.id);
          for(const reply of replies)panel.append(node('p',entryLine(reply)));
          if(!replies.length)panel.append(help(local('尚未登记客户回复。','No client reply recorded.')));
          if(editable)panel.append(action('REPLY',review.id));
        }else if(editable&&review===reviews[0]&&review.fields.result==='PASS'&&review.version===offer.version
            &&reportSource?.digest===review.source.digest)panel.append(action('SENT',review.id,null,true));
        else panel.append(help(local('未登记发送。只有当前约定和报告的最新通过版本可登记。','No delivery recorded. Only the latest approved version for the current terms and report is eligible.')));
        content.append(panel);
      }
    }else if(tab===1){
      const due=balance.due?.fields,totals=node('div',null,'delivery-totals');
      const labelDue=due&&balance.remaining==null?local('原应收','Previous due'):local('应收','Due');
      for(const [label,value] of [[labelDue,due?.amount],[local('已核对收款','Verified'),due&&balance.verified],
          [balance.remaining?.startsWith('-')?local('多收待核对','Excess to check'):local('待收','Outstanding'),balance.remaining?.replace(/^-/,'')]]){
        const item=node('div');item.append(help(label),node('strong',value?due.currency+' '+value:'—'));totals.append(item);
      }
      content.append(totals);
      if(due)content.append(help(local('应收依据','Amount due reference')+' · '+due.reference+' · '+local('约定','Terms')+' v'+balance.due.version));
      if(balance.remaining==null)content.append(help(local('请按当前约定核对应收总额。','Check the total due for the current agreement.')));
      if(balance.pending)content.append(help(local('未计入已核对收款的笔数','Excluded unverified entries')+' · '+balance.pending));
      if(editable){
        const controls=line();controls.append(action('DUE'),action('RECEIPT',null,null,true));content.append(controls);
      }
      for(const id of [...balance.receipts].reverse()){
        const row=entries[id-1],panel=node('section',null,'business-offer');
        panel.append(node('strong',entryLine(row)));
        if(editable){
          const controls=line();controls.append(action('RECEIPT',id,local('重新核对','Recheck')),action('VOID',id));panel.append(controls);
        }
        content.append(panel);
      }
    }else if(tab===3){
      showEconomics(data,action,editable);
    }else if(tab===4){
      showQuality(data,action,editable);
    }else{
      const sent=reviews.filter(e=>find('SENT',e.id));
      if(!sent.length)content.append(help(local('登记已发送的交付版本后可跟进售后。','Record a delivery before opening support requests.')));
      if(editable&&sent.length)content.append(action('SUPPORT',null,null,true));
      for(const ticket of tickets){
        const panel=node('section',null,'business-offer'),closed=find('CLOSE',ticket.id);
        panel.append(node('strong',artifact(entries[ticket.target-1])+' · '+resultLabels()[ticket.fields.scope]),
          node('p',ticket.fields.feedback,'business-text'),help(local('处理人','Owner')+' · '+ticket.fields.owner),
          node('p',local('下一步','Next step')+' · '+ticket.fields.nextStep));
        if(closed)panel.append(help(local('已关闭','Closed')+' · '+closed.fields.reference));
        else if(editable)panel.append(action('CLOSE',ticket.id));
        content.append(panel);
      }
    }
    if(entries.length){
      const log=node('details',null,'business-history');
      log.append(node('summary',local('全部登记记录','All entries')+' ('+entries.length+')'));
      for(const e of [...entries].reverse()){
        const description=stamp(e.createdMs)+' · v'+e.version+' · '+entryLine(e);
        log.append(node('p',description,'business-text'));
      }
      content.append(log);
    }
  }
  function showQuality(data,action,editable){
    const {entries,business}=data;
    const versions=data.quality||[];
    const agreement=business.latest.snapshot.confirmed.offer.version;
    const record=id=>id==null?null:entries[id-1];
    const repairLabel=entry=>entry.kind==='REVIEW'?local('内部退修','Internal revision'):
      local('客户退修','Client revision');
    const canReview=editable&&data.source;
    if(canReview)content.append(action('REVIEW',null,local('登记核验','Record review'),true));
    if(!versions.length)content.append(help(local('尚无交付核验。','No delivery reviews recorded.')));
    else content.append(help(local('内部退修记录','Internal revisions')+' · '+versions.filter(v=>record(v.reviewId).fields.result==='REPAIR').length+
      ' · '+local('曾被客户退修的版本','Versions returned by the client')+' · '+versions.filter(v=>v.repairReplyIds.length).length));
    for(const version of [...versions].reverse()){
      const review=record(version.reviewId),reply=record(version.currentReplyId),sent=record(version.sentId);
      const prior=record(review.target);
      const panel=node('section',null,'business-offer');
      panel.append(node('strong',artifact(review)),
        help(local('约定','Terms')+' v'+review.version+' · '+resultLabels()[review.fields.result]+' · '+review.fields.reference));
      if(prior){
        const original=prior.kind==='REVIEW'?prior:record(prior.target);
        panel.append(help(local('本次核验处理','This review addresses')+' · '+repairLabel(prior)+' #'+prior.id+' · '+artifact(original)));
      }
      panel.append(evidence(review.source));
      if(sent)panel.append(help(local('已发送','Sent')+' · '+stamp(sent.fields.occurredAt)+' · '+sent.fields.reference));
      if(reply)panel.append(node('p',local('当前客户回复','Current client reply')+' · '+entryLine(reply)));
      else if(sent)panel.append(help(local('等待客户回复','Awaiting client reply')));
      const repairs=(review.fields.result==='REPAIR'?[review]:[]).concat(version.repairReplyIds.map(record));
      for(const repair of repairs){
        const row=node('div',null,'business-history');
        row.append(node('strong',repairLabel(repair)+' #'+repair.id+' · '+repair.fields.reference),
          node('p',repair.fields.reason||local('未登记退修原因','No reason recorded'),'business-text'));
        if(canReview&&review.version===agreement)
          row.append(action('REVIEW',repair.id,local('核验修订版','Review revised version')));
        panel.append(row);
      }
      content.append(panel);
    }
  }
  // Use characteristics of the accepted version. Never paste source text into the next job.
  function localTime(iso){
    if(!iso)return '';
    const date=new Date(iso);
    return new Date(date.getTime()-date.getTimezoneOffset()*60000).toISOString().slice(0,19);
  }
  function deliveryForm(data,tab,kind,id){
    const {business:detail,entries,balance}=data;
    const prior=id?entries[id-1]:null;
    const draftId=data.reuse?.find(row=>row.permissionId===id)?.draftId;
    const draft=draftId?entries[draftId-1].fields:{};
    const offer=detail.latest.snapshot.confirmed.offer;
    const title=kind==='RECEIPT'&&prior?local('重新核对','Recheck'):entryLabels()[kind];
    screen(title);
    content.append(help(local('只登记已发生的事实。不会联系客户、派工或操作资金。请用简短编号代替原件。','Records only. No messages, assignments or transfers. Use brief references, not original documents.')));
    const context=line();
    context.append(node('strong',offer.terms.clientAlias),node('span',local('约定','Terms')+' v'+(prior?.version||offer.version)));
    content.append(context);
    if(prior)content.append(node('p',entryLine(prior),'business-text'));
    if(kind==='REVIEW')content.append(node('p',offer.terms.commitment,'business-text'),evidence(data.source),
      help(local('请核对原件和员工任务。交付物变化后须重新核验。','Check the original deliverable and task. Review each revised deliverable again.')));
    if(kind==='DUE')content.append(help(local('填写本单应收总额。新总额取代上一次总额，已核对收款保留。','Enter the total for this order. It replaces the previous total and keeps verified receipts.')));
    if(kind==='RECEIPT')content.append(help(local('缺少依据、时间或当前应收，币种不符或有争议时，金额不计入已核对收款。','Missing reference, time, current terms, a currency mismatch or a dispute excludes this entry from verified receipts.')));
    const inputs=node('div');
    const form=actionForm(detail,local('确认登记','Record entry'),async()=>{
      const fields={};
      let target=id;
      for(const control of inputs.querySelectorAll('[name]')){
        let value=control.value.trim();
        if(control.name==='target'){target=value?Number(value):null;continue;}
        if(control.disabled)continue;
        if(control.name==='occurredAt'&&value){
          const iso=new Date(value).toISOString();
          if(!localTime(iso).startsWith(value)){report(local('该时间在当前时区无效。','Invalid time for this time zone.'));return;}
          value=iso;
        }
        fields[control.name]=value;
      }
      const subject=target?entries[target-1]:null;
      const summary=[offer.terms.clientAlias,subject?subject.fields.artifact||'#'+target:null,
        fields.artifact,fields.amount?fields.currency+' '+fields.amount:null,resultLabels()[fields.result||fields.scope]].filter(Boolean).join(' · ');
      const confirmation=local('确认已核对这项记录？','Have you checked this entry?');
      if(!await window.aiwConfirm(confirmation,{title,target:summary,danger:kind==='VOID'}))return;
      const sourceDigest=['REVIEW','SENT'].includes(kind)?data.source.digest:null;
      await write(detail,'/delivery',{kind,target,fields,sourceDigest,expectedCount:entries.length},tab);
    },()=>showDelivery(data,tab));
    const ask=(label,key,value='',max=240,required=true)=>inputs.append(field(label,key,value,max,{required,rows:max===500?2:0}));
    const choose=(label,name,options,value='',required=true)=>{
      const row=node('label',null,'field'),select=node('select');
      select.name=name;select.required=required;
      select.append(new Option(required?local('请选择','Choose'):local('无关联退修','No linked revision'), ''));
      for(const [key,text] of options)select.append(new Option(text,key));
      select.value=value;row.append(node('span',label),select);inputs.append(row);return select;
    };
    const result=(keys,value)=>choose(local('结果','Result'),'result',keys.map(key=>[key,resultLabels()[key]]),value);
    if(kind==='REVIEW'){
      ask(local('交付物名称及版本或编号','Deliverable name and version or ID'),'artifact');
      const repairs=entries.filter(e=>e.version===offer.version&&['REVIEW','REPLY'].includes(e.kind)&&e.fields.result==='REPAIR');
      if(repairs.length)choose(local('本次核验处理的退修','Repair addressed by this review'),'target',
        repairs.map(e=>[e.id,(e.kind==='REVIEW'?local('内部','Internal'):local('客户','Client'))+' #'+e.id+' · '+e.fields.reference]),
        id==null?'':String(id),false);
    }
    if(kind==='REVIEW'||kind==='REPLY'){
      const decision=result([kind==='REVIEW'?'PASS':'ACCEPTED','REPAIR']);
      const reason=node('div');
      reason.append(field(local('退修原因','Reason for revision'),'reason','',500,{required:true,rows:3}));
      const update=()=>{
        reason.hidden=decision.value!=='REPAIR';
        reason.querySelector('textarea').disabled=reason.hidden;
      };
      decision.addEventListener('change',update);update();inputs.append(reason);
    }
    if(kind==='EFFORT'){
      ask(local('实际用时（分钟）','Time spent (minutes)'),'minutes','',6);
      inputs.querySelector('[name=minutes]').inputMode='numeric';
    }
    if(kind==='RECEIPT'||kind==='DUE'||kind==='EXPENSE'){
      const saved=kind==='DUE'?balance.due?.fields:prior?.fields;
      ask(kind==='DUE'?local('应收总额','Total due'):local('本笔金额','Amount'),'amount',saved?.amount,25);
      inputs.querySelector('[name=amount]').inputMode='decimal';
      ask(local('币种代码','Currency code'),'currency',saved?.currency||(kind==='EXPENSE'?'':balance.due?.fields.currency),3);
      if(kind==='RECEIPT')result(['PENDING','VERIFIED','DISPUTED'],saved?.result||'PENDING');
    }
    if(['SENT','REPLY','RECEIPT'].includes(kind)){
      const receipt=kind==='RECEIPT';
      const label=receipt?local('到账时间（未知可留空）','Received at (optional)'):kind==='SENT'?local('实际发送时间','Sent at'):local('客户回复时间','Client replied at');
      const time=field(label+' · '+defaultZone,'occurredAt',receipt?localTime(prior?.fields.occurredAt):'',null,{type:'datetime-local',required:!receipt});
      time.querySelector('input').step='1';inputs.append(time);
    }
    if(kind==='SUPPORT'){
      const versions=entries.filter(e=>e.kind==='SENT').reverse().map(e=>[e.target,artifact(entries[e.target-1])]);
      choose(local('对应交付版本','Delivered version'),'target',versions);
      choose(local('范围','Scope'),'scope',['AGREED','NEW'].map(key=>[key,resultLabels()[key]]));
      ask(local('客户反馈','Client feedback'),'feedback','',500);
      ask(local('处理人','Owner'),'owner','',80);
      ask(local('下一步','Next step'),'nextStep','',500);
    }else{
      const receipt=kind==='RECEIPT';
      const label=receipt?local('收款依据编号（未知可留空）','Receipt reference (optional)'):kind==='VOID'?local('作废原因','Reason for voiding'):
        kind==='CLOSE'?local('关闭依据','Closure reference'):local('核对依据或记录编号','Evidence or record reference');
      ask(label,'reference',receipt?prior?.fields.reference:'',240,!receipt);
    }
    form.prepend(inputs);
  }

  async function write(detail,suffix,input,tab){
    const recording=suffix==='/delivery';
    const expectedRevision=detail.latest?.revision||0;
    const data={...input,expectedRevision};
    let result;
    try{
      result=await api(path(detail.id)+suffix,data,{signal:AbortSignal.timeout(20000)});
      const saved=recording?result.business:result;
      if(saved.id!==detail.id||!saved.latest)throw new Error();
    }catch(error){
      if(error.httpStatus===409||!error.httpStatus||error.httpStatus>=500||error.httpStatus===200){
        report(error.httpStatus===409?localizedError(error):local('保存结果未知。请先核对最新记录，不要重复提交。','Save outcome unknown. Check the current record before retrying.'));
        if(!content.querySelector('.business-conflict')){
          const compare=node('div',null,'business-conflict');
          compare.append(button(local('核对最新记录，保留输入','Compare latest without losing edits'),async()=>{
            if(recording){
              const latest=await query(deliveryPath(detail.id));
              compare.replaceChildren(node('strong',local('最新登记','Latest entry')+' · '+local('约定','Terms')+' v'+latest.business.latest.snapshot.confirmed.offer.version));
              const first=latest.entries.length>input.expectedCount?input.expectedCount:-1;
              for(const entry of latest.entries.slice(first))
                compare.append(node('p',entryLine(entry),'business-text'));
              if(latest.source)compare.append(evidence(latest.source));
            }else{
              const saved=await read(detail.id);
              compare.replaceChildren(node('strong',local('最新记录','Latest record')+' #'+(saved.latest?.revision||0)));
              if(saved.latest)compare.append(display(saved.latest));
            }
            compare.append(button(local('放弃输入并重新打开','Discard edits and reopen'),async()=>{
              if(await discard())return recording?openDelivery(detail.id,tab):openRecord(detail.id);
            }));
          }));
          content.prepend(compare);
        }
        return;
      }
      throw error;
    }
    if(recording){
      showDelivery(result,tab);
      const row=result.entries.at(-1);
      report(input.kind==='RECEIPT'&&row.fields.result!=='VERIFIED'
        ?local('已登记，待核对金额未计入已收。','Saved. This receipt is excluded from verified funds.')
        :local('登记已保存。','Entry saved.'));
      return;
    }
    overview(result);
    report(result.latest.revision===expectedRevision?local('内容没有变化。','No changes.'):local('业务记录已保存。','Business record saved.'));
  }
  window.addEventListener('aiw:i18n-ready',()=>{
    launch.textContent=local('跟进清单','Follow-up list');
    create.textContent=local('新建委托','New commission');
    close.textContent=local('关闭','Close');
  },{once:true});
})();
