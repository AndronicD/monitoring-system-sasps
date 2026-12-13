// Anti-pattern variant (God Controller): a single module owns all state, talks to the server,
// applies the filter, builds the page, updates it and handles every user event. There is no
// model and no views: functions reach into the DOM by selector and into the shared `state`
// object directly. Like the MVC variant it builds the page once and then updates it in place;
// without change notifications it rewrites every card field on each new sample.
// Features, texts and CSS classes match the MVC variant.
import {
  DEFAULT_PINS, STATUS_ORDER, chartOptions, formatThreshold, formatTime, formatValue, matchesFilter,
  pollIntervalMs, topScopes,
} from '../shared/format.js';

const app = document.getElementById('app');
const pollMs = pollIntervalMs();
const state = {
  metrics: [],
  capacity: 60,
  status: null,
  labels: [],
  values: {},
  lastSequence: 0,
  scope: 'all',
  text: '',
  pins: new Set(DEFAULT_PINS),
  editing: '',
  error: null,
  charts: new Map(),
};

function escapeHtml(text) {
  return String(text).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
}

async function call(url, options = {}) {
  const response = await fetch(url, { cache: 'no-store', ...options });
  const body = await response.json().catch(() => ({}));
  if (!response.ok) throw new Error(body.error || `HTTP ${response.status}`);
  return body;
}

function addSamples(samples) {
  for (const sample of samples) {
    if (sample.sequence <= state.lastSequence) continue;
    state.labels.push(new Date(sample.timestamp).toLocaleTimeString('en-GB', { hour12: false }));
    for (const metric of state.metrics) {
      state.values[metric.id].push(sample.readings[metric.id]?.value ?? null);
      if (state.values[metric.id].length > state.capacity) state.values[metric.id].shift();
    }
    if (state.labels.length > state.capacity) state.labels.shift();
    state.lastSequence = sample.sequence;
  }
}

function unitOf(id) {
  return state.metrics.find((m) => m.id === id)?.unit ?? '';
}

function card(id) {
  return app.querySelector(`article.card[data-metric="${CSS.escape(id)}"]`);
}

function showMessage(text, kind) {
  const message = app.querySelector('.form-message');
  message.textContent = text;
  message.className = `form-message ${kind}`;
}

function selectForEdit(id) {
  const threshold = state.status?.metrics.find((m) => m.id === id)?.threshold;
  const form = app.querySelector('.threshold-form');
  state.editing = id;
  form.metric.value = id;
  form.warn.value = threshold ? threshold.warn : '';
  form.crit.value = threshold ? threshold.crit : '';
  form.direction.value = threshold ? threshold.direction : 'above';
  form.querySelector('.unit').textContent = `(${unitOf(id)})`;
}

