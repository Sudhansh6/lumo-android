// Lumo's OpenUI host runtime: the official @openuidev/lang-core (vendor/openui-lang-core-1.2.1.js, unmodified) parses
// and evaluates the program; this file defines Lumo's component library and draws lang-core's element tree as token
// HTML (openui.css), like lang-core's React and Vue renderers do for theirs. Native owns only tools, links and Ask:
// a Query calls `ui.query` and native answers through LumoOpenUI.answer. Every string is escaped; the model never
// writes HTML. At a glance: one AI dot (the first Title) and one primary Button (the first).
(function(root){
  var FIELD_TYPES = ['airport', 'date', 'time', 'person', 'place', 'count', 'choice'];

  /** The component library, shared with app/openui/prompt.cjs, which generates the model's prompt from it. */
  function library(L){
    var z = L.z;
    function reactive(schema){ L.markReactive(schema); return schema; }
    function C(name, props, description){ return L.defineComponent({name: name, props: z.object(props), description: description, component: name}); }
    var Field = C('Field', {type: z.enum(FIELD_TYPES), value: reactive(z.union([z.string(), z.number()])), options: z.array(z.union([z.string(), z.number()])).optional()},
      'A value the user edits in place: airport IATA code, date YYYY-MM-DD, time HH:mm, count options [min, max], choice options. Set its $variable: $n = 2.');
    var Row = C('Row', {title: z.string(), detail: z.string().optional(), trailing: z.string().optional(), action: z.any().optional()},
      'One row: a title, an optional detail line, an optional trailing value such as a price, and an optional action.');
    return L.createLibrary({root: 'Stack', components: [
      C('Stack', {children: z.array(z.any())}, 'The root: a vertical list of the parts below.'),
      C('Title', {parts: z.array(z.union([z.string(), Field.ref]))}, 'One heading line of text and Fields.'),
      C('Text', {text: z.string()}, 'One short sentence.'),
      C('Group', {rows: z.array(Row.ref)}, 'An inset list of at most 8 rows.'),
      Row, Field,
      C('Button', {label: z.string(), action: z.any()}, 'A labelled action; the first one is the primary. Display and ask only: never send, book or pay.')
    ]});
  }

  function esc(s){ return String(s).replace(/[&<>"']/g, function(c){ return {'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]; }); }
  function text(v){ return v == null ? '' : typeof v === 'object' ? '' : String(v); }

  /** Dates are stored as YYYY-MM-DD and shown as "Sat 12 Dec"; everything else as written. */
  function label(type, value){
    var m = type === 'date' && /^(\d{4})-(\d\d)-(\d\d)$/.exec(text(value));
    if (!m) return text(value);
    var d = new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]));
    return d.toLocaleDateString(undefined, {weekday: 'short'}) + ' ' + d.getDate() + ' ' + d.toLocaleDateString(undefined, {month: 'short'});
  }

  /** Draws one evaluated tree; returns the HTML and the action plans its buttons index into. */
  function render(tree, store, busy){
    var out = [], actions = [], dot = true, primary = true;
    function act(plan){ if (!plan || !plan.steps) return ''; actions.push(plan); return ' data-ou-act="' + (actions.length - 1) + '"'; }
    function field(n){
      var p = n.props, bind = p.value && p.value.__reactive === 'assign' ? p.value.target : null;
      var value = bind ? store.get(bind) : p.value, shown = esc(label(p.type, value));
      if (!bind || FIELD_TYPES.indexOf(p.type) < 0) return '<span class="ou-value">' + shown + '</span>';
      var data = ' data-ui-field="' + esc(bind) + '" data-type="' + esc(p.type) + '" data-value="';
      if (p.type === 'count') {
        // A count whose $variable holds no number (the model never declared it) starts at its minimum, so it shows and steps.
        var range = (p.options || []).map(Number), min = range.length > 1 ? range[0] : 1, n = text(value) === '' ? NaN : Number(value);
        if (isNaN(n)) n = min;
        return '<span class="ou-count"' + data + n + '" data-min="' + min + '" data-max="' + (range.length > 1 ? range[1] : 9) + '">' +
          '<button data-ui-step="-1" aria-label="Fewer">−</button><span>' + n + '</span><button data-ui-step="1" aria-label="More">+</button></span>';
      }
      data += esc(text(value)) + '"';
      var list = p.options ? ' data-options="' + esc(JSON.stringify(p.options.map(text))) + '"' : '';
      var glyph = p.type === 'date' ? 'g-event' : p.type === 'time' ? 'g-schedule' : 'g-chevron ou-down';
      return '<button class="ou-field"' + data + list + ' aria-expanded="false"><span class="ou-chip">' + shown + '<i class="glyph ' + glyph + '"></i></span></button>';
    }
    function inline(v){
      if (Array.isArray(v)) v.forEach(inline);
      else if (v && v.type === 'element') { if (v.typeName === 'Field') out.push(field(v)); }
      else if (v != null) out.push('<span>' + esc(text(v)) + '</span>');
    }
    function block(v){
      if (Array.isArray(v)) return v.forEach(block);
      if (v == null) return;
      if (v.type !== 'element') return out.push('<p class="ou-text">' + esc(text(v)) + '</p>');
      var p = v.props;
      switch (v.typeName) {
        case 'Stack': out.push('<div class="ou-stack">'); block(p.children); out.push('</div>'); break;
        case 'Title': case 'Field':
          out.push('<div class="ou-line">');
          if (v.typeName === 'Title' && dot) { out.push('<span class="ai-dot" aria-hidden="true"></span>'); dot = false; }
          inline(v.typeName === 'Title' ? p.parts : v);
          out.push('</div>'); break;
        case 'Text': out.push('<p class="ou-text">' + esc(text(p.text)) + '</p>'); break;
        case 'Group':
          var rows = (p.rows || []).filter(function(r){ return r && r.typeName === 'Row'; });
          if (rows.length) { out.push('<div class="ou-group">'); rows.forEach(block); out.push('</div>'); }
          break;
        case 'Row':
          var tag = p.action && p.action.steps ? 'button' : 'div';
          out.push('<' + tag + ' class="ou-row"' + act(p.action) + '><span class="ou-row-text"><span class="ou-row-title">' + esc(text(p.title)) + '</span>');
          if (text(p.detail)) out.push('<span class="ou-row-sub">' + esc(text(p.detail)) + '</span>');
          out.push('</span>');
          if (text(p.trailing)) out.push('<span class="ou-row-trail">' + esc(text(p.trailing)) + '</span>');
          out.push('</' + tag + '>'); break;
        case 'Button':
          out.push('<button class="' + (primary ? 'ou-primary' : 'ou-secondary') + '"' + act(p.action) + '>' + esc(text(p.label)) + '</button>');
          primary = false; break;
      }
    }
    block(tree);
    return {html: out.length ? '<div class="ou"' + (busy ? ' aria-busy="true"' : '') + '>' + out.join('') + '</div>' : '', actions: actions};
  }

  /**
   * One card on lang-core's streaming parser: [update] takes the program text so far (a reply still streaming, or
   * whole with complete=true) and redraws; state lives in lang-core's store, queries run through its query manager.
   * [persisted] fills `$values` over the defaults; [native] is the bridge: query(callId, tool, args), open(url), ask(text).
   */
  function mount(L, el, persisted, native){
    var lib = library(L), parser = L.createStreamingParser(lib.toJSONSchema(), 'Stack'), result = null, done = false;
    var store = L.createStore(), pending = {}, calls = 0, actions = [];
    var queries = L.createQueryManager({callTool: function(tool, args){
      return new Promise(function(resolve){ var id = ++calls; pending[id] = resolve; native.query(id, tool, args); });
    }});
    // While a query reloads (an edited value), show its defaults, never the previous result: an old fare must not
    // sit under a new route. lang-core itself keeps the stale result until the new one arrives.
    function loading(n){ var q = result.queryStatements.filter(function(q){ return q.statementId === n; })[0]; return q && q.defaultsAST ? L.evaluate(q.defaultsAST, ctx) : null; }
    var ctx = {getState: function(n){ return store.get(n); }, resolveRef: function(n){ return queries.isLoading(n) ? loading(n) : queries.getResult(n); }};
    function draw(){
      if (!result) return;
      if (done) queries.evaluateStatements(result.queryStatements, ctx); // never run a tool on half-streamed arguments
      var page = render(L.evaluateRoot(result, {ctx: ctx, library: lib, store: store}), store, queries.isAnyLoading());
      actions = page.actions;
      el.innerHTML = page.html;
    }
    function run(plan){
      plan.steps.forEach(function(s){
        if (s.type === 'set') store.set(s.target, L.evaluate(s.valueAST, ctx));
        else if (s.type === 'reset') s.targets.forEach(function(t){ store.set(t, result.stateDeclarations[t]); });
        else if (s.type === 'run') queries.invalidate([s.statementId]);
        else if (s.type === 'open_url') native.open(s.url);
        else if (s.type === 'continue_conversation') native.ask(s.message);
      });
    }
    el.addEventListener('click', function(e){ var b = e.target.closest('[data-ou-act]'); if (b) run(actions[Number(b.dataset.ouAct)]); });
    store.subscribe(draw);
    queries.subscribe(draw);
    queries.activate();
    return {
      update: function(text, complete){ done = !!complete; result = parser.set(text, done); store.initialize(result.stateDeclarations, persisted); draw(); },
      set: function(name, value){ store.set(name, value); },
      answer: function(id, value){ var r = pending[id]; delete pending[id]; if (r) r(value); }
    };
  }

  root.LumoOpenUI = {library: library, render: render, mount: mount};
})(this);
