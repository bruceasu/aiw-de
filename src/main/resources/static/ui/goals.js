(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const draftImages=window.aiwImageInput($('goal-body'));
  const managerImages=window.aiwImageInput($('goal-manager-message'));
  const discussionImages=window.aiwImageInput($('goal-message'));
  let managerFileIds=new Set();
  const csrf = document.querySelector('meta[name="csrf-token"]').content;
  let current = null, data = null, dirty = false, selectedSources = new Set(), busy = false;
  let goals = [], showDeleted = false;
  let pendingDeletion = null;
  let activeStatus = null, replyTimer = null, replyPolls = 0;
  let advicePage = 0, adviceRequest = 0;
  const adviceTypes={WORKFLOW:'Reusable workflow',SKILL:'Reusable Skill',TASK:'One-time task',
    MIXED:'Multiple deliverables',NEEDS_CLARIFICATION:'Clarification needed'};
  const text = message => window.aiwI18n?.t(message) || message;
  const status = message => {
    $('goal-status').textContent = text(message);
    if (activeStatus) $(activeStatus).textContent = text(message);
  };
  const node = (tag, text, className) => { const n = document.createElement(tag); if (text != null) n.textContent = text; if (className) n.className = className; return n; };
  const local=(cn,en)=>window.aiwI18n?.locale==='zh'?cn:en;
  let progress=null;
  function serviceBrief(){
    const brief=$('goal-service-brief');
    brief.hidden=!current||current.deleted||!!$('goal-body').value||!!data?.managerChat?.secretaryExecution;
    $('goal-use-brief').textContent=local('插入服务委托模板','Insert service brief');
    brief.querySelector('span').textContent=local('仅填入草稿。请用客户代号，省略敏感信息。','Draft only. Use a client alias and omit private details.');
  }
  $('goal-use-brief').onclick=()=>{
    const body=$('goal-body');
    if(busy||!current||current.deleted||body.value||body.readOnly||body.disabled)return;
    body.value=local('服务对象与要解决的问题\n当前做法和耗时\n可使用的资料\n本次交付物及不包含的工作\n交付时间\n验收人和验收方法\n需要我决定的情况及禁止操作',
      'Client and problem\nCurrent process and time needed\nPermitted sources\nDeliverables and exclusions\nDue date\nReviewer and acceptance checks\nWhen to ask me and what is off limits')
      .split('\n').map(line=>line+'  ').join('\n');
    body.dispatchEvent(new Event('input',{bubbles:true}));
    body.focus();body.setSelectionRange(body.value.indexOf('\n'),body.value.indexOf('\n'));
  };
  function deliveryState({state,taskState,verdict,report}){
    if(['STOPPED','STOPPING'].includes(state))return local('正在停止或已停止，请核对最后一次执行。','Stopping or stopped. Check the last attempt.');
    if(taskState==='INTERRUPTED')return local('执行中断。请先核对原任务，避免重复操作。','Interrupted. Check the original task before retrying.');
    if(state==='FAILED'||['FAILED','CANCELLED'].includes(taskState))return local('任务未完成。打开原任务核对失败原因或迟到的结果。','Unfinished. Check the task for failure details or a late result.');
    if(state==='PAUSED')return local('工作已暂停。请检查暂停原因。','Work paused. Check why it paused.');
    if(state==='WAITING_USER'||taskState==='WAITING_INPUT')return local('需要你补充资料或作决定。','Your input or decision is needed.');
    if(state==='WAITING_MEMBER'||taskState==='BLOCKED')return local('正在等待员工或前置条件。请查看阻塞原因。','Waiting for an employee or a prerequisite. Check the blocker.');
    if(state==='COMPLETED'){
      if(!report)return local('执行已结束，未找到正式报告。','Execution ended without a recorded report.');
      if(verdict==='REPAIR_REQUIRED')return local('员工报告需要返工，请核对未满足的要求。','The employee requested repair. Check the unmet requirements.');
      return local('已有员工报告，请按约定验收。客户确认和收款需另行核实。','Report ready for review. Check client acceptance and payment separately.');
    }
    if(taskState==='READY')return local('已派工，等待员工领取。','Assigned and waiting for an employee.');
    return local('工作正在推进，尚无最终交付。','Work is in progress. Final delivery is pending.');
  }
  function renderProgress(){
    const box=$('goal-progress'),record=progress;
    box.replaceChildren();box.hidden=!record;
    if(!record)return;
    const {id,turn,snapshot,failed}=record;
    const heading=node('div',null,'section-title'),title=node('h2',local('委托与交付','Work and delivery'));
    title.id='goal-progress-title';
    const refresh=node('button',local('刷新进度','Refresh progress'),'btn ghost small-btn');
    refresh.type='button';refresh.disabled=!snapshot&&!failed;refresh.onclick=()=>loadProgress();
    heading.append(title,refresh);box.append(heading);
    if(dirty||turn&&turn.sourceRevision+1!==current.revision)
      box.append(node('p',local('以下是此前派工的记录，当前修改尚未交给员工。','This shows the earlier assignment. Current edits are not part of it.'),'help'));
    const summary=node('p',failed?local('暂时无法核对进度，请刷新或打开原任务。','Progress unavailable. Refresh or open the original task.'):
      snapshot?deliveryState(snapshot):local('正在核对任务记录…','Checking the task record…'));
    summary.setAttribute('role','status');box.append(summary);
    const goal=turn?.agreedGoal||snapshot?.goal;
    if(goal){
      const detail=node('details');detail.append(node('summary',local('派工时的要求','Original assignment')),node('pre',goal));box.append(detail);
    }
    if(snapshot?.report){
      box.append(node('strong',snapshot.shortened?local('报告节选','Report excerpt'):local('员工报告','Employee report')),node('pre',snapshot.report));
    }
    const actions=node('div',null,'form-actions'),link=node('a',text('View employee task'),'btn ghost');
    link.href='/ui/tasks?execution='+encodeURIComponent(id);actions.append(link);
    if(snapshot)actions.append(node('span',[snapshot.taskId||id,new Date(snapshot.observedMs).toLocaleString()].join(' · '),'help'));
    box.append(actions);
  }
  async function loadProgress(){
    const chat=data?.managerChat;
    const turn=chat?.secretaryExecution?null:chat?.turns.findLast(item=>item.executionId);
    const id=chat?.secretaryExecution||turn?.executionId;
    const record=progress=!current||current.deleted||!id?null:{id,turn};
    renderProgress();
    if(!record)return;
    try{
      const response=await fetch('/api/r1/workflows/executions/'+encodeURIComponent(id)+'/progress',
        {credentials:'same-origin',cache:'no-store',signal:AbortSignal.timeout(15000)});
      if(!response.ok||response.redirected)throw new Error();
      const result=await response.json();
      if(result.executionId!==id)throw new Error();
      record.snapshot=result;
    }catch(_){record.failed=true;}
    if(progress===record)renderProgress();
  }
  function wishGuide() {
    const chinese = window.aiwI18n?.locale === 'zh';
    $('wish-guide-softshell').hidden = !chinese;
    $('wish-guide-spirit').hidden = chinese;
  }
  window.addEventListener('aiw:locale-changed', wishGuide);
  window.addEventListener('aiw:i18n-ready', wishGuide);
  wishGuide();
  async function api(path, value, options = {}) {
    const post = value !== undefined;
    const response = await fetch(`/api/r1/goals${path}${post ? (path.includes('?') ? '&' : '?') + '_csrf=' + encodeURIComponent(csrf) : ''}`, {
      method: post ? 'POST' : 'GET', headers: post ? {'Content-Type':'application/json'} : {},
      ...(post ? {body:JSON.stringify(value)} : {}), ...options
    });
    if (response.status === 401 || response.redirected && new URL(response.url).pathname === '/ui/login') {
      const error = new Error('Your console session is unavailable. Copy any unsaved changes before signing in again.');
      error.loginRequired = true;
      error.httpStatus = 401;
      throw error;
    }
    const type = response.headers.get('content-type') || '';
    const failure = message => {
      const error = new Error(message);
      error.httpStatus = response.status;
      return error;
    };
    if (!type.includes('application/json')) throw failure(`服务器返回了无法读取的响应（HTTP ${response.status}），请刷新页面核对登录状态。`);
    let result;
    try { result = await response.json(); }
    catch (_) { throw failure(`服务器响应无法解析（HTTP ${response.status}）。`); }
    if (!response.ok) throw failure(result?.message || result?.error || result?.detail || `请求失败（HTTP ${response.status}）。`);
    return result;
  }
  const business=window.aiwGoalBusiness?.({api,node,local,ready:()=>!busy});
  async function run(action, target = null) {
    if (busy) return;
    busy = true;
    activeStatus = target;
    if (target) status('Processing…');
    try { await action(); } catch (e) {
      status(e.message);
      if (e.loginRequired) {
        const login = node('a', 'Sign in');
        login.href = '/ui/login?next=' + encodeURIComponent(window.location.pathname);
        $('goal-status').append(' ', login);
      }
    } finally { busy = false; activeStatus = null; renderList(); }
  }
  function clean() {
    if (dirty||draftImages.has()) throw new Error('Save your goal and plan editing changes before continuing, or reload the saved version.');
  }
  async function list() {
    goals = await api(''); renderList();
  }
  function renderList() {
    $('goal-show-active').textContent = `当前目标（${goals.filter(row => !row.deleted).length}）`;
    $('goal-show-deleted').textContent = `已删除（${goals.filter(row => row.deleted).length}）`;
    $('goal-show-active').setAttribute('aria-pressed', String(!showDeleted));
    $('goal-show-deleted').setAttribute('aria-pressed', String(showDeleted));
    $('goal-list').replaceChildren();
    const query = $('goal-list-search').value.trim().toLocaleLowerCase();
    const rows = goals.filter(row => row.deleted === showDeleted && [row.title,row.id].some(value=>value.toLocaleLowerCase().includes(query)));
    rows.forEach(row => {
      const item = $('goal-list').insertRow(), link = node('a',row.title,'record-name');
      link.href='/ui/goals?goal='+encodeURIComponent(row.id);
      link.dataset.consoleIcon='goals';link.dataset.i18nSkip='';
      link.onclick = event => {
        if(event.button!==0||event.ctrlKey||event.metaKey||event.shiftKey||event.altKey)return;
        event.preventDefault();
        run(async () => {
          clean();
          if(current?.id!==row.id&&hasUnsentMessage()&&!await window.aiwConfirm(text('Discard the unsent message?')))return;
          await load(row.id); $('goal-back').focus();
        });
      };
      const action = node('button', row.deleted ? '恢复' : '删除', `btn ${row.deleted ? 'ghost' : 'danger'} small-btn goal-list-action`);
      action.type = 'button'; action.setAttribute('aria-label', `${row.deleted ? '恢复' : '删除'}目标：${row.title}`);
      action.onclick = () => run(() => changeDeleted(row, !row.deleted));
      action.disabled = busy;
      item.insertCell().append(link);
      const badge=node('span',text(row.deleted?'Deleted':'Current wishes'),'badge');badge.dataset.status=row.deleted?'OFFLINE':'ACTIVE';
      item.insertCell().append(badge);
      item.insertCell().textContent='v'+row.revision;
      item.insertCell().append(action);
    });
    if (!rows.length) {
      const cell=$('goal-list').insertRow().insertCell();cell.colSpan=4;cell.className='empty';
      cell.textContent=text(query?'No matching wishes':showDeleted?'No wishes are resting in the archive.':'The pool is quiet. Plant your first wish when you are ready.');
    }
  }
  $('goal-list-search').oninput=renderList;
  function updateGoalLocation(id,title) {
    const url=id?'/ui/goals?goal='+encodeURIComponent(id):'/ui/goals';
    if(location.pathname+location.search!==url)history.replaceState(null,'',url);
    window.dispatchEvent(new Event('aiw:desktop-location'));
    if(title)window.dispatchEvent(new CustomEvent('aiw:desktop-content',{detail:{title}}));
  }
  $('goal-back').onclick=()=>run(async()=>{
    clean();
    if(hasUnsentMessage()&&!await window.aiwConfirm(text('Discard the unsent message?'),{title:text('Back to wish list')}))return;
    clearSelection();
    await list();
    $('goal-list-search').focus();
  });
  function clearSelection() {
    const detail=$('goal-detail');
    if(window.aiwDesktopWindow?.has(detail)){window.aiwDesktopWindow.close(detail);return;}
    if ($('goal-discussion-dialog').open) $('goal-discussion-dialog').close();
    current = null; data = null; dirty = false;progress=null;renderProgress();business?.select(null);
    $('goal-detail').hidden = true; $('goal-catalogue').hidden = false;
    updateGoalLocation();
    clearComposers();
  }
  function clearComposers() {
    draftImages.clear();
    managerImages.clear();
    discussionImages.clear();
    $('goal-message').value = '';
    $('goal-manager-message').value = '';
    $('goal-project-directory').value='';
    delete $('goal-project-directory').dataset.grant;
    $('goal-project-access').open=false;
  }
  function hasUnsentMessage() { return $('goal-message').value.trim() || $('goal-manager-message').value.trim()
    ||directoryEdited()||draftImages.has()||managerImages.has()||discussionImages.has(); }
  const discussionDialog = $('goal-discussion-dialog');
  const discussionOpener = $('goal-discussion-open');
  const discussionMaximize = $('goal-discussion-maximize');
  function setDiscussionMaximized(maximized) {
    discussionDialog.dataset.maximized = String(maximized);
    discussionMaximize.setAttribute('aria-pressed', String(maximized));
    const label = text(maximized ? 'Restore wish discussion' : 'Maximize wish discussion');
    discussionMaximize.setAttribute('aria-label', label);
    discussionMaximize.title = label;
  }
  discussionOpener.onclick = () => {
    if (!current || current.deleted || discussionDialog.open) return;
    $('goal-discussion-subtitle').textContent = current.title;
    $('goal-board-link').href = '/ui/discussions?wish=' + encodeURIComponent(current.id);
    setDiscussionMaximized(false);
    discussionDialog.showModal();
    discussionOpener.setAttribute('aria-expanded', 'true');
    $('goal-message').focus({preventScroll:true});
  };
  $('goal-discussion-close').onclick = () => discussionDialog.close();
  discussionMaximize.onclick = () => {
    setDiscussionMaximized(discussionDialog.dataset.maximized !== 'true');
  };
  discussionDialog.addEventListener('close', () => {
    discussionOpener.setAttribute('aria-expanded', 'false');
    setDiscussionMaximized(false);
  });
  for (const deleted of [false, true]) $(deleted ? 'goal-show-deleted' : 'goal-show-active').onclick = () => run(async () => {
    clean();
    if (current && current.deleted !== deleted && hasUnsentMessage() && !await window.aiwConfirm('切换列表将放弃当前未发送的消息，是否继续？', {title:'切换目标列表'})) return;
    showDeleted = deleted;
    if (current && current.deleted !== deleted) clearSelection();
    renderList();
  });
  $('goal-refresh-list').onclick = () => run(async () => {
    clean();
    if (current) await load(current.id); else await list();
    status('目标列表已刷新。');
  });
  async function changeDeleted(draft, deleted) {
    clean();
    if (pendingDeletion) throw new Error('请先使用“核对操作结果”读取上一次删除或恢复的当前状态。无需再次确认或提交。');
    const unsent = current?.id === draft.id && hasUnsentMessage() ? '\n当前未发送的消息也将放弃。' : '';
    if (deleted && !await window.aiwConfirm(`删除目标“${draft.title}”？\n可在“已删除”中恢复。旧的待处理讨论回复不再采用，已创建的执行计划继续保留。${unsent}`, {title:'删除目标', danger:true})) return;
    $('goal-deletion-check').hidden = true;
    const controls = [...$('goal-workshop').querySelectorAll('input,textarea,select,button')].map(el => [el, el.disabled]);
    controls.forEach(([el]) => { el.disabled = true; });
    let saved;
    try {
      saved = await api(`/${encodeURIComponent(draft.id)}/${deleted ? 'delete' : 'restore'}`, {revision:draft.revision,confirmed:deleted});
      if (saved?.id !== draft.id || saved.deleted !== deleted || !Number.isSafeInteger(saved.revision)) {
        throw new Error('服务器未返回有效的目标状态。');
      }
    } catch (error) {
      const action = deleted ? '删除' : '恢复';
      if (error.httpStatus >= 400 && error.httpStatus < 500) {
        error.message = `${action}请求被拒绝：${error.message} 无需再次确认；请处理错误后刷新目标状态。`;
      } else {
        pendingDeletion = {id:draft.id, title:draft.title};
        $('goal-deletion-check').hidden = false;
        $('goal-check-deletion').hidden = false;
        $('goal-deletion-state').textContent = `暂时无法判断“${draft.title}”是否已${action}。无需再次确认，请点击“核对操作结果”；核对只读取状态，不会重复提交。`;
        error.message = `${action}结果暂时未知：${error.message} 请使用下方“核对操作结果”。`;
      }
      throw error;
    } finally {
      controls.forEach(([el, disabled]) => { el.disabled = disabled; });
    }
    goals = goals.map(row => row.id === saved.id ? saved : row);
    if (current?.id === saved.id) clearSelection();
    renderList();
    const message = deleted ? '目标已删除，可在“已删除”中恢复；已创建的执行计划保留。' : '目标已恢复，请在“当前目标”中打开。';
    try { await list(); status(message); }
    catch (error) { status(`${message} 列表刷新失败：${error.message}`); }
  }
  $('goal-check-deletion').onclick = () => run(async () => {
    if (!pendingDeletion) return;
    const target = pendingDeletion;
    const result = await api(`/${encodeURIComponent(target.id)}`);
    const draft = result?.draft;
    if (draft?.id !== target.id || typeof draft.deleted !== 'boolean' || !Number.isSafeInteger(draft.revision)) {
      throw new Error('未能读取有效的目标状态，请稍后再次核对；无需重复提交删除或恢复。');
    }
    goals = goals.map(row => row.id === draft.id ? draft : row);
    pendingDeletion = null;
    $('goal-check-deletion').hidden = true;
    $('goal-deletion-state').textContent = `已读取“${target.title}”的当前状态：${draft.deleted ? '已删除，可在“已删除”中恢复。' : '未删除，可在“当前目标”中打开。'}没有待确认的删除审批。${current?.id === draft.id ? ' 当前详情保留原有内容；请先复制未保存的编辑，再重新加载已保存版本。' : ''}`;
    status('目标状态核对完成，未重复提交任何操作。');
  });
  async function load(id, {preserveEdits = false, discardDraft = false} = {}) {
    clearTimeout(replyTimer);
    const latest = await api(`/${encodeURIComponent(id)}`);
    if (preserveEdits && (dirty || current?.id !== id)) { scheduleReplies(); return; }
    if(current?.id!==latest.draft.id){
      clearComposers();
      replyPolls = 0;
      const last=latest.managerChat.turns.at(-1);
      managerFileIds=new Set(last?.executionId?[]:last?.imageIds||[]);
      resetAdviceHistory();
      $('goal-project-enabled').checked=false;
      $('goal-manager-status').textContent='';
    } else if (discardDraft) {
      draftImages.clear();
    }
    data = latest; current = data.draft; dirty = false;
    showDeleted = current.deleted;
    const detail=$('goal-detail');
    detail.hidden = false;
    $('goal-catalogue').hidden = !window.aiwDesktopWindow;
    updateGoalLocation(current.id,current.title);
    $('goal-title').value = current.title; $('goal-body').value = current.content.body;
    $('goal-discussion-subtitle').textContent = current.title;
    $('goal-board-link').href='/ui/discussions?wish='+encodeURIComponent(current.id);
    selectedSources = new Set(current.content.knowledgeIds);
    $('goal-revision').textContent = `${current.deleted ? 'Deleted · ' : ''}Version ${current.revision}`;
    $('goal-delete').hidden = current.deleted; $('goal-restore').hidden = !current.deleted;
    $('goal-submit-help').hidden = current.deleted;
    $('goal-manager-review').hidden = current.deleted;
    $('goal-save').hidden = current.deleted;
    $('goal-discussion-open').hidden = current.deleted;
    $('goal-detail').querySelectorAll('input,textarea,select,button').forEach(el => { el.disabled = current.deleted; });
    discussionDialog.querySelectorAll('input,textarea,select,button').forEach(el => { el.disabled = current.deleted; });
    $('goal-restore').disabled = false; $('goal-reload').disabled = false;
    $('goal-back').disabled = false;
    if(window.aiwDesktopWindow?.has(detail)){
      if(!preserveEdits)window.aiwDesktopWindow.open(detail,{title:current.title,recordTitle:true});
    }else if(window.aiwDesktopWindow){
      const notice=$('goal-status'),marker=document.createComment('wish feedback');
      notice.before(marker);detail.prepend(notice);
      window.aiwDesktopWindow.open(detail,{title:current.title,recordTitle:true,icon:'goals',canClose:()=>!busy,canMinimize:()=>!busy,
        beforeClose:()=>!dirty&&!hasUnsentMessage()||window.aiwConfirm(text('Discard unsaved wish changes?'),{title:text('Back to wish list')}),
        onClose:()=>{marker.replaceWith(notice);clearSelection();renderList();}});
    }
    $('goal-messages').replaceChildren();
    current.content.messages.forEach(m => {
      const box = node('div', null, 'goal-message'); box.append(node('strong', `${m.role}${m.stale ? ' · Older goal context' : ''}`), node('p',m.text));
      for(const file of m.imageIds||[])box.append(attachmentPreview(file));
      $('goal-messages').append(box);
    });
    renderManagerChat();
    business?.select(current);
    if (!preserveEdits) {
      $('goal-sources').replaceChildren(); selectedSources.forEach(id => sourceChoice({id, preview:'Selected project source'}));
      renderFiles(); renderVersions();
    }
    await list();
    scheduleReplies();
  }
  function scheduleReplies() {
    clearTimeout(replyTimer);
    if (!current || current.deleted || !data.requests.length || replyPolls >= 40) return;
    const id = current.id;
    replyTimer = setTimeout(async () => {
      if (current?.id !== id) return;
      if (busy || dirty || business?.open) { scheduleReplies(); return; }
      replyPolls++;
      await run(async () => {
        const results = [];
        for (const request of data.requests) results.push(await api(`/${id}/replies/${request}`, {}));
        if (current?.id !== id) return;
        const terminal = results.some(r => ['FAILED','CANCELLED','INVALID','UNAVAILABLE'].includes(r.state));
        await load(id, {preserveEdits:true});
        if (terminal) clearTimeout(replyTimer);
        status(results.map(r => `${text(r.state)}: ${text(r.detail)}`).join(' · '));
        if (replyPolls >= 40) status('Automatic reply checks paused. Use Check replies to continue.');
      }, 'goal-discussion-status');
    }, 3000);
  }
  ['goal-title','goal-body'].forEach(id => $(id).addEventListener('input', () => {
    const wasDirty=dirty;
    dirty = true;
    serviceBrief();if(!wasDirty&&progress)renderProgress();
    $('goal-manager-compose').hidden=current.deleted||Boolean(data.managerChat.secretaryExecution);
  }));
  $('goal-new').onclick = () => run(async () => {
    clean();
    if(hasUnsentMessage()&&!await window.aiwConfirm(text('Discard the unsent message?')))return;
    const draft=await api('',{}); await load(draft.id);
    status('A new wish is ready. What would you like to make real?');
    $('goal-manager-message').focus();
  });
  $('goal-reload').onclick = () => run(async () => {
    if ((dirty||draftImages.has()) && !await window.aiwConfirm('放弃尚未保存的目标和计划编辑，重新加载已保存版本？', {title:'重新加载目标', danger:true})) return;
    const title = $('goal-title'), body = $('goal-body');
    title.readOnly = body.readOnly = true;
    try {
      await load(current.id, {discardDraft:true});
      status('Your saved wish is back in the pool.');
    } finally { title.readOnly = body.readOnly = false; }
  });
  async function saveWish() {
    const title=$('goal-title'),body=$('goal-body'),{id,revision,content}=current;
    title.readOnly=body.readOnly=true;
    try {
      const images=await draftImages.images();
      await api(`/${id}/edit`, {revision,title:title.value,body:body.value,missing:content.missing,
        backend:content.backend,knowledgeIds:[...selectedSources],images});
      draftImages.clear();
      await load(id);
      const toSelect = new Set(images.map(image => image.sha256));
      for (const file of data.attachments) {
        if (managerFileIds.has(file.id)) toSelect.delete(file.sha256);
      }
      for (const file of data.attachments) {
        if (file.status === 'IMAGE_READY' && toSelect.delete(file.sha256)) managerFileIds.add(file.id);
      }
      renderManagerFiles();
    } finally { title.readOnly=body.readOnly=false; }
  }
  $('goal-save').onclick = () => run(async () => {
    if(dirty||draftImages.has())await saveWish();
    status('Wish draft saved.');
  });
  for (const action of ['delete','restore']) $('goal-'+action).onclick = () => run(() => changeDeleted(current, action === 'delete'));
  $('goal-send').onclick = () => run(async () => {
    clean(); const text = $('goal-message').value;
    const attachments = [...document.querySelectorAll('[data-share-file]:checked')].map(n => n.value);
    const composer=$('goal-message');composer.readOnly=true;
    try {
      const images=await discussionImages.images();
      const reply = await api(`/${current.id}/messages`, {key:crypto.randomUUID(),revision:current.revision,text,attachments,images});
      discussionImages.clear(); composer.value = ''; replyPolls = 0; await load(current.id); status(reply.detail);
    } finally {composer.readOnly=false;}
  }, 'goal-discussion-status');
  $('goal-replies').onclick = () => run(async () => {
    clean(); replyPolls = 0; const results = [];
    for (const request of data.requests) results.push(await api(`/${current.id}/replies/${request}`, {}));
    await load(current.id); status(results.map(r => `${r.state}: ${r.detail}`).join(' · ') || 'No pending discussion requests.');
  }, 'goal-discussion-status');
  function sourceChoice(source) {
    const label = node('label', null, 'goal-source'); const check = document.createElement('input'); check.type='checkbox'; check.checked=selectedSources.has(source.id);
    check.onchange=()=>{ if(check.checked) selectedSources.add(source.id); else selectedSources.delete(source.id); dirty=true; };
    label.append(check, document.createTextNode(` ${source.id} · ${source.preview}`)); $('goal-sources').append(label);
  }
  $('goal-search').onclick=()=>run(async()=>{
    const sources=await api(`/sources?query=${encodeURIComponent($('goal-query').value)}`); $('goal-sources').replaceChildren();
    const found=new Set(sources.map(s=>s.id)); selectedSources.forEach(id=>{if(!found.has(id)) sourceChoice({id,preview:'Selected project source'});}); sources.forEach(sourceChoice);
  });
  $('goal-upload').onchange=()=>run(async()=>{
    clean(); const file=$('goal-upload').files[0]; if(!file)return;
    if(file.size>10*1024*1024)throw new Error('Attachment exceeds 10 MiB.');
    await api(`/${current.id}/attachments?revision=${current.revision}&filename=${encodeURIComponent(file.name)}`, {}, {headers:{'Content-Type':'application/octet-stream'},body:file});
    await load(current.id); $('goal-upload').value=''; status('附件已保存在本地。图片可明确勾选发送；其他附件请先转换、核对提取文本，再勾选发送。');
  });
  function renderFiles(){
    $('goal-attachments').replaceChildren(); data.attachments.forEach(a=>{
      const box=node('div',null,'goal-attachment'); const link=node('a',a.filename); link.href=`/api/r1/goals/${current.id}/attachments/${a.id}`;
      const convert=node('button','Convert locally','btn ghost'); convert.onclick=()=>run(async()=>{clean();status('Converting locally…');await api(`/${current.id}/attachments/${a.id}/convert`,{});await load(current.id);status('Conversion status updated.');});
      box.append(link,node('p',`${a.status}: ${a.detail}`));if(a.status!=='IMAGE_READY')box.append(convert);
      if(a.extracted){const detail=node('details');detail.append(node('summary','Review extracted text'),node('pre',a.extracted));box.append(detail);}
      if(a.status==='TEXT_EXTRACTED'){const label=node('label');const check=document.createElement('input');check.type='checkbox';check.value=a.id;check.dataset.shareFile='true';label.append(check,document.createTextNode(' Share this extracted text with the selected backend in my next message'));box.append(label);}
      if(a.status==='IMAGE_READY'){const label=node('label');const check=document.createElement('input');check.type='checkbox';check.value=a.id;check.dataset.shareFile='true';label.append(check,document.createTextNode(' 将这张图片随本次讨论发送给所选视觉模型'));box.append(label,attachmentPreview(a.id));}
      $('goal-attachments').append(box);
    });
  }
  function attachmentPreview(id) {
    if(current.deleted)return document.createDocumentFragment();
    const path='/api/r1/goals/'+encodeURIComponent(current.id)+'/attachments/'+encodeURIComponent(id);
    const link=node('a');link.href=path;
    const img=document.createElement('img');
    img.src=path+'/image';img.width=96;img.height=72;img.loading='lazy';img.style.objectFit='contain';
    img.alt=data.attachments.find(a=>a.id===id)?.filename||text('Attached image');
    link.append(img);
    return link;
  }
  function renderManagerFiles(){
    const list=$('goal-manager-files');list.replaceChildren();
    const available=data.attachments.filter(file=>file.status==='IMAGE_READY');
    if(!available.length)return;
    list.append(node('p',text('Share saved images with the manager and assigned employee')));
    for(const file of available){
      const label=node('label'),check=document.createElement('input');
      check.type='checkbox';check.checked=managerFileIds.has(file.id);
      check.onchange=()=>check.checked?managerFileIds.add(file.id):managerFileIds.delete(file.id);
      const name=node('span',file.filename);name.dataset.i18nSkip='';
      label.append(check,name);list.append(label,attachmentPreview(file.id));
    }
  }
  function renderManagerChat() {
    serviceBrief();loadProgress();
    const chat=data.managerChat, log=$('goal-manager-turns');
    log.replaceChildren();
    function bubble(role,body) {
      const box=node('div',null,'goal-message');
      if(role==='You')box.classList.add('goal-user-message');
      const content=node('p',body); content.dataset.i18nSkip='';
      box.append(node('strong',text(role)),content); log.append(box);
      return box;
    }
    for(const turn of chat.turns) {
      const user=bubble('You',turn.message);
      for(const file of turn.imageIds||[])user.append(attachmentPreview(file));
      const reply=bubble('Manager',turn.reply);
      if(turn.agreedGoal) {
        const details=node('details'), summary=node('p',turn.agreedGoal);
        summary.dataset.i18nSkip='';
        details.append(node('summary',text('Saved to the goal')),summary); reply.append(details);
      }
      if(turn.executionId) {
        const link=node('a',text('View employee task'),'btn ghost');
        link.href='/ui/tasks?execution='+encodeURIComponent(turn.executionId); reply.append(link);
      }
    }
    const last=chat.turns.at(-1);
    if(chat.latestAdvice&&chat.latestAdvice.advice!==last?.reply)bubble('Manager',chat.latestAdvice.advice);
    if(chat.question?.answer||chat.question?.answerImages?.length)
      bubble('You',chat.question.answer||'').append(window.aiwImageList(chat.question.answerImages));
    renderManagerFiles();
    if(chat.secretaryExecution) {
      const link=node('a',text('View employee task'),'btn ghost');
      link.href='/ui/tasks?execution='+encodeURIComponent(chat.secretaryExecution); log.append(link);
    }
    const assigned=chat.secretaryExecution||last?.executionId&&last.sourceRevision+1===current.revision;
    $('goal-manager-compose').hidden=current.deleted||Boolean(assigned);
    $('goal-project-choice').hidden=!chat.project;
    $('goal-project-missing').hidden=Boolean(chat.project||chat.projectError);
    const grant=chat.directoryGrant, field=$('goal-project-directory');
    if(field.dataset.grant!==(grant?.id||'')){
      field.value=grant?.directory||'';field.dataset.grant=grant?.id||'';
    }
    $('goal-project-remove').hidden=!grant?.directory;
    $('goal-project-error').hidden=!chat.projectError;
    $('goal-project-error').textContent=text(chat.projectError||'');
    if($('goal-project-enabled').value!==(chat.project?.id||''))$('goal-project-enabled').checked=Boolean(grant?.directory&&chat.project);
    $('goal-project-enabled').value=chat.project?.id||'';
    $('goal-project-name').textContent=[grant?.directory||chat.project?.name,chat.project?.checkId].filter(Boolean).join(' · ');
    log.scrollTop=log.scrollHeight;
  }
  function directoryEdited(){
    return $('goal-project-directory').value.trim()!==(data?.managerChat?.directoryGrant?.directory||'');
  }
  async function changeDirectory(remove){
    const field=$('goal-project-directory'), path=field.value.trim();
    if(!remove&&!path){field.focus();throw new Error(text('Enter an existing absolute project directory.'));}
    field.readOnly=true;
    try {
      data.managerChat=await api(`/${encodeURIComponent(current.id)}/project-directory`,{
        revision:current.revision,expectedGrantId:data.managerChat.directoryGrant?.id||null,directory:remove?null:path});
      delete field.dataset.grant;
      renderManagerChat();
      $('goal-project-enabled').checked=Boolean(!remove&&data.managerChat.directoryGrant?.directory&&data.managerChat.project);
      status(remove?'The directory was removed from this wish.':'Directory authorized. Send the wish to the manager to continue.');
    } finally {field.readOnly=false;}
  }
  $('goal-project-save').onclick=()=>run(()=>changeDirectory(false),'goal-manager-status');
  $('goal-project-remove').onclick=()=>run(()=>changeDirectory(true),'goal-manager-status');
  $('goal-manager-review').onclick=()=>run(async()=>{
    const input=$('goal-manager-message'), note=input.value.trim();
    if(directoryEdited()){ $('goal-project-access').open=true;throw new Error(text('Confirm the directory change before sending the wish.')); }
    if(data.managerChat.secretaryExecution)throw new Error(text('An employee task already exists. Reload the wish to open it.'));
    const hasImages=draftImages.has()||managerImages.has()||managerFileIds.size>0;
    if(!$('goal-body').value.trim()&&(!hasImages||note)) {
      if(!note){input.focus();throw new Error(text('Describe your wish before asking the manager.'));}
      $('goal-body').value=note;
      if(current.revision===0&&$('goal-title').value==='New goal')
        $('goal-title').value=note.split(/\r?\n/,1)[0].slice(0,160);
      dirty=true;
    }
    const chat=data.managerChat;
    const projectId=$('goal-project-enabled').checked?chat.project?.id:null;
    const selectedForQuestion=projectId&&chat.question&&chat.question.answer==null&&projectId!==chat.turns.at(-1)?.projectId;
    if(!dirty&&!note&&!hasImages&&!selectedForQuestion&&chat.question&&chat.question.answer==null) {
      input.focus();throw new Error(text('Answer the manager’s question to continue.'));
    }
    if(dirty||draftImages.has())await saveWish();
    if(projectId&&projectId!==data.managerChat.project?.id)throw new Error(text('The selected project authorization changed.'));
    const {id,revision}=current;
    const controls=[$('goal-title'),$('goal-body'),input,$('goal-project-enabled'),$('goal-manager-review'),
      ...$('goal-manager-files').querySelectorAll('input')];
    controls.forEach(el=>el.disabled=true);
    try {
      status('The manager is preparing a next step…');
      const turn=await api(`/${encodeURIComponent(id)}/manager-chat`,{revision,message:note||(selectedForQuestion?text('I selected the project for this wish.'):hasImages?'':current.content.body),
        images:await managerImages.images(),imageIds:[...managerFileIds],
        projectId,language:window.aiwI18n?.locale});
      managerImages.clear();managerFileIds=new Set(turn.imageIds);input.value='';
      await load(id);
      if($('goal-manager-history').open)loadAdviceHistory(0);
      status('');
      if(!$('goal-manager-compose').hidden)input.focus();
    } catch(error) {
      if(!error.httpStatus||error.httpStatus>=500)
        error.message+=' '+text('Reload the saved wish to check whether the reply and task were recorded.');
      throw error;
    } finally { controls.forEach(el=>el.disabled=Boolean(current?.deleted)); }
  }, 'goal-manager-status');
  function resetAdviceHistory(){
    ++adviceRequest;
    advicePage=0;
    $('goal-manager-history').open=false;
    $('goal-manager-history-items').replaceChildren();
    $('goal-manager-history-status').textContent='';
    $('goal-manager-history-pages').hidden=true;
  }
  async function loadAdviceHistory(page){
    if(!current)return;
    const id=current.id, request=++adviceRequest;
    const notice=$('goal-manager-history-status');
    const previous=$('goal-manager-history-previous'), next=$('goal-manager-history-next');
    previous.disabled=next.disabled=true;
    notice.textContent=text('Loading manager advice…');
    try{
      const result=await api(`/${encodeURIComponent(id)}/manager-reviews?page=${page}`);
      if(request!==adviceRequest||current?.id!==id)return;
      const rows=result.items.map(entry=>{
        const card=node('section',null,'goal-version');
        const when=new Date(entry.createdMs).toLocaleString(window.aiwI18n?.locale||undefined);
        const metadata=entry.sourceRevision==null?when:`${when} · ${text('Wish version')} ${entry.sourceRevision}`;
        card.append(node('h3',text(adviceTypes[entry.kind]||entry.kind)),node('p',metadata,'help'));
        if(entry.advice==null)card.append(node('p',text('The original advice text was not saved.'),'help'));
        else{
          const body=node('pre',entry.advice,'mission-fulltext');
          body.dataset.i18nSkip='';
          card.append(body);
        }
        return card;
      });
      $('goal-manager-history-items').replaceChildren(...rows);
      notice.textContent=rows.length?'':text('No manager advice has been saved yet.');
      advicePage=page;
      previous.disabled=page===0;
      next.disabled=!result.hasMore;
      $('goal-manager-history-pages').hidden=page===0&&!result.hasMore;
    }catch(error){
      if(request!==adviceRequest||current?.id!==id)return;
      notice.textContent=text(error.message);
      previous.disabled=advicePage===0;
      next.disabled=false;
    }
  }
  $('goal-manager-history').ontoggle=()=>{if($('goal-manager-history').open)loadAdviceHistory(0);};
  $('goal-manager-history-previous').onclick=()=>loadAdviceHistory(advicePage-1);
  $('goal-manager-history-next').onclick=()=>loadAdviceHistory(advicePage+1);
  function renderVersions(){
    $('goal-history').hidden=!data.versions.length;
    $('goal-versions').replaceChildren();
    data.versions.forEach(v=>{
      const box=node('section',null,'goal-version');box.dataset.versionId=v.id;
      box.append(node('h3',`${v.snapshot.title} · ${text('Goal version')} ${v.sourceRevision}`),
        node('p',text(v.snapshot.ready?'Ready':'Not ready · Missing information accepted')),node('pre',v.snapshot.goal));
      if(v.planId){const link=node('a',text('View execution plan'),'btn primary');link.href='/ui/plans/'+encodeURIComponent(v.planId);box.append(link);}
      else if(v.editor.workflowId||v.editor.workflowGenerationId){
        const link=node('a',text('View workflow draft'),'btn ghost');
        link.href=v.editor.workflowId?'/ui/workflows?definition='+encodeURIComponent(v.editor.workflowId)
          :'/ui/workflows?execution='+encodeURIComponent(v.editor.workflowGenerationId)+'&goalVersion='+encodeURIComponent(v.id);
        box.append(link);
      }
      $('goal-versions').append(box);
    });
  }
  window.addEventListener('aiw:locale-changed',()=>{serviceBrief();renderProgress();});
  window.addEventListener('aiw:i18n-ready',()=>{serviceBrief();renderProgress();},{once:true});
  run(async () => {
    await list();
    const goal = new URLSearchParams(location.search).get('goal');
    if (goal) await load(goal);
  });
})();
