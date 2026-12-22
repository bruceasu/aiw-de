(() => {
  const host=document.getElementById('model-price-repair-review');
  if(!host)return;
  const csrf=document.querySelector('meta[name="csrf-token"]')?.content||'';
  const words=()=>window.aiwI18n?.group('modelPriceReview') ?? {};
  let generation=0;
  const locale=()=>window.aiwI18n?.locale||'en';
  const text=(tag,value,cls)=>{const element=document.createElement(tag);element.textContent=value;if(cls)element.className=cls;return element;};
  const wordsNow=()=>words();
  function block(label,value,open){
    const details=document.createElement('details');details.open=open;
    const summary=text('summary',label);const content=text('pre',value||'');
    details.append(summary,content);return details;
  }
  function renderItem(item,w){
    const card=document.createElement('article');card.className='card';
    card.append(text('h3',item.provider),text('p',w.summary+': '+item.summary,'help'));
    card.append(text('p',w.source+': '+item.sourceUrl,'muted'));
    card.append(text('p',w.observed+': '+new Date(item.pageObservedMs).toLocaleString(locale())));
    card.append(text('p',w.candidateHash+': '+item.candidateSha256,'muted'));
    card.append(text('p',w.pageHash+': '+item.pageSha256,'muted'));
    if(item.previousFailure)card.append(text('p',w.previous+': '+item.previousFailure,'callout warn-callout'));
    card.append(block(w.candidate,item.candidateSource,true),block(w.checks,item.checksSource,false),block(w.page,item.pageContent,true));
    const label=document.createElement('label');const check=document.createElement('input');check.type='checkbox';
    const approveText=document.createElement('span');approveText.textContent=w.approveCheck;label.append(check,approveText);
    const approve=document.createElement('button');approve.type='button';approve.className='btn primary';approve.textContent=w.approve;approve.disabled=true;
    const reject=document.createElement('button');reject.type='button';reject.className='btn ghost';reject.textContent=w.reject;
    const actions=document.createElement('div');actions.className='observations-actions';actions.append(approve,reject);
    const feedback=text('p','', 'muted');
    check.addEventListener('change',()=>{approve.disabled=!check.checked;});
    approve.addEventListener('click',()=>submit(item,'APPROVE',approve,reject,check,feedback,w));
    reject.addEventListener('click',()=>submit(item,'REJECT',approve,reject,check,feedback,w));
    card.append(label,actions,feedback);return card;
  }
  async function submit(item,decision,approve,reject,check,feedback,w){
    approve.disabled=true;reject.disabled=true;feedback.textContent=w.submitting;
    try{
      const response=await fetch('/api/r1/authority/execution-configurations/price-repair-decision',{method:'POST',credentials:'same-origin',headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},body:JSON.stringify({materialId:item.materialId,candidateSha256:item.candidateSha256,pageSha256:item.pageSha256,decision})});
      if(!response.ok){const message=response.status===409?w.stale:w.decisionFailed;feedback.textContent=message;document.getElementById('model-price-review-result').textContent=message;await load();return;}
      feedback.textContent=decision==='APPROVE'?w.approved:w.rejected;
      document.getElementById('model-price-review-result').textContent=feedback.textContent;
      document.getElementById('model-usage-refresh')?.click();
    }catch(error){feedback.textContent=w.decisionFailed;approve.disabled=!check.checked;reject.disabled=false;}
  }
  async function load(){
    const current=++generation;const w=wordsNow();
    document.getElementById('model-price-review-title').textContent=w.title;
    document.getElementById('model-price-review-caption').textContent=w.caption;
    host.setAttribute('aria-busy','true');host.replaceChildren(text('p',w.loading,'empty'));
    try{
      const response=await fetch('/api/r1/authority/execution-configurations/state?kind=model-price-repair-review',{method:'POST',credentials:'same-origin',headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},body:'{}'});
      if(!response.ok)throw new Error('unavailable');const data=await response.json();
      if(data.protocol!=='aiw.model-price-repair-review.v1'||!Array.isArray(data.candidates))throw new Error('invalid');
      if(current!==generation)return;host.replaceChildren();
      if(!data.candidates.length)host.append(text('p',w.empty,'empty'));
      else data.candidates.forEach(item=>host.append(renderItem(item,w)));
    }catch(error){if(current===generation)host.replaceChildren(text('p',w.failed,'empty'));}
    finally{if(current===generation)host.setAttribute('aria-busy','false');}
  }
  window.addEventListener('aiw:locale-changed',load);
  window.addEventListener('pagehide',()=>{generation++;host.replaceChildren();});
  document.getElementById('model-usage-refresh')?.addEventListener('click',load);
  if(window.aiwI18n?.ready)load();
})();
