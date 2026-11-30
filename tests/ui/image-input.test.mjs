import assert from 'node:assert/strict';
import { webcrypto } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { runInNewContext } from 'node:vm';

const source=readFileSync(new URL('../../src/main/resources/static/ui/image-input.js', import.meta.url),'utf8');
class Element extends EventTarget {
  children=[]; style={}; value=''; maxLength=4000; selectionStart=0; selectionEnd=0;
  append(...nodes){this.children.push(...nodes);}
  replaceChildren(...nodes){this.children=nodes;}
  closest(){return null;}
  after(node){this.sibling=node;}
  setAttribute(key,value){this[key]=value;}
  setRangeText(text){this.value=text;}
}
class Reader {
  async readAsDataURL(file){
    this.result='data:'+file.type+';base64,'+Buffer.from(await file.arrayBuffer()).toString('base64');this.onload();
  }
}
test('pasted and selected images retain their bytes, selection and removal state',async()=>{
  const window={},field=new Element();
  runInNewContext(source,{window,document:{createElement:()=>new Element()},URL,crypto:webcrypto,CustomEvent,Event,FileReader:Reader});
  const media=window.aiwImageInput(field);
  const file=new File([Uint8Array.from([255,216,255,224])],'capture.jpg',{type:'image/jpeg'});
  const event=new Event('paste',{cancelable:true});
  event.clipboardData={items:[{kind:'file',getAsFile:()=>file}],getData:()=>'Screenshot'};
  field.dispatchEvent(event);
  assert.equal(event.defaultPrevented,true);
  assert.equal(field.value,'Screenshot');
  const [pasted]=await media.images();
  assert.equal(pasted.base64,'/9j/4A==');
  media.clear();
  assert.equal(media.has(),false);
  const input=field.sibling.children[0].children[1];
  input.files=[file,new File([file],'capture.JPG')];input.onchange();
  const images=await media.images();
  assert.equal(images.length,1);
  const [chosen]=images;
  assert.equal(chosen.mime,'image/jpeg');
  assert.equal(chosen.sha256,pasted.sha256);
  media.restore([chosen]);
  field.sibling.children[1].children[0].onclick();
  assert.equal(media.has(),false);
  input.files=[new File([new Uint8Array(512*1024+1)],'large.png',{type:'image/png'})];input.onchange();
  assert.equal(media.has(),false);
  assert.match(field.sibling.children[2].textContent,/512 KiB/);
});
