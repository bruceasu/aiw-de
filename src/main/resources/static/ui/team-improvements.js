/* Owner-scoped manager proposals. Only the explicit comparison button can contact a model. */
'use strict';
window.aiwTeamImprovements=({host,raw,t,request,skillDiff,reviewLink,showHistory})=>{
  const box=host.querySelector('[data-team-patrol]'),$=s=>box.querySelector(s);
  const open=$('[data-patrol-open]'),close=$('[data-patrol-close]'),dialog=$('[data-improvements]');
  const area=$('[data-patrol-body]'),status=$('[data-patrol-status]'),base='/improvements';
  const zh=()=>window.aiwI18n?.locale==='zh',say=(cn,en)=>zh()?cn:en;
  const help=message=>raw('p',message,'help'),actions=()=>raw('div',null,'record-actions');
  const state=item=>item.archived?say('员工已解散','Member archived'):({
    OPEN:say('待查看','Open'),DRAFT:say('已存草稿','Draft'),EVALUATING:say('比较中','Comparing'),
    EVALUATED:say('已比较','Compared'),FAILED:say('比较未完成','Comparison failed'),
    APPROVED:say('已采用','Approved'),DISMISSED:say('已关闭','Dismissed'),STALE:say('依据已变化','Outdated')
  }[item.state]||item.state);
  const kind=problem=>problem.kind==='FALSE_PASS'?t('False pass'):problem.kind==='FALSE_REPAIR'?t('False repair'):
    t('Execution failures')+' · '+problem.code;
  const countText=n=>say(n+' 项待处理',n+' pending');
  const issueText=item=>[kind(item.issue.problem),item.issue.problem.node,
    say(item.issue.sources.length+' 个独立任务',item.issue.sources.length+' distinct tasks')].join(' · ');
  const path=item=>base+'/'+encodeURIComponent(item.id);
  let count=null,checked=0,page=0,busy=false,dirty=false,comparing=false,view=0;
  function labels(){
    $('#improvement-title').textContent=$('[data-patrol-label]').textContent=say('经理巡察','Manager review');
    open.textContent=say('查看建议与历史','Proposals and history');
    close.textContent=t('Close');
    $('[data-patrol-count]').textContent=count===null?say('检查重复问题','Check for recurring problems'):countText(count);
    open.classList.toggle('primary',count>0);
    open.classList.toggle('ghost',!count);
  }
  function update(data){
    count=data.pending;checked=Date.now();labels();
  }
  async function refresh(){
    if(dialog.open||Date.now()-checked<60000)return;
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
    finally{if(id===view){busy=false;area.disabled=false;comparing=false;close.textContent=t('Close');}}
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
  function discard(){return !dirty||window.confirm(say('放弃未保存的修改？','Discard unsaved changes?'));}
  function finish(){
    if((busy&&!comparing)||!discard())return;
    view++;dialog.close();area.replaceChildren();dirty=false;busy=false;area.disabled=false;comparing=false;
    checked=0;refresh();
  }
  close.onclick=finish;
  dialog.oncancel=event=>{event.preventDefault();finish();};
  open.onclick=()=>{
    if(dialog.open)return;
    view++;labels();dialog.showModal();perform(()=>list(0));
  };
  async function list(index){
    if(!discard())return;
    const result=await request(base+'?page='+index);
    page=index;dirty=false;update(result);area.replaceChildren();
    const head=actions();
    head.append(raw('strong',countText(count)),button(say('立即巡察','Scan now'),async()=>{
      const result=await request(base+'/scan',{});
      await list(0);
      message(say('巡察完成，新增 '+result.created+' 项建议。','Scan complete. New proposals: '+result.created+'.'));
    },true),button(say('刷新','Refresh'),()=>list(page)));
    area.append(head,help(say('经理定期检查本地记录。同一员工在相同工作步骤的两个独立任务中遇到同类问题才会提示。巡察不会调用模型。',
      'The manager checks local records for recurring problems on two distinct tasks at the same step for one employee. Scanning does not call a model.')));
    const rows=raw('div',null,'patrol-list');
    for(const item of result.items){
      const row=button('',()=>show(item));
      row.append(raw('strong',item.name),raw('span',issueText(item)),raw('small',new Date(item.updatedMs).toLocaleString()),
        raw('span',state(item),'pill neutral'));
      rows.append(row);
    }
    if(!result.items.length)rows.append(help(say('尚未发现重复问题。可以先在员工复盘中核对已完成的报告。','No recurring issue found. Review completed reports in the member profile.')));
    const nav=actions();
    if(page)nav.append(button(t('Previous page'),()=>list(page-1)));
    if(result.more)nav.append(button(t('Next page'),()=>list(page+1)));
    area.append(rows,nav);dialog.scrollTop=0;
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
    header.append(raw('strong','#'+(index+1)+' · '+(sample.trigger?say('问题案例','Reported issue'):say('对照案例','Control'))),
      raw('span',t('Human verdict')+' · '+verdict(source.expected)));
    if(evaluation){
      const a=evaluation.ratings.baseline[index],b=evaluation.ratings.proposed[index];
      const wrong=b.verdict!==source.expected;
      header.append(raw('span',verdict(a.verdict)+' → '+verdict(b.verdict)),
        raw('strong',a.verdict===b.verdict?(wrong?say('仍有误','Still wrong'):say('保持一致','Still correct')):
          (wrong?say('退步','Regressed'):say('改善','Improved')),wrong?'patrol-warning':''));
      body.append(raw('strong',say('原版依据','Baseline reason')),raw('p',a.reason),
        raw('strong',say('候选版依据','Candidate reason')),raw('p',b.reason));
    }
    body.append(reviewLink(source.runId,t('Open execution')+' ↗'),
      help([t('Attempt ID')+' '+source.attemptId,say('复盘版本 ','Review revision ')+source.reviewRevision,
        say('当时使用的 Skill v','Skill used v')+sample.usedVersion].join(' · ')));
    if(sample.shortened)body.append(help(say('内容已截短，模型只会看到下方节选。','The model sees only the excerpts below.')));
    body.append(raw('strong',say('任务要求','Requirements')),raw('pre',sample.requirements||'—'),
      raw('strong',say('员工报告','Employee report')),raw('pre',sample.report));
    row.append(header,body);return row;
  }
  function scores(result,total){
    const stats=raw('div',null,'review-counts patrol-stats');
    for(const [label,value,warning] of [
      [say('原版与人一致','Baseline matches'),result.baseline.agreements+' / '+total],
      [say('候选版与人一致','Candidate matches'),result.proposed.agreements+' / '+total],
      [say('改善','Improved'),result.improved],[say('退步','Regressed'),result.regressed,result.regressed>0]]){
      const cell=raw('div',label,warning?'review-error':'');cell.append(raw('strong',value));stats.append(cell);
    }
    const {ratings,baseline:a,proposed:b}=result;
    area.append(stats,help([t('False pass')+' '+a.falsePasses+' → '+b.falsePasses,
      t('False repair')+' '+a.falseRepairs+' → '+b.falseRepairs,ratings.profileId+' v'+ratings.profileVersion,ratings.model].join(' · ')));
    if(result.regressed||!result.improved)area.append(raw('p',result.regressed?
      say('候选版在部分案例上退步。请先核对，再决定是否采用。','Some cases regressed. Review those cases before deciding.'):
      say('这些案例没有显示改善。','These cases show no improvement.'),'patrol-warning'));
  }
  function render(result){
    const {item,draft,skills,evaluation,digest,notice}=result;
    const editable=!item.archived&&['OPEN','DRAFT','FAILED','EVALUATED'].includes(item.state);
    dirty=false;area.replaceChildren();message('');dialog.scrollTop=0;
    const nav=actions();
    nav.append(button(say('返回清单','Back to list'),()=>list(page)),
      button(say('刷新','Refresh'),()=>discard()&&show(item)),raw('span',state(item),'pill neutral'));
    area.append(nav,raw('h3',item.name+' · '+issueText(item)));
    if(item.state==='EVALUATING')area.append(help(say('比较仍在进行，可稍后刷新。关闭窗口不会取消请求。','Comparison in progress. Refresh later. Closing this window does not cancel the request.')));
    if(item.state==='FAILED')area.append(help(say('没有完整结果。请检查后再决定是否重新调用模型，不会自动重试。','No complete result. Check before requesting another comparison. There is no automatic retry.')));
    if(notice==='CHANGED'||item.state==='STALE')area.append(raw('p',say('员工、技能或复盘依据有变化。请重新巡察或从当前版本重新起草。',
      'A member, Skill or review changed. Scan again or prepare a fresh draft.'),'patrol-warning'));
    if(notice==='INCOMPLETE')area.append(raw('p',say('缺少原始任务要求，无法进行比较。','Missing original requirements. Comparison unavailable.'),'patrol-warning'));
    if(!draft){
      area.append(help(item.issue.problem.kind==='EXECUTION_FAILURE'?
        say('这是执行故障。请打开原执行记录排查环境或服务。','This is an execution failure. Check the environment or service in the original runs.'):
        say('找不到所有来源任务共用且仍可编辑的员工 Skill。请先核对原记录。','No editable employee Skill is shared by all source tasks. Check the original runs.')),records(item));
    }
    let changed=false,note=null,editor=null;
    const saveActions=actions(),decision=raw('div',null,'patrol-decision');
    const save=button(say('保存草稿','Save draft'),async()=>{
      const saved=await request(path(item)+'/draft',{expectedRevision:item.revision,memberRevision:draft.memberRevision,
        ref:draft.ref,baseVersion:draft.baseVersion,baseDigest:draft.baseDigest,content:editor.value});
      render(saved);
      message(say('已保存到本地。请核对案例和两个版本后再比较。','Saved locally. Check the cases and both versions before comparing.'));
    },true);
    const compare=button(say('请经理比较两个版本','Compare both versions'),async()=>{
      if(changed||!digest)return;
      if(!window.confirm(say('将分两次把原版和候选版 Skill、相同的任务要求与报告节选发送给已配置的经理模型，可能产生费用。确认发送？',
        'Send each Skill version with the same requirement and report excerpts to the configured manager model? Two requests may incur charges.')))return;
      const id=view;
      comparing=true;close.textContent=say('关闭并稍后查看','Close and check later');
      message(say('正在比较，请勿重复提交。关闭后可稍后查看结果。','Comparing. You can close and check later. Avoid resubmitting.'));
      try{
        const checked=await request(path(item)+'/evaluate',{expectedRevision:item.revision,digest,language:zh()?'zh':'en'},300000);
        if(id===view)render(checked);
      }catch(err){
        if(id===view){try{await show(item);}catch(_){/* Keep the saved draft visible. */}throw err;}
      }
    },true);
    const approve=button(say('批准并创建新版本','Approve new version'),()=>decide('APPROVE'),true);
    const unsaved=help(say('修改后需重新保存和比较。下方若有结果，属于上次保存的草稿。','Save and compare your edits again. Any ratings below belong to the last saved draft.'));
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
        (evaluation.regressed?say('有案例退步。','Some cases regressed. '):'')+
        say('为 '+item.name+' 新增 '+draft.ref+' 版本？只影响今后绑定此 Skill 的任务。',
          'Add a new version of '+draft.ref+' for '+item.name+'? Only future Skill bindings change.'):
        say('关闭这项建议？不会修改 Skill，未保存的修改将丢弃。','Dismiss this proposal? The Skill stays unchanged. Unsaved edits will be discarded.');
      if(!window.confirm(question))return;
      const closed=await request(path(item)+'/decision',{expectedRevision:item.revision,digest,action,note:note.value});
      render(closed);checked=0;
      if(count!==null){count=Math.max(0,count-1);labels();}
    }
    if(draft){
      const section=raw('div',null,'review-trial'),heading=actions();
      heading.append(raw('strong',draft.ref+' · '+say('基准 v','Base v')+draft.baseVersion));
      if(editable&&skills.length){
        if(skills.length>1){
          const choice=raw('select');
          for(const ref of skills)choice.add(new Option(ref,ref));
          choice.value=draft.ref;
          choice.onchange=()=>perform(async()=>{
            const ref=choice.value;choice.value=draft.ref;
            if(discard())await show(item,ref);
          });
          heading.append(field(say('共用 Skill','Shared Skill'),choice));
        }
        if(digest)heading.append(button(say('从当前版本重新起草','Start from current version'),()=>discard()&&show(item,skills.includes(draft.ref)?draft.ref:skills[0])));
      }
      const diff=raw('pre',null,'team-skill-diff');
      const updateDiff=content=>{
        const lines=skillDiff(draft.original,content).split('\n').filter(line=>/^[+-] /.test(line));
        diff.textContent=lines.join('\n')||say('暂无差异，请编辑候选版。','No difference yet. Edit the candidate.');
      };
      updateDiff(draft.candidate);
      section.append(heading,raw('strong',say('改动行','Changed lines')),diff,
        details(say('完整基准版','Full baseline'),raw('pre',draft.original)));
      if(editable&&notice!=='CHANGED'){
        editor=raw('textarea');editor.defaultValue=draft.candidate;editor.rows=10;editor.spellcheck=false;
        editor.oninput=()=>{updateDiff(editor.value);edits();};
        const expand=details(say('编辑完整候选版','Edit full candidate'),field(say('候选 Skill，最多 200 行及 16 KiB','Candidate Skill, up to 200 lines and 16 KiB'),editor));
        section.append(expand,help(say('保存会在本地保留两个版本和案例节选，不会修改员工当前的 Skill。','Saving stores both versions and case excerpts locally. The current Skill stays unchanged.')));
        saveActions.append(save,unsaved);section.append(saveActions);
      }else section.append(details(say('完整候选版','Full candidate'),raw('pre',draft.candidate)));
      area.append(section,raw('h3',say('固定案例与人工判断','Fixed cases and human verdicts')));
      if(evaluation)scores(evaluation,draft.samples.length);
      area.append(help(say('仅比较经理阅读历史报告时的判断。不会重跑任务，也不能证明新任务一定表现更好。展开案例查看原文节选。',
        'This checks the manager’s judgment on saved reports. Tasks are not rerun. Future performance is unknown. Expand a case to see the excerpts.')));
      if(new Set(draft.samples.map(s=>s.source.expected)).size===1)
        area.append(raw('p',say('目前只有一种人工结论，无法检验另一种误判风险。','Only one human verdict is represented. The opposite error cannot be measured.'),'patrol-warning'));
      draft.samples.forEach((sample,i)=>area.append(sampleRow(sample,i,evaluation)));
      if(editable&&digest&&!evaluation&&!notice){
        area.append(help(say('比较可能产生费用。经理模型分两次收到两个版本的 Skill 及相同的任务要求和报告节选，不附人工标签。请先检查内容是否适合发送。',
          'Two model requests may incur charges. Each sends one Skill version and the same requirement and report excerpts, without human labels. Check the material before sending.')),compare);
      }
    }
    if(editable){
      note=raw('textarea');note.maxLength=1000;note.rows=2;note.oninput=edits;
      const buttons=actions();
      buttons.append(approve,button(say('关闭建议','Dismiss proposal'),()=>decide('DISMISS')));
      decision.append(field(say('决定理由（选填）','Decision note (optional)'),note),buttons);area.append(decision);edits();
    }else if(result.decidedBy){
      decision.append(raw('strong',[state(item),result.appliedVersion!=null?'v'+result.appliedVersion:'',result.decidedBy,
        new Date(item.updatedMs).toLocaleString()].filter(Boolean).join(' · ')),raw('p',result.decisionNote));
      if(result.appliedVersion!=null&&!item.archived)decision.append(button(say('查看原版与恢复选项','View baseline and restore options'),async()=>{
        await showHistory(item,draft);dialog.close();
      }));
      area.append(decision);
    }
  }
  box.hidden=false;labels();
  window.addEventListener('aiw:i18n-ready',labels,{once:true});
  window.addEventListener('aiw:locale-changed',labels);
  return {refresh,get open(){return dialog.open;}};
};
