(() => {
  'use strict';
  const host=document.querySelector('[data-team-members]');if(!host)return;
  const $=s=>host.querySelector(s),form=$('[data-team-form]'),factory=host.dataset.teamMode==='factory';
  const root='/api/r1/team-members',csrf=document.querySelector('meta[name="csrf-token"]').content;
  const skillHistories=new Map();
  const openSkillPanels=new Set();
  const t=value=>window.aiwI18n?.t(value,'teamMembers') ?? value;
  const node=(tag,value,cls)=>{const n=document.createElement(tag);if(value!=null)n.textContent=value;if(cls)n.className=cls;return n;};
  const raw=(tag,value,cls)=>{const n=node(tag,value,cls);n.dataset.i18nSkip='';return n;};
  let data=null,editing=null,detailId=null,busy=false,loading=false,references=[],experiences=[];const histories=new Map();
  function translate(){host.querySelectorAll('[data-team-label]').forEach(n=>n.textContent=t(n.dataset.teamLabel));}
  let statusMessage='';
  const reviewDialog=$('[data-team-reviews]');
  function status(value){
    if(reviewDialog.open){
      const notice=$('[data-review-status]');notice.textContent=t(value);
      if(value)notice.scrollIntoView({block:'nearest'});
      return;
    }
    statusMessage=value;$('[data-team-status]').textContent=t(value);
  }
  function controls(){
    host.querySelectorAll('button').forEach(b=>{if(!b.closest('[data-team-patrol]'))b.disabled=busy||loading;});
    reviewDialog.querySelectorAll('input,select,textarea').forEach(field=>field.disabled=busy||loading);
    $('[data-team-fields]').disabled=busy||loading;
  }
  async function request(path='',body,timeout=20000,base=root){
    let response;
    try{response=await fetch(base+path,{method:body===undefined?'GET':'POST',credentials:'same-origin',headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},signal:AbortSignal.timeout(timeout),body:body===undefined?undefined:JSON.stringify(body)});}
    catch(_){throw new Error(body===undefined?'Could not load members':'Request outcome is unknown. Refresh to check the original member before retrying.');}
    if(response.redirected||!response.headers.get('content-type')?.includes('application/json'))throw new Error(body===undefined?'Could not load members':'Request outcome is unknown. Refresh to check the original member before retrying.');
    let result;try{result=await response.json();}catch(_){throw new Error(body===undefined?'Could not load members':'Request outcome is unknown. Refresh to check the original member before retrying.');}
    if(!response.ok)throw new Error(response.status>=500&&body!==undefined?'Request outcome is unknown. Refresh to check the original member before retrying.':result.error||'Could not load members');return result;
  }
  async function act(work){if(busy||loading)return;busy=true;controls();try{await work();}catch(error){status(error.message);}finally{busy=false;controls();}}
  function button(label,callback){const b=node('button',t(label),'btn ghost');b.type='button';b.onclick=()=>act(callback);return b;}
  function showMember(member){
    detailId=member.id;
    render();
    const detail=$('[data-team-detail]');
    if(window.aiwDesktopWindow)window.aiwDesktopWindow.open(detail,{title:member.name,recordTitle:true,icon:'workers',onClose:()=>{detailId=null;render();}});
    else detail.focus();
  }
  function render(){
    if(!data)return;
    const list=$('[data-team-list]'),detail=$('[data-team-detail]');
    const search=$('[data-team-search]').value.trim().toLocaleLowerCase();
    const members=data.members.filter(member=>[member.name,member.purpose,...member.skills].some(value=>value.toLocaleLowerCase().includes(search)));
    const selected=data.members.find(member=>member.id===detailId);
    list.replaceChildren();
    for(const member of members){
      const row=list.insertRow(),name=button(member.name,()=>showMember(member));
      name.textContent=member.name;
      name.dataset.i18nSkip='';name.dataset.consoleIcon='workers';name.classList.add('small-btn');
      name.setAttribute('aria-expanded',String(member.id===detailId));
      row.insertCell().append(name);
      const badge=node('span',t(member.state),'badge');badge.dataset.status=member.state;
      row.insertCell().append(badge);
      row.insertCell().textContent=member.skills.join(' · ')||'—';
      row.insertCell().textContent=String(data.work.filter(work=>work.member_id===member.id).length);
    }
    if(!members.length){
      const cell=list.insertRow().insertCell();cell.colSpan=4;cell.className='empty';
      cell.textContent=t(search?'No matching members':'No members in this list');
    }
    detail.replaceChildren();detail.hidden=!selected;detail.tabIndex=-1;
    for(const member of selected?[selected]:[]){
      const card=node('article',null,'team-card'),heading=node('div',null,'workers-heading');
      let mark=0;for(const char of member.id)mark=(mark*31+char.charCodeAt(0))>>>0;
      const avatar=raw('span',[...member.name].slice(0,2).join(''),'team-avatar');avatar.dataset.shape=String(mark%4);heading.append(avatar,raw('h3',member.name),node('span',t(member.state),'pill neutral'));card.append(heading,raw('p',member.purpose.length>300?member.purpose.slice(0,300)+'…':member.purpose),raw('p',member.skills.join(' · '),'help'));
      card.append(member.model?raw('p',[member.model,t(member.effort)].filter(Boolean).join(' · '),'help'):
        node('p',t('Inherit task or Worker default'),'help'));
      const skillPanel=node('details',null,'team-skill-panel');skillPanel.append(node('summary',t('Skill versions')));
      if(!member.skills.length)skillPanel.append(node('p',t('No Skills configured'),'help'));
      for(const skill of member.skills){
        const row=node('div',null,'record-actions');
        row.append(raw('span',skill));
        if(!skill.startsWith('custom-'))row.append(button('View versions',()=>openSkillHistory(member.id,skill)));
        skillPanel.append(row);
      }
      const selectedHistory=skillHistories.get(member.id);if(selectedHistory&&member.skills.includes(selectedHistory.ref))renderSkillHistory(skillPanel,member,selectedHistory);else if(selectedHistory)skillHistories.delete(member.id);
      skillPanel.open=openSkillPanels.has(member.id);skillPanel.ontoggle=()=>{if(skillPanel.open)openSkillPanels.add(member.id);else openSkillPanels.delete(member.id);};
      card.append(skillPanel);
      const work=data.work.filter(w=>w.member_id===member.id),runs=data.runs.filter(r=>r.member_id===member.id),seen=new Set();
      if(!work.length&&!runs.length)card.append(node('p',t('No assigned work in this snapshot'),'help'));
      for(const item of work.slice(0,3)){
        const state=['CLAIMED','RUNNING','YIELDING'].includes(item.state)?'Running':item.state==='WAITING_INPUT'?'Waiting':'Ready';
        const link=node('a',t(state)+' · '+item.title);link.href=item.goal_id?'/ui/discussions/goal?goal='+encodeURIComponent(item.goal_id)
          :item.run_id?'/ui/tasks?execution='+encodeURIComponent(item.run_id):'/ui/tasks?task='+encodeURIComponent(item.task_id);link.dataset.i18nSkip='';card.append(link);if(item.run_id)seen.add(item.run_id);
        if(item.last_heartbeat_at_epoch_ms&&data.observedAt-item.last_heartbeat_at_epoch_ms>90000)card.append(node('p',t('Connection issue; process state is unconfirmed'),'help'));
      }
      for(const run of runs.filter(r=>!seen.has(r.run_id)).slice(0,3)){const link=node('a',t('Linked workflow')+' · '+run.run_id);link.href='/ui/tasks?execution='+encodeURIComponent(run.run_id);card.append(link);}
      if(work.length>3)card.append(node('p',t('Current work shown')+': 3 / '+work.length,'help'));
      const actions=node('div',null,'workers-heading');
      actions.append(button('Review outcomes',()=>openReviews(member)));
      if(factory && member.state==='ACTIVE'){
        const trial=raw('a','用此角色建立任务','btn primary');
        trial.href='/ui/tasks?member='+encodeURIComponent(member.id)+'#task-create';
        actions.prepend(trial);
      }
      if(member.state!=='ARCHIVED'){
        actions.append(button('Edit',()=>edit(member.id)),button(member.state==='ACTIVE'?'Stop accepting work':'Resume accepting work',()=>change(member,member.state==='ACTIVE'?'stop':'resume')),
          button('Dissolve member',()=>change(member,'archive')));
      }
      actions.append(button('Execution history (latest 100)',async()=>{histories.set(member.id,{rows:await request('/'+encodeURIComponent(member.id)+'/history'),open:true});render();}),button('Export profile and notes',()=>exportMember(member.id)),button('Close details',()=>{window.aiwDesktopWindow?.close(detail);detailId=null;render();$('[data-team-search]').focus();}));card.append(actions);
      if(histories.has(member.id)){const history=histories.get(member.id),details=node('details');details.open=history.open;details.ontoggle=()=>history.open=details.open;details.append(node('summary',t('Execution history (latest 100)')));for(const run of history.rows){const link=raw('a',t(run.state)+' · '+(run.title||run.id));link.href='/ui/tasks?'+(run.kind==='TASK'?'task=':'execution=')+encodeURIComponent(run.id);details.append(link,node('br'));}if(!history.rows.length)details.append(node('p',t('No execution history'),'help'));card.append(details);}detail.append(card);
    }
    controls();
  }
  $('[data-team-search]').oninput=render;
  let reviewing=null;
  const reviewPath=()=>'/'+encodeURIComponent(reviewing.member.id)+'/reviews';
  const reviewDate=ms=>new Date(ms).toLocaleString(window.aiwI18n?.locale || 'en');
  const verdictLabel=value=>value==='PASS'?'Pass':value==='REPAIR_REQUIRED'?'Needs repair':'Execution failures';
  function reviewLabel(item){
    const {evidence,review}=item;
    if(!review)return 'Not yet rated';
    if(evidence.reported==='FAILED')return 'Reviewed failures';
    if(evidence.reported===review.humanVerdict)return 'Agreement';
    return evidence.reported==='PASS'?'False pass':'False repair';
  }
  function reviewLink(runId,label,taskId){
    const link=raw('a',label);
    link.href=taskId?'/ui/tasks?task='+encodeURIComponent(taskId):'/ui/tasks?execution='+encodeURIComponent(runId);
    link.target='_blank';link.rel='noopener';
    return link;
  }
  function discardReview(){
    return !reviewing?.dirty||window.aiwConfirm('Discard unsaved review edits?');
  }
  $('[data-review-close]').onclick=async()=>{if(!busy&&await discardReview())reviewDialog.close();};
  reviewDialog.oncancel=async event=>{
    event.preventDefault();
    if(!busy&&await discardReview())reviewDialog.close();
  };
  reviewDialog.onclose=()=>{reviewing=null;};
  async function openReviews(member){
    reviewing={member,page:0,filter:'ALL',dirty:false};
    $('[data-review-name]').textContent=member.name;
    $('[data-review-filter]').value='ALL';
    $('[data-review-trial]').open=false;
    $('[data-review-trial-form]').reset();
    for(const key of ['list','case','counts','navigation','status','comparison'])$('[data-review-'+key+']').replaceChildren();
    reviewDialog.showModal();
    await loadReviews('ALL',0);
  }
  $('[data-review-filter]').onchange=event=>act(async()=>{
    if(!await discardReview()){event.target.value=reviewing.filter;return;}
    try{await loadReviews(event.target.value,0);}catch(error){event.target.value=reviewing.filter;throw error;}
  });
  async function loadReviews(filter,page,saved){
    const result=await request(reviewPath()+'?view='+filter+'&page='+page);
    reviewing.page=page;reviewing.filter=filter;
    const numbers=$('[data-review-counts]'),list=$('[data-review-list]'),navigation=$('[data-review-navigation]');
    numbers.replaceChildren();list.replaceChildren();navigation.replaceChildren();
    for(const [key,label] of [['pending','Not yet rated'],['agreements','Agreement'],['falsePasses','False pass'],['falseRepairs','False repair'],['failed','Reviewed failures']]){
      const cell=node('div',t(label));cell.append(node('strong',result.counts[key]));
      if(key.startsWith('false')&&result.counts[key])cell.className='review-error';
      numbers.append(cell);
    }
    for(const item of result.cases){
      const e=item.evidence;
      const row=button('',async()=>{
        if(!await discardReview())return;
        showCase(item);
        if(matchMedia('(max-width:720px)').matches)$('[data-review-case]').scrollIntoView({block:'start'});
      });
      row.dataset.attempt=e.attemptId;
      const preview=e.failureCode||e.failureCategory||e.summary||'';
      row.append(raw('span',(e.node||t('Task'))+' · #'+e.attemptNo+' · '+t(reviewLabel(item))),
        raw('span',preview.slice(0,100),'review-preview'),raw('small',reviewDate(e.finishedMs)));
      list.append(row);
    }
    if(!result.cases.length)list.append(node('p',t('No matching attempts'),'help'));
    if(page>0)navigation.append(button('Previous page',async()=>await discardReview()&&loadReviews(filter,page-1)));
    if(result.more)navigation.append(button('Next page',async()=>await discardReview()&&loadReviews(filter,page+1)));
    // A newly rated row can leave the pending filter. Keep its receipt and adoption action visible.
    showCase(saved||result.cases[0]);
  }
  function showCase(item,draft){
    const target=$('[data-review-case]');
    target.replaceChildren();status('');reviewing.dirty=!!draft;
    for(const row of $('[data-review-list]').querySelectorAll('button'))
      row.setAttribute('aria-pressed',String(row.dataset.attempt===item?.evidence.attemptId));
    if(!item)return;
    const {evidence:e,review}=item;
    const failed=e.reported==='FAILED',archived=reviewing.member.state==='ARCHIVED';
    const heading=node('div',null,'workers-heading'),source=node('details',null,'review-source'),ids=node('dl');
    heading.append(raw('h3',[e.node,t('Attempt')+' #'+e.attemptNo].filter(Boolean).join(' · ')),
      reviewLink(e.runId,t('Open execution')+' ↗',e.runId?null:e.taskId));
    for(const [label,value] of [['Workflow ID',e.runId],['Task ID',e.taskId],['Attempt ID',e.attemptId],
        ['Instruction revision',e.instructionRevision],['Model profile version',e.profileVersion],['Result revision',e.resultRevision]]){
      if(value!=null)ids.append(node('dt',t(label)),raw('dd',value));
    }
    source.append(node('summary',t('IDs and versions')),ids);
    target.append(heading,raw('p',[reviewDate(e.finishedMs),t('Profile revision')+' '+e.memberRevision,e.model].filter(Boolean).join(' · '),'help'),source);
    const report=[e.failureCategory,e.failureCode,e.summary].filter(Boolean).join('\n');
    target.append(raw('pre',report||t('No formal report')));
    if(item.changedSkill){
      const change=node('div',null,'record-actions');
      change.append(raw('strong',t('Skill updated by this task')+' · '+item.changedSkill+' v'+item.skillVersion));
      if(reviewing.member.skills.includes(item.changedSkill))change.append(button('Inspect Skill change',async()=>{
        if(!await discardReview())return;
        await openSkillHistory(reviewing.member.id,item.changedSkill,item.skillVersion);
        reviewDialog.close();
      }));
      target.append(change);
    }
    if(failed)target.append(node('p',t('This attempt failed to run. Record the cause without rating the work.'),'help'));
    else{
      if(!review)target.append(node('p',t('Rate the result against the original task. Open the report verdict when ready.'),'help'));
      if(review)target.append(node('p',t('Reported verdict')+' · '+t(verdictLabel(e.reported))));
      else{
        const details=node('details');
        details.append(node('summary',t('Reported verdict')),node('p',t(verdictLabel(e.reported))));
        target.append(details);
      }
    }
    if(review){
      const tools=node('div',null,'record-actions'),history=node('div');
      tools.append(node('strong',t(reviewLabel(item))+' · v'+review.revision),
        button('Review history (latest 20)',async()=>{
          const rows=await request(reviewPath()+'/history?attemptId='+encodeURIComponent(e.attemptId));
          history.replaceChildren();
          for(const entry of rows)history.append(raw('p','v'+entry.revision+' · '+reviewDate(entry.createdMs)+' · '+t(verdictLabel(entry.humanVerdict))),
            raw('pre',[entry.rationale,entry.lesson].filter(Boolean).join('\n')));
        }));
      if(!archived&&review.lesson)tools.append(button('Use lesson in member draft',()=>draftLesson(item)));
      target.append(tools,history);
    }
    if(archived){
      if(review)target.append(raw('pre',[t(verdictLabel(review.humanVerdict)),review.rationale,review.lesson].filter(Boolean).join('\n')));
      return;
    }
    if(draft){
      const comparison=node('section');
      comparison.append(node('strong',t('Latest saved review. Check it against your draft below before saving again.')),
        raw('pre',[t(verdictLabel(review.humanVerdict)),review.rationale,review.lesson].filter(Boolean).join('\n')));
      target.append(comparison);comparison.scrollIntoView({block:'center'});
    }
    const values=draft||review;
    const editor=node('form');
    function field(label,control){
      const wrapper=node('label',null,'field');wrapper.append(node('span',t(label)),control);editor.append(wrapper);
    }
    const choice=node('select');
    if(!failed){
      for(const [key,label] of [['','Select a verdict'],['PASS','Pass'],['REPAIR_REQUIRED','Needs repair']])choice.add(new Option(t(label),key));
      choice.required=true;choice.value=values?.humanVerdict||'';field('Human verdict',choice);
    }
    const rationale=raw('textarea'),lesson=raw('textarea');
    rationale.required=true;rationale.rows=2;rationale.maxLength=1000;rationale.value=values?.rationale||'';
    lesson.rows=2;lesson.maxLength=2000;lesson.value=values?.lesson||'';
    field('Reason and acceptance criterion',rationale);field('Lesson for similar tasks (optional)',lesson);
    if(!failed&&e.runId)editor.append(node('p',t('A false pass excludes this task from future automatic lesson recall. Existing assignments and Skill versions stay unchanged.'),'help'));
    const save=node('button',t('Save review'),'btn primary');save.type='submit';editor.append(save);
    const currentDraft=()=>({humanVerdict:failed?'FAILED':choice.value,rationale:rationale.value,lesson:lesson.value});
    editor.oninput=()=>{reviewing.dirty=true;};
    editor.onsubmit=event=>{
      event.preventDefault();
      act(async()=>{
        let result;
        try{
          result=await request(reviewPath(),{attemptId:e.attemptId,evidenceDigest:item.evidenceDigest,expectedRevision:review?.revision||0,...currentDraft()});
        }catch(error){
          if(error.message!=='Review changed. Reload before deciding.')throw error;
          status(error.message);
          const notice=$('[data-review-status]');
          notice.append(' ',button('Compare latest review with this draft',async()=>{
            const versions=await request(reviewPath()+'/history?attemptId='+encodeURIComponent(e.attemptId));
            if(!versions.length)throw error;
            showCase({...item,review:versions[0]},currentDraft());
          }));
          notice.scrollIntoView({block:'center'});
          return;
        }
        $('[data-review-comparison]').replaceChildren();
        const saved={...item,review:result};
        showCase(saved);
        try{
          await loadReviews(reviewing.filter,reviewing.page,saved);
          status('Review saved. Lessons are adopted separately.');
        }catch(_){status('Review saved. Reopen to refresh the counts.');}
      });
    };
    target.append(editor);
  }
  async function draftLesson(item){
    if(!await discardReview()||editing&&!await window.aiwConfirm('Discard unsaved edits?'))return;
    const profile=await request('/'+encodeURIComponent(reviewing.member.id));
    const {evidence,review}=item,entries=profile.settings.experience;
    const index=entries.findIndex(x=>x.review?.attemptId===evidence.attemptId);
    if(index<0&&entries.length>=8)throw new Error('Select up to eight experiences');
    if(index>=0&&entries[index].review.revision===review.revision)throw new Error('This lesson is already in the member profile');
    if(index>=0&&!await window.aiwConfirm('Replace the previously adopted revision of this lesson in the draft?'))return;
    entries[index<0?entries.length:index]={sourceRun:evidence.runId||evidence.taskId,text:review.lesson,review:{attemptId:evidence.attemptId,revision:review.revision}};
    reviewDialog.close();window.aiwDesktopWindow?.close(form);show(profile);
    status('Review the lesson and save the member to use it on future assignments.');
  }
  const trialForm=$('[data-review-trial-form]');
  trialForm.oninput=()=>$('[data-review-comparison]').replaceChildren();
  trialForm.onsubmit=event=>{
    event.preventDefault();
    act(async()=>{
      const target=$('[data-review-comparison]');target.replaceChildren();
      const result=await request(reviewPath()+'/trial?commandId='+encodeURIComponent(trialForm.elements.commandId.value.trim()));
      if(!result.baseline.agreements&&!result.baseline.falsePasses&&!result.baseline.falseRepairs){
        target.append(node('p',t('No human-rated reports yet'),'help'));return;
      }
      const table=node('table'),header=table.createTHead().insertRow(),body=table.createTBody();
      header.append(raw('th',result.commandId),node('th',t('Before')),node('th',t('After')));
      for(const [key,label] of [['agreements','Agreement'],['falsePasses','False pass'],['falseRepairs','False repair']]){
        const tr=body.insertRow(),metric=node('th',t(label));metric.scope='row';tr.append(metric);
        tr.insertCell().textContent=result.baseline[key];tr.insertCell().textContent=result.proposed[key];
      }
      const wrap=node('div',null,'table-wrap');wrap.append(table);
      target.append(wrap,node('p',t('Missing receipts for reported passes')+' · '+result.missingReceipts+' · '+t('Missing evidence does not prove a failed check. Compare similar tasks only.'),'help'));
      for(const change of result.changes)target.append(reviewLink(change.runId,
        [t(change.humanVerdict==='PASS'?'Would reject a correct pass':'Would catch a false pass'),t(change.commandStatus),change.attemptId].join(' · ')));
    });
  };
  async function openSkillHistory(member,ref,version){
    const base='/'+encodeURIComponent(member)+'/skills/'+encodeURIComponent(ref)+'/versions',history=await request(base),selected=version??history.currentVersion;
    const content=await request(base+'/'+selected),previous=selected>0?await request(base+'/'+(selected-1)):null;
    skillHistories.set(member,{ref,history,selected,content,previous});openSkillPanels.add(member);render();
  }
  function skillDiff(before,after){
    const oldLines=before?before.split(/\r?\n/):[],newLines=after.split(/\r?\n/);
    if(oldLines.length>250||newLines.length>250)return '+ '+newLines.join('\n+ ');
    const rows=oldLines.length+1,cols=newLines.length+1,table=Array.from({length:rows},()=>new Uint16Array(cols));
    for(let i=oldLines.length-1;i>=0;i--)for(let j=newLines.length-1;j>=0;j--)table[i][j]=oldLines[i]===newLines[j]?table[i+1][j+1]+1:Math.max(table[i+1][j],table[i][j+1]);
    const result=[];let i=0,j=0;
    while(i<oldLines.length||j<newLines.length){
      if(i<oldLines.length&&j<newLines.length&&oldLines[i]===newLines[j]){result.push('  '+oldLines[i]);i++;j++;}
      else if(i<oldLines.length&&(j===newLines.length||table[i+1][j]>=table[i][j+1])){result.push('- '+oldLines[i]);i++;}
      else {result.push('+ '+newLines[j]);j++;}
    }
    return result.join('\n');
  }
  function renderSkillHistory(target,member,state){
    const details=node('details',null,'team-skill-history');details.open=true;details.append(node('summary',state.ref));
    const selector=raw('select');selector.setAttribute('aria-label',t('Select a Skill version'));
    for(const item of state.history.versions){const label='v'+item.version+(item.version===state.history.currentVersion?' · '+t('Current version'):'');selector.add(new Option(label,String(item.version)));}
    selector.value=String(state.selected);selector.onchange=()=>act(()=>openSkillHistory(member.id,state.ref,Number(selector.value)));
    const selected=state.history.versions.find(item=>item.version===state.selected);
    const reason=state.selected===0?t('Built-in baseline'):(selected?.reason||state.content.reason);
    details.append(selector,node('p',t('Version')+' '+state.selected+' · '+t('Reason')+': '+reason,'help'));
    if(selected?.sourceTaskId)details.append(node('p',t('Source task')+': '+selected.sourceTaskId,'help'));
    if(selected?.sourceRunId){const link=raw('a',t('Source Plan')+': '+selected.sourceRunId);link.href='/ui/tasks?execution='+encodeURIComponent(selected.sourceRunId);link.target='_blank';link.rel='noopener';details.append(link);}
    details.append(raw('pre',skillDiff(state.previous?.content||null,state.content.content),'team-skill-diff'));
    if(member.state!=='ARCHIVED'&&state.selected!==state.history.currentVersion)details.append(button('Restore this version',async()=>{
      await request('/'+encodeURIComponent(member.id)+'/skills/'+encodeURIComponent(state.ref)+'/restore',{expectedVersion:state.history.currentVersion,targetVersion:state.selected});
      status('Skill restored as a new version');await openSkillHistory(member.id,state.ref);
    }));
    target.append(details);
  }
  async function load(){
    if(loading)return;loading=true;controls();
    patrol?.refresh();
    try{data=await request('?archived='+$('[data-team-archived]').value);if(editing)modelOptions(selectedModels());render();}
    finally{loading=false;controls();}
  }
  function show(profile){
    editing=profile;form.hidden=false;form.elements.name.value=profile.name;form.elements.purpose.value=profile.purpose;form.elements.notes.value=profile.notes;
    const settings=profile.settings||{};form.elements.model.value=settings.model||'';form.elements.effort.value=settings.effort||'';
    form.elements.acceptance.value=settings.acceptance||'';
    form.elements.requiredCapabilities.value=(settings.requiredCapabilities||[]).join(', ');
    const runtime=form.elements.runtimeProfile;
    runtime.replaceChildren(new Option(t('Inherit task or Worker default'),''));
    for(const id of new Set([...(data.runtimeProfiles||[]),settings.runtimeProfile].filter(Boolean)))runtime.add(new Option(data.runtimeProfileNames?.[id]||id,id));
    runtime.value=settings.runtimeProfile||'';
    modelOptions(settings.allowedProfiles||[]);
    references=[...(settings.knowledge||[])];experiences=(settings.experience||[]).map(item=>({...item}));renderReferences();renderExperience();$('[data-team-files]').value='';
    const source=$('[data-team-experience-source]');source.replaceChildren(new Option(t('Select an assigned execution'),''));
    if(profile.revision>0)request('/'+encodeURIComponent(profile.id)+'/history').then(runs=>{if(editing!==profile)return;for(const run of runs)source.add(new Option(run.title||run.id,run.id));}).catch(error=>status(error.message));
    const choice=$('[data-team-skills]');choice.replaceChildren();for(const id of new Set([...(data.workflowSkills||data.skills),...profile.skills])){const option=new Option(id,id);option.selected=profile.skills.includes(id);choice.add(option);}
    if(window.aiwDesktopWindow){
      const feedback=$('[data-team-status]'),marker=document.createComment('team feedback');
      feedback.before(marker);form.prepend(feedback);
      window.aiwDesktopWindow.open(form,{title:profile.name||'Create team member',recordTitle:Boolean(profile.name),icon:'workers',focus:form.elements.name,
        canClose:()=>!busy,canMinimize:()=>!busy,onClose:()=>{marker.replaceWith(feedback);editing=null;form.hidden=true;}});
    }else requestAnimationFrame(()=>form.elements.name.focus());
  }
  async function edit(id){
    if(editing&&!await window.aiwConfirm('Discard unsaved edits?'))return;
    const profile=await request('/'+encodeURIComponent(id));
    window.aiwDesktopWindow?.close(form);
    show(profile);
  }
  const sameModel=(a,b)=>a?.id===b?.id&&['provider','runtime','model','effort','fast','level'].every(key=>a?.profile?.[key]===b?.profile?.[key]);
  const selectedModels=()=>[...form.elements.allowedProfiles.selectedOptions].map(option=>option.memberModel);
  function modelOptions(saved){
    const current=data?.modelProfiles||[],choices=[...current,...saved.filter(item=>!current.some(value=>sameModel(item,value)))];form.elements.allowedProfiles.replaceChildren();
    choices.forEach((item,index)=>{const available=current.some(value=>sameModel(item,value));const option=new Option(item.profile.provider+' / '+item.profile.runtime+' · '+item.profile.model+' · '+t(item.profile.effort)+(available?'':' · '+t('Unavailable profile; explicitly reselect')),String(index));option.dataset.i18nSkip='';option.memberModel=item;option.selected=saved.some(value=>sameModel(item,value));form.elements.allowedProfiles.add(option);});
  }
  function renderReferences(){const target=$('[data-team-references]');target.replaceChildren();references.forEach((item,index)=>{const row=node('div',null,'record-actions');row.append(raw('span',item.title),button('Remove reference',()=>{references.splice(index,1);renderReferences();}));target.append(row);});}
  function renderExperience(){
    const target=$('[data-team-experience]');target.replaceChildren();
    experiences.forEach((item,index)=>{
      const row=node('div',null,'field'),input=raw('textarea');
      input.value=item.text;input.maxLength=2000;input.readOnly=!!item.review;input.required=!item.review;
      input.setAttribute('aria-label',t(item.review?'Reviewed lesson':'Review and correct this experience'));
      input.oninput=()=>item.text=input.value;
      row.append(reviewLink(item.sourceRun,item.sourceRun,item.sourceRun.startsWith('task-')?item.sourceRun:null));
      if(item.review)row.append(raw('span',[t('Reviewed lesson'),item.review.attemptId,'v'+item.review.revision].join(' · '),'help'));
      row.append(input,button('Remove experience',()=>{experiences.splice(index,1);renderExperience();}));target.append(row);
    });
  }
  $('[data-team-files]').onchange=()=>act(async()=>{
    const files=[...$('[data-team-files]').files];if(files.length+references.length>6||files.some(file=>file.size>131072))throw new Error('Select up to six UTF-8 reference files, each at most 128 KiB');
    const added=[];
    for(const file of files){
      const bytes=await file.arrayBuffer();
      let content;
      try{content=new TextDecoder('utf-8',{fatal:true}).decode(bytes);}
      catch(error){if(!(error instanceof TypeError))throw error;throw new Error('Reference files must contain valid UTF-8 text.');}
      if(!content.trim()||content.includes('\0'))throw new Error('Reference files must contain valid UTF-8 text.');
      added.push({kind:'knowledge',title:file.name.slice(0,160),content,digest:null});
    }
    references.push(...added);renderReferences();$('[data-team-files]').value='';
  });
  $('[data-team-quote]').onclick=()=>act(async()=>{
    const runId=$('[data-team-experience-source]').value;if(!editing?.revision||!runId)throw new Error('Select an assigned execution');if(experiences.length>=8)throw new Error('Select up to eight experiences');
    const result=await request('/'+encodeURIComponent(editing.id)+'/experience-source?runId='+encodeURIComponent(runId));experiences.push({sourceRun:result.sourceRun,text:result.content});renderExperience();status(result.truncated?'Source result shortened; review before saving':'Review the quoted result before saving');
  });
  async function change(member,action){
    if(action==='archive'&&!await window.aiwConfirm('Dissolve this member? Finish or stop assigned workflows first. Profile and history stay read-only; shared processes and knowledge are retained.',{danger:true,target:member.name}))return;
    if(action==='stop'&&!await window.aiwConfirm('Current work continues; unclaimed work waits until this member resumes.',{target:member.name}))return;
    const changed=await request('/'+encodeURIComponent(member.id)+'/state',{revision:member.revision,action});
    if(editing?.id===changed.id&&editing.revision===member.revision)editing={...editing,revision:changed.revision,state:changed.state};
    if(changed.state==='ARCHIVED'&&editing?.id===changed.id){editing=null;form.hidden=true;}await load();status('State updated');
  }
  async function exportMember(id){const exported=await request('/'+encodeURIComponent(id)+'/export'),url=URL.createObjectURL(new Blob([JSON.stringify(exported,null,2)],{type:'application/json'})),link=document.createElement('a');link.href=url;link.download=id+'.json';document.body.append(link);link.click();link.remove();setTimeout(()=>URL.revokeObjectURL(url),1000);}
  $('[data-team-new]').hidden=!factory;$('[data-team-archive-filter]').hidden=factory;
  if(factory){const link=host.querySelector('a[href="/ui/agent-factory"]');link.href='/ui/workers';link.dataset.teamLabel='Open team';}
  function newMember(role={}){
    show({id:'member-'+crypto.randomUUID(),revision:0,name:role.name||'',purpose:role.purpose||'',skills:[],notes:'',
      settings:{acceptance:role.acceptance||'',requiredCapabilities:role.requiredCapabilities||[]}});
  }
  $('[data-team-new]').onclick=()=>act(async()=>{
    if(window.aiwDesktopWindow?.has(form)){window.aiwDesktopWindow.open(form,{});return;}
    if(editing&&!await window.aiwConfirm('Discard unsaved edits?'))return;
    if(!data)await load();newMember();
  });
  $('[data-team-cancel]').onclick=()=>{window.aiwDesktopWindow?.close(form);editing=null;form.hidden=true;};
  $('[data-team-refresh]').onclick=()=>act(load);$('[data-team-archived]').onchange=()=>act(load);
  form.onsubmit=event=>{event.preventDefault();act(async()=>{const selected=[...$('[data-team-skills]').selectedOptions].map(o=>o.value),allowed=selectedModels();if(selected.length>8)throw new Error('Select up to eight registered platform Skills');if(allowed.some(item=>!(data.modelProfiles||[]).some(current=>sameModel(item,current))))throw new Error('Registered profiles changed; explicitly reselect before saving');status('Saving member…');await request('',{id:editing.id,revision:editing.revision,name:form.elements.name.value,purpose:form.elements.purpose.value,skills:selected,notes:form.elements.notes.value,settings:{model:form.elements.model.value,effort:form.elements.effort.value,allowedProfiles:allowed,knowledge:references,experience:experiences,
    runtimeProfile:form.elements.runtimeProfile.value,acceptance:form.elements.acceptance.value,requiredCapabilities:form.elements.requiredCapabilities.value.split(',').map(value=>value.trim()).filter(Boolean)}});window.aiwDesktopWindow?.close(form);editing=null;form.hidden=true;status('Member saved');try{await load();}catch(_){status('Member saved. Refresh the list to display it.');}});};
  const patrol=window.aiwTeamImprovements?.({host,raw,t,request,skillDiff,reviewLink,showHistory:async(item,draft)=>{
    $('[data-team-archived]').value='false';
    await load();
    const member=data.members.find(m=>m.id===item.memberId);
    if(!member||!member.skills.includes(draft.ref))throw new Error('Skill is not configured for this member');
    await openSkillHistory(member.id,draft.ref,draft.baseVersion);
    showMember(member);
  }});
  function applyLanguage(){
    translate();
    status(statusMessage);
    render();
    if(editing)modelOptions(selectedModels());
    const runtime=form.elements.runtimeProfile.options[0],source=$('[data-team-experience-source]').options[0];
    if(runtime?.value==='')runtime.textContent=t('Inherit task or Worker default');
    if(source?.value==='')source.textContent=t('Select an assigned execution');
    renderReferences();
    renderExperience();
  }
  window.addEventListener('aiw:i18n-ready',applyLanguage,{once:true});
  window.addEventListener('aiw:locale-changed',applyLanguage);
  translate();act(load);
  const timer=setInterval(()=>{if(!document.hidden&&!editing&&!reviewDialog.open&&!patrol?.open&&!busy&&!loading)act(load);},8000);window.addEventListener('pagehide',()=>clearInterval(timer));
})();
