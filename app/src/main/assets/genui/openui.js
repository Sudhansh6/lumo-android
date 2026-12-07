// OpenUI cards: loads the vendored lang-core once (served by the locked WebView's interceptor, so V8 caches it), mounts
// the program from `.ou-mount` through openui-host.js, and edits typed values in place: airports (nearby first, then
// search) and people come from Lumo.options, a date is a month calendar, a time is a window of half-hour slots, a
// choice lists its options, a count steps. The page reports its height so native sizes the card to it.
(function(){
  var mountEl = document.querySelector('.ou-mount');
  if (!window.Lumo || !mountEl) return;
  var open = null, sent = -1, card = null;
  function call(id, payload){ window.Lumo.action(id, JSON.stringify(payload)); }
  var vendor = document.createElement('script');
  vendor.src = 'https://lumo.local/genui/vendor/openui-lang-core-1.2.1.js';
  vendor.onload = function(){
    card = window.LumoOpenUI.mount(window.OpenUILang, mountEl, JSON.parse(mountEl.dataset.state || '{}'), {
      query: function(id, tool, args){ call('ui.query', {id: id, tool: tool, args: args}); },
      open: function(url){ call('ui.open', {url: url}); },
      ask: function(text){ call('ui.ask', {text: text}); }
    });
    window.LumoOpenUI.answer = card.answer;
    card.update(mountEl.dataset.program, true);
  };
  document.head.appendChild(vendor);
  var HINT = {airport: 'Airport or city', person: 'Name', place: 'Place'};

  function el(tag, cls, text){ var e = document.createElement(tag); if (cls) e.className = cls; if (text != null) e.textContent = text; return e; }
  function pad(n){ return (n < 10 ? '0' : '') + n; }
  function iso(d){ return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()); }
  function send(name, value){ card.set(name, value); }

  function measure(){
    if (!document.querySelector('.ou')) return;
    document.documentElement.classList.add('ou-page');
    var h = Math.ceil(document.body.getBoundingClientRect().height);
    if (h !== sent) { sent = h; call('ui.height', {h: h}); }
  }
  new ResizeObserver(measure).observe(document.body);
  measure();

  function close(){
    if (!open) return;
    open.panel.remove();
    open.field.setAttribute('aria-expanded', 'false');
    open = null;
  }

  function rows(list, items, value, pick){
    list.textContent = '';
    items.forEach(function(item){
      var b = el('button', 'ou-pick' + (item.value === value ? ' on' : ''));
      b.appendChild(el('span', 'ou-pick-title', item.title));
      if (item.detail) b.appendChild(el('span', 'ou-pick-sub', item.detail));
      b.addEventListener('click', function(){ pick(item.value); });
      list.appendChild(b);
    });
  }

  function search(panel, type, value, pick){
    var head = el('p', 'ou-hint'), list = el('div', 'ou-list'), input = el('input', 'ou-search');
    input.type = 'search';
    input.placeholder = HINT[type] || 'Search';
    input.setAttribute('enterkeyhint', 'done');
    function fill(){
      var q = input.value.trim(), items = JSON.parse(window.Lumo.options(type, q, value) || '[]');
      if (q && type !== 'airport') items.unshift({value: q, title: q});
      head.textContent = !q && type === 'airport' && items.length ? 'Near ' + value : '';
      head.hidden = !head.textContent;
      rows(list, items, value, pick);
    }
    input.addEventListener('input', fill);
    input.addEventListener('keydown', function(e){ if (e.key === 'Enter') input.blur(); });
    panel.appendChild(head); panel.appendChild(list); panel.appendChild(input);
    fill();
  }

  function calendar(panel, value, pick){
    var m = /^(\d{4})-(\d\d)-(\d\d)$/.exec(value), now = new Date();
    var today = new Date(now.getFullYear(), now.getMonth(), now.getDate()), first = new Date(today.getFullYear(), today.getMonth(), 1);
    var shown = m ? new Date(Number(m[1]), Number(m[2]) - 1, 1) : first;
    var head = el('div', 'ou-cal-head'), title = el('span', 'ou-cal-title'), grid = el('div', 'ou-cal');
    var prev = el('button', 'ou-icon'), next = el('button', 'ou-icon');
    prev.appendChild(el('i', 'glyph g-back')); prev.setAttribute('aria-label', 'Previous month');
    next.appendChild(el('i', 'glyph g-chevron')); next.setAttribute('aria-label', 'Next month');
    head.appendChild(title); head.appendChild(prev); head.appendChild(next);
    function draw(){
      title.textContent = shown.toLocaleDateString(undefined, {month: 'long', year: 'numeric'});
      prev.disabled = shown <= first;
      grid.textContent = '';
      for (var w = 0; w < 7; w++) grid.appendChild(el('span', 'ou-wd', new Date(2024, 0, 1 + w).toLocaleDateString(undefined, {weekday: 'narrow'})));
      for (var lead = (shown.getDay() + 6) % 7; lead > 0; lead--) grid.appendChild(el('span'));
      var days = new Date(shown.getFullYear(), shown.getMonth() + 1, 0).getDate();
      for (var d = 1; d <= days; d++) (function(day){
        var v = iso(day), cell = el('button', 'ou-day' + (v === value ? ' on' : '') + (v === iso(today) ? ' today' : ''), String(day.getDate()));
        cell.disabled = day < today;
        cell.addEventListener('click', function(){ pick(v); });
        grid.appendChild(cell);
      })(new Date(shown.getFullYear(), shown.getMonth(), d));
    }
    prev.addEventListener('click', function(){ shown = new Date(shown.getFullYear(), shown.getMonth() - 1, 1); draw(); });
    next.addEventListener('click', function(){ shown = new Date(shown.getFullYear(), shown.getMonth() + 1, 1); draw(); });
    panel.appendChild(head); panel.appendChild(grid);
    draw();
  }

  function times(panel, value, pick){
    var m = /^(\d\d):(\d\d)$/.exec(value), at = m ? Number(m[1]) * 60 + Number(m[2]) : 9 * 60, span = 6 * 60, end = 24 * 60;
    var start = Math.max(0, Math.min(Math.floor(at / 30) * 30 - 150, end - span));
    var grid = el('div', 'ou-times'), nav = el('div', 'ou-nav'), earlier = el('button', 'ou-plain', 'Earlier'), later = el('button', 'ou-plain', 'Later');
    function draw(){
      grid.textContent = '';
      for (var t = start; t < start + span; t += 30) (function(v){
        var b = el('button', 'ou-slot' + (v === value ? ' on' : ''), v);
        b.addEventListener('click', function(){ pick(v); });
        grid.appendChild(b);
      })(pad(Math.floor(t / 60)) + ':' + pad(t % 60));
      earlier.disabled = start === 0;
      later.disabled = start + span >= end;
    }
    earlier.addEventListener('click', function(){ start = Math.max(0, start - span); draw(); });
    later.addEventListener('click', function(){ start = Math.min(end - span, start + span); draw(); });
    nav.appendChild(earlier); nav.appendChild(later);
    panel.appendChild(grid); panel.appendChild(nav);
    draw();
  }

  function edit(field){
    var type = field.dataset.type, value = field.dataset.value || '', panel = el('div', 'ou-edit');
    function pick(v){ close(); if (v !== value) send(field.dataset.uiField, v); }
    if (type === 'date') calendar(panel, value, pick);
    else if (type === 'time') times(panel, value, pick);
    else if (type === 'choice') {
      var list = el('div', 'ou-list');
      rows(list, JSON.parse(field.dataset.options || '[]').map(function(o){ return {value: o, title: o}; }), value, pick);
      panel.appendChild(list);
    } else search(panel, type, value, pick);
    field.setAttribute('aria-expanded', 'true');
    (field.closest('.ou-line') || field).after(panel);
    open = {field: field, panel: panel};
  }

  document.addEventListener('click', function(event){
    var step = event.target.closest('[data-ui-step]');
    if (step) {
      var count = step.closest('[data-ui-field]'), v = Number(count.dataset.value) + Number(step.dataset.uiStep);
      if (v >= Number(count.dataset.min) && v <= Number(count.dataset.max)) send(count.dataset.uiField, v);
      return;
    }
    var field = event.target.closest('button[data-ui-field]');
    if (!field) return;
    if (open && !open.panel.isConnected) open = null; // the card re-rendered underneath
    var same = open && open.field === field;
    close();
    if (!same) edit(field);
  });
})();
