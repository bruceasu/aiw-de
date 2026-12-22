(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const draftImages=window.aiwImageInput($('goal-body'));
  const managerImages=window.aiwImageInput($('goal-manager-message'));
  const discussionImages=window.aiwImageInput($('goal-message'));
  let managerFileIds=new Set();
  const csrf = document.querySelector('meta[name="csrf-token"]').content;
  let current = null, data = null, dirty = false, selectedSources = new Set(), busy = false;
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
  const msg=(key,values)=>window.aiwI18n?.format(key,values) ?? key;
  let progress=null;
  function renderProgress(){
    const box=$('goal-progress'),record=progress;
    box.replaceChildren();
    box.hidden=!record;
    if(!record)return;
    const title=node('h2',msg("goals.assignment-history"));
    title.id='goal-progress-title';
    box.append(title);
    if(record.turn?.agreedGoal){
      const detail=node('details');
      detail.append(node('summary',msg("goals.original-assignment")),node('pre',record.turn.agreedGoal));
      box.append(detail);
    }
    const link=node('a',text('View employee task'),'btn ghost');
    link.href='/ui/tasks?execution='+encodeURIComponent(record.id);
    box.append(link);
  }
  function loadProgress(){
    const chat=data?.managerChat;
    const turn=chat?.turns.findLast(item=>item.executionId);
    const id=chat?.secretaryExecution||turn?.executionId;
    progress=!current||current.deleted||!id?null:{id,turn};
    renderProgress();
  }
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
    } finally { busy = false; activeStatus = null; }
  }
  function clean() {
    if (dirty||draftImages.has()) throw new Error('Save your goal and plan editing changes before continuing, or reload the saved version.');
  }
  function updateGoalLocation(id,title) {
    const url='/ui/discussions/goal?goal='+encodeURIComponent(id);
    if(location.pathname+location.search!==url)history.replaceState(null,'',url);
    window.dispatchEvent(new Event('aiw:desktop-location'));
    if(title)window.dispatchEvent(new CustomEvent('aiw:desktop-content',{detail:{title}}));
  }
  $('goal-back').onclick=()=>run(async()=>{
    clean();
    if(hasUnsentMessage()&&!await window.aiwConfirm(text('Discard the unsent message?')))return;
    location.assign('/ui/discussions');
  });
  function clearComposers() {
    draftImages.clear();
    managerImages.clear();
    discussionImages.clear();
    $('goal-message').value = '';
    $('goal-manager-message').value = '';
  }
  function hasUnsentMessage() { return $('goal-message').value.trim() || $('goal-manager-message').value.trim()
    ||draftImages.has()||managerImages.has()||discussionImages.has(); }
  const discussionWindow = $('goal-discussion-dialog');
  const desktop = window.aiwDesktopWindow;
  $('goal-discussion-open').onclick = () => {
    if (!current || current.deleted) return;
    discussionWindow.hidden = false;
    desktop.open(discussionWindow, {
      title: 'Requirements clarification', icon: 'questions', maxWidth: 1080,
      focus: $('goal-message'), describedBy: 'goal-discussion-subtitle',
      onClose: () => { discussionWindow.hidden = true; }
    });
  };
  async function changeDeleted(draft, deleted) {
    clean();
    if (pendingDeletion) throw new Error('请先使用“核对操作结果”读取上一次删除或恢复的当前状态。无需再次确认或提交。');
    const unsent = current?.id === draft.id && hasUnsentMessage() ? '\n当前未发送的消息也将放弃。' : '';
    if (deleted && !await window.aiwConfirm(`删除目标“${draft.title}”？\n可以在本页恢复。旧的待处理讨论回复不再采用，已创建的执行计划继续保留。${unsent}`, {title:'删除目标', danger:true})) return;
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
    await load(saved.id,{discardDraft:true});
    status(deleted ? '目标已删除，可以在本页恢复。' : '目标已恢复。');
  }
  $('goal-check-deletion').onclick = () => run(async () => {
    if (!pendingDeletion) return;
    const target = pendingDeletion;
    const result = await api(`/${encodeURIComponent(target.id)}`);
    const draft = result?.draft;
    if (draft?.id !== target.id || typeof draft.deleted !== 'boolean' || !Number.isSafeInteger(draft.revision)) {
      throw new Error('未能读取有效的目标状态，请稍后再次核对；无需重复提交删除或恢复。');
    }
    pendingDeletion = null;
    $('goal-check-deletion').hidden = true;
    $('goal-deletion-state').textContent = `已读取“${target.title}”的当前状态：${draft.deleted ? '已删除，可以在本页恢复。' : '未删除。'}没有待确认的删除审批。${current?.id === draft.id ? ' 当前详情保留原有内容；请先复制未保存的编辑，再重新加载已保存版本。' : ''}`;
    status('目标状态核对完成，未重复提交任何操作。');
  });
  async function load(id, {preserveEdits = false, discardDraft = false} = {}) {
    clearTimeout(replyTimer);
    const latest = await api(`/${encodeURIComponent(id)}`);
    if (preserveEdits && (dirty || current?.id !== id)) { scheduleReplies(); return; }
    if (current?.id !== latest.draft.id || latest.draft.deleted) desktop.close(discussionWindow);
    if(current?.id!==latest.draft.id){
      clearComposers();
      replyPolls = 0;
      const last=latest.managerChat.turns.at(-1);
      managerFileIds=new Set(last?.executionId?[]:last?.imageIds||[]);
      resetAdviceHistory();
      $('goal-manager-status').textContent='';
    } else if (discardDraft) {
      draftImages.clear();
    }
    data = latest; current = data.draft; dirty = false;
    const detail=$('goal-detail');
    detail.hidden = false;
    updateGoalLocation(current.id,current.title);
    $('goal-title').value = current.title; $('goal-body').value = current.content.body;
    $('goal-direct-tasks').href='/ui/tasks?goalId='+encodeURIComponent(current.id);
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
    discussionWindow.querySelectorAll('input,textarea,select,button').forEach(el => { el.disabled = current.deleted; });
    $('goal-restore').disabled = false; $('goal-reload').disabled = false;
    $('goal-back').disabled = false;
    $('goal-messages').replaceChildren();
    current.content.messages.forEach(m => {
      const box = node('div', null, 'goal-message'); box.append(node('strong', `${m.role}${m.stale ? ' · Older goal context' : ''}`), node('p',m.text));
      for(const file of m.imageIds||[])box.append(attachmentPreview(file));
      $('goal-messages').append(box);
    });
    renderManagerChat();
    if (!preserveEdits) {
      $('goal-sources').replaceChildren(); selectedSources.forEach(id => sourceChoice({id, preview:'Selected project source'}));
      renderFiles(); renderVersions();
    }
    scheduleReplies();
  }
  function scheduleReplies() {
    clearTimeout(replyTimer);
    if (!current || current.deleted || !data.requests.length || replyPolls >= 40) return;
    const id = current.id;
    replyTimer = setTimeout(async () => {
      if (current?.id !== id) return;
      if (busy || dirty) { scheduleReplies(); return; }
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
    if(!wasDirty&&progress)renderProgress();
    $('goal-manager-compose').hidden=current.deleted||Boolean(data.managerChat.secretaryExecution);
  }));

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
        knowledgeIds:[...selectedSources],images});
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
      if(a.status==='TEXT_EXTRACTED'){const label=node('label');const check=document.createElement('input');check.type='checkbox';check.value=a.id;check.dataset.shareFile='true';label.append(check,document.createTextNode(' Include this extracted text in my next message'));box.append(label);}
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
    list.append(node('p',text('Share saved images with the manager')));
    for(const file of available){
      const label=node('label'),check=document.createElement('input');
      check.type='checkbox';check.checked=managerFileIds.has(file.id);
      check.onchange=()=>check.checked?managerFileIds.add(file.id):managerFileIds.delete(file.id);
      const name=node('span',file.filename);name.dataset.i18nSkip='';
      label.append(check,name);list.append(label,attachmentPreview(file.id));
    }
  }
  function renderManagerChat() {
    loadProgress();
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
    $('goal-manager-compose').hidden=current.deleted;
    log.scrollTop=log.scrollHeight;
  }
  $('goal-manager-review').onclick=()=>run(async()=>{
    const input=$('goal-manager-message'), note=input.value.trim();
    const hasImages=draftImages.has()||managerImages.has()||managerFileIds.size>0;
    if(!$('goal-body').value.trim()&&(!hasImages||note)) {
      if(!note){input.focus();throw new Error(text('Describe your wish before asking the manager.'));}
      $('goal-body').value=note;
      if(current.revision===0&&$('goal-title').value==='New goal')
        $('goal-title').value=note.split(/\r?\n/,1)[0].slice(0,160);
      dirty=true;
    }
    const chat=data.managerChat;
    if(!dirty&&!note&&!hasImages&&chat.question&&chat.question.answer==null) {
      input.focus();throw new Error(text('Answer the manager’s question to continue.'));
    }
    if(dirty||draftImages.has())await saveWish();
    const {id,revision}=current;
    const controls=[$('goal-title'),$('goal-body'),input,$('goal-manager-review'),
      ...$('goal-manager-files').querySelectorAll('input')];
    controls.forEach(el=>el.disabled=true);
    try {
      status('Waiting for the manager’s reply…');
      const turn=await api(`/${encodeURIComponent(id)}/manager-chat`,{revision,message:note||(hasImages?'':current.content.body),
        images:await managerImages.images(),imageIds:[...managerFileIds],
        language:window.aiwI18n?.locale});
      managerImages.clear();managerFileIds=new Set(turn.imageIds);input.value='';
      await load(id);
      if($('goal-manager-history').open)loadAdviceHistory(0);
      status('');
      if(!$('goal-manager-compose').hidden)input.focus();
    } catch(error) {
      if(!error.httpStatus||error.httpStatus>=500)
        error.message+=' '+text('Reload the saved wish to check whether the reply was recorded.');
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
      if(v.planId){const link=node('a',text('View employee task'),'btn ghost');link.href='/ui/tasks?execution='+encodeURIComponent(v.planId);box.append(link);}
      else if(v.editor?.workflowGenerationId){
        const link=node('a',text('View employee task'),'btn ghost');
        link.href=v.editor.workflowGenerationId?'/ui/tasks?execution='+encodeURIComponent(v.editor.workflowGenerationId):'/ui/tasks';
        box.append(link);
      }
      $('goal-versions').append(box);
    });
  }
  window.addEventListener('aiw:locale-changed',()=>{renderProgress();});
  window.addEventListener('aiw:i18n-ready',()=>{renderProgress();},{once:true});
  run(async () => {
    const goal = new URLSearchParams(location.search).get('goal');
    if (goal) await load(goal);
  });
})();
