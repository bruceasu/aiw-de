(() => {
  'use strict';
  const host=document.querySelector('[data-team-members]');if(!host)return;
  const $=s=>host.querySelector(s),form=$('[data-team-form]'),factory=host.dataset.teamMode==='factory';
  const root='/api/r1/team-members',csrf=document.querySelector('meta[name="csrf-token"]').content;
  const skillHistories=new Map();
  const openSkillPanels=new Set();
  const words={
    'Role draft. Save to create a new member.':['岗位草稿，保存后才会创建新员工。'],
    'This version is no longer accepted.':['这个交付版本已不再处于验收通过状态。'],
    'The draft changed. Open the latest draft.':['工作方法已更新，请重新打开最新草稿。'],
    'Open an active business record first.':['请先打开跟进中的业务事项。'],
    'Team members':['团队成员'],'Create in Agent factory':['到 Agent 工厂创建'],'Create member':['创建成员'],'Create team member':['创建团队成员'],'Refresh members':['刷新成员'],
    'Team member':['员工'],'Status':['状态'],'Skills':['技能'],'Active work':['当前任务'],'Search members':['搜索员工'],
    'No matching members':['没有匹配的员工'],'Close details':['关闭详情'],
    'A team member is a stable specialist identity with responsibilities and Skills. A Worker is the running process that performs a task; creating a member does not start a process or grant tools.':['团队成员是长期保留的专业角色身份，包含职责和 Skills。Worker 是实际执行任务的运行进程；创建成员不会启动进程，也不会授予工具权限。'],
    'Optional model preferences':['可选的模型偏好'],
    'Platform Skills (up to 8)':['平台 Skills（最多 8 项）'],
    'Default acceptance criteria':['默认验收标准'],
    'Required execution capabilities':['所需执行能力'],
    'Preferred runtime profile':['首选运行配置'],
    'Leave defaults blank to inherit the task or Worker settings. Defaults guide model choice; they are not a cost limit.':['默认值留空时继承任务或 Worker 的设置。默认值用于选择模型，并不是费用上限。'],
    'Allowed profiles limit which registered models this member can use when switching. They are not a token or spending budget.':['允许的模型方案限制成员切换时可用的已登记模型；它不是 Token 或费用预算。'],
    'Open team':['查看团队'],
    'Skill versions':['Skill 版本'],'View versions':['查看版本'],'Version':['版本'],'Reason':['修改理由'],'Source task':['来源任务'],'Source Plan':['来源 Plan'],'Current version':['当前版本'],'Restore this version':['恢复此版本'],'Skill restored as a new version':['已恢复为新的 Skill 版本'],'Built-in baseline':['内置初始版本'],'Select a Skill version':['选择 Skill 版本'],'No Skills configured':['没有配置 Skill'],
    'Member identities survive process restarts. Processes are shared; member settings do not grant tools or permissions.':['成员身份在进程重启后仍保留。执行进程可共享；成员设定不增加工具或权限。'],
    'Member work currently uses the read-only text runtime. Skills do not enable file edits.':['当前成员工作仅支持只读文本执行；选择 Skills 不会启用文件修改。'],
    'Member list':['成员列表'],'Current members':['当前成员'],'Dissolved members (read-only)':['已解散成员（只读）'],
    'Member name':['成员名称'],'Responsibilities and strengths':['职责与专长'],'Built-in Skills (up to 8)':['内置 Skills（最多 8 项）'],
    'Human-maintained experience':['人工维护的经验'],'Save member':['保存成员'],'Cancel edit':['取消编辑'],
    'Notes are unverified context sent with assigned work. Do not enter passwords or API keys. Changes affect future assignments; frozen assignments stay unchanged.':['经验未经自动核实，会随成员任务发送给模型。请勿填写密码或 API Key。修改影响之后的分配；已冻结的成员设定保持不变。'],
    'Up to 100 members and 200 linked records are shown. Export includes settings, attached references and confirmed experience; external knowledge services and model credentials are excluded.':['最多显示 100 个成员及 200 条关联记录。导出包含设定、显式参考资料和确认经验，不含外部知识库或模型凭据。'],
    'ACTIVE':['可接单'],'DRAINING':['已停止接单'],'ARCHIVED':['已解散（只读）'],
    'Edit':['修改设定与经验'],'Export profile and notes':['导出资料与经验'],'Stop accepting work':['停止接单'],'Resume accepting work':['恢复接单'],'Dissolve member':['解散成员'],
    'Current work continues; unclaimed work waits until this member resumes.':['当前工作继续；尚未领取的工作等待该成员恢复接单。'],
    'Dissolve this member? Finish or stop assigned workflows first. Profile and history stay read-only; shared processes and knowledge are retained.':['解散该成员？须先完成或停止关联流程。成员资料和历史将保留为只读，不终止共享进程、不删除共享知识。'],
    'Open execution':['查看执行'],'No assigned work in this snapshot':['当前快照没有关联工作'],'No members in this list':['此列表暂无成员'],
    'Execution history (latest 100)':['执行历史（最近 100 条）'],'No execution history':['暂无关联的执行历史'],'Current work shown':['当前快照中已显示的工作'],
    'RUNNING':['执行中'],'PAUSED':['后续步骤已暂停'],'WAITING_USER':['待你回答'],'STOPPING':['等待停止确认'],'STOPPED':['已停止'],'COMPLETED':['已完成'],'FAILED':['需要处理'],
    'READY':['待领取'],'BLOCKED':['已阻塞'],'WAITING_MEMBER':['等待匹配员工'],'WAITING_INPUT':['等待补充信息'],'CANCELLED':['已取消'],
    'Member saved':['成员已保存'],'Saving member…':['正在保存成员…'],'Member saved. Refresh the list to display it.':['成员已保存。请刷新列表查看。'],'State updated':['成员状态已更新'],'Connection issue; process state is unconfirmed':['连接异常；进程状态尚未确认'],
    'Could not load members':['无法读取成员，请检查登录与连接'],
    'Request outcome is unknown. Refresh to check the original member before retrying.':['请求结果尚未确认。请先刷新核对原成员，再决定是否重试。'],
    'Discard unsaved edits?':['放弃未保存的修改？'],'Select up to eight registered platform Skills':['请选择最多 8 项已注册的平台 Skills'],
    'Member changed; refresh before applying this action':['成员已变化，请刷新后操作'],
    'Member changed or is archived; refresh before saving':['成员已变化或已解散，请刷新后保存'],
    'Skill is not configured for this member':['此 Skill 未配置给该成员'],'Skill changed; refresh before restoring':['Skill 已变化，请刷新后再恢复'],'Skill version not found':['找不到此 Skill 版本'],'Skill restore request required':['缺少 Skill 恢复参数'],
    'Finish or stop assigned workflows before dissolving this member':['请先完成或停止该成员关联的流程，再解散'],
    'Archived members are read-only':['已解散成员只能查看或导出'],
    'Member already exists; refresh before changing it':['成员已存在，请刷新核对后再修改'],
    'Member not found':['成员不存在或不属于当前账号'],
    'Member text is empty or too long':['成员名称或职责为空，或资料超过长度限制'],
    'Operator login required':['请使用具有操作权限的账号登录'],
    'At most 100 current members per account':['每个账号最多保留 100 个未解散成员'],
    'Ready':['等待领取'],'Running':['执行中'],'Waiting':['待处理'],'Linked workflow':['关联流程'],
    'Default model (blank inherits)':['默认模型（留空继承）'],
    'Default effort (explicit override)':['默认强度（手动覆盖）'],
    'API default':['API 默认值'],
    'default':['默认','Default'],'none':['关闭推理','None'],'minimal':['极低','Minimal'],'low':['低','Low'],'medium':['中','Medium'],
    'high':['高','High'],'xhigh':['很高','Very high'],'max':['最高','Maximum'],
    'Invalid member model name':['成员模型名称格式无效'],
    'Invalid member effort':['成员推理强度无效'],
    'Invalid member runtime profile.':['员工运行配置标识无效。'],
    'Select an enabled member runtime profile.':['请选择已启用的员工运行配置。'],
    'Select up to eight distinct execution capability labels.':['最多填写 8 个不同的执行能力标签。'],
    'Select up to eight enabled platform Skills':['请选择最多 8 项已启用的平台 Skills'],
    'Choose one version of each platform Skill':['每项平台 Skill 只能选择一个版本'],
    'Stored member Skill revision is corrupted':['员工 Skill 版本记录已损坏'],
    'Invalid Skill version':['Skill 版本无效'],
    'Member profile is too large':['员工资料超过大小限制'],
    'Reference files must contain valid UTF-8 text.':['参考文件必须是有效的 UTF-8 文本。'],
    'Unavailable profile; explicitly reselect':['方案已失效，请明确重新选择'],
    'Registered profiles changed; explicitly reselect before saving':['已注册方案已变化，请明确重新选择后再保存'],
    'Select up to eight text sources totaling 512 KiB':['任务与成员资料合计最多 8 项、512 KiB'],
    'Select up to eight model profiles, six sources and eight experiences':['最多选择 8 个模型方案、6 份资料和 8 条经验'],
    'Member references must be knowledge, not executable Skills':['成员参考资料不能注册为可执行 Skills'],
    'Inherit task or Worker default':['继承任务或 Worker 默认值'],
    'Allowed registered model profiles (optional)':['允许的已注册模型方案（可选）'],
    'Defaults do not change accounts or tools. Explicit task preferences take priority within approved limits. Model switching requires a selected allowed range.':['默认值不改变账户或工具权限；任务明确指定的值在许可范围内优先。切换模型必须有明确的允许范围。'],
    'Reference text (up to 6 UTF-8 files)':['参考资料（最多 6 个 UTF-8 文本）'],
    'Saving explicitly makes these references available to this member\'s future work. They grant no tools or file permissions. Task and member references share the 8-source, 512-KiB limit.':['保存后，这些资料将供分配给此成员的后续工作按需读取，不授予工具或文件权限。任务与成员资料合计最多 8 项、512 KiB。'],
    'Quote an assigned execution':['引用参与过的执行'],
    'Quote result as an experience draft':['引用结果，作为经验草稿'],
    'Quoted results are drafts. Correct them and save to confirm adoption; deleting here affects future assignments only. Past execution records remain unchanged.':['引用结果只是草稿，请纠正后保存，明确采用为经验。这里的修改或删除只影响后续分配，不改历史执行。'],
    'Remove reference':['移除参考资料'],'Remove experience':['移除这条经验'],
    'Review and correct this experience':['核对并纠正经验'],
    'Select an assigned execution':['请选择参与过的执行'],
    'Source result shortened; review before saving':['来源结果已截短，请核对后保存'],
    'Review the quoted result before saving':['请核对引用结果，再保存为经验'],
    'Select up to six UTF-8 reference files, each at most 128 KiB':['最多选择 6 个 UTF-8 文本，每个不超过 128 KiB'],
    'Select up to eight experiences':['最多保存 8 条有来源的经验'],
    'Select only approved workflow model profiles':['只能选择已获准的工作流模型方案'],
    'Member defaults must match an approved workflow model profile':['默认值必须符合允许的工作流模型方案'],
    'Select an execution assigned to this member':['请选择此成员实际参与过的执行'],
    'This member has no recorded result in that execution yet':['这次执行中尚无此成员的结果记录'],
    'Review outcomes':['员工复盘'],'Show attempts':['筛选执行记录'],'All attempts':['全部记录'],'Not yet rated':['待复核'],
    'Disagreements':['判断不一致'],'Reviewed':['已复核'],'Execution failures':['执行失败'],'Reviewed failures':['已复核的执行失败'],
    'Agreement':['判断一致'],'False pass':['误放行'],'False repair':['误判返工'],'Close':['关闭'],
    'Only human-rated reports are compared. Failed attempts are counted separately.':['只比较人工复核过的正式结论。执行失败单独统计。'],
    'Try a required check on past reports':['用历史案例试算必做检查'],
    'Compare up to 30 recent ratings. Without a passing receipt, a reported pass would need repair. No commands run and no policies change.':['取最近复核的最多 30 份正式报告试算。员工判通过但没有合格回执时，模拟改为需返工。不会执行命令或修改规则。'],
    'Command ID':['检查命令 ID'],'Compare results':['试算影响'],'Before':['原始判断'],'After':['加上检查后'],
    'No human-rated reports yet':['尚无已复核的正式报告'],'No matching attempts':['没有符合条件的执行记录'],
    'Missing receipts for reported passes':['报通过但没有回执的记录数'],
    'Missing evidence does not prove a failed check. Compare similar tasks only.':['缺少回执不能证明检查失败。请只对同类任务解读试算结果。'],
    'Would catch a false pass':['可拦下误放行'],'Would reject a correct pass':['会拦下正确放行'],
    'Check failed':['检查未通过'],'Check needs rerun':['检查需要重跑'],'Check not run':['未运行检查'],'Not recorded':['无回执'],
    'Previous page':['上一页'],'Next page':['下一页'],'Attempt':['执行尝试'],'Profile revision':['成员版本'],
    'Reported verdict':['员工结论'],'Human verdict':['人工判断'],'Pass':['通过'],'Needs repair':['需返工'],
    'Select a verdict':['选择人工判断'],'No formal report':['没有正式报告'],'Reason and acceptance criterion':['判断依据与验收标准'],
    'Lesson for similar tasks (optional)':['给同类任务的经验（选填）'],'Save review':['保存复盘'],
    'Rate the result against the original task. Open the report verdict when ready.':['先对照原任务独立判断，再展开查看员工结论。'],
    'This attempt failed to run. Record the cause without rating the work.':['本次执行失败。只记录故障原因，不判定工作质量。'],
    'A false pass excludes this task from future automatic lesson recall. Existing assignments and Skill versions stay unchanged.':['误放行的任务将不再自动提供团队经验。已派发的任务和现有 Skill 版本保持不变。'],
    'Review saved. Lessons are adopted separately.':['复盘已保存。需要采用经验时，请另行确认。'],
    'Review history (latest 20)':['复盘历史（最近 20 版）'],'Use lesson in member draft':['将经验带到成员草稿'],
    'Review the lesson and save the member to use it on future assignments.':['请核对经验，保存成员后才会用于以后的任务。'],
    'This lesson is already in the member profile':['这版经验已在成员资料中'],
    'Reviewed lesson':['复盘经验'],'Discard unsaved review edits?':['放弃尚未保存的复盘修改？'],
    'Skill updated by this task':['此任务已更新 Skill'],'Inspect Skill change':['查看 Skill 改动'],
    'IDs and versions':['编号与版本'],'Instruction revision':['指令版本'],'Model profile version':['模型配置版本'],
    'Result revision':['成果版本'],'Workflow ID':['工作流 ID'],'Task ID':['任务 ID'],'Attempt ID':['执行尝试 ID'],
    'Review saved. Reopen to refresh the counts.':['复盘已保存。请重新打开页面刷新统计。'],
    'Replace the previously adopted revision of this lesson in the draft?':['用本版经验替换成员草稿里已采用的旧版本？'],
    'The reviewed lesson changed. Reload the review.':['来源经验已变化，请重新打开复盘。'],
    'Review changed. Reload before deciding.':['复盘已更新，请重新打开后再判断。'],
    'Compare latest review with this draft':['保留草稿并对比最新复盘'],
    'Latest saved review. Check it against your draft below before saving again.':['这是已保存的最新复盘。请与下方保留的草稿对比，再决定是否保存。'],
    'Attempt evidence changed. Reload the review.':['执行证据已变化，请重新打开复盘。'],
    'Use one lesson per attempt':['每次执行只能采用一条复盘经验'],
    'Check the review reason and lesson length':['请填写复盘依据并核对经验长度'],
    'Enter a command ID':['请输入有效的检查命令 ID'],'Choose a verdict for this type of attempt':['请选择与记录类型相符的判断'],
  };
  const t=x=>words[x]?.[window.aiwI18n?.locale==='zh'?0:1]||window.aiwI18n?.t(x)||x;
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
        const link=node('a',t(state)+' · '+item.title);link.href=item.goal_id?'/ui/goals?goal='+encodeURIComponent(item.goal_id):'/ui/workflows?execution='+encodeURIComponent(item.run_id);link.dataset.i18nSkip='';card.append(link);if(item.run_id)seen.add(item.run_id);
        if(item.last_heartbeat_at_epoch_ms&&data.observedAt-item.last_heartbeat_at_epoch_ms>90000)card.append(node('p',t('Connection issue; process state is unconfirmed'),'help'));
      }
      for(const run of runs.filter(r=>!seen.has(r.run_id)).slice(0,3)){const link=node('a',t('Linked workflow')+' · '+run.run_id);link.href='/ui/workflows?execution='+encodeURIComponent(run.run_id);card.append(link);}
      if(work.length>3)card.append(node('p',t('Current work shown')+': 3 / '+work.length,'help'));
      const actions=node('div',null,'workers-heading');
      actions.append(button('Review outcomes',()=>openReviews(member)));
      if(member.state!=='ARCHIVED'){
        actions.append(button('Edit',()=>edit(member.id)),button(member.state==='ACTIVE'?'Stop accepting work':'Resume accepting work',()=>change(member,member.state==='ACTIVE'?'stop':'resume')),
          button('Dissolve member',()=>change(member,'archive')));
      }
      actions.append(button('Execution history (latest 100)',async()=>{histories.set(member.id,{rows:await request('/'+encodeURIComponent(member.id)+'/history'),open:true});render();}),button('Export profile and notes',()=>exportMember(member.id)),button('Close details',()=>{window.aiwDesktopWindow?.close(detail);detailId=null;render();$('[data-team-search]').focus();}));card.append(actions);
      if(histories.has(member.id)){const history=histories.get(member.id),details=node('details');details.open=history.open;details.ontoggle=()=>history.open=details.open;details.append(node('summary',t('Execution history (latest 100)')));for(const run of history.rows){const link=raw('a',t(run.state)+' · '+(run.title||run.id));link.href='/ui/workflows?execution='+encodeURIComponent(run.id);details.append(link,node('br'));}if(!history.rows.length)details.append(node('p',t('No execution history'),'help'));card.append(details);}detail.append(card);
    }
    controls();
  }
  $('[data-team-search]').oninput=render;
  let reviewing=null;
  const reviewPath=()=>'/'+encodeURIComponent(reviewing.member.id)+'/reviews';
  const reviewDate=ms=>new Date(ms).toLocaleString();
  const verdictLabel=value=>value==='PASS'?'Pass':value==='REPAIR_REQUIRED'?'Needs repair':'Execution failures';
  function reviewLabel(item){
    const {evidence,review}=item;
    if(!review)return 'Not yet rated';
    if(evidence.reported==='FAILED')return 'Reviewed failures';
    if(evidence.reported===review.humanVerdict)return 'Agreement';
    return evidence.reported==='PASS'?'False pass':'False repair';
  }
  function reviewLink(runId,label){
    const link=raw('a',label);
    link.href='/ui/workflows?execution='+encodeURIComponent(runId);
    link.target='_blank';link.rel='noopener';
    return link;
  }
  function discardReview(){
    return !reviewing?.dirty||window.confirm(t('Discard unsaved review edits?'));
  }
  $('[data-review-close]').onclick=()=>{if(!busy&&discardReview())reviewDialog.close();};
  reviewDialog.oncancel=event=>{if(busy||!discardReview())event.preventDefault();};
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
    if(!discardReview()){event.target.value=reviewing.filter;return;}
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
      const row=button('',()=>{
        if(!discardReview())return;
        showCase(item);
        if(matchMedia('(max-width:720px)').matches)$('[data-review-case]').scrollIntoView({block:'start'});
      });
      row.dataset.attempt=e.attemptId;
      const preview=e.failureCode||e.failureCategory||e.summary||'';
      row.append(raw('span',e.node+' · #'+e.attemptNo+' · '+t(reviewLabel(item))),
        raw('span',preview.slice(0,100),'review-preview'),raw('small',reviewDate(e.finishedMs)));
      list.append(row);
    }
    if(!result.cases.length)list.append(node('p',t('No matching attempts'),'help'));
    if(page>0)navigation.append(button('Previous page',()=>discardReview()&&loadReviews(filter,page-1)));
    if(result.more)navigation.append(button('Next page',()=>discardReview()&&loadReviews(filter,page+1)));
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
    heading.append(raw('h3',e.node+' · '+t('Attempt')+' #'+e.attemptNo),reviewLink(e.runId,t('Open execution')+' ↗'));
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
        if(!discardReview())return;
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
    if(!failed)editor.append(node('p',t('A false pass excludes this task from future automatic lesson recall. Existing assignments and Skill versions stay unchanged.'),'help'));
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
    if(!discardReview()||editing&&!window.confirm(t('Discard unsaved edits?')))return;
    const profile=await request('/'+encodeURIComponent(reviewing.member.id));
    const {evidence,review}=item,entries=profile.settings.experience;
    const index=entries.findIndex(x=>x.review?.attemptId===evidence.attemptId);
    if(index<0&&entries.length>=8)throw new Error('Select up to eight experiences');
    if(index>=0&&entries[index].review.revision===review.revision)throw new Error('This lesson is already in the member profile');
    if(index>=0&&!window.confirm(t('Replace the previously adopted revision of this lesson in the draft?')))return;
    entries[index<0?entries.length:index]={sourceRun:evidence.runId,text:review.lesson,review:{attemptId:evidence.attemptId,revision:review.revision}};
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
    if(selected?.sourceRunId){const link=raw('a',t('Source Plan')+': '+selected.sourceRunId);link.href='/ui/workflows?execution='+encodeURIComponent(selected.sourceRunId);link.target='_blank';link.rel='noopener';details.append(link);}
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
    if(editing&&!window.confirm(t('Discard unsaved edits?')))return;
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
      row.append(reviewLink(item.sourceRun,item.sourceRun));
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
    if(action==='archive'&&!window.confirm(t('Dissolve this member? Finish or stop assigned workflows first. Profile and history stay read-only; shared processes and knowledge are retained.')))return;
    if(action==='stop'&&!window.confirm(t('Current work continues; unclaimed work waits until this member resumes.')))return;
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
    if(editing&&!window.confirm(t('Discard unsaved edits?')))return;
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
  translate();act(async()=>{
    await load();
    const route=new URLSearchParams(location.search);
    if(factory&&route.has('methodGoal')&&route.has('methodEntry')){
      const path='/'+encodeURIComponent(route.get('methodGoal'))+'/business/methods/'+encodeURIComponent(route.get('methodEntry'));
      const {role}=await request(path,undefined,20000,'/api/r1/goals');
      newMember(role);status('Role draft. Save to create a new member.');
    }else if(factory&&route.has('trialGoal')&&route.has('trialEntry')){
      const path='/'+encodeURIComponent(route.get('trialGoal'))+'/business/trials/'+encodeURIComponent(route.get('trialEntry'))+'/role';
      const {role}=await request(path,undefined,20000,'/api/r1/goals');
      newMember(role);status('Role draft. Save to create a new member.');
    }
  });
  const timer=setInterval(()=>{if(!document.hidden&&!editing&&!reviewDialog.open&&!patrol?.open&&!busy&&!loading)act(load);},8000);window.addEventListener('pagehide',()=>clearInterval(timer));
})();
