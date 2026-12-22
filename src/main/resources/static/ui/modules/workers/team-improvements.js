/* Owner-scoped manager proposals. Only the explicit comparison button can contact a model. */
'use strict';
window.aiwTeamImprovements=({host,raw,t,request,skillDiff,reviewLink,showHistory})=>{
  const box=host.querySelector('[data-team-patrol]'),$=s=>box.querySelector(s);
  const open=$('[data-patrol-open]'),area=$('[data-patrol-body]'),status=$('[data-patrol-status]'),base='/improvements';
  const desktop=()=>window.aiwDesktopWindow;
  let panel=$('[data-improvements]');
  if(panel instanceof HTMLDialogElement){
    const cached=panel;
    panel=raw('section',null,'team-improvements');
    panel.dataset.improvements='';
    panel.dataset.i18nSkip='';
    panel.hidden=true;
    panel.append(status,area);
    cached.replaceWith(panel);
  }
  const zh=()=>window.aiwI18n?.locale==='zh';
  const msg=(key,values)=>window.aiwI18n?.format(key,values) ?? key;
  const help=message=>raw('p',message,'help'),actions=()=>raw('div',null,'record-actions');
  const state=item=>item.archived?msg("teamImprovements.member-archived"):({
    OPEN:msg("teamImprovements.open"),DRAFT:msg("teamImprovements.draft"),EVALUATING:msg("teamImprovements.comparing"),
    EVALUATED:msg("teamImprovements.compared"),FAILED:msg("teamImprovements.comparison-failed"),
    APPROVED:msg("teamImprovements.approved"),DISMISSED:msg("teamImprovements.dismissed"),STALE:msg("teamImprovements.outdated")
  }[item.state]||item.state);
  const kind=problem=>problem.kind==='FALSE_PASS'?t('False pass'):problem.kind==='FALSE_REPAIR'?t('False repair'):
    t('Execution failures')+' · '+problem.code;
  const countText=n=>msg("teamImprovements.value1-pending", {value1:n});
  const issueText=item=>[kind(item.issue.problem),item.issue.problem.node,
    msg("teamImprovements.value1-distinct-tasks", {value1:item.issue.sources.length})].join(' · ');
  const path=item=>base+'/'+encodeURIComponent(item.id);
  let count=null,checked=0,page=0,busy=false,dirty=false,comparing=false,view=0;
  function labels(){
    $('[data-patrol-label]').textContent=msg("teamImprovements.manager-review");
    open.textContent=msg("message.proposals-and-history");
    $('[data-patrol-count]').textContent=count===null?msg("teamImprovements.check-for-recurring-problems"):countText(count);
    open.classList.toggle('primary',count>0);
    open.classList.toggle('ghost',!count);
  }
  function update(data){
    count=data.pending;checked=Date.now();labels();
  }
  async function refresh(){
    if(desktop()?.has(panel)||Date.now()-checked<60000)return;
    checked=Date.now();
    const id=view;
    try{const result=await request(base);if(id===view)update(result);}
    catch(_){if(id===view){count=null;labels();}}
  }
  function message(value){
    status.textContent=value;
    if(value)status.scrollIntoView({block:'nearest'});
  }
  async function perform(work){
    if(busy)return;
    const id=view;
    busy=true;area.disabled=true;message('');
    try{await work();}
    catch(err){if(id===view)message(t(err.message));}
    finally{if(id===view){busy=false;area.disabled=false;comparing=false;}}
  }
  function button(text,action,primary=false){
    const element=raw('button',text,primary?'btn primary':'btn ghost');
    element.type='button';element.onclick=()=>perform(action);return element;
  }
  function field(label,control){
    const wrapper=raw('label',null,'field');wrapper.append(raw('span',label),control);return wrapper;
  }
  function details(title,content){
    const wrapper=raw('details');wrapper.append(raw('summary',title),content);return wrapper;
  }
  function discard(){return !dirty||window.aiwConfirm(msg("teamImprovements.discard-unsaved-changes"));}
  const canClose=()=>!busy||comparing;
  function finish(){
    view++;panel.hidden=true;area.replaceChildren();dirty=false;busy=false;area.disabled=false;comparing=false;
    checked=0;refresh();
  }
  open.setAttribute('aria-haspopup','dialog');
  open.onclick=()=>{
    if(desktop().has(panel)){desktop().open(panel);return;}
    view++;labels();panel.hidden=false;
    desktop().open(panel,{
      title:'Proposals and history',icon:'workers',container:host,maxWidth:1080,
      canClose,canMinimize:canClose,beforeClose:discard,onClose:finish
    });
    perform(()=>list(0));
  };
  async function list(index){
    if(!await discard())return;
    const result=await request(base+'?page='+index);
    page=index;dirty=false;update(result);area.replaceChildren();
    const head=actions();
    head.append(raw('strong',countText(count)),button(msg("teamImprovements.scan-now"),async()=>{
      const result=await request(base+'/scan',{});
      await list(0);
      message(msg("teamImprovements.scan-complete-new-proposals-value1", {value1:result.created}));
    },true),button(msg("common.refresh"),()=>list(page)));
    area.append(head,help(msg("teamImprovements.the-manager-checks-local-records-for-recurring-problems")));
    const rows=raw('div',null,'patrol-list');
    for(const item of result.items){
      const row=button('',()=>show(item));
      row.append(raw('strong',item.name),raw('span',issueText(item)),raw('small',new Date(item.updatedMs).toLocaleString(window.aiwI18n?.locale || 'en')),
        raw('span',state(item),'pill neutral'));
      rows.append(row);
    }
    if(!result.items.length)rows.append(help(msg("teamImprovements.no-recurring-issue-found-review-completed-reports-in")));
    const nav=actions();
    if(page)nav.append(button(t('Previous page'),()=>list(page-1)));
    if(result.more)nav.append(button(t('Next page'),()=>list(page+1)));
    area.append(rows,nav);panel.parentElement.scrollTop=0;
  }
  async function show(item,ref){
    render(await request(path(item)+(ref?'?ref='+encodeURIComponent(ref):'')));
  }
  function records(item){
    const block=raw('div',null,'patrol-sources');
    for(const source of item.issue.sources){
      block.append(reviewLink(source.runId,t('Attempt')+' · '+source.attemptId+' ↗'));
    }
    return block;
  }
  function sampleRow(sample,index,evaluation){
    const verdict=value=>t(value==='PASS'?'Pass':'Needs repair');
    const {source}=sample,body=raw('div'),header=raw('summary'),row=raw('details',null,'patrol-case');
    header.append(raw('strong','#'+(index+1)+' · '+(sample.trigger?msg("teamImprovements.reported-issue"):msg("teamImprovements.control"))),
      raw('span',t('Human verdict')+' · '+verdict(source.expected)));
    if(evaluation){
      const a=evaluation.ratings.baseline[index],b=evaluation.ratings.proposed[index];
      const wrong=b.verdict!==source.expected;
      header.append(raw('span',verdict(a.verdict)+' → '+verdict(b.verdict)),
        raw('strong',a.verdict===b.verdict?(wrong?msg("teamImprovements.still-wrong"):msg("teamImprovements.still-correct")):
          (wrong?msg("teamImprovements.regressed"):msg("teamImprovements.improved")),wrong?'patrol-warning':''));
      body.append(raw('strong',msg("teamImprovements.baseline-reason")),raw('p',a.reason),
        raw('strong',msg("teamImprovements.candidate-reason")),raw('p',b.reason));
    }
    body.append(reviewLink(source.runId,t('Open execution')+' ↗'),
      help([t('Attempt ID')+' '+source.attemptId,msg("teamImprovements.review-revision")+source.reviewRevision,
        msg("teamImprovements.skill-used-v")+sample.usedVersion].join(' · ')));
    if(sample.shortened)body.append(help(msg("teamImprovements.the-model-sees-only-the-excerpts-below")));
    body.append(raw('strong',msg("teamImprovements.requirements")),raw('pre',sample.requirements||'—'),
      raw('strong',msg("teamImprovements.employee-report")),raw('pre',sample.report));
    row.append(header,body);return row;
  }
  function scores(result,total){
    const stats=raw('div',null,'review-counts patrol-stats');
    for(const [label,value,warning] of [
      [msg("teamImprovements.baseline-matches"),result.baseline.agreements+' / '+total],
      [msg("teamImprovements.candidate-matches"),result.proposed.agreements+' / '+total],
      [msg("teamImprovements.improved"),result.improved],[msg("teamImprovements.regressed"),result.regressed,result.regressed>0]]){
      const cell=raw('div',label,warning?'review-error':'');cell.append(raw('strong',value));stats.append(cell);
    }
    const {ratings,baseline:a,proposed:b}=result;
    area.append(stats,help([t('False pass')+' '+a.falsePasses+' → '+b.falsePasses,
      t('False repair')+' '+a.falseRepairs+' → '+b.falseRepairs,ratings.profileId+' v'+ratings.profileVersion,ratings.model].join(' · ')));
    if(result.regressed||!result.improved)area.append(raw('p',result.regressed?
      msg("teamImprovements.some-cases-regressed-review-those-cases-before-deciding"):
      msg("teamImprovements.these-cases-show-no-improvement"),'patrol-warning'));
  }
  function render(result){
    const {item,draft,skills,evaluation,digest,notice}=result;
    const editable=!item.archived&&['OPEN','DRAFT','FAILED','EVALUATED'].includes(item.state);
    dirty=false;area.replaceChildren();message('');panel.parentElement.scrollTop=0;
    const nav=actions();
    nav.append(button(msg("teamImprovements.back-to-list"),()=>list(page)),
      button(msg("common.refresh"),async()=>{if(await discard())await show(item);}),raw('span',state(item),'pill neutral'));
    area.append(nav,raw('h3',item.name+' · '+issueText(item)));
    if(item.state==='EVALUATING')area.append(help(msg("teamImprovements.comparison-in-progress-refresh-later-closing-this-window")));
    if(item.state==='FAILED')area.append(help(msg("teamImprovements.no-complete-result-check-before-requesting-another-comparison")));
    if(notice==='CHANGED'||item.state==='STALE')area.append(raw('p',msg("teamImprovements.a-member-skill-or-review-changed-scan-again"),'patrol-warning'));
    if(notice==='INCOMPLETE')area.append(raw('p',msg("teamImprovements.missing-original-requirements-comparison-unavailable"),'patrol-warning'));
    if(!draft){
      area.append(help(item.issue.problem.kind==='EXECUTION_FAILURE'?
        msg("teamImprovements.this-is-an-execution-failure-check-the-environment"):
        msg("teamImprovements.no-editable-employee-skill-is-shared-by-all")),records(item));
    }
    let changed=false,note=null,editor=null;
    const saveActions=actions(),decision=raw('div',null,'patrol-decision');
    const save=button(msg("message.save-draft"),async()=>{
      const saved=await request(path(item)+'/draft',{expectedRevision:item.revision,memberRevision:draft.memberRevision,
        ref:draft.ref,baseVersion:draft.baseVersion,baseDigest:draft.baseDigest,content:editor.value});
      render(saved);
      message(msg("teamImprovements.saved-locally-check-the-cases-and-both-versions"));
    },true);
    const compare=button(msg("teamImprovements.compare-both-versions"),async()=>{
      if(changed||!digest)return;
      if(!await window.aiwConfirm(msg("teamImprovements.send-each-skill-version-with-the-same-requirement")))return;
      const id=view;
      comparing=true;
      message(msg("teamImprovements.comparing-you-can-close-and-check-later-avoid"));
      try{
        const checked=await request(path(item)+'/evaluate',{expectedRevision:item.revision,digest,language:zh()?'zh':'en'},300000);
        if(id===view)render(checked);
      }catch(err){
        if(id===view){try{await show(item);}catch(_){/* Keep the saved draft visible. */}throw err;}
      }
    },true);
    const approve=button(msg("teamImprovements.approve-new-version"),()=>decide('APPROVE'),true);
    const unsaved=help(msg("teamImprovements.save-and-compare-your-edits-again-any-ratings"));
    function edits(){
      changed=!!editor&&editor.value!==editor.defaultValue;
      dirty=changed||!!note?.value;
      save.hidden=!!digest&&!changed;
      compare.hidden=!digest||changed||!!notice||!['DRAFT','FAILED'].includes(item.state);
      approve.hidden=changed||!!notice||!evaluation||item.state!=='EVALUATED';
      unsaved.hidden=!changed;
    }
    async function decide(action){
      const applying=action==='APPROVE';
      if(applying&&(!evaluation||changed))return;
      const question=applying?
        (evaluation.regressed?msg("teamImprovements.some-cases-regressed"):'')+
        msg("teamImprovements.add-a-new-version-of-value1-for-value2", {value1:draft.ref, value2:item.name}):
        msg("teamImprovements.dismiss-this-proposal-the-skill-stays-unchanged-unsaved");
      if(!await window.aiwConfirm(question,{target:item.name}))return;
      const closed=await request(path(item)+'/decision',{expectedRevision:item.revision,digest,action,note:note.value});
      render(closed);checked=0;
      if(count!==null){count=Math.max(0,count-1);labels();}
    }
    if(draft){
      const section=raw('div',null,'review-trial'),heading=actions();
      heading.append(raw('strong',draft.ref+' · '+msg("teamImprovements.base-v")+draft.baseVersion));
      if(editable&&skills.length){
        if(skills.length>1){
          const choice=raw('select');
          for(const ref of skills)choice.add(new Option(ref,ref));
          choice.value=draft.ref;
          choice.onchange=()=>perform(async()=>{
            const ref=choice.value;choice.value=draft.ref;
            if(await discard())await show(item,ref);
          });
          heading.append(field(msg("teamImprovements.shared-skill"),choice));
        }
        if(digest)heading.append(button(msg("teamImprovements.start-from-current-version"),async()=>{if(await discard())await show(item,skills.includes(draft.ref)?draft.ref:skills[0]);}));
      }
      const diff=raw('pre',null,'team-skill-diff');
      const updateDiff=content=>{
        const lines=skillDiff(draft.original,content).split('\n').filter(line=>/^[+-] /.test(line));
        diff.textContent=lines.join('\n')||msg("teamImprovements.no-difference-yet-edit-the-candidate");
      };
      updateDiff(draft.candidate);
      section.append(heading,raw('strong',msg("teamImprovements.changed-lines")),diff,
        details(msg("teamImprovements.full-baseline"),raw('pre',draft.original)));
      if(editable&&notice!=='CHANGED'){
        editor=raw('textarea');editor.defaultValue=draft.candidate;editor.rows=10;editor.spellcheck=false;
        editor.oninput=()=>{updateDiff(editor.value);edits();};
        const expand=details(msg("teamImprovements.edit-full-candidate"),field(msg("teamImprovements.candidate-skill-up-to-200-lines-and-16"),editor));
        section.append(expand,help(msg("teamImprovements.saving-stores-both-versions-and-case-excerpts-locally")));
        saveActions.append(save,unsaved);section.append(saveActions);
      }else section.append(details(msg("teamImprovements.full-candidate"),raw('pre',draft.candidate)));
      area.append(section,raw('h3',msg("teamImprovements.fixed-cases-and-human-verdicts")));
      if(evaluation)scores(evaluation,draft.samples.length);
      area.append(help(msg("teamImprovements.this-checks-the-manager-s-judgment-on-saved")));
      if(new Set(draft.samples.map(s=>s.source.expected)).size===1)
        area.append(raw('p',msg("teamImprovements.only-one-human-verdict-is-represented-the-opposite"),'patrol-warning'));
      draft.samples.forEach((sample,i)=>area.append(sampleRow(sample,i,evaluation)));
      if(editable&&digest&&!evaluation&&!notice){
        area.append(help(msg("teamImprovements.two-model-requests-may-incur-charges-each-sends")),compare);
      }
    }
    if(editable){
      note=raw('textarea');note.maxLength=1000;note.rows=2;note.oninput=edits;
      const buttons=actions();
      buttons.append(approve,button(msg("teamImprovements.dismiss-proposal"),()=>decide('DISMISS')));
      decision.append(field(msg("teamImprovements.decision-note-optional"),note),buttons);area.append(decision);edits();
    }else if(result.decidedBy){
      decision.append(raw('strong',[state(item),result.appliedVersion!=null?'v'+result.appliedVersion:'',result.decidedBy,
        new Date(item.updatedMs).toLocaleString(window.aiwI18n?.locale || 'en')].filter(Boolean).join(' · ')),raw('p',result.decisionNote));
      if(result.appliedVersion!=null&&!item.archived)decision.append(button(msg("teamImprovements.view-baseline-and-restore-options"),async()=>{
        await showHistory(item,draft);desktop().close(panel);
      }));
      area.append(decision);
    }
  }
  box.hidden=false;labels();
  window.addEventListener('aiw:i18n-ready',labels,{once:true});
  window.addEventListener('aiw:locale-changed',labels);
  return {refresh,get open(){return desktop()?.has(panel)===true;}};
};
