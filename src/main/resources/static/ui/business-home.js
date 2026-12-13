(() => {
  'use strict';
  const home=document.querySelector('[data-business-home]');
  if(!home)return;
  const body=home.querySelector('[data-home-body]'),stamp=home.querySelector('[data-home-stamp]');
  const status=home.querySelector('[data-home-status]'),refresh=home.querySelector('[data-home-refresh]');
  const manager=home.querySelector('[data-home-assignments]');
  const t=(cn,en)=>window.aiwI18n?.locale==='zh'?cn:en;
  const node=(tag,text,cls)=>{
    const el=document.createElement(tag);
    if(text!=null)el.textContent=text;
    if(cls)el.className=cls;
    return el;
  };
  const link=(label,url,cls)=>{
    const el=node('a',label,cls);el.href=url;return el;
  };
  const url=(row,tab='record')=>tab==='wish'?'/ui/goals?goal='+encodeURIComponent(row.item.goalId)
    :'/ui/goals#business/'+encodeURIComponent(row.item.goalId)+'/'+tab;
  let data=null,view='all',page=0,request=0,error='';

  function action(code) {
    const labels={
      WAITING_USER:['答复任务问题','Answer the task question','wish'],
      WAITING_MEMBER:['核对派工阻塞','Check what is blocking assignment','wish'],
      INTERRUPTED:['核对中断前的执行结果','Check the interrupted task before retrying','wish'],
      FAILED:['查看执行失败原因','Check the failed task','wish'],
      PAUSED:['核对暂停原因','Check why work paused','wish'],
      STOPPED:['核对已停止的任务','Check the stopped task','wish'],
      CHANGE:['核对约定变更','Review the proposed change','record'],
      CHECK_RESULT:['核对执行结果','Check the task result','delivery'],
      INTERNAL_REPAIR:['跟进内部退修','Follow up on internal revisions','delivery'],
      REVIEWED:['核对发送记录','Check the delivery record','delivery'],
      CLIENT_REPAIR:['处理客户退修','Review client revisions','delivery'],
      NEW_SCOPE:['判断新增需求范围','Decide on extra scope','support'],
      DISPUTED:['处理收款争议','Resolve a disputed receipt','receipts'],
      PENDING:['核对收款依据','Check receipt evidence','receipts'],
      EXCESS:['核对多收款项','Check excess payment','receipts'],
      RECHECK:['按新约定核对应收','Recheck the agreed amount','receipts']
    };
    const [cn,en,tab]=labels[code];
    return [t(cn,en),tab];
  }

  function due(days) {
    if(days<0)return t('逾期 '+(-days)+' 天',(-days)+'d overdue');
    if(days===0)return t('今天','Today');
    if(days===1)return t('明天','Tomorrow');
    return t(days+' 天后','In '+days+' days');
  }

  function suggestion(row) {
    const {deliveryDays,followDays,renewal,decisions,delivery,payment,openSupport,item}=row;
    const dates=[[deliveryDays,'delivery'],[followDays,'record'],[renewal?.days,'renewal']]
      .filter(([days])=>days!=null&&(view!=='soon'||days>0&&days<=7)).sort((a,b)=>a[0]-b[0]);
    const [days,tab]=dates[0]||[];
    if(item.deleted)return [t('愿望已删除，请核对保留的业务记录。','Wish deleted. Check the retained record.'),'record'];
    if(view==='decisions'||view==='all'&&decisions.length&&(days==null||days>0))return action(decisions[0]);
    if(tab==='renewal'&&(view==='aftercare'||days<=7))
      return [t('续单跟进','Renewal follow-up')+' · '+due(days),'delivery'];
    if(view!=='aftercare'&&days<=7){
      if(tab==='record')return [t('跟进','Follow up')+' · '+due(days)+' · '+item.followUp.nextStep,tab];
      const when=t('交付','Delivery')+' · '+due(days);
      if(decisions.length){
        const [step,target]=action(decisions[0]);
        if(target!=='support'&&target!=='receipts')return [when+' · '+step,target];
      }
      return [when+' · '+t('尚未登记发送，请核对进度。','No delivery recorded. Check progress.'),tab];
    }
    if(openSupport)return [t('跟进未关闭的售后事项','Follow up on open support requests'),'support'];
    if(delivery==='CLIENT_REPAIR')return action(delivery);
    if(delivery==='AWAITING_REPLY')return [t('核对客户是否已回复','Check for a client reply'),'delivery'];
    if(['DISPUTED','PENDING','EXCESS','RECHECK'].includes(payment))return action(payment);
    if(payment==='OUTSTANDING')return [t('查看待收款项','Review outstanding payments'),'receipts'];
    if(payment==='UNKNOWN')return [t('应收未登记，请核对约定。','Amount due unknown. Check the terms.'),'receipts'];
    if(days!=null)return [t('下次安排','Next date')+' · '+due(days),'record'];
    if(item.followUp.nextStep)return [item.followUp.nextStep,'record'];
    if(!item.confirmed)return [t('客户尚未确认，安排下一步。','Terms unconfirmed. Plan the next step.'),'record'];
    if(delivery==='ACCEPTED')return [t('已登记客户验收和收款，可核对是否暂停跟进。','Acceptance and payment recorded. Consider pausing follow-up.'),'record'];
    return [t('交期和下一步待安排。','Plan the delivery date and next step.'),'record'];
  }

  function digest(first) {
    const box=node('section',null,'home-digest'),copy=node('div');
    const line=node('div',null,'home-kicker');
    line.append(node('strong',t('秘书摘要','Secretary brief')),node('span',
      t(data.overdue+' 项逾期 · '+data.today+' 项今天到期',data.overdue+' overdue · '+data.today+' due today')));
    copy.append(line);box.append(copy);
    if(first){
      const [prompt,target]=suggestion(first);
      const heading=node('h3');
      heading.append(node('bdi',first.item.clientAlias),' · ',prompt);
      copy.append(heading);
      const scope=view==='all'&&!page?t('按业务登记和执行状态整理。','Based on business records and execution status.')
        :t('建议针对当前页首项。上方统计包括全部跟进中的业务。','Suggestion for the first item on this page. Totals include all active work.');
      copy.append(node('p',scope,'home-note'));
      const label={wish:t('查看任务','View task'),record:t('查看约定','View terms'),delivery:t('核对交付','Check delivery'),
        support:t('查看售后','View support'),receipts:t('核对收款','Check receipts')};
      box.append(link(label[target],url(first,target),'btn primary'));
    }else{
      copy.append(node('h3',data.total?t('这个分组暂无记录','No items in this view')
        :data.paused?t('目前只有已暂停的业务','All follow-ups are paused'):t('尚未记录业务事项','No client work recorded yet')));
      if(data.total)box.append(choice(t('查看全部','Show all'),'all',0));
      else if(data.paused)box.append(link(t('查看已暂停的 '+data.paused+' 项','View paused ('+data.paused+')'),'/ui/goals#business/paused','btn ghost'));
      else{
        copy.append(node('p',t('在许愿池打开一个愿望，记录客户代号、约定和下一步。','Open a wish and add a client alias, terms and the next step.'),'home-note'));
        box.append(link(t('打开许愿池','Open Wish Pool'),'/ui/goals','btn ghost'));
      }
    }
    return box;
  }

  function calendar(label,date,zone,days,href) {
    const block=link('',href,'home-date');
    const value=days==null?t('日期待定','Date open'):due(days);
    const title=node('strong',label+' · '+value);
    if(days!=null&&days<=0)title.className=days<0?'home-late':'home-today';
    block.append(title);
    if(date)block.append(node('span',date+' · '+zone,'home-note'));
    return block;
  }

  function work(row) {
    const {item,delivery,execution,payment,openSupport,decisions,deliveryDays,followDays,renewal}=row;
    const line=node('article',null,'home-row');
    const client=node('div'),plan=node('div'),dates=node('div'),ledger=node('div');
    const name=link(item.clientAlias,url(row),'home-client');
    const version=(item.confirmed?t('约定','Agreed'):t('草案','Draft'))+' v'+item.version;
    client.append(name,node('span',version,'home-version'));
    client.append(link(item.title,url(row,'wish'),'home-wish'));
    if(item.deleted)client.append(node('span',t('愿望已删除 · 只读','Deleted wish · read only'),'home-note'));
    if(item.confirmed&&item.pendingVersion!=null)
      client.append(node('span',t('变更待确认','Change pending')+' v'+item.pendingVersion,'home-note'));
    for(const code of decisions){
      const [prompt,target]=action(code);
      plan.append(link(prompt,url(row,target),'home-decision'));
    }
    const follow=item.followUp;
    if(follow.nextStep)plan.append(link(follow.nextStep,url(row),'home-step'));
    else if(!decisions.length)plan.append(link(t('下一步未安排','Next step not set'),url(row),'home-note'));
    if(follow.followDate)dates.append(calendar(t('跟进','Follow-up'),follow.followDate,follow.zone,followDays,url(row)));
    if(renewal)dates.append(calendar(t('续单','Renewal'),renewal.date,renewal.zone,renewal.days,url(row,'delivery')));
    if(!item.confirmed){
      dates.append(node('span',t('客户尚未确认','Client has not confirmed'),'home-note'));
      if(item.deliveryDate)dates.append(node('span',t('拟定','Proposed')+' · '+item.deliveryDate+' · '+item.zone,'home-note'));
    }else if(deliveryDays!=null||!item.deliveryDate&&['REVIEWED','INTERNAL_REPAIR','NO_REVIEW'].includes(delivery))
      dates.append(calendar(t('交付','Delivery'),item.deliveryDate,item.zone,deliveryDays,url(row)));
    else if(!follow.followDate)dates.append(node('span',['REVIEWED','INTERNAL_REPAIR'].includes(delivery)
      ?t('前版已登记发送','Earlier delivery recorded'):t('已登记发送','Delivery recorded'),'home-note'));

    const states={NO_REVIEW:t('未登记核验','Review not recorded'),REVIEWED:t('内部核验通过','Internal review passed'),
      INTERNAL_REPAIR:t('内部退修','Internal revisions'),AWAITING_REPLY:t('待客户回复','Client reply pending'),
      CLIENT_REPAIR:t('客户要求修改','Client revisions'),ACCEPTED:t('客户已验收','Client accepted')};
    const receipts={DISPUTED:t('收款有争议','Disputed receipt'),PENDING:t('收款待核对','Unverified receipts'),
      EXCESS:t('多收待核对','Excess to check'),RECHECK:t('应收待重核','Amount needs review'),
      UNKNOWN:t('应收未登记','Amount due unknown'),OUTSTANDING:t('有款待收','Payment outstanding'),SETTLED:t('已收齐','Paid in full')};
    const jobs={COMPLETED:t('执行已结束','Work completed'),RUNNING:t('执行中','Running'),STOPPING:t('正在停止','Stopping')};
    if(jobs[execution]&&['NO_REVIEW','DRAFT'].includes(delivery))ledger.append(link(jobs[execution],url(row,'wish')));
    if(states[delivery])ledger.append(link(states[delivery],url(row,'delivery')));
    if(receipts[payment])ledger.append(link(receipts[payment],url(row,'receipts')));
    if(openSupport)ledger.append(link(t('售后未关闭','Open support')+' · '+openSupport,url(row,'support')));
    if(!ledger.childElementCount)ledger.append(link(t('查看草案','View draft'),url(row)));
    line.append(client,plan,dates,ledger);
    return line;
  }

  function recommendation(row){
    const {reason,behind,pending}=row;
    switch(reason){
      case 'FIRST':return t('建议先做','Start first');
      case 'WORKING':return t('已在执行，保留当前安排','Underway · keep current assignment');
      case 'MEMBER_QUEUE':return t('同一员工，排在「'+behind+'」之后','Same employee · after '+behind);
      case 'WORKER_QUEUE':return t('符合要求的空位已分给其他事项','Matching capacity goes to other work');
      case 'FLEET_QUEUE':return t('本轮已排满并发名额','All slots in this round are allocated');
      case 'MEMBER_STOPPED':return t('员工已停止接单，核对能否恢复或另派','Employee unavailable. Check whether to resume or reassign.');
      case 'MEMBER_BUSY':return behind?t('员工正处理「'+behind+'」的任务，等待或另派','Busy with '+behind+'. Wait or consider reassignment.')
        :t('员工正在处理其他任务，等待或另派','Employee busy. Wait or consider reassignment.');
      case 'OFFLINE':return t('没有可接单的在线 Worker，先核对连接','No active Worker online. Check the connection.');
      case 'NO_MATCH':return t('没有单个 Worker 能满足全部必需能力，先核对能力缺口','No single Worker has all required capabilities. Check the gap.');
      case 'PROFILE':return t('能力匹配，固定运行配置不符。先核对对应的 Worker。','Capabilities match but the fixed runtime does not. Check the Worker.');
      case 'CAPACITY':return t('匹配的 Worker 已满，等待空位或核对其他资源','Matching Workers are busy. Wait or review capacity.');
      case 'FLEET_FULL':return t('并发已满，等待在办任务完成','Concurrency limit reached. Wait for active work.');
      case 'DEPENDENCY':return t('等 '+pending+' 项前置任务完成，先核对进度',pending===1?'Check the unfinished prerequisite.':'Check the '+pending+' unfinished prerequisites.');
      case 'BUDGET':return t('余额不足，先缩小范围或由你决定是否追加预算','Insufficient budget. Reduce scope or decide whether to raise the limit.');
      case 'CHECK_COST':return t('有未核清的用量，先对账','Unresolved usage. Reconcile it first.');
      case 'POLICY':return t('先核对执行授权和有效期','Check authorization and expiry first.');
      case 'TOOL_APPROVAL':return t('按原审批核对本次工具操作','Review approval for this tool operation.');
      case 'AUTHORIZATION_QUESTION':return t('查看原授权请求，核对本次需要的范围','Review the original authorization request and scope.');
      case 'MEMBER_SKILLS':return t('现有员工没有同时满足要求的技能','No team member has all required Skills.');
      case 'PROFILE_SELECTION':return t('等待经理选定运行配置','Waiting for the manager to select a runtime profile.');
      case 'WAITING_INPUT_RECORD':return t('任务在等待，先核对原记录确认原因','The task is waiting. Review the original record for the reason.');
      case 'NO_ASSIGNMENT':return t('未找到当前派工，先核对委托','No current assignment found. Review the wish.');
      case 'COMPLETED':return t('执行已结束，先核对交付物','Work finished. Check the deliverable.');
      case 'STOPPING':return t('等停止确认，再核对最后结果','Wait for stop confirmation, then review results.');
      case 'INTERNAL_REPAIR':case 'CLIENT_REPAIR':
      case 'WAITING_USER':case 'WAITING_MEMBER':case 'FAILED':case 'INTERRUPTED':case 'PAUSED':case 'STOPPED':
        return action(reason)[0];
      default:return t('核对任务状态后再安排','Check task status before scheduling.');
    }
  }

  function blockage(row,task){
    const info=row.blockage;
    if(!info)return null;
    const box=node('div',null,'assignment-evidence');
    const categories={
      CAPABILITY:t('能力缺口','Capability gap'),RESOURCE:t('资源不足或待核对','Resource constraint'),
      PERMISSION:t('权限待处理','Authorization needed'),INPUT:t('等待本人输入','Waiting for your input'),
      DEPENDENCY:t('等待前置任务','Waiting for prerequisites'),REVIEW:t('等待核验','Awaiting review'),CHECK:t('原因待核对','Reason to check')
    };
    const policy={
      POLICY_PAUSED:t('执行政策已暂停','Execution policy is paused'),
      POLICY_REVOKED:t('执行政策已撤销','Execution policy was revoked'),
      POLICY_EXPIRED:t('执行政策已到期','Execution policy expired')
    };
    const owner=info.responsible==='OWNER'?t('由本人处理','Owner to review'):t('由经理核对','Manager to check');
    box.append(node('span',categories[info.category]+' · '+owner,'home-note'));
    if(info.requiredCapabilities.length)box.append(node('span',
      t('任务要求 ','Required capabilities · ')+info.requiredCapabilities.join(', '),'home-note'));
    if(info.availableSlots!=null)box.append(node('span',
      t('本轮可用名额 ','Available slots · ')+info.availableSlots,'home-note'));
    const plan=encodeURIComponent(row.executionId||'');
    const record=encodeURIComponent(info.recordId||'');
    let href=task,label=t('核对原记录','Check source record');
    if(info.evidence==='TOOL_APPROVAL'){
      href='/ui/configurations?view=workbench&planId='+plan+'&approvalId='+record;
      label=t('查看工具审批','View tool approval');
    }else if(info.evidence==='FORMAL_QUESTION'){
      href='/ui/questions?planId='+plan+'&questionId='+record;
      label=t('查看原问题','View original question');
    }else if(info.evidence==='COST_LEDGER'||policy[info.evidence]){
      href='/ui/authority#authority-execution';
      label=info.evidence==='COST_LEDGER'?t('核对预算记录','Check budget records'):policy[info.evidence];
      if(info.recordId)label+=' · '+info.recordId;
    }else if(['FLEET','FLEET_LIMIT'].includes(info.evidence)){
      href='/ui/workers';label=t('核对 Worker 与并发','Check Workers and concurrency');
    }else if(['TEAM','MEMBER_SELECTION'].includes(info.evidence)){
      href='/ui/agent-factory';label=t('核对员工与技能','Check team and Skills');
    }else if(info.evidence==='DELIVERY'){
      href=url(row,'delivery');label=t('核对交付记录','Check delivery record');
    }else if(info.evidence==='WORKFLOW'&&row.executionId){
      href='/ui/workflows?execution='+plan;label=t('查看工作流记录','View workflow record');
    }
    box.append(link(label,href,'assignment-task'));
    return box;
  }

  function assignment(row){
    const {item,reason,previous,member,worker,budget,usage}=row;
    const line=node('article',null,'home-row assignment-row');
    const client=node('div'),plan=node('div'),staff=node('div'),cost=node('div');
    const note=value=>node('span',value,'home-note');
    client.append(link(item.clientAlias,url(row),'home-client'),node('span',t('约定','Agreed')+' v'+item.version,'home-version'),
      link(item.title,url(row,'wish'),'home-wish'),note(item.deliveryDate?item.deliveryDate+' · '+item.zone:t('交期待核对','Check the due date')));
    line.dataset.reason=reason;
    if(previous)plan.append(node('span',previous==='FIRST'?t('原先可先做','Previously first'):t('原先排队','Previously queued'),'assignment-before'));
    plan.append(node('strong',recommendation(row)));
    if(row.prerequisite)plan.append(link(t('先完成「'+row.prerequisite.clientAlias+'」的','Waiting for '+row.prerequisite.clientAlias+' · ')+row.prerequisite.title,
      url({item:row.prerequisite},'wish'),'assignment-task'));
    if(row.urgentFor){
      const order=row.urgentFor;
      plan.append(link(t('影响「'+order.clientAlias+'」的交期','Needed for '+order.clientAlias)+' · '+order.deliveryDate+' · '+order.zone,
        url({item:order}),'assignment-task'));
    }
    if(reason.endsWith('_QUEUE')&&previous!=='FIRST'){
      const button=node('button',t('试算优先做这项','Try this first'),'btn ghost small-btn');
      button.type='button';button.onclick=()=>load('assignments',0,true,item.goalId);
      button.setAttribute('aria-label',button.textContent+' · '+item.clientAlias+' · '+item.title);
      plan.append(button);
    }
    if(member)staff.append(node('strong',member));
    if(worker)staff.append(note(t('建议使用 ','Proposed Worker · ')+worker));
    if(row.matches!=null)staff.append(note(t('匹配的在线 Worker · ','Matching Workers online · ')+row.matches));
    if(!member&&!worker&&row.matches==null)staff.append(note(t('人员待核对','Check assignment')));
    const task=row.executionId?'/ui/tasks?execution='+encodeURIComponent(row.executionId):url(row,'wish');
    staff.append(link(row.executionId?t('查看原任务','View task'):t('打开愿望','Open wish'),task,'assignment-task'));
    const diagnosis=blockage(row,task);
    if(diagnosis)plan.append(diagnosis);
    if(budget&&!budget.uncertain){
      cost.append(node('strong',t('单次所需额度 ','Required per attempt ')+budget.unit+' '+budget.attempt),
        note(t('可用余额 ','Available ')+budget.unit+' '+budget.remaining));
    }else cost.append(node('span',budget?.uncertain?t('预算待核对','Check budget'):t('单次成本未知','Next cost unknown')));
    const values=Object.entries(usage?.estimates||{}).map(([unit,amount])=>unit+' '+amount);
    cost.append(note(values.length?t('已用估算 ','Past estimates ')+values.join(' · '):t('暂无已用估算','No past estimate')));
    if(usage?.missing)cost.append(note(t('缺估价的调用 · '+usage.missing,'Unpriced calls · '+usage.missing)));
    line.append(client,plan,staff,cost);
    return line;
  }

  function assignments(){
    const {total,ready,working,queued,items,first}=data;
    const card=node('section',null,'home-digest assignment-digest'),copy=node('div');
    const kicker=node('div',null,'home-kicker');
    const checks=total-ready-queued-working;
    kicker.append(node('strong',t('经理分工 · 只读试算','Manager · allocation preview')),
      node('span',t(ready+' 项先做 · '+queued+' 项排队 · '+working+' 项执行中 · '+checks+' 项待核对',
        ready+' first · '+queued+' queued · '+working+' underway · '+checks+' to check')));
    const lead=items.find(row=>row.reason==='FIRST');
    const displaced=items.filter(row=>row.previous==='FIRST');
    let message;
    if(data.stale)message=t('原先选择已不适用，已按最新记录重新试排。','The selection is no longer available. Showing the current plan.');
    else if(!total)message=t('暂时没有待交付或退修的已确认事项','No confirmed work awaiting delivery or revision');
    else if(page)message=t('第 '+(page+1)+' 页 · 统计覆盖全部事项','Page '+(page+1)+' · totals cover all work');
    else if(lead){
      message=t('先做「'+lead.item.clientAlias+'」的'+lead.item.title,'Start with '+lead.item.clientAlias+' · '+lead.item.title);
      if(displaced.length===1&&!data.more)message+=t('，「'+displaced[0].item.clientAlias+'」改为排队。','. '+displaced[0].item.clientAlias+' moves to the queue.');
      else if(displaced.length)message+=t('，本页有 '+displaced.length+' 项改为排队。',' · newly queued on this page · '+displaced.length);
      else if(ready>1)message+=t('，另有 '+(ready-1)+' 项可并行。',' · '+(ready-1)+' more in parallel');
    }else message=checks?t('本轮没有可新开的任务，请先核对下方阻塞。','No new starts this round. Review the blockers below.')
      :t('已有任务在执行，继续跟进进度。','Work is in progress. Monitor the current tasks.');
    const title=node('h3',message);title.tabIndex=-1;
    copy.append(kicker,title,node('p',first?t('这是你选择的顺序。请核对受影响的交期，再决定是否调序或另派。实际任务保持原状。',
      'Your alternative. Check affected deadlines before changing priorities or reassigning. Actual tasks are unchanged.')
      :total?t('按确认交期和前置任务试排，每名员工本轮先接一项。调序、另派或追加预算由你决定。试算不改动真实任务。',
      'Uses agreed deadlines, prerequisites and one new task per employee. You decide on changes. This preview leaves tasks and budgets untouched.')
      :t('在业务跟进中登记客户已确认的约定。已暂停、已删除和等待客户回复的事项不参加试排。',
        'Record confirmed terms in follow-ups. Paused, deleted and awaiting-reply items are excluded.'),'home-note'));
    card.append(copy);
    for(const gap of data.hiringGaps||[]){
      const detail=node('p',t('重复能力缺口','Repeated capability gap')+' · '+gap.capabilities.join(', ')+' · '+
        t(gap.orders+' 项业务',gap.orders+' orders'),'home-note');
      copy.append(detail,link(t('核对岗位和试岗草稿','Review role and trial proposal'),
        url({item:gap.sources[0]},'trial'),'assignment-task'));
    }
    const affected=new Map();
    for(const row of displaced){
      if(row.urgentFor)affected.set(row.urgentFor.goalId,row.urgentFor);
      affected.set(row.item.goalId,row.item);
    }
    for(const item of affected.values()){
      const date=item.deliveryDate?item.deliveryDate+' · '+item.zone:t('交期待核对','Check the due date');
      copy.append(link(t('核对「'+item.clientAlias+'」的','Review '+item.clientAlias+' · ')+item.title+' · '+date,url({item}),'assignment-task'));
    }
    if(first&&data.more)copy.append(node('p',t('还有其他事项，请翻页核对调序影响。','Check the following pages for other affected work.'),'home-note'));
    if(first)card.append(choice(t('恢复按交期试排','Restore deadline order'),'assignments',0));
    body.append(card);
    if(items.length){
      const grid=node('div',null,'home-list assignment-list'),labels=node('div',null,'home-columns');
      for(const label of [t('客户与交期','Client and deadline'),t('建议与选择','Recommendation and options'),
        t('员工与执行能力','Employee and capacity'),t('预算与已用估算','Budget and past estimates')])labels.append(node('span',label));
      grid.append(labels,...items.map(assignment));body.append(grid);
    }
    const foot=node('div',null,'home-footer');
    if(total)foot.append(node('span',t('按在线能力、固定运行配置和空位试排。领取时还需核对权限和工作区。过往模型用量按币种估算，缺价保留未知。试算不扣款。',
      'Uses online capabilities, fixed profiles and free slots. Claims still require permission and workspace checks. Past estimates are grouped by currency. This preview incurs no charge.'),'home-note'));
    footer(foot);
  }

  function choice(label,filter,index,active){
    const button=node('button',label,active?'btn primary':'btn ghost');
    button.type='button';
    if(active!=null){
      button.dataset.view=filter;
      button.setAttribute('aria-pressed',String(active));
    }
    button.onclick=()=>load(filter||view,index,true,filter?'':data.first);
    return button;
  }

  function render(){
    home.querySelector('h2').textContent=t('经营首页','Business home');
    home.querySelector('[data-home-queue]').textContent=t('业务跟进','All follow-ups');
    const planning=view==='assignments';
    manager.textContent=planning?t('返回秘书摘要','Back to brief'):t('经理分工','Manager plan');
    refresh.textContent=planning?t('重新试排','Recalculate'):t('刷新摘要','Refresh brief');
    stamp.textContent='';status.replaceChildren();body.replaceChildren();
    if(!data){
      if(error==='login'){
        status.append(t('登录已失效。','Session expired. '),link(t('重新登录','Sign in'),'/ui/login?next=%2Fui'));
      }else status.textContent=error?t('无法读取业务记录，请刷新重试。','Business records unavailable. Refresh to retry.')
        :t('正在读取业务记录…','Loading business records…');
      return;
    }
    stamp.textContent=t('更新于 ','Updated ')+new Date(data.observedMs).toLocaleString(t('zh-CN','en-GB'),{dateStyle:'medium',timeStyle:'short'});
    if(planning)return assignments();
    body.append(digest(data.items[0]));
    if(data.total){
      const tabs=node('div',null,'home-filters');
      tabs.setAttribute('role','group');tabs.setAttribute('aria-label',t('筛选业务事项','Filter client work'));
      const counts=[['all',t('全部','All active'),data.total],['due',t('今日及逾期','Due and overdue'),data.overdue+data.today],
        ['decisions',t('待你决定','Your decisions'),data.decisions],['soon',t('未来七日','Next 7 days'),data.soon],
        ['aftercare',t('验收、款项与售后','Aftercare & dues'),data.aftercare]];
      for(const [key,name,count] of counts){
        const tab=choice(name,key,0,view===key);
        tab.append(node('strong',count));tabs.append(tab);
      }
      body.append(tabs);
      if(data.items.length){
        const grid=node('div',null,'home-list');
        const labels=node('div',null,'home-columns');
        for(const label of [t('客户与事项','Client and wish'),t('待办与下一步','Decisions and next steps'),
          t('跟进与交期','Dates and time zones'),t('交付与收款','Delivery and receipts')])labels.append(node('span',label));
        grid.append(labels,...data.items.map(work));body.append(grid);
      }
    }
    const foot=node('div',null,'home-footer');
    if(data.total)foot.append(node('span',t('每项业务只列一次，可同时符合多个筛选。日期按各自时区计算。',
      'One row per wish. Filters can overlap. Dates use each record’s time zone.'),'home-note'));
    if(data.total&&data.paused)foot.append(link(t('另有 '+data.paused+' 项已暂停，原约定仍保留',data.paused+' paused · agreements retained'),'/ui/goals#business/paused'));
    footer(foot);
  }

  function footer(foot){
    if(page||data.more){
      const pages=node('div',null,'home-pages');
      if(page)pages.append(choice(t('上一页','Previous'),null,page-1));
      pages.append(node('span',t('第 '+(page+1)+' 页','Page '+(page+1))));
      if(data.more)pages.append(choice(t('下一页','Next'),null,page+1));
      foot.append(pages);
    }
    body.append(foot);
  }

  async function load(filter,index,focus=false,first=''){
    const ticket=++request;
    home.setAttribute('aria-busy','true');
    refresh.disabled=true;error='';
    try{
      const planning=filter==='assignments';
      const query=new URLSearchParams({page:String(index)});
      if(!planning)query.set('view',filter);
      else if(first)query.set('first',first);
      const endpoint=planning?'assignments':'briefing';
      const res=await fetch('/api/r1/goals/business/'+endpoint+'?'+query,{cache:'no-store',signal:AbortSignal.timeout(15000)});
      const result=res.ok&&!res.redirected?await res.json():null;
      if(ticket!==request)return;
      view=filter;page=index;
      if(!result||!Array.isArray(result.items)){
        data=null;error=res.redirected||res.status===401?'login':'unavailable';
      }else{
        data=result;
      }
      render();
      if(focus)body.querySelector(planning?'.assignment-digest h3':'button[aria-pressed="true"]')?.focus();
    }catch(_){
      if(ticket!==request)return;
      view=filter;page=index;data=null;error='unavailable';render();
    }finally{
      if(ticket===request){refresh.disabled=false;home.setAttribute('aria-busy','false');}
    }
  }
  manager.onclick=()=>load(view==='assignments'?'all':'assignments',0,true);
  refresh.onclick=()=>load(view,0,false,data?.first);
  window.addEventListener('aiw:locale-changed',render);
  window.addEventListener('pagehide',()=>{++request;data=null;body.replaceChildren();stamp.textContent='';});
  window.addEventListener('pageshow',event=>{if(event.persisted)load(view,page);});
  render();load('all',0);
})();