function build() {
  let html = '<header class="topbar"><h1>Resource monitor</h1><span class="variant-badge">God controller</span>';
  html += '<div class="overall status-NONE">Overall: –</div><div class="sample-info">Waiting for data…</div>';
  html += '<p class="connection-error" hidden></p></header>';
  html += '<section class="toolbar"><div class="scopes">';
  for (const scope of topScopes(state.metrics)) {
    html += `<button class="scope-button${scope === state.scope ? ' active' : ''}" type="button" data-scope="${escapeHtml(scope)}">${escapeHtml(scope)}</button>`;
  }
  html += '</div><input class="search" type="search" placeholder="Filter metrics…" aria-label="Filter metrics">';
  html += `<div class="counts">${STATUS_ORDER.map((s) => `<span class="count-chip status-${s}" data-status="${s}"></span>`).join('')}</div></section>`;
  html += '<main class="layout"><section class="cards" aria-label="Metrics">';
  for (const metric of state.metrics) {
    html += `<article class="card status-NONE" title="${escapeHtml(metric.meaning)}" data-metric="${escapeHtml(metric.id)}">`;
    html += `<div class="card-head"><span class="card-title">${escapeHtml(metric.id)}</span><span class="status-pill status-NONE">NONE</span></div>`;
    html += '<div class="card-value">–</div><div class="card-meta"></div><div class="card-reason"></div>';
    html += `<div class="card-actions"><button class="icon-button pin-button${state.pins.has(metric.id) ? ' active' : ''}" type="button" title="Show chart" data-metric="${escapeHtml(metric.id)}">Chart</button>`;
    html += `<button class="icon-button edit-button" type="button" title="Edit threshold" data-metric="${escapeHtml(metric.id)}">Threshold</button></div></article>`;
  }
  html += '</section><aside class="side">';
  html += '<section class="panel charts"><h2>History</h2><p class="empty-hint">Use “Chart” on a metric card to plot its history.</p><div class="charts-grid"></div></section>';
  html += '<section class="panel thresholds"><h2>Thresholds</h2><form class="threshold-form">';
  html += `<label class="wide">Metric<select name="metric">${state.metrics.map((m) => `<option value="${escapeHtml(m.id)}">${escapeHtml(m.id)}</option>`).join('')}</select></label>`;
  html += '<label><span>Warn <span class="unit"></span></span><input name="warn" type="number" step="any" required></label>';
  html += '<label>Crit<input name="crit" type="number" step="any" required></label>';
  html += '<label class="wide">Direction<select name="direction"><option value="above">above (high is bad)</option><option value="below">below (low is bad)</option></select></label>';
  html += '<div class="form-actions"><button class="primary-button" type="submit">Save</button><button class="secondary-button remove-button" type="button">Remove</button></div>';
  html += '<p class="form-message" role="status"></p></form>';
  html += '<table class="threshold-table"><thead><tr><th>Metric</th><th>Warn</th><th>Crit</th><th>Dir</th></tr></thead><tbody></tbody></table></section></aside></main>';
  app.innerHTML = html;

  app.addEventListener('click', async (e) => {
    const scope = e.target.closest('.scope-button');
    if (scope) {
      state.scope = scope.dataset.scope;
      app.querySelectorAll('.scope-button').forEach((b) => b.classList.toggle('active', b.dataset.scope === state.scope));
      for (const metric of state.metrics) card(metric.id).hidden = !matchesFilter(metric, state);
      return;
    }
    const pin = e.target.closest('.pin-button');
    if (pin) {
      if (state.pins.has(pin.dataset.metric)) state.pins.delete(pin.dataset.metric);
      else state.pins.add(pin.dataset.metric);
      pin.classList.toggle('active', state.pins.has(pin.dataset.metric));
      syncCharts();
      return;
    }
    const edit = e.target.closest('.edit-button');
    if (edit) {
      selectForEdit(edit.dataset.metric);
      return;
    }
    if (e.target.closest('.remove-button')) {
      const metric = app.querySelector('.threshold-form').metric.value;
      try {
        await call(`/dashboard/api/thresholds?metric=${encodeURIComponent(metric)}`, { method: 'DELETE' });
        await refresh();
        update();
        selectForEdit(metric);
        showMessage(`Removed threshold for ${metric}`, 'success');
      } catch (error) {
        showMessage(error.message, 'error');
      }
    }
  });
  app.querySelector('.search').addEventListener('input', (e) => {
    state.text = e.target.value;
    for (const metric of state.metrics) card(metric.id).hidden = !matchesFilter(metric, state);
  });
  const form = app.querySelector('.threshold-form');
  form.metric.addEventListener('change', (e) => selectForEdit(e.target.value));
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    if (form.warn.value === '' || form.crit.value === '') {
      showMessage('Warn and crit are required', 'error');
      return;
    }
    try {
      await call('/dashboard/api/thresholds', {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ metric: form.metric.value, warn: Number(form.warn.value), crit: Number(form.crit.value), direction: form.direction.value }),
      });
      await refresh();
      update();
      showMessage(`Saved threshold for ${form.metric.value}`, 'success');
    } catch (error) {
      showMessage(error.message, 'error');
    }
  });
  syncCharts();
}

function syncCharts() {
  const grid = app.querySelector('.charts-grid');
  for (const [id, chart] of state.charts) {
    if (!state.pins.has(id)) {
      chart.destroy();
      grid.querySelector(`.chart-box[data-metric="${CSS.escape(id)}"]`).remove();
      state.charts.delete(id);
    }
  }
  for (const metric of state.metrics) {
    if (!state.pins.has(metric.id) || state.charts.has(metric.id)) continue;
    const box = document.createElement('div');
    box.className = 'chart-box';
    box.dataset.metric = metric.id;
    box.innerHTML = `<div class="chart-title"><span>${escapeHtml(metric.id)}</span><span class="latest"></span></div><div class="chart-canvas"><canvas></canvas></div>`;
    const next = [...grid.children].find((child) => state.metrics.findIndex((m) => m.id === child.dataset.metric)
      > state.metrics.findIndex((m) => m.id === metric.id));
    grid.insertBefore(box, next ?? null);
    state.charts.set(metric.id, new window.Chart(box.querySelector('canvas'), {
      type: 'line',
      data: { labels: [], datasets: [{ data: [], borderColor: '#127fbf', backgroundColor: 'rgba(18,127,191,0.12)', fill: true }] },
      options: chartOptions(metric.unit),
    }));
  }
  app.querySelector('.empty-hint').hidden = state.charts.size > 0;
  update();
}

