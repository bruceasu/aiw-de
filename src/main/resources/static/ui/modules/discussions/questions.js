(() => {
  'use strict';
  const host=document.getElementById('question-detail');
  const id=new URLSearchParams(location.search).get('questionId');
  if(!host||!id)return;

  const csrf=document.querySelector('meta[name="csrf-token"]').content;
  const canReply=document.querySelector('meta[name="question-can-operate"]').content==='true';
  const states={OPEN:'等待回答',ANSWERED:'已回答，等待接续',APPLIED:'已接续',SUPERSEDED:'问题已失效'};
  let busy=false,pending=null;
  const status=node('p','','question-feedback');
  status.setAttribute('role','status');
  function node(tag,text,cls){
    const element=document.createElement(tag);
    if(text)element.textContent=text;
    if(cls)element.className=cls;
    return element;
  }
  function feedback(message,error=false){
    status.textContent=message;
    status.hidden=!message;
    status.dataset.tone=error?'error':'info';
  }
  async function request(route,body){
    const response=await fetch('/api/r1/authority/questions/'+route,{
      method:'POST',credentials:'same-origin',
      headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},body:JSON.stringify(body)
    });
    if(response.redirected)throw new Error('请重新登录，再查看这个问题。');
    if(!response.ok){
      const error=new Error(response.status===403?'当前账号无权处理这个问题。'
        :response.status===409?'问题状态已变化，请刷新核对。':'暂时无法读取或提交问题。');
      error.definitive=response.status<500;
      throw error;
    }
    const result=await response.json();
    if(result.questionId!==id)throw new Error('收到的记录与当前问题不一致，请刷新核对。');
    return result;
  }
  function paragraph(title,text){
    if(text)host.append(node('h3',title),node('p',text,'question-text'));
  }
  function taskLink(title,value){
    if(!value)return;
    const link=node('a',title);
    link.href='/ui/tasks?task='+encodeURIComponent(value);
    const row=node('p');
    row.append(link);
    host.append(row);
  }
  function render(question){
    host.replaceChildren(status,node('span',states[question.state]||question.state,'badge'),node('h2',question.question));
    paragraph('背景',question.context);
    paragraph('回答要求',question.answerRequirements);
    taskLink('查看原任务',question.source.taskId);
    if(question.answer){
      paragraph('已提交的回答',question.answer.rawAnswer);
      if(question.answer.images?.length)host.append(window.aiwImageList(question.answer.images));
    }
    taskLink('查看接续任务',question.successorTaskId);
    if(question.state==='ANSWERED'&&question.blockedReason)
      paragraph('等待接续',question.blockedReason==='SOURCE_CHANGED'?'任务依据已变化，请查看原任务。':'任务正在等待前置条件或执行确认。');
    if(canReply&&(question.state==='OPEN'||question.state==='ANSWERED'&&question.answer?.delegated))
      renderReply(question);
  }
  function renderReply(question){
    const form=node('form'),field=node('label','回答','field'),input=node('textarea');
    input.rows=5;
    input.maxLength=8000;
    field.append(input);
    const actions=node('div','','question-actions'),submit=node('button','提交回答','btn primary');
    const refresh=node('button','刷新状态','btn ghost');
    refresh.type='button';
    actions.append(submit,refresh);
    form.append(field);
    const images=window.aiwImageInput(input);
    for(const option of question.options||[]){
      const button=node('button',option,'btn ghost');
      button.type='button';
      button.onclick=()=>{input.value=option;input.focus();};
      actions.prepend(button);
    }
    let reason;
    if(question.answer?.delegated){
      const reasonField=node('label','覆盖原回答的原因','field');
      reason=node('input');
      reason.required=true;
      reason.maxLength=2000;
      reasonField.append(reason);
      form.append(reasonField);
    }
    form.append(actions);
    host.append(form);

    refresh.onclick=async()=>{
      if(busy)return;
      busy=true;
      try{
        const latest=await request('read',{questionId:id});
        if(!pending||latest.answer?.messageId===pending.messageId
            ||latest.requestVersion!==question.requestVersion||latest.answerRevision!==question.answerRevision){
          pending=null;
          feedback('');
          render(latest);
        } else feedback('暂未找到原回执，可以重试同一份回答。');
      }catch(error){feedback(error.message,true);}
      finally{busy=false;}
    };
    form.onsubmit=async event=>{
      event.preventDefault();
      if(busy)return;
      if(!pending&&!input.value.trim()&&!images.has()){
        feedback('请输入回答或附上图片。',true);
        return;
      }
      busy=true;
      submit.disabled=true;
      try{
        if(!pending){
          const attachments=await images.images();
          pending={questionId:id,requestVersion:question.requestVersion,messageId:crypto.randomUUID(),
            rawAnswer:input.value.trim(),images:attachments,expectedAnswerRevision:question.answerRevision,
            overrideReason:reason?.value.trim()||null};
        }
        const result=await request('reply',pending);
        pending=null;
        images.clear();
        feedback('已提交回答。');
        render(result);
        document.dispatchEvent(new Event('aiw:question-replied'));
      }catch(error){
        if(error.definitive)pending=null;
        feedback(pending?'提交结果待核对。可以刷新状态或重试同一份回答。':error.message,true);
        input.readOnly=Boolean(pending);
        if(reason)reason.readOnly=Boolean(pending);
        submit.textContent=pending?'重试原回答':'提交回答';
      }finally{
        busy=false;
        submit.disabled=false;
      }
    };
  }

  host.replaceChildren(status);
  feedback('正在读取问题…');
  host.hidden=false;
  window.aiwDesktopWindow?.open(host,{title:'问题详情',icon:'questions',canClose:()=>!busy,
    onClose:()=>{
      const url=new URL(location.href);
      url.searchParams.delete('questionId');
      history.replaceState(null,'',url);
      host.hidden=true;
    }});
  request('read',{questionId:id}).then(question=>{
    feedback('');
    render(question);
  }).catch(error=>feedback(error.message,true));
})();
