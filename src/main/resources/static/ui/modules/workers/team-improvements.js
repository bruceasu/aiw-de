/* Recurring issues are read from task reviews when the panel opens. */
'use strict';
window.aiwTeamImprovements=({host,raw,t,request,skillDiff,reviewLink,showHistory})=>{
  const box=host.querySelector('[data-team-patrol]');
  const panel=box.querySelector('[data-improvements]');
  const open=box.querySelector('[data-patrol-open]');
  const area=box.querySelector('[data-patrol-body]');
  const status=box.querySelector('[data-patrol-status]');
  const desktop=window.aiwDesktopWindow;
  const msg=(key,values)=>window.aiwI18n?.format('teamImprovements.'+key,values) ?? key;
  const path=issue=>'/'+encodeURIComponent(issue.memberId)+'/improvements/'+encodeURIComponent(issue.id);
  let page=0,busy=false,dirty=false;

  const issueLabel=issue=>issue.kind==='FALSE_PASS'?t('False pass'):issue.kind==='FALSE_REPAIR'?t('False repair'):
    t('Execution failures')+' · '+issue.code;
  async function perform(action){
    if(busy)return;
    busy=true;
    area.disabled=true;
    status.textContent='';
    try{await action();}
    catch(error){status.textContent=t(error.message);}
    finally{area.disabled=false;busy=false;}
  }
  const discard=()=>!dirty||window.aiwConfirm(msg('discard-unsaved-changes'));
  function button(label,action,primary=false){
    const control=raw('button',label,primary?'btn primary':'btn ghost');
    control.type='button';
    control.onclick=()=>perform(action);
    return control;
  }
  async function list(index){
    if(!await discard())return;
    const result=await request('/improvements?page='+index);
    page=index;
    dirty=false;
    const navigation=raw('div',null,'record-actions');
    navigation.append(button(t('Refresh'),()=>list(page)));
    if(page>0)navigation.append(button(t('Previous page'),()=>list(page-1)));
    if(result.more)navigation.append(button(t('Next page'),()=>list(page+1)));
    const list=raw('div',null,'patrol-list');
    for(const issue of result.items){
      const row=button('',()=>show(issue));
      row.append(raw('strong',issue.memberName),raw('span',issueLabel(issue)),
        raw('small',msg('value1-distinct-tasks',{value1:issue.taskCount})));
      list.append(row);
    }
    if(!result.items.length)list.append(raw('p',msg('no-recurring-issues'),'help'));
    area.replaceChildren(navigation,list);
  }
  async function show(issue,ref){
    const result=await request(path(issue)+(ref?'?ref='+encodeURIComponent(ref):''));
    dirty=false;
    const sources=raw('div',null,'patrol-sources');
    for(const source of result.issue.sources){
      sources.append(reviewLink(source.taskId,t('Task ID')+' '+source.taskId+' · '+t('Attempt')+' '+source.attemptId));
    }
    area.replaceChildren(button(msg('back-to-list'),()=>list(page)),raw('h3',issue.memberName+' · '+issueLabel(issue)),sources);
    if(!result.draft){
      area.append(raw('p',msg(issue.kind==='EXECUTION_FAILURE'?'inspect-execution-failure':'no-current-shared-skill'),'help'));
      return;
    }

    const draft=result.draft;
    const selector=raw('select');
    for(const skill of result.skills)selector.add(new Option(skill,skill));
    selector.value=draft.ref;
    selector.onchange=()=>perform(async()=>{
      const selected=selector.value;
      selector.value=draft.ref;
      if(await discard())await show(issue,selected);
    });
    const skillField=raw('label',t('Skill'),'field');
    skillField.append(selector);
    const editor=raw('textarea');
    editor.value=draft.candidate;
    editor.rows=12;
    editor.maxLength=16384;
    const editorField=raw('label',msg('skill-revision'),'field');
    editorField.append(editor);
    const diff=raw('pre',skillDiff(draft.original,draft.candidate),'team-skill-diff');
    const apply=button(msg('adopt-version'),async()=>{
      if(editor.value.trim()===draft.original.trim())return;
      const text=msg('add-a-new-version-of-value1-for-value2',{value1:draft.ref,value2:issue.memberName});
      if(!await window.aiwConfirm(text,{target:issue.memberName}))return;
      const adopted=await request(path(issue)+'/adopt',{
        ref:draft.ref,memberRevision:draft.memberRevision,baseVersion:draft.baseVersion,
        baseDigest:draft.baseDigest,content:editor.value
      });
      dirty=false;
      status.textContent=msg('adopted-version',{value1:adopted.ref,value2:adopted.version});
      area.replaceChildren(button(msg('back-to-list'),()=>list(page)),
        button(t('View versions'),()=>showHistory(issue,adopted.ref,adopted.version)));
    },true);
    editor.oninput=()=>{
      dirty=editor.value!==draft.candidate;
      diff.textContent=skillDiff(draft.original,editor.value);
      apply.disabled=!editor.value.trim()||editor.value.trim()===draft.original.trim();
    };
    editor.oninput();
    const comparison=raw('details');
    comparison.append(raw('summary',msg('view-changes')),diff);
    area.append(skillField,editorField,comparison,apply);
  }
  function labels(){
    open.textContent=msg('manager-review');
  }
  open.onclick=()=>{
    if(desktop.has(panel)){desktop.open(panel);return;}
    panel.hidden=false;
    desktop.open(panel,{title:msg('manager-review'),recordTitle:true,icon:'workers',container:host,maxWidth:960,
      canClose:()=>!busy,canMinimize:()=>!busy,beforeClose:discard,
      onClose:()=>{panel.hidden=true;area.replaceChildren();dirty=false;}});
    perform(()=>list(0));
  };
  box.hidden=false;
  window.addEventListener('aiw:locale-changed',labels);
  labels();
  return {get open(){return desktop.has(panel);}};
};
