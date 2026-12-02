import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { setImmediate } from 'node:timers/promises';
import { runInNewContext } from 'node:vm';

const source = readFileSync(new URL('../../src/main/resources/static/ui/goals.js', import.meta.url), 'utf8');

class Element extends EventTarget {
  value = '';
  dataset = {};
  style = {};
  children = [];
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = nodes; }
  insertRow() { const row = new Element(); this.append(row); return row; }
  insertCell() { const cell = new Element(); this.append(cell); return cell; }
  querySelectorAll() { return []; }
  setAttribute() {}
  focus() {}
  before() {}
  prepend() {}
  replaceWith() {}
}

async function page({attachments = [], requests = []} = {}) {
  const elements = new Map(), posts = [], timers = new Set();
  function get(id) {
    if (!elements.has(id)) elements.set(id, new Element());
    return elements.get(id);
  }
  const state = {failRead:false, confirm:true};
  const window = Object.assign(new EventTarget(), {
    aiwConfirm: () => state.confirm,
    aiwDesktopWindow: {
      has: () => Boolean(state.dialog),
      open: (_, options) => { state.dialog ??= options; },
      close: () => { const dialog = state.dialog; state.dialog = null; dialog.onClose(); }
    },
    aiwImageInput(field) {
      field.images = [];
      return {has:() => field.images.length > 0, clear:() => { field.images = []; }, images:() => field.images};
    }
  });
  const document = {
    getElementById:get, createElement:() => new Element(), createComment:() => new Element(),
    createTextNode:value => value,
    querySelector:() => ({content:'token'})
  };
  const wish = id => ({id, title:id, deleted:false, revision:1, content:{body:'Original', knowledgeIds:[], messages:[]}});
  async function fetch(url, options) {
    const path = new URL(url, 'http://localhost').pathname.slice('/api/r1/goals'.length);
    if (options.method === 'POST') {
      posts.push({path, body:JSON.parse(options.body)});
      const value = path === '' ? wish('second') : path.endsWith('manager-chat') ? {imageIds:[]} : {};
      return response(value);
    }
    if (!path) return response([wish('first'), wish('second')]);
    if (state.failRead) throw new Error('detail unavailable');
    return response({draft:wish(path.slice(1)), attachments, requests, versions:[], managerChat:{turns:[]}});
  }
  function response(value) {
    return {ok:true, headers:{get:() => 'application/json'}, json:async() => value};
  }
  runInNewContext(source, {
    window, document, fetch, URLSearchParams, Event, CustomEvent,
    history:{replaceState() {}}, location:{pathname:'/ui/goals', search:'?goal=first'},
    setTimeout:callback => { timers.add(callback); return callback; },
    clearTimeout:callback => timers.delete(callback)
  });
  await setImmediate();
  assert.equal(get('goal-title').value, 'first');
  return {get, state, posts, timers, window};
}

test('discarding a wish window clears all three image inputs before creating another wish', async () => {
  const {get, state, posts, window} = await page();
  const fields = ['goal-body', 'goal-manager-message', 'goal-message'].map(get);
  for (const field of fields) field.images.push({sha256:'one'});
  state.confirm = false;
  assert.equal(await state.dialog.beforeClose(), false);
  assert.ok(fields.every(field => field.images.length === 1));
  state.confirm = true;
  assert.equal(await state.dialog.beforeClose(), true);
  window.aiwDesktopWindow.close();
  assert.ok(fields.every(field => field.images.length === 0));
  await get('goal-new').onclick();
  assert.equal(posts[0].path, '');
  assert.equal(get('goal-title').value, 'second');
});

test('reloading discards draft edits only after wish details arrive and keeps unsent messages', async () => {
  const {get, state} = await page();
  const body = get('goal-body'), manager = get('goal-manager-message');
  body.value = 'Edited';
  body.dispatchEvent(new Event('input'));
  body.images.push({sha256:'draft'});
  manager.images.push({sha256:'message'});
  state.failRead = true;
  await get('goal-reload').onclick();
  assert.equal(get('goal-status').textContent, 'detail unavailable');
  assert.equal(body.value, 'Edited');
  assert.equal(body.images.length, 1);
  assert.equal(body.readOnly, false);
  state.failRead = false;
  await get('goal-reload').onclick();
  assert.equal(body.value, 'Original');
  assert.equal(body.images.length, 0);
  assert.equal(manager.images.length, 1);
});

test('a pasted draft image selects one matching ready attachment for the manager', async () => {
  const attachments = ['SAVED', 'IMAGE_READY', 'IMAGE_READY'].map((status, index) => ({
    id:'file-' + index, filename:'screenshot.png', sha256:'same', status
  }));
  const {get, posts} = await page({attachments});
  get('goal-body').images.push({sha256:'same'});
  await get('goal-manager-review').onclick();
  assert.deepEqual(posts.map(post => post.path), ['/first/edit', '/first/manager-chat']);
  assert.deepEqual(posts[1].body.imageIds, ['file-1']);
});

test('a new wish can poll for replies after another wish reaches its polling limit', async () => {
  const {get, posts, timers} = await page({requests:['pending']});
  for (let count = 0; count < 40; count++) {
    const [poll] = timers;
    assert.ok(poll);
    timers.delete(poll);
    await poll();
  }
  assert.equal(timers.size, 0);
  await get('goal-new').onclick();
  assert.equal(timers.size, 1);
  await [...timers][0]();
  assert.equal(posts.at(-1).path, '/second/replies/pending');
});
