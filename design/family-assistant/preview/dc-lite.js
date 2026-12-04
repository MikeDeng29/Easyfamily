/*
 * dc-lite.js — 本地预览用的轻量运行时，用来渲染 ../project/*.dc.html 设计稿。
 * 支持：{{ path }} 取值、<sc-for>、<sc-if>、onClick 等事件、setState 重渲染、
 * <helmet> 里的样式和字体、画板之间的 <a href="X.dc.html"> 跳转。
 * 用法：frame.html?f=Main.dc.html（必须通过 http 服务打开，file:// 下 fetch 会失败）。
 */
(async function () {
  const params = new URLSearchParams(location.search);
  const file = params.get('f') || 'Main.dc.html';
  const root = document.getElementById('root');

  let text;
  try {
    const res = await fetch('../project/' + encodeURIComponent(file));
    if (!res.ok) throw new Error(res.status + ' ' + res.statusText);
    text = await res.text();
  } catch (err) {
    root.textContent = '无法读取 ' + file + '：' + err.message + '（请用 http 服务打开，见 README）';
    return;
  }

  const doc = new DOMParser().parseFromString(text, 'text/html');
  document.title = doc.title || file;
  const xdc = doc.querySelector('x-dc');
  if (!xdc) { root.textContent = file + ' 里没有 <x-dc>'; return; }

  // <helmet>：样式、字体放进本页 <head>
  const helmet = xdc.querySelector('helmet');
  if (helmet) {
    for (const n of Array.from(helmet.children)) document.head.appendChild(document.importNode(n, true));
    helmet.remove();
  }

  // 逻辑类
  const script = doc.querySelector('script[data-dc-script]');
  let propsDef = {};
  try { propsDef = JSON.parse((script && script.getAttribute('data-props')) || '{}'); } catch (e) { /* 忽略 */ }
  const props = {};
  for (const k of Object.keys(propsDef)) {
    if (k[0] !== '$' && propsDef[k] && 'default' in propsDef[k]) props[k] = propsDef[k].default;
  }
  for (const [k, v] of params) {
    if (k === 'f') continue;
    props[k] = v === 'true' ? true : v === 'false' ? false : v;
  }

  let pending = false;
  const schedule = () => { if (!pending) { pending = true; queueMicrotask(draw); } };
  class DCLogic {
    constructor(p) { this.props = p || {}; this.state = {}; }
    setState(patch, cb) {
      const next = typeof patch === 'function' ? patch(this.state, this.props) : patch;
      this.state = Object.assign({}, this.state, next);
      schedule();
      if (cb) queueMicrotask(cb);
    }
    forceUpdate() { schedule(); }
    renderVals() { return {}; }
  }
  let Component = DCLogic;
  if (script && script.textContent.trim()) {
    // eslint-disable-next-line no-new-func
    Component = new Function('DCLogic', script.textContent + '\n;return Component;')(DCLogic);
  }
  const inst = new Component(props);

  // 模板求值
  const WHOLE = /^\s*\{\{([^}]+)\}\}\s*$/;
  const HOLE = /\{\{([^}]+)\}\}/g;
  function lookup(path, scope) {
    path = path.trim();
    if (path === 'true') return true;
    if (path === 'false') return false;
    if (path === 'null') return null;
    if (/^-?\d+(\.\d+)?$/.test(path)) return Number(path);
    if (/^(['"]).*\1$/.test(path)) return path.slice(1, -1);
    let v = scope;
    for (const part of path.split('.')) { if (v == null) return undefined; v = v[part]; }
    return v;
  }
  const interp = (s, scope) => s.replace(HOLE, (_, p) => { const v = lookup(p, scope); return v == null ? '' : String(v); });
  const HTML_NS = 'http://www.w3.org/1999/xhtml';

  function render(node, scope, out) {
    if (node.nodeType === 3) { out.appendChild(document.createTextNode(interp(node.nodeValue, scope))); return; }
    if (node.nodeType !== 1) return;
    const tag = node.localName;
    if (tag === 'helmet' || tag === 'script') return;
    if (tag === 'sc-for') {
      const m = (node.getAttribute('list') || '').match(WHOLE);
      const list = (m && lookup(m[1], scope)) || [];
      const as = node.getAttribute('as') || 'item';
      Array.from(list).forEach((it, i) => {
        const s = Object.create(scope); s[as] = it; s.$index = i;
        for (const c of node.childNodes) render(c, s, out);
      });
      return;
    }
    if (tag === 'sc-if') {
      const m = (node.getAttribute('value') || '').match(WHOLE);
      if (m && lookup(m[1], scope)) for (const c of node.childNodes) render(c, scope, out);
      return;
    }
    const el = node.namespaceURI === HTML_NS ? document.createElement(tag) : document.createElementNS(node.namespaceURI, node.localName);
    for (const a of Array.from(node.attributes)) {
      const n = a.name, v = a.value;
      if (n.startsWith('hint-')) continue;
      const m = v.match(WHOLE);
      if (/^on[a-z]+$/.test(n)) {
        if (m) { const fn = lookup(m[1], scope); if (typeof fn === 'function') el.addEventListener(n.slice(2), (e) => fn(e)); }
        continue;
      }
      if (m) {
        const val = lookup(m[1], scope);
        if (val === false || val == null) continue;
        el.setAttribute(n, val === true ? '' : String(val));
      } else {
        el.setAttribute(n, interp(v, scope));
      }
    }
    for (const c of node.childNodes) render(c, scope, el);
    out.appendChild(el);
  }

  const template = Array.from(xdc.childNodes);
  let mounted = false;
  function draw() {
    pending = false;
    const vals = inst.renderVals() || {};
    const frag = document.createDocumentFragment();
    for (const n of template) render(n, vals, frag);
    root.replaceChildren(frag);
    if (!mounted) { mounted = true; if (inst.componentDidMount) inst.componentDidMount(); }
  }
  draw();

  // 画板之间的跳转
  document.addEventListener('click', (e) => {
    const a = e.target.closest && e.target.closest('a[href]');
    if (!a) return;
    const href = a.getAttribute('href');
    if (href === '#' || href === '') { e.preventDefault(); return; }
    if (/\.dc\.html$/.test(href)) {
      e.preventDefault();
      const next = href.replace(/^\.?\//, '');
      location.search = '?f=' + encodeURIComponent(next);
    }
  });
})();
