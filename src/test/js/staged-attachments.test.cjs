const { test } = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');

// Exercise the production handlers with an isolated DOM/bridge and controllable reads.
function client() {
  const nodes = new Map();
  function node() {
    return { children: [], handlers: {}, value: '', hidden: true, dataset: {},
      classList: { add() {}, remove() {} },
      append(...items) { this.children.push(...items); },
      replaceChildren(...items) { this.children = items; },
      setAttribute() {}, focus() {}, querySelectorAll() { return []; },
      addEventListener(type, fn) { (this.handlers[type] ||= []).push(fn); },
      fire(type) { for (const fn of this.handlers[type] || []) fn({ preventDefault() {} }); }
    };
  }
  const get = id => { if (!nodes.has(id)) nodes.set(id, node()); return nodes.get(id); };
  const reads = [], uploads = [], sends = [];
  const context = vm.createContext({
    document: { getElementById: get, createElement: node, addEventListener() {} },
    window: { chatflow: { ready() {}, upload: (...args) => uploads.push(args), send: text => sends.push(text) } },
    FileReader: class { readAsDataURL(file) { reads.push({ reader: this, file }); } },
    setTimeout, clearTimeout, setInterval, clearInterval, console
  });
  const run = code => vm.runInContext(code, context);
  run(fs.readFileSync(path.resolve(__dirname, '../../main/resources/web/messenger.js'), 'utf8'));
  run("showStatus = () => {}; playSendSound = () => {}; setFunctionalIcon = () => {}; selectedId = '1'; window.chatflowReady();");
  const pick = (name = 'document.pdf', size = 20) => {
    get('attachment').files = [{ name, size, type: 'application/pdf' }];
    get('attachment').fire('change');
  };
  const finishRead = (result = 'data:application/pdf;base64,YQ==') => {
    const { reader } = reads.shift(); reader.result = result; reader.onload();
  };
  return { get, run, pick, finishRead, reads, uploads, sends };
}

test('selection waits for Send; repeated submission uploads only once', () => {
  const c = client(); c.pick();
  assert.equal(c.reads.length, 0); assert.equal(c.get('staged-file').hidden, false);
  c.get('composer').fire('submit'); c.get('composer').fire('submit');
  assert.equal(c.reads.length, 1); c.finishRead(); assert.equal(c.uploads.length, 1);
  c.run("attachmentFinished('ok', true)");
  assert.equal(c.get('staged-file').hidden, true);
});
test('text and attachment each use one existing send path', () => {
  const c = client(); c.pick(); c.get('message').value = 'bonjour';
  c.get('composer').fire('submit'); c.get('composer').fire('submit'); c.finishRead();
  assert.deepEqual(c.sends, ['bonjour']); assert.equal(c.uploads.length, 1);
});
test('drafts stay isolated and success clears the original conversation only', () => {
  const c = client(); c.pick('first.pdf'); c.get('composer').fire('submit');
  c.run("selectedId = '2'; renderStagedFile()"); assert.equal(c.get('staged-file').hidden, true);
  c.finishRead(); assert.equal(c.uploads[0][0], '1');
  c.run("attachmentFinished('ok', true)"); c.pick('second.pdf');
  c.run("selectedId = '1'; renderStagedFile()"); assert.equal(c.get('staged-file').hidden, true);
  assert.equal(c.run("staged.get('2').file.name"), 'second.pdf');
});
test('failure retains draft, retry works, removing it invalidates Retry', () => {
  const c = client(); c.pick(); c.get('composer').fire('submit'); c.finishRead();
  c.run("attachmentFinished('failed', false); retryAttachment()"); c.finishRead();
  assert.equal(c.uploads.length, 2);
  c.run("attachmentFinished('failed', false)");
  c.get('staged-file').children.at(-1).fire('click'); c.run('retryAttachment()');
  assert.equal(c.reads.length, 0); assert.equal(c.get('staged-file').hidden, true);
});
test('replacement invalidates failed file and rejected selections keep valid draft', () => {
  const c = client(); c.pick('first.pdf'); c.get('composer').fire('submit'); c.finishRead();
  c.run("attachmentFinished('failed', false)"); c.pick('second.pdf'); c.run('retryAttachment()');
  assert.equal(c.reads.length, 0);
  c.pick('bad.exe'); c.pick('empty.pdf', 0); c.pick('large.pdf', 13 * 1024 * 1024);
  assert.equal(c.run("staged.get('1').file.name"), 'second.pdf');
});
test('read failure can be retried; vocal draft and native sending preserve staged file', () => {
  const c = client(); c.pick(); c.get('composer').fire('submit');
  c.reads.shift().reader.onerror(); assert.equal(c.run('attachmentBusy'), false);
  c.run("voiceState = 'ready'"); c.get('composer').fire('submit'); c.run('retryAttachment()');
  assert.equal(c.reads.length, 0);
  c.run("window.nativeVoiceRecordingSending(); attachmentFinished('voice ok', true)");
  assert.equal(c.run('staged.size'), 1); assert.equal(c.run('failedAttachment'), null);
});
