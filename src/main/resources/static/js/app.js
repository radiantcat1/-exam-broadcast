/* 考场播音控制台 · 前端主逻辑（无框架、无外部依赖，离线可用） */
(function () {
  'use strict';

  const S = {
    screen: 'A',
    status: null, preflight: null,
    schedules: [], collections: [], media: [], states: [], agents: [],
    selectedSchedule: null, selectedState: null, selectedCollection: null,
    eventCursor: 0, events: [], lastPlay: null
  };
  const TITLES = { A: '总览看板', B: '播放日程', C: '科目集合', D: '播音方案', E: '音乐素材', F: '运行日志', G: '考场终端' };

  /* ---------------- 工具 ---------------- */
  const $ = (sel) => document.querySelector(sel);
  const $$ = (sel) => Array.prototype.slice.call(document.querySelectorAll(sel));
  const esc = (v) => String(v == null ? '' : v).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  /* 同时兼容 "15:00:00" 与 "2026-11-25 15:00:00" 两种后端字段 */
  const hhmm = (s) => {
    if (!s) return '—';
    const v = String(s);
    return v.length > 8 ? v.slice(11, 16) : v.slice(0, 5);
  };
  const hhmmss = (s) => s ? String(s).slice(-8) : '—';
  function offsetText(sec) {
    const n = Math.abs(Number(sec) || 0);
    const h = Math.floor(n / 3600), m = Math.floor(n % 3600 / 60), s = n % 60;
    const txt = h ? h + ':' + String(m).padStart(2, '0') + ':' + String(s).padStart(2, '0')
                  : String(m).padStart(2, '0') + ':' + String(s).padStart(2, '0');
    if (!Number(sec)) return '0 · 开考';
    return (Number(sec) < 0 ? 'T-' : 'T+') + txt;
  }
  function timeText(ms) {
    const d = new Date(ms);
    return String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0') + ':' + String(d.getSeconds()).padStart(2, '0');
  }
  function stateBadge(st) {
    if (!st.fired_at) return st.claimed_at
      ? '<span class="badge warn">占位中</span>' : '<span class="badge ac">待触发</span>';
    const map = { success: ['ok', '成功'], failed: ['bad', '失败'], skipped: ['warn', '跳过'], manual: ['ac', '手动'] };
    const b = map[st.result] || ['', st.result || '已处理'];
    return '<span class="badge ' + b[0] + '">' + b[1] + '</span>';
  }
  function toast(msg, type) {
    const el = document.createElement('div');
    el.className = 'toast' + (type ? ' ' + type : '');
    el.textContent = msg;
    $('#toasts').appendChild(el);
    setTimeout(() => el.remove(), 3600);
  }
  function fail(e) { toast((e && e.message) || String(e), 'bad'); }
  function wrap(fn) { return async function () { try { await fn.apply(this, arguments); } catch (e) { fail(e); } }; }

  /* ---------------- 弹窗 ---------------- */
  let dlgOk = null;
  function dialog(title, bodyHtml, onOk, okText) {
    $('#dlg-title').textContent = title;
    $('#dlg-body').innerHTML = bodyHtml;
    $('#dlg-ok').textContent = okText || '确定';
    dlgOk = onOk;
    $('#mask').hidden = false;
    setTimeout(() => { const f = $('#dlg-body input, #dlg-body select'); if (f) f.focus(); }, 30);
  }
  function closeDialog() { $('#mask').hidden = true; dlgOk = null; }
  $('#dlg-close').onclick = closeDialog;
  $('#dlg-cancel').onclick = closeDialog;
  $('#mask').onclick = (e) => { if (e.target === $('#mask')) closeDialog(); };
  $('#dlg-ok').onclick = wrap(async () => {
    if (!dlgOk) return closeDialog();
    const btn = $('#dlg-ok'); btn.disabled = true;
    try {
      const keep = await dlgOk();
      if (keep !== false) closeDialog();
    } finally { btn.disabled = false; }
  });

  /* ---------------- 导航 ---------------- */
  function applyScreen(screen) {
    S.screen = screen;
    $$('.navi').forEach(b => b.classList.toggle('on', b.dataset.screen === screen));
    $$('.screen').forEach(p => p.classList.toggle('on', p.dataset.screen === screen));
    $('#screen-title').textContent = TITLES[screen];
    $('#content').scrollTop = 0;
    renderAll();
    if (screen === 'C') loadNodes();
    if (screen === 'F') loadLogs();
    if (screen === 'G') loadAgents();
  }
  function goto(screen) {
    applyScreen(screen);
    history.replaceState(null, '', '#' + screen);
  }
  $('#nav').onclick = (e) => { const b = e.target.closest('.navi'); if (b) goto(b.dataset.screen); };
  document.addEventListener('click', (e) => { const b = e.target.closest('[data-goto]'); if (b) goto(b.dataset.goto); });
  window.addEventListener('hashchange', () => {
    const k = (location.hash || '#A').slice(1);
    if (TITLES[k] && k !== S.screen) applyScreen(k);
  });
  $('#btn-refresh').onclick = wrap(refreshAll);

  /* ---------------- 数据加载 ---------------- */
  async function refreshAll() {
    const [status, preflight, schedules, collections, media, agents] = await Promise.all([
      Api.status(), Api.preflight(), Api.schedules(), Api.collections(), Api.media(), Api.agents()
    ]);
    S.status = status; S.preflight = preflight;
    S.schedules = schedules || []; S.collections = collections || []; S.media = media || []; S.agents = agents || [];

    if (!S.schedules.some(s => s.id === S.selectedSchedule)) {
      S.selectedSchedule = S.schedules.length ? S.schedules[0].id : null;
      S.selectedState = null;
    }
    if (!S.collections.some(c => c.id === S.selectedCollection)) {
      S.selectedCollection = S.collections.length ? S.collections[0].id : null;
    }
    S.states = S.selectedSchedule ? (await Api.states(S.selectedSchedule)).states || [] : [];
    if (!S.states.some(s => s.id === S.selectedState)) S.selectedState = null;

    renderAll();
  }
  function renderAll() {
    renderHeader(); renderGate();
    if (S.screen === 'A') renderA();
    if (S.screen === 'B') renderB();
    if (S.screen === 'C') renderC();
    if (S.screen === 'D') renderD();
    if (S.screen === 'E') renderE();
    if (S.screen === 'F') renderF();
    if (S.screen === 'G') renderG();
  }

  /* ---------------- 顶栏 / 门禁 ---------------- */
  function renderHeader() {
    const st = S.status || {}, pf = S.preflight || {};
    const run = $('#pill-run'), gate = $('#pill-gate');
    run.className = 'pill ' + (!st.running ? 'bad' : st.paused ? 'warn' : 'ok');
    run.querySelector('span').textContent = !st.running ? '未连接' : st.paused ? '已暂停' : '调度中';
    const ready = !!pf.ready;
    gate.className = 'pill ' + (ready ? 'ok' : 'bad');
    gate.querySelector('span').textContent = ready ? '自检通过' : '自检未过';
    $('#owner-tag').textContent = st.owner || '本机实例';
  }
  function renderGate() {
    const pf = S.preflight || {}, checks = pf.checks || [];
    const ready = !!pf.ready;
    $('#gate-bar').classList.toggle('on', !ready);
    if (!ready) {
      const bad = checks.filter(c => !c.auto_ok).map(c => c.label).join('、');
      $('#gate-reason').textContent = (bad ? '自动检查未过：' + bad + '。' : '请勾选四项人工确认。') + ' 未完成前所有节点不会自动播放。';
    }
    $('#check-list').innerHTML = checks.map(c => {
      const bad = !c.auto_ok;
      return '<div class="check' + (bad ? ' auto-bad' : '') + '">' +
        '<div class="check-top"><input type="checkbox" id="ack-' + esc(c.key) + '" data-key="' + esc(c.key) + '"' + (c.acknowledged ? ' checked' : '') + '>' +
        '<label for="ack-' + esc(c.key) + '">' + esc(c.label) + '</label>' +
        (bad ? '<span class="badge bad">自动检查未过</span>' : '<span class="badge ok">自动检查通过</span>') + '</div>' +
        '<div class="check-detail">' + esc(c.detail) + '</div>' +
        '<div class="check-hint">' + esc(c.hint) + '</div></div>';
    }).join('') || '<div class="empty">正在读取自检项…</div>';
    $('#gate-status').className = 'gate-status' + (ready ? ' ready' : '');
    $('#gate-status').textContent = ready
      ? '四项确认完成，调度已解锁，系统进入待命。'
      : '调度锁定中：' + checks.filter(c => c.acknowledged).length + '/' + checks.length + ' 项已勾选。';
  }
  $('#check-list').onchange = wrap(async (e) => {
    const cb = e.target.closest('input[data-key]'); if (!cb) return;
    await Api.ack(cb.dataset.key, cb.checked);
    await refreshAll();
  });
  $('#btn-gate-reset').onclick = wrap(async () => {
    if (!confirm('确定重新自检？会清除全部勾选并重新锁定调度。')) return;
    await Api.resetPreflight(); await refreshAll(); toast('已重新锁定，请逐项确认', 'ok');
  });

  /* ---------------- A 屏 ---------------- */
  function renderA() {
    const sched = S.schedules.find(s => s.id === S.selectedSchedule);
    const pending = S.states.filter(s => !s.fired_at);
    const done = S.states.filter(s => s.fired_at && s.result === 'success').length;
    const failed = S.states.filter(s => s.fired_at && s.result === 'failed').length;
    const st = S.status || {};
    $('#stat-cards').innerHTML = [
      ['日程总数', S.schedules.length, '已配置 ' + S.collections.length + ' 个科目集合'],
      ['待触发节点', pending.length, sched ? '当前：' + sched.title : '未选择日程'],
      ['已成功播报', done, failed ? '失败 ' + failed + ' 条' : '无失败'],
      ['调度状态', st.paused ? '已暂停' : '运行中', st.owner || '本机实例']
    ].map(x => '<div class="stat"><div class="stat-label">' + x[0] + '</div><div class="stat-value">' + esc(x[1]) + '</div><div class="stat-note">' + esc(x[2]) + '</div></div>').join('');

    const last = S.lastPlay;
    $('#np-title').textContent = last ? (last.node_title || '节点已触发') : (sched ? '等待触发 · ' + sched.title : '暂无日程');
    $('#np-sub').textContent = last ? ((last.schedule_title || '') + ' · ' + offsetText(last.offset_sec) + ' · ' + hhmmss(last.planned_at)) : '等待下一个节点自动触发';
    $('#np-progress').style.width = last ? '100%' : '0%';
    $('#live-badge').textContent = last ? '最近触发' : '待命';
    $('#cur-schedule').textContent = sched ? sched.title + ' · ' + hhmm(sched.start_time) : '未选择';
    $('#cur-state').textContent = !st.running ? '未连接' : st.paused ? '已暂停' : '运行中';

    $('#upcoming-hint').textContent = pending.length + ' 条待触发';
    $('#upcoming-list').innerHTML = pending.slice(0, 6).map(s =>
      '<div class="row' + (s.id === S.selectedState ? ' sel' : '') + '" data-state="' + s.id + '">' +
      '<div class="row-main"><div class="row-title">' + esc(s.node_title) + '</div>' +
      '<div class="row-sub">' + esc(s.schedule_title) + ' · ' + offsetText(s.offset_sec) + '</div></div>' +
      '<div class="mono">' + hhmm(s.planned_at) + '</div>' + stateBadge(s) + '</div>'
    ).join('') || '<div class="empty">没有待触发节点</div>';

    $('#today-list').innerHTML = S.schedules.map(s =>
      '<div class="row" data-schedule="' + s.id + '"><div class="row-main">' +
      '<div class="row-title">' + esc(s.title) + '</div><div class="row-sub">' + esc(s.collection_name || '') + ' · ' + s.node_count + ' 节点</div></div>' +
      '<div class="mono">' + esc(s.exam_date) + ' ' + hhmm(s.start_time) + '</div></div>'
    ).join('') || '<div class="empty">还没有日程，去「播放日程」新建</div>';

    renderEvents();
  }
  $('#upcoming-list').onclick = (e) => {
    const r = e.target.closest('[data-state]'); if (!r) return;
    S.selectedState = Number(r.dataset.state); renderA();
  };
  $('#today-list').onclick = (e) => {
    const r = e.target.closest('[data-schedule]'); if (!r) return;
    S.selectedSchedule = Number(r.dataset.schedule); S.selectedState = null;
    wrap(refreshAll)();
  };

  function renderEvents() {
    $('#event-list').innerHTML = S.events.slice(-12).reverse().map(e =>
      '<div class="event"><span class="ev-time">' + timeText(e.at) + '</span>' +
      '<span class="ev-kind">' + esc(e.kind) + '</span>' +
      '<span class="ev-msg">' + esc(e.node_title || e.summary || e.wav_path || e.state_id || '') + '</span></div>'
    ).join('') || '<div class="empty">暂无事件</div>';
  }

  $('#btn-pause').onclick = wrap(async () => { await Api.pause(); await refreshAll(); toast('调度已暂停', 'ok'); });
  $('#btn-resume').onclick = wrap(async () => { await Api.resume(); await refreshAll(); toast('调度已恢复', 'ok'); });
  $('#btn-emergency').onclick = wrap(async () => {
    const usable = S.media.filter(m => String(m.reviewed) === '1' && m.file_path);
    dialog('应急广播', '<p class="tip">应急广播会抢占当前播放，不改动待触发行。请选择已审核素材。</p>' +
      '<label>播音素材<select id="dlg-wav">' + usable.map(m => '<option value="' + esc(m.file_path) + '">' + esc(m.name) + '</option>').join('') + '</select></label>',
      async () => {
        const path = $('#dlg-wav').value;
        if (!path) { toast('没有可用的已审核素材', 'bad'); return false; }
        if (!confirm('确定立即播放应急广播？')) return false;
        await Api.emergency(path); await refreshAll(); toast('应急广播已发出', 'ok');
      }, '立即播放');
  });
  function needState() {
    if (!S.selectedState) { toast('请先选中一个待触发节点', 'bad'); return null; }
    return S.selectedState;
  }
  $('#btn-fire').onclick = wrap(async () => {
    const id = needState(); if (!id) return;
    const r = await Api.fire(id);
    toast(r && r.accepted ? '已发出播放指令，请确认结果后回执' : '播放未被接受', r && r.accepted ? 'ok' : 'bad');
    await refreshAll();
  });
  $('#btn-skip').onclick = wrap(async () => {
    const id = needState(); if (!id) return;
    if (!confirm('确定跳过该节点？会记为 skipped。')) return;
    await Api.skip(id); await refreshAll(); toast('已跳过', 'ok');
  });
  $('#btn-report-ok').onclick = wrap(async () => {
    const id = needState(); if (!id) return;
    const r = await Api.report(id, true, '人工确认播放成功');
    toast(r.written ? '回执成功已写入' : '该节点已回执，未重复写入', r.written ? 'ok' : '');
    await refreshAll();
  });
  $('#btn-report-fail').onclick = wrap(async () => {
    const id = needState(); if (!id) return;
    const r = await Api.report(id, false, '人工确认播放失败', 'failed');
    toast(r.written ? '失败已写入日志' : '该节点已回执，未重复写入', r.written ? 'ok' : '');
    await refreshAll();
  });

  /* ---------------- B 屏 ---------------- */
  function renderB() {
    $('#sched-count').textContent = S.schedules.length + ' 场日程';
    $('#schedule-rows').innerHTML = S.schedules.map(s =>
      '<div class="grid-row sched-grid"><span class="mono">' + esc(s.exam_date) + '</span><span class="mono">' + hhmmss(s.start_time) + '</span>' +
      '<span>' + esc(s.title) + '</span><span>' + esc(s.collection_name || '—') + '</span><span>' + s.node_count + ' 个</span>' +
      '<span class="actions"><button class="btn outline sm" data-view="' + s.id + '">查看节点</button></span></div>'
    ).join('') || '<div class="empty">暂无日程</div>';

    $('#schedule-select').innerHTML = S.schedules.map(s =>
      '<option value="' + s.id + '"' + (s.id === S.selectedSchedule ? ' selected' : '') + '>' + esc(s.exam_date + ' ' + hhmm(s.start_time) + ' · ' + s.title) + '</option>'
    ).join('') || '<option value="">无日程</option>';

    $('#state-rows').innerHTML = S.states.map(s =>
      '<div class="grid-row state-grid' + (s.id === S.selectedState ? ' sel' : '') + '" data-state="' + s.id + '">' +
      '<span class="mono">' + hhmmss(s.planned_at) + '</span><span>' + esc(s.node_title) + '</span>' +
      '<span>' + s.volume + '%</span><span>' + esc((s.file_path || '').split(/[\\/]/).pop() || '—') + '</span>' +
      '<span>' + stateBadge(s) + '</span>' +
      '<span class="actions"><button class="btn outline sm" data-fire="' + s.id + '">触发</button>' +
      '<button class="btn ghost sm" data-skip="' + s.id + '">跳过</button></span></div>'
    ).join('') || '<div class="empty">该日程暂无待触发行</div>';
  }
  $('#schedule-select').onchange = wrap(async (e) => {
    S.selectedSchedule = Number(e.target.value); S.selectedState = null;
    S.states = (await Api.states(S.selectedSchedule)).states || []; renderB();
  });
  $('#schedule-rows').onclick = wrap(async (e) => {
    const b = e.target.closest('[data-view]'); if (!b) return;
    S.selectedSchedule = Number(b.dataset.view); S.selectedState = null;
    S.states = (await Api.states(S.selectedSchedule)).states || []; renderB();
    $('#schedule-select').scrollIntoView({ behavior: 'smooth', block: 'center' });
  });
  $('#state-rows').onclick = wrap(async (e) => {
    const b = e.target.closest('[data-fire],[data-skip]');
    if (b) {
      const id = Number(b.dataset.fire || b.dataset.skip);
      if (b.dataset.skip) { if (!confirm('确定跳过该节点？')) return; await Api.skip(id); }
      else { const r = await Api.fire(id); toast(r.accepted ? '已发出播放指令，记得回执' : '播放未被接受', r.accepted ? 'ok' : 'bad'); }
    } else {
      const r = e.target.closest('[data-state]'); if (!r) return;
      S.selectedState = Number(r.dataset.state); renderB(); return;
    }
    await refreshAll();
  });
  $('#btn-regenerate').onclick = wrap(async () => {
    if (!S.selectedSchedule) return toast('请先选择日程', 'bad');
    if (!confirm('重建会删除所有未触发的行并按当前节点重新生成，确定继续？')) return;
    const r = await Api.regenerate(S.selectedSchedule);
    await refreshAll(); toast('已重建 ' + r.pending + ' 条待触发行', 'ok');
  });
  $('#btn-new-schedule').onclick = wrap(async () => {
    if (!S.collections.length) return toast('请先到「科目集合」建一个集合', 'bad');
    const now = new Date(), d = now.toISOString().slice(0, 10), t = String(now.getHours() + 1).padStart(2, '0') + ':00:00';
    dialog('新建日程', '<label>日程名称<input id="dlg-title" value="高考数学（下午场）"></label>' +
      '<label>科目集合<select id="dlg-cid">' + S.collections.map(c => '<option value="' + c.id + '"' + (c.id === S.selectedCollection ? ' selected' : '') + '>' + esc(c.name) + '</option>').join('') + '</select></label>' +
      '<label>考试日期<input id="dlg-date" type="date" value="' + d + '"></label>' +
      '<label>开考时间<input id="dlg-time" type="time" step="1" value="' + t.slice(0, 5) + '"></label>' +
      '<p class="tip">建日程会立即生成待触发行，并快照素材路径与音量。</p>',
      async () => {
        const r = await Api.createSchedule({
          collection_id: Number($('#dlg-cid').value), title: $('#dlg-title').value,
          exam_date: $('#dlg-date').value, start_time: $('#dlg-time').value + ':00'
        });
        S.selectedSchedule = r.schedule_id; await refreshAll();
        goto('B'); toast('日程已建立，生成 ' + r.pending + ' 条待触发行', 'ok');
      }, '创建');
  });

  /* ---------------- C 屏 ---------------- */
  function renderC() {
    $('#collection-list').innerHTML = S.collections.map(c =>
      '<div class="row' + (c.id === S.selectedCollection ? ' sel' : '') + '" data-collection="' + c.id + '">' +
      '<div class="row-main"><div class="row-title">' + esc(c.name) + '</div><div class="row-sub">' + c.duration_min + ' 分钟</div></div></div>'
    ).join('') || '<div class="empty">暂无集合</div>';

    const col = S.collections.find(c => c.id === S.selectedCollection);
    $('#timeline-title').textContent = col ? col.name + ' · 播音时间轴' : '播音时间轴';
    const nodes = S.selectedCollection ? (S._nodes || []) : [];
    const warm = nodes.filter(n => Number(n.offset_sec) < 0);
    const zero = nodes.filter(n => Number(n.offset_sec) === 0);
    const after = nodes.filter(n => Number(n.offset_sec) > 0);
    const chips = arr => arr.map(n =>
      '<div class="chip" title="' + esc(n.title) + '"><b>' + offsetText(n.offset_sec) + '</b>' + esc(n.title) + '</div>').join('') || '<span class="hint">无节点</span>';
    $('#timeline').innerHTML =
      '<div class="zone warm"><div class="zone-title">开考前 T&lt;0</div><div class="chips">' + chips(warm) + '</div></div>' +
      '<div class="zero"><div class="zero-badge">0 · 开考</div><div class="zero-line"></div></div>' +
      '<div class="zone cool"><div class="zone-title">开考后 T&gt;0</div><div class="chips">' + chips(zero.concat(after)) + '</div></div>';

    $('#node-media').innerHTML = '<option value="">（不配素材）</option>' + S.media.map(m =>
      '<option value="' + m.id + '">' + esc(m.name) + (String(m.reviewed) === '1' ? '' : '（未审核）') + '</option>').join('');
  }
  async function loadNodes() {
    if (!S.selectedCollection) { S._nodes = []; renderC(); return; }
    S._nodes = await Api.nodes(S.selectedCollection);
    if (S.screen === 'C') renderC();
  }
  $('#collection-list').onclick = wrap(async (e) => {
    const r = e.target.closest('[data-collection]'); if (!r) return;
    S.selectedCollection = Number(r.dataset.collection); await loadNodes();
  });
  $('#btn-new-collection').onclick = wrap(async () => {
    dialog('新建科目集合', '<label>集合名称<input id="dlg-name" value="高考英语"></label>' +
      '<label>考试时长（分钟）<input id="dlg-duration" type="number" value="120"></label>',
      async () => {
        await Api.createCollection($('#dlg-name').value, Number($('#dlg-duration').value));
        await refreshAll(); await loadNodes(); toast('集合已建立', 'ok');
      }, '创建');
  });
  $('#btn-add-node').onclick = wrap(async () => {
    if (!S.selectedCollection) return toast('请先选择科目集合', 'bad');
    const mid = $('#node-media').value;
    await Api.createNode({
      collection_id: S.selectedCollection, offset_sec: Number($('#node-offset').value),
      title: $('#node-title').value || '未命名节点', media_id: mid ? Number(mid) : null,
      volume: Number($('#node-volume').value), fade_sec: Number($('#node-fade').value),
      machine_id: $('#node-machine').value || null,
      sort_order: Number($('#node-order').value)
    });
    await loadNodes(); toast('节点已添加；建日程或重建待触发行后生效', 'ok');
  });

  /* ---------------- D 屏 ---------------- */
  function renderD() {
    $('#plan-cards').innerHTML = S.collections.map((c, i) => {
      const n = (S._nodesByCol && S._nodesByCol[c.id]) || [];
      return '<div class="plan"><h3>' + esc(c.name) + '</h3><p>' + c.duration_min + ' 分钟 · ' + n.length + ' 个节点</p>' +
        '<p class="hint">' + (n.length ? n.map(x => offsetText(x.offset_sec)).join(' / ') : '尚未配置节点') + '</p>' +
        '<div class="plan-foot"><span class="badge ac">集合 ' + (i + 1) + '</span>' +
        '<button class="btn outline sm" data-plan="' + c.id + '">用它建日程</button></div></div>';
    }).join('') || '<div class="empty">暂无科目集合</div>';
  }
  $('#plan-cards').onclick = wrap(async (e) => {
    const b = e.target.closest('[data-plan]'); if (!b) return;
    S.selectedCollection = Number(b.dataset.plan); goto('B'); $('#btn-new-schedule').click();
  });

  /* ---------------- E 屏 ---------------- */
  function renderE() {
    const kw = ($('#media-search').value || '').trim().toLowerCase();
    const list = S.media.filter(m => !kw || String(m.name).toLowerCase().includes(kw));
    $('#media-count').textContent = list.length + ' / ' + S.media.length + ' 条';
    $('#media-rows').innerHTML = list.map(m => {
      const approved = String(m.reviewed) === '1';
      return '<div class="row media-item"><div class="media-ico">♪</div><div class="row-main">' +
        '<div class="row-title">' + esc(m.name) + '</div><div class="row-sub mono">' + esc(m.file_path) + '</div></div>' +
        '<span class="badge ' + (approved ? 'ok' : 'warn') + '">' + (approved ? '已审核' : '未审核') + '</span>' +
        '<span class="actions"><button class="btn outline sm" data-play="' + m.id + '">试听</button>' +
        '<button class="btn ghost sm" data-approve="' + m.id + '" data-approved="' + (approved ? '0' : '1') + '">' + (approved ? '撤销审核' : '审核') + '</button></span></div>';
    }).join('') || '<div class="empty">没有素材，点右上角登记或生成提示音</div>';
  }
  $('#media-search').oninput = renderE;
  $('#media-rows').onclick = wrap(async (e) => {
    const p = e.target.closest('[data-play]');
    if (p) {
      const player = $('#player');
      player.src = Api.streamUrl(p.dataset.play);
      try { await player.play(); toast('正在试听'); } catch (err) { toast('浏览器拒绝播放，请检查素材文件', 'bad'); }
      return;
    }
    const a = e.target.closest('[data-approve]');
    if (a) {
      await Api.approve(a.dataset.approve, a.dataset.approved === '1');
      await refreshAll(); toast(a.dataset.approved === '1' ? '已审核' : '已撤销审核', 'ok');
    }
  });
  $('#btn-new-media').onclick = wrap(async () => {
    dialog('登记素材', '<label>素材名称<input id="dlg-name" placeholder="例：开考指令"></label>' +
      '<label>文件路径<input id="dlg-path" placeholder="D:/Github_git/Ringing/data/media/start.wav"></label>' +
      '<p class="tip">登记后默认是「未审核」，试听确认无误后请点审核。</p>',
      async () => {
        await Api.addMedia($('#dlg-name').value, $('#dlg-path').value);
        await refreshAll(); toast('素材已登记', 'ok');
      }, '登记');
  });
  $('#btn-gen-beep').onclick = wrap(async () => {
    dialog('生成提示音 WAV', '<label>名称<input id="dlg-name" value="提示音"></label>' +
      '<label>时长（秒）<input id="dlg-sec" type="number" value="1" min="0.2" max="60" step="0.1"></label>',
      async () => {
        const r = await Api.generateBeep($('#dlg-name').value, Number($('#dlg-sec').value));
        await refreshAll(); toast('已生成并登记，记得试听后审核', 'ok');
      }, '生成');
  });

  /* ---------------- F 屏 ---------------- */
  let logs = [];
  async function loadLogs() {
    logs = await Api.logs(Number($('#log-days').value), $('#log-status').value);
    if (S.screen === 'F') renderF();
  }
  function renderF() {
    const map = { success: ['ok', '成功'], failed: ['bad', '失败'], skipped: ['warn', '跳过'], manual: ['ac', '手动'] };
    $('#log-rows').innerHTML = logs.map(l => {
      const b = map[l.result] || ['', l.result || '—'];
      return '<div class="grid-row log-grid"><span class="mono">' + esc(l.happened_at) + '</span>' +
        '<span>' + esc(l.category) + '</span><span>' + esc(l.summary) + '</span>' +
        '<span class="hint" title="' + esc(l.detail) + '">' + esc(l.detail || '—') + '</span>' +
        '<span class="badge ' + b[0] + '">' + b[1] + '</span></div>';
    }).join('') || '<div class="empty">该条件下没有日志</div>';
  }
  $('#log-days').onchange = wrap(loadLogs);
  $('#log-status').onchange = wrap(loadLogs);
  $('#btn-export-log').onclick = () => {
    const head = '时间,级别,类别,摘要,详情,状态\n';
    const q = v => '"' + String(v == null ? '' : v).replace(/"/g, '""') + '"';
    const csv = head + logs.map(l => [l.happened_at, l.level, l.category, l.summary, l.detail, l.result].map(q).join(',')).join('\n');
    const url = URL.createObjectURL(new Blob(['\ufeff' + csv], { type: 'text/csv;charset=utf-8' }));
    const a = document.createElement('a'); a.href = url;
    a.download = 'broadcast-logs-' + new Date().toISOString().slice(0, 10) + '.csv';
    a.click(); URL.revokeObjectURL(url);
  };

  /* ---------------- G 屏：考场终端 ---------------- */
  async function loadAgents() {
    S.agents = await Api.agents();
    if (S.screen === 'G') renderG();
  }
  function renderG() {
    const online = S.agents.filter(a => a.status === 'online').length;
    $('#agent-hint').textContent = '共 ' + S.agents.length + ' 台，在线 ' + online + ' 台 · 心跳 30 秒内视为在线';
    $('#agent-rows').innerHTML = S.agents.map(a => {
      const on = a.status === 'online';
      let current = '—';
      if (a.current_cmd) {
        try { current = esc(JSON.parse(a.current_cmd).node_title || '播报中'); }
        catch (e) { current = '播报中'; }
      }
      return '<div class="grid-row agent-grid">' +
        '<span class="mono">' + esc(a.machine_id) + '</span>' +
        '<span>' + esc(a.name || '—') + '</span>' +
        '<span>' + esc(a.room || '—') + '</span>' +
        '<span class="' + (on ? 'agent-online' : 'agent-offline') + '">' + (on ? '● 在线' : '○ 离线') + '</span>' +
        '<span>' + (a.pending_cmds || 0) + '</span>' +
        '<span class="hint">' + esc(a.last_seen || '—') + '</span>' +
        '<span>' + current + '</span></div>';
    }).join('') || '<div class="empty">尚无终端注册。在每台考场机运行 agent 后自动出现。</div>';

    // C 屏的终端下拉也在这里同步刷新
    const sel = $('#node-machine');
    if (sel) {
      const cur = sel.value;
      sel.innerHTML = '<option value="">本机播放</option>' + S.agents.map(a =>
        '<option value="' + esc(a.machine_id) + '">' + esc(a.machine_id) +
        (a.name && a.name !== a.machine_id ? '（' + esc(a.name) + '）' : '') + '</option>').join('');
      sel.value = cur;
    }
  }
  $('#btn-agent-refresh').onclick = wrap(loadAgents);

  /* ---------------- SSE 直播流 + 状态轮询 ---------------- */
  let sse = null, refreshTimer = null;
  const LIFE_KINDS = ['play', 'success', 'failed', 'skipped', 'manual'];
  function setSseBadge(text, live) {
    const b = $('#sse-badge');
    if (!b) return;
    b.textContent = text;
    b.className = 'badge ' + (live ? 'live' : 'warn');
  }
  function queueRefresh() {
    clearTimeout(refreshTimer);
    refreshTimer = setTimeout(() => { refreshAll().catch(() => {}); }, 350);
  }
  function handleEvent(e) {
    if (!e || !e.seq || e.seq <= S.eventCursor) return;   // 断点续传可能重叠，按 seq 去重
    S.events.push(e);
    if (e.kind === 'play') S.lastPlay = e;
    if (S.events.length > 200) S.events = S.events.slice(-200);
    S.eventCursor = e.seq;
    if (S.screen === 'A') {
      if (LIFE_KINDS.indexOf(e.kind) >= 0) renderA(); else renderEvents();
    }
    if (['paused', 'resumed', 'time_jump', 'emergency'].indexOf(e.kind) >= 0 || LIFE_KINDS.indexOf(e.kind) >= 0) {
      queueRefresh();   // 生命周期事件会影响状态灯/待触发行
    }
  }
  function connectEvents() {
    if (sse) { sse.close(); sse = null; }
    setSseBadge('连接中…', false);
    try {
      sse = new EventSource(Api.eventsStreamUrl(S.eventCursor));
      sse.onopen = () => setSseBadge('● LIVE', true);
      sse.onmessage = (ev) => {
        try { handleEvent(JSON.parse(ev.data)); } catch (e) { /* 坏包忽略 */ }
      };
      sse.onerror = () => { setSseBadge('重连中…', false); };  // EventSource 自动重连，不弹窗
    } catch (e) { setSseBadge('不可用', false); }
  }
  async function pollStatus() {
    try { S.status = await Api.status(); renderHeader(); } catch (e) { /* 忽略 */ }
  }
  setInterval(pollStatus, 6000);
  setInterval(() => { $('#clock').textContent = new Date().toLocaleString('zh-CN', { hour12: false }); }, 1000);

  /* ---------------- 启动 ---------------- */
  (async function init() {
    $('#clock').textContent = new Date().toLocaleString('zh-CN', { hour12: false });
    const initial = (location.hash || '#A').slice(1);
    if (TITLES[initial]) applyScreen(initial);
    try {
      await refreshAll();
      await loadNodes();
      const byCol = {};
      for (const c of S.collections) byCol[c.id] = await Api.nodes(c.id);
      S._nodesByCol = byCol;
      const r = await Api.events(0, 20);
      S.eventCursor = r.cursor || 0;
      S.events = r.events || [];
      S.lastPlay = S.events.filter(e => e.kind === 'play').pop() || null;
      renderAll();
    } catch (e) { fail(e); }
    finally { connectEvents(); }   // ★ 从当前 cursor 接 SSE，历史补发不重复、实时事件不丢
    if (S.screen === 'F') loadLogs();
  })();

})();
