(() => {
  'use strict';
  const $=id=>document.getElementById(id);
  const node=(tag,value,className)=>{
    const element=document.createElement(tag);
    if(value!=null)element.textContent=value;
    if(className)element.className=className;
    return element;
  };
  const msg=(key,values)=>window.aiwI18n?.format(key,values) ?? key;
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
  const content=$('business-content'),desktop=window.aiwDesktopWindow;
  const launch=$('business-list'),create=$('business-create'),notice=$('business-status');
  let workWindow=$('client-work-window');
  const cachedDialog=$('client-work-dialog');
  // Long-running Plane instances can still render the old template from Thymeleaf's cache.
  if(!workWindow&&cachedDialog){
    workWindow=document.createElement('section');
    workWindow.id='client-work-window';
    workWindow.dataset.i18nSkip='';
    workWindow.hidden=true;
    workWindow.append(notice,content);
    cachedDialog.replaceWith(workWindow);
  }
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
      'The business record changed. Check the latest version.':"clientWork.errors.the-business-record-changed-check-the-latest-version",
      'The draft version changed. Check the latest version.':"clientWork.errors.the-draft-version-changed-check-the-latest-version",
      'Choose a time zone such as Asia/Tokyo or UTC.':"clientWork.errors.choose-a-time-zone-such-as-asia-tokyo",
      'Choose a valid date in the selected time zone.':"clientWork.errors.choose-a-valid-date-in-the-selected-time",
      'Check the business fields and their length.':"clientWork.errors.check-the-business-fields-and-their-length",
      'Withdraw the pending change to keep the confirmed agreement.':"clientWork.errors.withdraw-the-pending-change-to-keep-the-confirmed",
      'Resume follow-up before editing.':"clientWork.errors.resume-follow-up-before-editing",
      'Follow-up is already active.':"clientWork.errors.follow-up-is-already-active",
      'Record the agreed terms first.':"clientWork.errors.record-the-agreed-terms-first",
      'Delivery records changed. Check the latest entries.':"clientWork.errors.delivery-records-changed-check-the-latest-entries",
      'The employee report changed or is unavailable. Review the task again.':"clientWork.errors.the-employee-report-changed-or-is-unavailable-review",
      'Enter a valid time that has already passed.':"clientWork.errors.enter-a-valid-time-that-has-already-passed",
      'Enter a positive amount with up to six decimal places.':"clientWork.errors.enter-a-positive-amount-with-up-to-six",
      'Enter a valid currency code.':"clientWork.errors.enter-a-valid-currency-code",
      'Enter a positive whole number of minutes (up to 999999).':"clientWork.errors.enter-a-positive-whole-number-of-minutes-up",
      'This entry was already voided.':"clientWork.errors.this-entry-was-already-voided",
      'The repeated capability gap is no longer confirmed.':"clientWork.errors.the-repeated-capability-gap-is-no-longer-confirmed",
      'The trial evidence changed. Review a new proposal.':"clientWork.errors.the-trial-evidence-changed-review-a-new-proposal",
      'The trial state has changed.':"clientWork.errors.the-trial-state-has-changed",
      'There is already an open trial for this capability gap.':"clientWork.errors.there-is-already-an-open-trial-for-this",
      'Enter a nonnegative trial amount with up to six decimals.':"clientWork.errors.enter-a-nonnegative-trial-amount-with-up-to",
      'A trial over the agreed cost cannot pass.':"clientWork.errors.a-trial-over-the-agreed-cost-cannot-pass",
      'Select a valid repair record.':"clientWork.errors.select-a-valid-repair-record",
      'This repair belongs to a different agreement version.':"clientWork.errors.this-repair-belongs-to-a-different-agreement-version",
      'A permission for this purpose is already recorded.':"clientWork.errors.a-permission-for-this-purpose-is-already-recorded",
      'This permission was already withdrawn.':"clientWork.errors.this-permission-was-already-withdrawn",
      'Record an active permission for this version and purpose first.':"clientWork.errors.record-an-active-permission-for-this-version-and",
      'This reminder is no longer active.':"clientWork.errors.this-reminder-is-no-longer-active",
      'Choose a valid reminder date from today onward and a valid time zone.':"clientWork.errors.choose-a-valid-reminder-date-from-today-onward",
      'Remove the permission reference from the case study.':"clientWork.errors.remove-the-permission-reference-from-the-case-study",
      'This receipt reference is already recorded. Recheck the original entry.':"clientWork.errors.this-receipt-reference-is-already-recorded-recheck-the",
      'The currency must match the verified receipts.':"clientWork.errors.the-currency-must-match-the-verified-receipts",
      'A reply cannot precede the delivery.':"clientWork.errors.a-reply-cannot-precede-the-delivery",
      'This receipt has changed.':"clientWork.errors.this-receipt-has-changed",
      'This version was already recorded as sent.':"clientWork.errors.this-version-was-already-recorded-as-sent",
      'This support request is already closed.':"clientWork.errors.this-support-request-is-already-closed",
      'Check this delivery version against the current agreement and report first.':"clientWork.errors.check-this-delivery-version-against-the-current-agreement",
      'This business record is unavailable.':"clientWork.errors.this-business-record-is-unavailable",
      'This version is no longer accepted.':"clientWork.errors.this-version-is-no-longer-accepted",
      'Remove client details, dates, amounts, paths and secrets from the method.':"clientWork.errors.remove-client-details-dates-amounts-paths-and-secrets",
      'Summarize the method without copying original material or references.':"clientWork.errors.summarize-the-method-without-copying-original-material-or"
    };
    return messages[err.message] ? msg(messages[err.message]) : window.aiwI18n?.t(err.message) ?? err.message;
  }
  async function act(work){
    if(working)return;
    working=true;content.disabled=true;report('');
    try{await work();}
    catch(err){report(localizedError(err));}
    finally{working=false;content.disabled=false;}
  }
  function button(label,callback,primary=false){
    const control=node('button',label,primary?'btn primary':'btn ghost');
    control.type='button';control.onclick=()=>act(callback);
    return control;
  }
  function screen(title){
    content.replaceChildren();report('');dirty=false;
    workWindow.hidden=false;
    desktop.open(workWindow,{
      title,recordTitle:true,icon:'goals',maxWidth:800,
      canClose:()=>!working,canMinimize:()=>!working,beforeClose:discard,onClose:closeScreen
    });
    workWindow.parentElement.scrollTop=0;
  }
  function start(callback){
    if(working)return;
    if(desktop.has(workWindow)){desktop.open(workWindow);return;}
    screen(msg("clientWork.business-follow-up"));
    act(callback);
  }
  async function discard(){
    return !dirty||await window.aiwConfirm(msg("clientWork.discard-unsaved-business-edits"));
  }
  function closeScreen(){
    workWindow.hidden=true;dirty=false;content.replaceChildren();report('');
  }
  content.addEventListener('input',()=>{dirty=true;});
  window.addEventListener('beforeunload',e=>{
    if(desktop.has(workWindow)&&dirty){e.preventDefault();e.returnValue='';}
  });

  function when(date,zone,showUrgency=true){
    if(!date)return node('span',msg("clientWork.date-open"),'help');
    const result=node('span',date+' · '+zone,'business-date');
    if(showUrgency){
      // An older browser may not know every IANA zone supported by the server.
      let parts;
      try{parts=new Intl.DateTimeFormat('en',{timeZone:zone,year:'numeric',month:'2-digit',day:'2-digit'}).formatToParts(new Date());}
      catch(_){return result;}
      const today=['year','month','day'].map(key=>parts.find(p=>p.type===key).value).join('-');
      if(date<=today){
        result.classList.add('business-due');
        result.textContent=(date===today?msg("clientWork.today"):msg("clientWork.past-due"))+' · '+result.textContent;
      }
    }
    return result;
  }
  function delivery(offer,confirmed,active=true){
    const row=line();
    row.append(node('strong',offer.terms.clientAlias),node('span',
      (confirmed?msg("clientWork.client-confirmed"):msg("clientWork.our-draft"))+' v'+offer.version,'pill neutral'),
      node('span',confirmed?msg("clientWork.agreed-delivery"):msg("clientWork.proposed-delivery"),'help'),
      when(offer.terms.deliveryDate,offer.terms.zone,active));
    return row;
  }
  function next(follow,active=true){
    const row=node('div',null,'business-next');
    row.append(node('strong',msg("message.next-step")),node('span',follow.nextStep||msg("clientWork.unscheduled")));
    if(follow.followDate)row.append(when(follow.followDate,follow.zone,active));
    return row;
  }
  function navigation(index,more,load){
    const nav=line();
    if(index>0)nav.append(button(msg("clientWork.previous"),()=>load(index-1)));
    if(index>0||more)nav.append(node('span',msg("clientWork.page-value1", {value1:index+1}),'help'));
    if(more)nav.append(button(msg("clientWork.next"),()=>load(index+1)));
    content.append(nav);
  }
  async function queue(index=0,showPaused=paused){
    const result=await query('?paused='+showPaused+'&page='+index);
    paused=showPaused;page=index;screen(msg("clientWork.business-follow-up"));
    const filters=line();
    for(const [flag,label] of [[false,msg("clientWork.active")],[true,msg("message.paused")]]){
      const filter=button(label,()=>queue(0,flag),flag===paused);
      filter.setAttribute('aria-pressed',String(flag===paused));filters.append(filter);
    }
    filters.append(button(msg("common.refresh"),()=>queue(page)));
    content.append(filters,help(msg("clientWork.sorted-by-the-earlier-of-follow-up-and")));
    const rows=node('div',null,'business-queue');
    for(const item of result.items){
      const row=button('',()=>openRecord(item.id));
      const head=line();
      head.append(node('strong',item.clientAlias),node('span',item.title));
      const dates=line();
      dates.append(node('span',(item.confirmed?msg("message.confirmed"):msg("clientWork.draft"))+' v'+item.version),
        when(item.deliveryDate,item.zone,!paused));
      if(item.confirmed&&item.pendingVersion)dates.append(node('span',msg("clientWork.pending")+' v'+item.pendingVersion,'pill neutral'));
      row.append(head,dates,next(item.followUp,!paused));rows.append(row);
    }
    if(!result.items.length)rows.append(help(paused?msg("clientWork.no-paused-records"):
      msg("clientWork.no-active-records")));
    content.append(rows);navigation(index,result.more,n=>queue(n));
  }
  launch.onclick=()=>start(()=>queue(0,false));
  create.onclick=()=>start(()=>edit({id:null,latest:null},false));

  function offerPanel(offer,confirmation,active){
    const section=node('section',null,'business-offer'+(confirmation?' business-confirmed':''));
    section.append(delivery(offer,!!confirmation,active),node('p',offer.terms.commitment,'business-text'));
    if(confirmation)section.append(help(msg("clientWork.confirmation-reference")+' · '+confirmation.reference+
      ' · '+msg("clientWork.recorded")+' '+new Date(confirmation.recordedMs).toLocaleString(window.aiwI18n?.locale || 'en')));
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
      const link=node('a',msg("clientWork.open-linked-task"));
      link.href='/ui/tasks?task='+encodeURIComponent(detail.taskId);
      heading.append(link);
    }
    content.append(heading);
  }
  async function linkTask(detail){
    const tasks=await request('/api/tasks');
    screen(msg("clientWork.link-task"));
    const form=actionForm(detail,msg("clientWork.save-link"),async form=>{
      overview(await api(path(detail.id)+'/task',{taskId:form.elements.task.value,expectedTaskId:detail.taskId}));
    });
    const label=node('label',null,'field'),select=node('select');
    select.name='task';
    select.append(new Option(msg("clientWork.no-linked-task"),''));
    for(const task of tasks.filter(task=>task.subjectType==='user-task'||task.subjectType==='goal-task')){
      const title=task.instruction?.split('\n',1)[0]||task.id.value;
      select.append(new Option(title.slice(0,120)+' · '+task.state,task.id.value));
    }
    if(detail.taskId&&!Array.from(select.options).some(item=>item.value===detail.taskId))
      select.append(new Option(detail.taskId,detail.taskId));
    select.value=detail.taskId||'';
    label.append(node('span',msg("clientWork.delivery-task")),select);
    form.prepend(label);
  }
  function overview(detail){
    const {latest}=detail;
    screen(msg("clientWork.client-work"));
    const nav=line();
    nav.append(button(msg("clientWork.all-follow-ups"),()=>queue(page)),
      button(msg("clientWork.link-task"),()=>linkTask(detail)));
    if(latest?.snapshot.confirmed)nav.append(button(msg("clientWork.delivery-and-receipts"),()=>openDelivery(detail.id),true));
    if(latest)nav.append(button(msg("clientWork.history"),()=>history(detail,0)));
    content.append(nav);source(detail);
    if(!latest)return;
    const {draft,confirmed}=latest.snapshot;
    if(latest.paused)content.append(help(msg("clientWork.follow-up-paused-tasks-and-agreements-are-unchanged")));
    if(confirmed&&draft)content.append(help(msg("clientWork.the-proposed-change-does-not-replace-the-agreed")));
    content.append(display(latest));
    const actions=line();
    if(!latest.paused){
      if(draft)actions.append(button(msg("clientWork.record-client-confirmation"),()=>confirmDraft(detail),true));
      actions.append(button(msg("clientWork.update-next-step"),()=>edit(detail,true),!draft),
        button(draft?msg("clientWork.edit-draft"):msg("clientWork.propose-change"),()=>edit(detail,false)));
      if(draft&&confirmed)actions.append(button(msg("clientWork.withdraw-change"),()=>decide(detail,'WITHDRAW')));
    }
    actions.append(button(latest.paused?msg("clientWork.resume-follow-up"):msg("clientWork.pause-follow-up"),
      ()=>decide(detail,latest.paused?'RESUME':'PAUSE')));
    content.append(actions,help(msg("clientWork.recording-terms-never-assigns-work-sends-a-message")));
  }
  async function history(detail,index){
    const result=await query(path(detail.id)+'/history?page='+index);
    screen(msg("clientWork.business-history"));
    content.append(button(msg("clientWork.back-to-record"),()=>openRecord(detail.id)));
    source(detail);
    const kinds={DRAFT:msg("clientWork.draft-saved"),FOLLOW_UP:msg("clientWork.follow-up-updated"),
      CONFIRM:msg("clientWork.client-confirmation-recorded"),WITHDRAW:msg("clientWork.change-withdrawn"),
      PAUSE:msg("clientWork.follow-up-paused"),RESUME:msg("clientWork.follow-up-resumed")};
    for(const event of result.items){
      const row=node('details',null,'business-history');
      row.append(node('summary','#'+event.revision+' · '+kinds[event.kind]+' · '+new Date(event.createdMs).toLocaleString(window.aiwI18n?.locale || 'en')),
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
    const timeZone=field(msg("message.time-zone"),'zone',zone,80,{required:true});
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
    controls.append(apply,button(msg("common.cancel"),async()=>{
      if(!await discard())return;
      if(onCancel)return onCancel();
      if(detail.latest)overview(detail);else desktop.close(workWindow);
    }));
    form.onsubmit=event=>{event.preventDefault();act(()=>save(form));};
    form.append(controls);content.append(form);return form;
  }
  function edit(detail,onlyNext){
    const prior=detail.latest?.snapshot;
    const terms=(prior?.draft||prior?.confirmed?.offer)?.terms;
    const follow=prior?.followUp;
    const label=onlyNext?msg("clientWork.update-next-step"):msg("clientWork.save-draft-terms");
    screen(onlyNext?label:prior?msg("clientWork.draft-client-terms"):msg("clientWork.add-business-record"));
    source(detail);
    content.append(help(msg("clientWork.saved-separately-in-this-console-account-local-users")));
    if(onlyNext)content.append(help(msg("clientWork.updating-the-next-step-keeps-the-agreement-version")));
    else if(prior?.confirmed)content.append(help(msg("clientWork.the-confirmed-version-stays-in-effect-until-the")));
    const form=actionForm(detail,label,async form=>{
      const value=key=>form.elements.namedItem(key).value.trim();
      const nextTerms=onlyNext?terms:{clientAlias:value('clientAlias'),commitment:value('commitment'),
        deliveryDate:value('deliveryDate')||null,zone:value('zone')};
      const nextFollow=onlyNext||!prior?{nextStep:value('nextStep'),followDate:value('followDate')||null,zone:value('zone')}:follow;
      if(nextFollow.followDate&&!nextFollow.nextStep){
        report(msg("clientWork.enter-a-next-step-for-the-follow-up"));return;
      }
      if(detail.id)await write(detail,'',{terms:nextTerms,followUp:nextFollow});
      else overview(await api('',{title:value('title'),terms:nextTerms,followUp:nextFollow}));
    });
    const inputs=node('div');
    if(!detail.id)inputs.append(field(msg("clientWork.commission-title"),'title','',160,{required:true}));
    if(!onlyNext){
      inputs.append(field(msg("clientWork.client-alias"),'clientAlias',terms?.clientAlias,80,{required:true}),
        field(msg("clientWork.deliverables-scope-and-acceptance-checks"),'commitment',terms?.commitment,3000,{rows:5,required:true}),
        calendar(msg("clientWork.proposed-delivery-date-optional"),'deliveryDate',terms?.deliveryDate,terms?.zone||defaultZone));
    }
    if(onlyNext||!prior){
      inputs.append(field(msg("message.next-step-optional"),'nextStep',follow?.nextStep,500,{rows:2}));
      if(onlyNext)inputs.append(calendar(msg("clientWork.follow-up-date-optional"),'followDate',follow?.followDate,follow.zone));
      else inputs.append(field(msg("clientWork.follow-up-date-same-time-zone-optional"),'followDate',null,null,{type:'date'}));
    }
    form.prepend(inputs);
  }
  function confirmDraft(detail){
    const draft=detail.latest.snapshot.draft;
    screen(msg("clientWork.record-client-confirmation"));
    source(detail);content.append(offerPanel(draft,null,true));
    content.append(help(msg("clientWork.record-this-only-after-the-client-accepted-this")));
    const form=actionForm(detail,msg("clientWork.record-confirmation"),form=>decide(detail,'CONFIRM',form.elements.reference.value.trim()));
    form.prepend(field(msg("clientWork.confirmation-reference"),'reference','',240,{required:true}));
  }
  async function decide(detail,action,reference){
    const {draft,confirmed}=detail.latest.snapshot;
    if(action==='CONFIRM'&&!reference){report(msg("clientWork.enter-a-confirmation-reference"));return;}
    const question={
      CONFIRM:msg("clientWork.record-that-the-client-has-accepted-this-version"),
      WITHDRAW:msg("clientWork.withdraw-the-pending-change-and-keep-the-agreed"),
      PAUSE:msg("clientWork.move-this-to-the-paused-list-existing-commitments"),
      RESUME:msg("clientWork.return-this-record-to-active-follow-up")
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
    return {REVIEW:msg("clientWork.internal-review"),SENT:msg("clientWork.record-delivery"),
      REPLY:msg("clientWork.record-client-reply"),DUE:msg("clientWork.set-amount-due"),
      RECEIPT:msg("clientWork.record-receipt"),VOID:msg("clientWork.void-entry"),
      EFFORT:msg("clientWork.record-my-time"),EXPENSE:msg("clientWork.record-direct-expense"),
      SUPPORT:msg("clientWork.open-support-request"),CLOSE:msg("clientWork.close-support-request")};
  }
  function resultLabels(){
    return {PASS:msg("clientWork.review-passed"),REPAIR:msg("clientWork.changes-requested"),
      ACCEPTED:msg("clientWork.client-accepted"),VERIFIED:msg("clientWork.verified"),
      PENDING:msg("clientWork.unverified"),DISPUTED:msg("clientWork.disputed"),
      AGREED:msg("clientWork.within-scope"),NEW:msg("clientWork.new-request")};
  }
  const stamp=ms=>new Date(ms).toLocaleString(window.aiwI18n?.locale || 'en');
  const artifact=entry=>'#'+entry.id+' · '+entry.fields.artifact;
  function evidence(item){
    const panel=node('details',null,'business-history');
    panel.append(node('summary',msg("clientWork.employee-report-summary")+' · '+item.verdict+' · '+msg("clientWork.attempt")+item.attemptNo+msg("clientWork.text")));
    const link=node('a',msg("clientWork.open-employee-task"));
    link.href='/ui/tasks?task='+encodeURIComponent(item.taskId);link.target='_blank';link.rel='noopener';
    panel.append(node('p',item.excerpt,'business-text'),link,help([item.taskId,item.attemptId,item.resultRevision].filter(Boolean).join(' · ')));
    return panel;
  }
  function entryLine(entry){
    const f=entry.fields;
    return ['#'+entry.id,entryLabels()[entry.kind],entry.target?'→ #'+entry.target:null,
      f.artifact,
      f.currency?f.currency+' '+f.amount:null,
      f.minutes?f.minutes+' '+msg("clientWork.min"):null,resultLabels()[f.result||f.scope],
      f.occurredAt?stamp(f.occurredAt):null,f.reference,f.feedback,f.owner,f.nextStep].filter(Boolean).join(' · ');
  }
  function showEconomics(data,action,editable){
    const {business,entries,balance}=data;
    const totals=node('div',null,'delivery-totals');
    const money=(currency,value)=>value==null?msg("message.unknown-2"):currency+' '+value;
    const metric=(label,value)=>{
      const item=node('div');
      item.append(help(label),node('strong',value));totals.append(item);
    };
    const currency=balance.due?.fields.currency;
    metric(msg("clientWork.verified-receipts"),money(currency,currency?balance.verified:null));
    const excess=balance.remaining?.startsWith('-');
    metric(excess?msg("clientWork.excess-to-check"):msg("clientWork.outstanding"),
      money(currency,excess?balance.remaining.slice(1):balance.remaining));
    content.append(totals);
    if(balance.pending)content.append(help(msg("clientWork.unverified-receipt-entries")+' · '+balance.pending));
    const figures=node('section',null,'business-offer');
    figures.setAttribute('aria-live','polite');
    content.append(figures);
    const load=async()=>{
      figures.replaceChildren(help(msg("clientWork.loading-costs-and-receipts")));
      try{
        const summary=await query(path(business.id)+'/economics');
        const info=(label,value)=>node('p',label+' · '+value);
        const unknown=msg("message.unknown-2");
        const costs=Object.entries(summary.directExpenses).map(([unit,amount])=>money(unit,amount));
        const models=summary.modelEstimates.map(row=>money(row.currency,row.amount));
        figures.replaceChildren(
          info(msg("clientWork.my-recorded-time"),summary.recordedMinutes==null?unknown:
            summary.recordedMinutes+' '+msg("clientWork.min")),
          info(msg("clientWork.recorded-direct-expenses"),costs.join(' / ')||unknown),
          info(msg("clientWork.estimated-model-charges"),models.join(' / ')||unknown),
          info(msg("clientWork.recorded-calls-without-an-estimate"),summary.callsWithoutEstimate),
          info(msg("clientWork.internal-requests-for-changes"),summary.internalRepairs),
          info(msg("clientWork.versions-returned-for-changes-by-client"),summary.clientRepairs),
          help(msg("clientWork.totals-reflect-available-records-model-estimates-use-linked")));
      }catch{
        figures.replaceChildren(help(msg("clientWork.could-not-load-costs-and-time")),
          button(msg("message.retry"),load));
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
    screen(msg("clientWork.delivery-and-receipts"));
    const bar=line();
    bar.append(button(msg("clientWork.back-to-record"),()=>openRecord(detail.id)),
      button(msg("common.refresh"),()=>openDelivery(detail.id,tab)));
    content.append(bar);source(detail);
    const terms=node('details',null,'business-history');
    terms.append(node('summary',offer.terms.clientAlias+' · '+msg("clientWork.agreed-terms")+' v'+offer.version),
      node('p',offer.terms.commitment,'business-text'),when(offer.terms.deliveryDate,offer.terms.zone,false));
    content.append(terms);
    if(detail.latest.paused)content.append(help(msg("clientWork.follow-up-is-paused-read-only")));
    const tabs=line();
    [msg("clientWork.delivery-and-acceptance"),msg("clientWork.receipts"),
      msg("clientWork.support")+' ('+tickets.filter(t=>!find('CLOSE',t.id)).length+')',msg("clientWork.costs-and-receipts"),
      msg("clientWork.quality-and-rework")]
      .forEach((label,index)=>{
        const item=button(label,()=>showDelivery(data,index),tab===index);
        item.setAttribute('aria-pressed',String(tab===index));tabs.append(item);
      });
    content.append(tabs);
    if(tab===0){
      if(editable&&reportSource)content.append(evidence(reportSource),action('REVIEW',null,null,true));
      else if(editable)content.append(help(msg("clientWork.no-final-employee-report-for-this-assignment-check")));
      if(!reviews.length)content.append(help(msg("clientWork.no-internal-review-employee-reports-do-not-establish")));
      for(const review of reviews){
        const panel=node('section',null,'business-offer'),sent=find('SENT',review.id);
        panel.append(node('strong',artifact(review)),help(msg("clientWork.terms")+' v'+review.version+' · '+resultLabels()[review.fields.result]+' · '+review.fields.reference),
          evidence(review.source));
        if(sent){
          panel.append(node('p',msg("clientWork.sent")+' · '+stamp(sent.fields.occurredAt)+' · '+sent.fields.reference));
          const replies=entries.filter(e=>e.kind==='REPLY'&&e.target===review.id)
            .sort((a,b)=>Date.parse(b.fields.occurredAt)-Date.parse(a.fields.occurredAt)||b.id-a.id);
          for(const reply of replies)panel.append(node('p',entryLine(reply)));
          if(!replies.length)panel.append(help(msg("clientWork.no-client-reply-recorded")));
          if(editable)panel.append(action('REPLY',review.id));
        }else if(editable&&review===reviews[0]&&review.fields.result==='PASS'&&review.version===offer.version
            &&reportSource?.digest===review.source.digest)panel.append(action('SENT',review.id,null,true));
        else panel.append(help(msg("clientWork.no-delivery-recorded-only-the-latest-approved-version")));
        content.append(panel);
      }
    }else if(tab===1){
      const due=balance.due?.fields,totals=node('div',null,'delivery-totals');
      const labelDue=due&&balance.remaining==null?msg("clientWork.previous-due"):msg("clientWork.due");
      for(const [label,value] of [[labelDue,due?.amount],[msg("clientWork.verified-2"),due&&balance.verified],
          [balance.remaining?.startsWith('-')?msg("clientWork.excess-to-check"):msg("clientWork.outstanding"),balance.remaining?.replace(/^-/,'')]]){
        const item=node('div');item.append(help(label),node('strong',value?due.currency+' '+value:'—'));totals.append(item);
      }
      content.append(totals);
      if(due)content.append(help(msg("clientWork.amount-due-reference")+' · '+due.reference+' · '+msg("clientWork.terms")+' v'+balance.due.version));
      if(balance.remaining==null)content.append(help(msg("clientWork.check-the-total-due-for-the-current-agreement")));
      if(balance.pending)content.append(help(msg("clientWork.excluded-unverified-entries")+' · '+balance.pending));
      if(editable){
        const controls=line();controls.append(action('DUE'),action('RECEIPT',null,null,true));content.append(controls);
      }
      for(const id of [...balance.receipts].reverse()){
        const row=entries[id-1],panel=node('section',null,'business-offer');
        panel.append(node('strong',entryLine(row)));
        if(editable){
          const controls=line();controls.append(action('RECEIPT',id,msg("clientWork.recheck")),action('VOID',id));panel.append(controls);
        }
        content.append(panel);
      }
    }else if(tab===3){
      showEconomics(data,action,editable);
    }else if(tab===4){
      showQuality(data,action,editable);
    }else{
      const sent=reviews.filter(e=>find('SENT',e.id));
      if(!sent.length)content.append(help(msg("clientWork.record-a-delivery-before-opening-support-requests")));
      if(editable&&sent.length)content.append(action('SUPPORT',null,null,true));
      for(const ticket of tickets){
        const panel=node('section',null,'business-offer'),closed=find('CLOSE',ticket.id);
        panel.append(node('strong',artifact(entries[ticket.target-1])+' · '+resultLabels()[ticket.fields.scope]),
          node('p',ticket.fields.feedback,'business-text'),help(msg("clientWork.owner")+' · '+ticket.fields.owner),
          node('p',msg("message.next-step")+' · '+ticket.fields.nextStep));
        if(closed)panel.append(help(msg("message.closed")+' · '+closed.fields.reference));
        else if(editable)panel.append(action('CLOSE',ticket.id));
        content.append(panel);
      }
    }
    if(entries.length){
      const log=node('details',null,'business-history');
      log.append(node('summary',msg("clientWork.all-entries")+' ('+entries.length+')'));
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
    const repairLabel=entry=>entry.kind==='REVIEW'?msg("clientWork.internal-revision"):
      msg("clientWork.client-revision");
    const canReview=editable&&data.source;
    if(canReview)content.append(action('REVIEW',null,msg("clientWork.record-review"),true));
    if(!versions.length)content.append(help(msg("clientWork.no-delivery-reviews-recorded")));
    else content.append(help(msg("clientWork.internal-revisions")+' · '+versions.filter(v=>record(v.reviewId).fields.result==='REPAIR').length+
      ' · '+msg("clientWork.versions-returned-by-the-client")+' · '+versions.filter(v=>v.repairReplyIds.length).length));
    for(const version of [...versions].reverse()){
      const review=record(version.reviewId),reply=record(version.currentReplyId),sent=record(version.sentId);
      const prior=record(review.target);
      const panel=node('section',null,'business-offer');
      panel.append(node('strong',artifact(review)),
        help(msg("clientWork.terms")+' v'+review.version+' · '+resultLabels()[review.fields.result]+' · '+review.fields.reference));
      if(prior){
        const original=prior.kind==='REVIEW'?prior:record(prior.target);
        panel.append(help(msg("clientWork.this-review-addresses")+' · '+repairLabel(prior)+' #'+prior.id+' · '+artifact(original)));
      }
      panel.append(evidence(review.source));
      if(sent)panel.append(help(msg("clientWork.sent")+' · '+stamp(sent.fields.occurredAt)+' · '+sent.fields.reference));
      if(reply)panel.append(node('p',msg("clientWork.current-client-reply")+' · '+entryLine(reply)));
      else if(sent)panel.append(help(msg("clientWork.awaiting-client-reply")));
      const repairs=(review.fields.result==='REPAIR'?[review]:[]).concat(version.repairReplyIds.map(record));
      for(const repair of repairs){
        const row=node('div',null,'business-history');
        row.append(node('strong',repairLabel(repair)+' #'+repair.id+' · '+repair.fields.reference),
          node('p',repair.fields.reason||msg("clientWork.no-reason-recorded"),'business-text'));
        if(canReview&&review.version===agreement)
          row.append(action('REVIEW',repair.id,msg("clientWork.review-revised-version")));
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
    const title=kind==='RECEIPT'&&prior?msg("clientWork.recheck"):entryLabels()[kind];
    screen(title);
    content.append(help(msg("clientWork.records-only-no-messages-assignments-or-transfers-use")));
    const context=line();
    context.append(node('strong',offer.terms.clientAlias),node('span',msg("clientWork.terms")+' v'+(prior?.version||offer.version)));
    content.append(context);
    if(prior)content.append(node('p',entryLine(prior),'business-text'));
    if(kind==='REVIEW')content.append(node('p',offer.terms.commitment,'business-text'),evidence(data.source),
      help(msg("clientWork.check-the-original-deliverable-and-task-review-each")));
    if(kind==='DUE')content.append(help(msg("clientWork.enter-the-total-for-this-order-it-replaces")));
    if(kind==='RECEIPT')content.append(help(msg("clientWork.missing-reference-time-current-terms-a-currency-mismatch")));
    const inputs=node('div');
    const form=actionForm(detail,msg("clientWork.record-entry"),async()=>{
      const fields={};
      let target=id;
      for(const control of inputs.querySelectorAll('[name]')){
        let value=control.value.trim();
        if(control.name==='target'){target=value?Number(value):null;continue;}
        if(control.disabled)continue;
        if(control.name==='occurredAt'&&value){
          const iso=new Date(value).toISOString();
          if(!localTime(iso).startsWith(value)){report(msg("clientWork.invalid-time-for-this-time-zone"));return;}
          value=iso;
        }
        fields[control.name]=value;
      }
      const subject=target?entries[target-1]:null;
      const summary=[offer.terms.clientAlias,subject?subject.fields.artifact||'#'+target:null,
        fields.artifact,fields.amount?fields.currency+' '+fields.amount:null,resultLabels()[fields.result||fields.scope]].filter(Boolean).join(' · ');
      const confirmation=msg("clientWork.have-you-checked-this-entry");
      if(!await window.aiwConfirm(confirmation,{title,target:summary,danger:kind==='VOID'}))return;
      const sourceDigest=['REVIEW','SENT'].includes(kind)?data.source.digest:null;
      await write(detail,'/delivery',{kind,target,fields,sourceDigest,expectedCount:entries.length},tab);
    },()=>showDelivery(data,tab));
    const ask=(label,key,value='',max=240,required=true)=>inputs.append(field(label,key,value,max,{required,rows:max===500?2:0}));
    const choose=(label,name,options,value='',required=true)=>{
      const row=node('label',null,'field'),select=node('select');
      select.name=name;select.required=required;
      select.append(new Option(required?msg("clientWork.choose"):msg("clientWork.no-linked-revision"), ''));
      for(const [key,text] of options)select.append(new Option(text,key));
      select.value=value;row.append(node('span',label),select);inputs.append(row);return select;
    };
    const result=(keys,value)=>choose(msg("message.result"),'result',keys.map(key=>[key,resultLabels()[key]]),value);
    if(kind==='REVIEW'){
      ask(msg("clientWork.deliverable-name-and-version-or-id"),'artifact');
      const repairs=entries.filter(e=>e.version===offer.version&&['REVIEW','REPLY'].includes(e.kind)&&e.fields.result==='REPAIR');
      if(repairs.length)choose(msg("clientWork.repair-addressed-by-this-review"),'target',
        repairs.map(e=>[e.id,(e.kind==='REVIEW'?msg("clientWork.internal"):msg("clientWork.client"))+' #'+e.id+' · '+e.fields.reference]),
        id==null?'':String(id),false);
    }
    if(kind==='REVIEW'||kind==='REPLY'){
      const decision=result([kind==='REVIEW'?'PASS':'ACCEPTED','REPAIR']);
      const reason=node('div');
      reason.append(field(msg("clientWork.reason-for-revision"),'reason','',500,{required:true,rows:3}));
      const update=()=>{
        reason.hidden=decision.value!=='REPAIR';
        reason.querySelector('textarea').disabled=reason.hidden;
      };
      decision.addEventListener('change',update);update();inputs.append(reason);
    }
    if(kind==='EFFORT'){
      ask(msg("clientWork.time-spent-minutes"),'minutes','',6);
      inputs.querySelector('[name=minutes]').inputMode='numeric';
    }
    if(kind==='RECEIPT'||kind==='DUE'||kind==='EXPENSE'){
      const saved=kind==='DUE'?balance.due?.fields:prior?.fields;
      ask(kind==='DUE'?msg("clientWork.total-due"):msg("clientWork.amount"),'amount',saved?.amount,25);
      inputs.querySelector('[name=amount]').inputMode='decimal';
      ask(msg("clientWork.currency-code"),'currency',saved?.currency||(kind==='EXPENSE'?'':balance.due?.fields.currency),3);
      if(kind==='RECEIPT')result(['PENDING','VERIFIED','DISPUTED'],saved?.result||'PENDING');
    }
    if(['SENT','REPLY','RECEIPT'].includes(kind)){
      const receipt=kind==='RECEIPT';
      const label=receipt?msg("clientWork.received-at-optional"):kind==='SENT'?msg("clientWork.sent-at"):msg("clientWork.client-replied-at");
      const time=field(label+' · '+defaultZone,'occurredAt',receipt?localTime(prior?.fields.occurredAt):'',null,{type:'datetime-local',required:!receipt});
      time.querySelector('input').step='1';inputs.append(time);
    }
    if(kind==='SUPPORT'){
      const versions=entries.filter(e=>e.kind==='SENT').reverse().map(e=>[e.target,artifact(entries[e.target-1])]);
      choose(msg("clientWork.delivered-version"),'target',versions);
      choose(msg("clientWork.scope"),'scope',['AGREED','NEW'].map(key=>[key,resultLabels()[key]]));
      ask(msg("clientWork.client-feedback"),'feedback','',500);
      ask(msg("clientWork.owner"),'owner','',80);
      ask(msg("message.next-step"),'nextStep','',500);
    }else{
      const receipt=kind==='RECEIPT';
      const label=receipt?msg("clientWork.receipt-reference-optional"):kind==='VOID'?msg("clientWork.reason-for-voiding"):
        kind==='CLOSE'?msg("clientWork.closure-reference"):msg("clientWork.evidence-or-record-reference");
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
        report(error.httpStatus===409?localizedError(error):msg("clientWork.save-outcome-unknown-check-the-current-record-before"));
        if(!content.querySelector('.business-conflict')){
          const compare=node('div',null,'business-conflict');
          compare.append(button(msg("clientWork.compare-latest-without-losing-edits"),async()=>{
            if(recording){
              const latest=await query(deliveryPath(detail.id));
              compare.replaceChildren(node('strong',msg("clientWork.latest-entry")+' · '+msg("clientWork.terms")+' v'+latest.business.latest.snapshot.confirmed.offer.version));
              const first=latest.entries.length>input.expectedCount?input.expectedCount:-1;
              for(const entry of latest.entries.slice(first))
                compare.append(node('p',entryLine(entry),'business-text'));
              if(latest.source)compare.append(evidence(latest.source));
            }else{
              const saved=await read(detail.id);
              compare.replaceChildren(node('strong',msg("clientWork.latest-record")+' #'+(saved.latest?.revision||0)));
              if(saved.latest)compare.append(display(saved.latest));
            }
            compare.append(button(msg("clientWork.discard-edits-and-reopen"),async()=>{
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
        ?msg("clientWork.saved-this-receipt-is-excluded-from-verified-funds")
        :msg("clientWork.entry-saved"));
      return;
    }
    overview(result);
    report(result.latest.revision===expectedRevision?msg("clientWork.no-changes"):msg("clientWork.business-record-saved"));
  }
  window.addEventListener('aiw:i18n-ready',()=>{
    launch.textContent=msg("message.follow-up-list");
    create.textContent=msg("clientWork.new-commission");
  },{once:true});
})();
