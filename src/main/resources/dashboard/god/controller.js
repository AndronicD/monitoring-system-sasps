// Anti-pattern variant (God Controller): a single module owns all state, talks to the server,
// applies the filter, builds the whole page as one HTML string and re-binds every handler.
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
  form: { metric: '', warn: '', crit: '', direction: 'above' },
  message: { text: '', kind: '' },
  error: null,
  charts: [],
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

function selectForEdit(id) {
  const threshold = state.status?.metrics.find((m) => m.id === id)?.threshold;
  state.form = {
    metric: id,
    warn: threshold ? String(threshold.warn) : '',
    crit: threshold ? String(threshold.crit) : '',
    direction: threshold ? threshold.direction : 'above',
  };
}

function render() {
  for (const chart of state.charts) chart.destroy();
  state.charts = [];
  const status = state.status;
  const byId = new Map((status?.metrics ?? []).map((m) => [m.id, m]));
  const pinned = state.metrics.filter((m) => state.pins.has(m.id));
  const unitOf = (id) => state.metrics.find((m) => m.id === id)?.unit ?? '';

  let html = '<header class="topbar"><h1>Resource monitor</h1><span class="variant-badge">God controller</span>';
  html += `<div class="overall status-${status ? status.overall : 'NONE'}">Overall: ${status ? status.overall : '–'}</div>`;
  html += `<div class="sample-info">${status ? `sample #${status.sequence} · ${formatTime(status.timestamp)} · ${state.metrics.length} metrics` : 'Waiting for data…'}</div>`;
  html += `<p class="connection-error"${state.error ? '' : ' hidden'}>${state.error ? `Connection problem: ${escapeHtml(state.error)}` : ''}</p></header>`;

  html += '<section class="toolbar"><div class="scopes">';
  for (const scope of topScopes(state.metrics)) {
    html += `<button class="scope-button${scope === state.scope ? ' active' : ''}" type="button" data-scope="${escapeHtml(scope)}">${escapeHtml(scope)}</button>`;
  }
  html += `</div><input class="search" type="search" placeholder="Filter metrics…" aria-label="Filter metrics" value="${escapeHtml(state.text)}">`;
  html += '<div class="counts">';
  for (const s of STATUS_ORDER) {
    html += `<span class="count-chip status-${s}">${s} ${status ? status.counts[s] ?? 0 : ''}</span>`;
  }
  html += '</div></section>';

  html += '<main class="layout"><section class="cards" aria-label="Metrics">';
  for (const metric of state.metrics) {
    const entry = byId.get(metric.id);
    const s = entry ? entry.status : 'NONE';
    const hidden = matchesFilter(metric, { scope: state.scope, text: state.text }) ? '' : ' hidden';
    html += `<article class="card status-${s}" title="${escapeHtml(metric.meaning)}" data-metric="${escapeHtml(metric.id)}"${hidden}>`;
    html += `<div class="card-head"><span class="card-title">${escapeHtml(metric.id)}</span><span class="status-pill status-${s}">${s}</span></div>`;
    html += `<div class="card-value">${entry ? escapeHtml(formatValue(entry.value, entry.unit)) : '–'}</div>`;
    html += `<div class="card-meta">${entry ? escapeHtml(`${entry.scope} · ${formatThreshold(entry.threshold, entry.unit)} · since #${entry.sinceSequence}`) : ''}</div>`;
    html += `<div class="card-reason">${entry?.unavailableReason ? escapeHtml(entry.unavailableReason) : ''}</div>`;
    html += `<div class="card-actions"><button class="icon-button pin-button${state.pins.has(metric.id) ? ' active' : ''}" type="button" title="Show chart" data-metric="${escapeHtml(metric.id)}">Chart</button>`;
    html += `<button class="icon-button edit-button" type="button" title="Edit threshold" data-metric="${escapeHtml(metric.id)}">Threshold</button></div></article>`;
  }
  html += '</section><aside class="side">';

  html += `<section class="panel charts"><h2>History</h2><p class="empty-hint"${pinned.length ? ' hidden' : ''}>Use “Chart” on a metric card to plot its history.</p><div class="charts-grid">`;
  for (const metric of pinned) {
    const values = state.values[metric.id] ?? [];
    html += `<div class="chart-box" data-metric="${escapeHtml(metric.id)}"><div class="chart-title"><span>${escapeHtml(metric.id)}</span><span>${escapeHtml(formatValue(values[values.length - 1], metric.unit))}</span></div>`;
    html += '<div class="chart-canvas"><canvas></canvas></div></div>';
  }
  html += '</div></section>';

  html += '<section class="panel thresholds"><h2>Thresholds</h2><form class="threshold-form">';
  html += '<label class="wide">Metric<select name="metric">';
  for (const metric of state.metrics) {
    html += `<option value="${escapeHtml(metric.id)}"${metric.id === state.form.metric ? ' selected' : ''}>${escapeHtml(metric.id)}</option>`;
  }
  html += '</select></label>';
  html += `<label><span>Warn <span>(${escapeHtml(unitOf(state.form.metric))})</span></span><input name="warn" type="number" step="any" required value="${escapeHtml(state.form.warn)}"></label>`;
  html += `<label>Crit<input name="crit" type="number" step="any" required value="${escapeHtml(state.form.crit)}"></label>`;
  html += '<label class="wide">Direction<select name="direction">';
  html += `<option value="above"${state.form.direction === 'above' ? ' selected' : ''}>above (high is bad)</option>`;
  html += `<option value="below"${state.form.direction === 'below' ? ' selected' : ''}>below (low is bad)</option></select></label>`;
  html += '<div class="form-actions"><button class="primary-button" type="submit">Save</button><button class="secondary-button remove-button" type="button">Remove</button></div>';
  html += `<p class="form-message ${state.message.kind}" role="status">${escapeHtml(state.message.text)}</p></form>`;
  html += '<table class="threshold-table"><thead><tr><th>Metric</th><th>Warn</th><th>Crit</th><th>Dir</th></tr></thead><tbody>';
  for (const metric of state.metrics) {
    const t = byId.get(metric.id)?.threshold;
    if (!t) continue;
    html += `<tr data-metric="${escapeHtml(t.metric)}"><td>${escapeHtml(t.metric)}</td><td>${escapeHtml(formatValue(t.warn, metric.unit))}</td><td>${escapeHtml(formatValue(t.crit, metric.unit))}</td><td>${t.direction}</td></tr>`;
  }
  html += '</tbody></table></section></aside></main>';

  app.innerHTML = html;

  app.querySelectorAll('.chart-box').forEach((box) => {
    state.charts.push(new window.Chart(box.querySelector('canvas'), {
      type: 'line',
      data: {
        labels: state.labels.slice(),
        datasets: [{ data: (state.values[box.dataset.metric] ?? []).slice(), borderColor: '#127fbf', backgroundColor: 'rgba(18,127,191,0.12)', fill: true }],
      },
      options: chartOptions(unitOf(box.dataset.metric)),
    }));
  });
  app.querySelectorAll('.scope-button').forEach((button) => button.addEventListener('click', () => {
    state.scope = button.dataset.scope;
    render();
  }));
  app.querySelector('.search').addEventListener('input', (e) => {
    state.text = e.target.value;
    render();
    const search = app.querySelector('.search');
    search.focus();
    search.setSelectionRange(search.value.length, search.value.length);
  });
  app.querySelectorAll('.pin-button').forEach((button) => button.addEventListener('click', () => {
    if (state.pins.has(button.dataset.metric)) state.pins.delete(button.dataset.metric);
    else state.pins.add(button.dataset.metric);
    render();
  }));
  app.querySelectorAll('.edit-button').forEach((button) => button.addEventListener('click', () => {
    selectForEdit(button.dataset.metric);
    render();
  }));
  const form = app.querySelector('.threshold-form');
  form.metric.addEventListener('change', (e) => {
    selectForEdit(e.target.value);
    render();
  });
  form.warn.addEventListener('input', (e) => { state.form.warn = e.target.value; });
  form.crit.addEventListener('input', (e) => { state.form.crit = e.target.value; });
  form.direction.addEventListener('change', (e) => { state.form.direction = e.target.value; });
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    if (state.form.warn === '' || state.form.crit === '') {
      state.message = { text: 'Warn and crit are required', kind: 'error' };
      render();
      return;
    }
    try {
      await call('/dashboard/api/thresholds', {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ metric: state.form.metric, warn: Number(state.form.warn), crit: Number(state.form.crit), direction: state.form.direction }),
      });
      state.message = { text: `Saved threshold for ${state.form.metric}`, kind: 'success' };
      await refresh();
      render();
    } catch (error) {
      state.message = { text: error.message, kind: 'error' };
      render();
    }
  });
  form.querySelector('.remove-button').addEventListener('click', async () => {
    const metric = state.form.metric;
    try {
      await call(`/dashboard/api/thresholds?metric=${encodeURIComponent(metric)}`, { method: 'DELETE' });
      state.message = { text: `Removed threshold for ${metric}`, kind: 'success' };
      await refresh();
      selectForEdit(metric);
      render();
    } catch (error) {
      state.message = { text: error.message, kind: 'error' };
      render();
    }
  });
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
    if (changed) render();
  } catch (error) {
    state.error = error.message;
    render();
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
      state.error = error.message;
      render();
      await new Promise((resolve) => setTimeout(resolve, pollMs));
    }
  }
  await refresh();
  selectForEdit(state.metrics[0]?.id ?? '');
  render();
  const tick = async () => {
    await refresh();
    setTimeout(tick, pollMs);
  };
  setTimeout(tick, pollMs);
}

start();