function update() {
  const status = state.status;
  const error = app.querySelector('.connection-error');
  error.hidden = !state.error;
  error.textContent = state.error ? `Connection problem: ${state.error}` : '';
  if (status) {
    const overall = app.querySelector('.overall');
    overall.className = `overall status-${status.overall}`;
    overall.textContent = `Overall: ${status.overall}`;
    app.querySelector('.sample-info').textContent = `sample #${status.sequence} · ${formatTime(status.timestamp)} · ${state.metrics.length} metrics`;
    app.querySelectorAll('.count-chip').forEach((chip) => {
      chip.textContent = `${chip.dataset.status} ${status.counts[chip.dataset.status] ?? 0}`;
    });
    let rows = '';
    for (const entry of status.metrics) {
      const el = card(entry.id);
      el.className = `card status-${entry.status}`;
      const pill = el.querySelector('.status-pill');
      pill.className = `status-pill status-${entry.status}`;
      pill.textContent = entry.status;
      el.querySelector('.card-value').textContent = formatValue(entry.value, entry.unit);
      el.querySelector('.card-meta').textContent = `${entry.scope} · ${formatThreshold(entry.threshold, entry.unit)} · since #${entry.sinceSequence}`;
      el.querySelector('.card-reason').textContent = entry.unavailableReason ?? '';
      const t = entry.threshold;
      if (t) {
        rows += `<tr data-metric="${escapeHtml(t.metric)}"><td>${escapeHtml(t.metric)}</td><td>${escapeHtml(formatValue(t.warn, entry.unit))}</td><td>${escapeHtml(formatValue(t.crit, entry.unit))}</td><td>${t.direction}</td></tr>`;
      }
    }
    app.querySelector('.threshold-table tbody').innerHTML = rows;
  }
  for (const [id, chart] of state.charts) {
    const values = state.values[id] ?? [];
    chart.data.labels = state.labels.slice();
    chart.data.datasets[0].data = values.slice();
    chart.update('none');
    app.querySelector(`.chart-box[data-metric="${CSS.escape(id)}"] .latest`).textContent = formatValue(values[values.length - 1], unitOf(id));
  }
}

async function refresh() {
  try {
    const [status, newer] = await Promise.all([
      call('/dashboard/api/status'),
      call(state.lastSequence > 0 ? `/history?since=${state.lastSequence}` : '/history'),
    ]);
    let samples = newer;
    if (status.sequence < state.lastSequence) {
      state.labels = [];
      for (const metric of state.metrics) state.values[metric.id] = [];
      state.lastSequence = 0;
      samples = await call('/history');
    }
    const changed = status.sequence !== state.status?.sequence || samples.length > 0 || state.error !== null;
    state.status = status;
    addSamples(samples);
    state.error = null;
    if (changed) update();
  } catch (error) {
    state.error = error.message;
    if (state.metrics.length) update();
  }
}

async function start() {
  for (;;) {
    try {
      const [metadata, history] = await Promise.all([call('/metadata'), call('/history')]);
      state.metrics = metadata.metrics;
      state.capacity = metadata.historyCapacity;
      state.pins = new Set([...state.pins].filter((id) => state.metrics.some((m) => m.id === id)));
      for (const metric of state.metrics) state.values[metric.id] = [];
      addSamples(history);
      break;
    } catch (error) {
      app.innerHTML = `<p class="loading">Connection problem: ${escapeHtml(error.message)}</p>`;
      await new Promise((resolve) => setTimeout(resolve, pollMs));
    }
  }
  build();
  await refresh();
  selectForEdit(state.metrics[0]?.id ?? '');
  const tick = async () => {
    await refresh();
    setTimeout(tick, pollMs);
  };
  setTimeout(tick, pollMs);
}

start();
