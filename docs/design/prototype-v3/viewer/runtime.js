/* Skye prototype viewer. Renders the .dc.html boards offline, clickable.
   Open viewer/index.html in any browser. #Main, #MoneyDark, #Body?access=off … */
(function () {
  const BOARDS = window.SKYE_BOARDS; // { Name: source }
  class DCLogic {
    constructor(props) { this.props = props || {}; this.state = {}; }
    setState(s) {
      const next = typeof s === 'function' ? s(this.state, this.props) : s;
      Object.assign(this.state, next);
      schedule();
    }
  }
  const parsed = {};
  function parse(name) {
    if (parsed[name]) return parsed[name];
    const src = BOARDS[name];
    if (!src) throw new Error('No board ' + name);
    const body = src.split('<x-dc>')[1].split('</x-dc>')[0].replace(/<helmet>[\s\S]*?<\/helmet>/, '');
    const m = src.match(/<script type="text\/x-dc"[^>]*>([\s\S]*?)<\/script>/);
    const Comp = new Function('DCLogic', m[1] + '\n;return Component;')(DCLogic);
    const tpl = document.createElement('template');
    tpl.innerHTML = body;
    return (parsed[name] = { Comp, tpl });
  }
  function lookup(expr, scope) {
    expr = expr.trim();
    if (expr === 'true') return true;
    if (expr === 'false') return false;
    if (expr === 'null') return null;
    if (/^-?\d+(\.\d+)?$/.test(expr)) return Number(expr);
    let v = scope;
    for (const k of expr.split('.')) { if (v == null) return undefined; v = v[k]; }
    return v;
  }
  const HOLE = /\{\{([^}]+)\}\}/g;
  function value(str, scope) {
    const whole = str.match(/^\s*\{\{([^}]+)\}\}\s*$/);
    if (whole) return lookup(whole[1], scope);
    return str.replace(HOLE, (_, e) => { const v = lookup(e, scope); return v == null ? '' : String(v); });
  }
  const camel = (s) => s.replace(/-([a-z])/g, (_, c) => c.toUpperCase());
  const instances = {};
  function renderBoard(name, props, path) {
    const { Comp, tpl } = parse(name);
    let inst = instances[path];
    if (!inst || inst.__name !== name) { inst = new Comp(props); inst.__name = name; instances[path] = inst; }
    inst.props = props;
    const vals = inst.renderVals();
    const frag = document.createDocumentFragment();
    walk(tpl.content, frag, vals, path);
    return frag;
  }
  let importCount = 0;
  function walk(src, out, scope, path) {
    for (const n of src.childNodes) {
      if (n.nodeType === 3) { out.appendChild(document.createTextNode(value(n.textContent, scope))); continue; }
      if (n.nodeType !== 1) continue;
      const tag = n.tagName.toLowerCase();
      if (tag === 'sc-if') { if (lookup(n.getAttribute('value').replace(/[{}]/g, ''), scope)) walk(n, out, scope, path); continue; }
      if (tag === 'sc-for') {
        const list = lookup(n.getAttribute('list').replace(/[{}]/g, ''), scope) || [];
        const as = n.getAttribute('as');
        list.forEach((item, i) => walk(n, out, Object.assign(Object.create(scope), { [as]: item }), path + '/' + as + i));
        continue;
      }
      if (tag === 'dc-import') {
        const props = {};
        for (const a of n.attributes) if (a.name !== 'name' && !a.name.startsWith('hint-')) props[camel(a.name)] = value(a.value, scope);
        out.appendChild(renderBoard(n.getAttribute('name'), props, path + '>' + n.getAttribute('name') + (importCount++)));
        continue;
      }
      const el = n.namespaceURI === 'http://www.w3.org/2000/svg' ? document.createElementNS(n.namespaceURI, n.tagName) : document.createElement(tag);
      for (const a of n.attributes) {
        if (/^on[a-z]+$/i.test(a.name)) {
          const fn = value(a.value, scope);
          if (typeof fn === 'function') el.addEventListener(a.name.slice(2).toLowerCase(), (e) => { e.preventDefault(); e.stopPropagation(); fn(e); });
          continue;
        }
        const v = value(a.value, scope);
        if (a.name === 'value' && tag === 'input') el.value = v;
        el.setAttribute(a.name, v == null ? '' : v);
      }
      walk(n, el, scope, path);
      out.appendChild(el);
    }
  }
  let root, current;
  function draw() {
    importCount = 0;
    root.replaceChildren(renderBoard(current.name, current.props, current.name));
  }
  let pending = false;
  function schedule() { if (pending) return; pending = true; queueMicrotask(() => { pending = false; draw(); }); }
  function route() {
    const h = decodeURIComponent(location.hash.slice(1)) || 'Main';
    const [name, q] = h.split('?');
    const props = {};
    new URLSearchParams(q || '').forEach((v, k) => (props[camel(k)] = v));
    for (const k in instances) delete instances[k];
    current = { name: name.replace('.dc.html', ''), props };
    document.title = 'Skye · ' + current.name;
    document.querySelectorAll('#nav a').forEach((a) => a.classList.toggle('on', a.getAttribute('href') === '#' + h));
    draw();
  }
  window.addEventListener('DOMContentLoaded', () => {
    root = document.getElementById('board');
    root.addEventListener('click', (e) => {
      const a = e.target.closest('a[href]');
      if (!a) return;
      const href = a.getAttribute('href');
      if (href.endsWith('.dc.html')) { e.preventDefault(); location.hash = href.replace('.dc.html', ''); }
    });
    const nav = document.getElementById('nav');
    if (nav) nav.innerHTML = Object.keys(BOARDS).filter((b) => b !== 'Frame').map((b) => '<a href="#' + b + '">' + b + '</a>').join('');
    window.addEventListener('hashchange', route);
    route();
  });
})();
