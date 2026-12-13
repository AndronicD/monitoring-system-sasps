import {
  STATUS_ORDER, chartOptions, formatThreshold, formatTime, formatValue, topScopes,
} from '../shared/format.js';

// View: each view builds its DOM once, subscribes to model events and patches only what changed.
// User actions are forwarded to controller intents; views never fetch or change the model.

/** Small element builder so views create nodes once and later update only their text/classes. */
export function el(tag, props = {}, children = []) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(props)) {
    if (key === 'class') node.className = value;
    else if (key === 'text') node.textContent = value;
    else if (key === 'dataset') Object.assign(node.dataset, value);
    else if (key.startsWith('on')) node.addEventListener(key.slice(2), value);
    else node.setAttribute(key, value);
  }
  for (const child of [].concat(children)) node.append(child);
  return node;
}

function setStatusClass(node, base, status) {
  setClass(node, `${base} status-${status}`);
}

/** Writes only real changes: an identical write still costs a DOM mutation and style invalidation. */
function setText(node, text) {
  if (node.textContent !== text) node.textContent = text;
}

function setClass(node, className) {
  if (node.className !== className) node.className = className;
}

export class HeaderView {
  constructor(root, model) {
    this.model = model;
    this.overall = el('div', { class: 'overall status-NONE', text: 'Overall: –' });
    this.info = el('div', { class: 'sample-info', text: 'Waiting for data…' });
    this.error = el('p', { class: 'connection-error', hidden: '' });
    root.append(el('header', { class: 'topbar' }, [
      el('h1', { text: 'Resource monitor' }),
      el('span', { class: 'variant-badge', text: 'MVC' }),
      this.overall, this.info, this.error,
    ]));
    model.addEventListener('status', (e) => e.detail.summaryChanged && this.renderSummary());
    model.addEventListener('connection', () => this.renderConnection());
  }

  renderSummary() {
    const { sequence, timestamp, overall } = this.model.summary;
    setStatusClass(this.overall, 'overall', overall);
    setText(this.overall, `Overall: ${overall}`);
    setText(this.info, `sample #${sequence} · ${formatTime(timestamp)} · ${this.model.metrics.length} metrics`);
  }

  renderConnection() {
    this.error.hidden = !this.model.connectionError;
    this.error.textContent = this.model.connectionError ? `Connection problem: ${this.model.connectionError}` : '';
  }
}

export class ToolbarView {
  constructor(root, model, intents) {
    this.model = model;
    this.intents = intents;
    this.scopes = el('div', { class: 'scopes' });
    this.search = el('input', {
      class: 'search', type: 'search', placeholder: 'Filter metrics…', 'aria-label': 'Filter metrics',
      oninput: (e) => intents.filterText(e.target.value),
    });
    this.chips = new Map(STATUS_ORDER.map((s) => [s, el('span', { class: `count-chip status-${s}` })]));
    root.append(el('section', { class: 'toolbar' }, [
      this.scopes, this.search, el('div', { class: 'counts' }, [...this.chips.values()]),
    ]));
    model.addEventListener('metadata', () => this.renderScopes());
    model.addEventListener('filter', () => this.renderActiveScope());
    model.addEventListener('status', (e) => e.detail.summaryChanged && this.renderCounts());
  }

  renderScopes() {
    this.scopes.replaceChildren(...topScopes(this.model.metrics).map((scope) => el('button', {
      class: 'scope-button', type: 'button', text: scope, dataset: { scope },
      onclick: () => this.intents.filterScope(scope),
    })));
    this.renderActiveScope();
  }

  renderActiveScope() {
    for (const button of this.scopes.children) {
      button.classList.toggle('active', button.dataset.scope === this.model.filter.scope);
    }
  }

  renderCounts() {
    for (const [status, chip] of this.chips) {
      setStatusClass(chip, 'count-chip', status);
      setText(chip, `${status} ${this.model.summary.counts[status] ?? 0}`);
    }
  }
}

/** One card per metric, built once; each update rewrites only the cards whose data changed. */
export class CardsView {
  constructor(root, model, intents) {
    this.model = model;
    this.intents = intents;
    this.cards = new Map();
    this.container = el('section', { class: 'cards', 'aria-label': 'Metrics' });
    root.append(this.container);
    model.addEventListener('metadata', () => this.build());
    model.addEventListener('status', (e) => e.detail.changed.forEach((id) => this.renderCard(id)));
    model.addEventListener('filter', () => this.renderVisibility());
    model.addEventListener('pins', (e) => this.renderPin(e.detail.id));
  }

  build() {
    this.cards.clear();
    this.container.replaceChildren(...this.model.metrics.map((metric) => {
      const refs = {
        pill: el('span', { class: 'status-pill status-NONE', text: 'NONE' }),
        value: el('div', { class: 'card-value', text: '–' }),
        meta: el('div', { class: 'card-meta' }),
        reason: el('div', { class: 'card-reason' }),
        pin: el('button', {
          class: 'icon-button', type: 'button', text: 'Chart', title: 'Show chart',
          onclick: () => this.intents.togglePin(metric.id),
        }),
      };
      refs.root = el('article', { class: 'card status-NONE', title: metric.meaning, dataset: { metric: metric.id } }, [
        el('div', { class: 'card-head' }, [el('span', { class: 'card-title', text: metric.id }), refs.pill]),
        refs.value, refs.meta, refs.reason,
        el('div', { class: 'card-actions' }, [refs.pin, el('button', {
          class: 'icon-button', type: 'button', text: 'Threshold', title: 'Edit threshold',
          onclick: () => this.intents.edit(metric.id),
        })]),
      ]);
      this.cards.set(metric.id, refs);
      return refs.root;
    }));
    for (const id of this.cards.keys()) this.renderPin(id);
    this.renderVisibility();
  }

  renderCard(id) {
    const refs = this.cards.get(id);
    const entry = this.model.statusById.get(id);
    if (!refs || !entry) return;
    setStatusClass(refs.root, 'card', entry.status);
    setStatusClass(refs.pill, 'status-pill', entry.status);
    setText(refs.pill, entry.status);
    setText(refs.value, formatValue(entry.value, entry.unit));
    setText(refs.meta, `${entry.scope} · ${formatThreshold(entry.threshold, entry.unit)} · since #${entry.sinceSequence}`);
    setText(refs.reason, entry.unavailableReason ?? '');
  }

  renderVisibility() {
    for (const [id, refs] of this.cards) refs.root.hidden = !this.model.isVisible(id);
  }

  renderPin(id) {
    this.cards.get(id)?.pin.classList.toggle('active', this.model.pins.has(id));
  }
}

/** Keeps one Chart.js instance per pinned metric and feeds it new points in place. */
export class ChartsView {
  constructor(root, model) {
    this.model = model;
    this.charts = new Map();
    this.grid = el('div', { class: 'charts-grid' });
    this.hint = el('p', { class: 'empty-hint', text: 'Use “Chart” on a metric card to plot its history.' });
    root.append(el('section', { class: 'panel charts' }, [el('h2', { text: 'History' }), this.hint, this.grid]));
    model.addEventListener('metadata', () => this.syncPins());
    model.addEventListener('pins', () => this.syncPins());
    model.addEventListener('series', () => this.renderData());
  }

  pinnedInOrder() {
    return this.model.metrics.map((m) => m.id).filter((id) => this.model.pins.has(id));
  }

  syncPins() {
    for (const [id, chart] of this.charts) {
      if (!this.model.pins.has(id)) {
        chart.instance.destroy();
        chart.box.remove();
        this.charts.delete(id);
      }
    }
    for (const id of this.pinnedInOrder()) {
      if (!this.charts.has(id)) this.charts.set(id, this.create(id));
    }
    this.hint.hidden = this.charts.size > 0;
    this.renderData();
  }

  create(id) {
    const canvas = el('canvas');
    const latest = el('span');
    const box = el('div', { class: 'chart-box', dataset: { metric: id } }, [
      el('div', { class: 'chart-title' }, [el('span', { text: id }), latest]),
      el('div', { class: 'chart-canvas' }, [canvas]),
    ]);
    const order = this.pinnedInOrder();
    const next = [...this.grid.children].find((child) => order.indexOf(child.dataset.metric) > order.indexOf(id));
    this.grid.insertBefore(box, next ?? null);
    const instance = new window.Chart(canvas, {
      type: 'line',
      data: { labels: [], datasets: [{ data: [], borderColor: '#127fbf', backgroundColor: 'rgba(18,127,191,0.12)', fill: true }] },
      options: chartOptions(this.model.metricById.get(id).unit),
    });
    return { box, instance, latest };
  }

  renderData() {
    for (const [id, chart] of this.charts) {
      const points = this.model.series.get(id);
      if (!points) continue;
      chart.instance.data.labels = points.labels.slice();
      chart.instance.data.datasets[0].data = points.values.slice();
      chart.instance.update('none');
      const unit = this.model.metricById.get(id).unit;
      setText(chart.latest, formatValue(points.values[points.values.length - 1], unit));
    }
  }
}

/** Threshold form and table. Polling never touches the inputs, so typing is not interrupted. */
export class ThresholdView {
  constructor(root, model, intents) {
    this.model = model;
    this.metric = el('select', { name: 'metric', onchange: (e) => intents.edit(e.target.value) });
    this.warn = el('input', { name: 'warn', type: 'number', step: 'any', required: '' });
    this.crit = el('input', { name: 'crit', type: 'number', step: 'any', required: '' });
    this.direction = el('select', { name: 'direction' }, [
      el('option', { value: 'above', text: 'above (high is bad)' }),
      el('option', { value: 'below', text: 'below (low is bad)' }),
    ]);
    this.unit = el('span');
    this.message = el('p', { class: 'form-message', role: 'status' });
    this.rows = el('tbody');
    const form = el('form', {
      class: 'threshold-form',
      onsubmit: (e) => {
        e.preventDefault();
        intents.save({ metric: this.metric.value, warn: this.warn.value, crit: this.crit.value, direction: this.direction.value });
      },
    }, [
      el('label', { class: 'wide' }, ['Metric', this.metric]),
      el('label', {}, [el('span', {}, ['Warn ', this.unit]), this.warn]),
      el('label', {}, ['Crit', this.crit]),
      el('label', { class: 'wide' }, ['Direction', this.direction]),
      el('div', { class: 'form-actions' }, [
        el('button', { class: 'primary-button', type: 'submit', text: 'Save' }),
        el('button', { class: 'secondary-button', type: 'button', text: 'Remove', onclick: () => intents.remove(this.metric.value) }),
      ]),
      this.message,
    ]);
    root.append(el('section', { class: 'panel thresholds' }, [
      el('h2', { text: 'Thresholds' }), form,
      el('table', { class: 'threshold-table' }, [
        el('thead', {}, [el('tr', {}, ['Metric', 'Warn', 'Crit', 'Dir'].map((h) => el('th', { text: h })))]),
        this.rows,
      ]),
    ]));
    model.addEventListener('metadata', () => this.renderOptions());
    model.addEventListener('edit', () => this.renderForm());
    model.addEventListener('status', (e) => e.detail.thresholdsChanged && this.renderTable());
    model.addEventListener('message', () => this.renderMessage());
  }

  renderOptions() {
    this.metric.replaceChildren(...this.model.metrics.map((m) => el('option', { value: m.id, text: m.id })));
  }

  renderForm() {
    const id = this.model.editing;
    const threshold = this.model.statusById.get(id)?.threshold;
    this.metric.value = id;
    this.warn.value = threshold ? threshold.warn : '';
    this.crit.value = threshold ? threshold.crit : '';
    this.direction.value = threshold ? threshold.direction : 'above';
    this.unit.textContent = `(${this.model.metricById.get(id)?.unit ?? ''})`;
  }

  renderTable() {
    this.rows.replaceChildren(...this.model.thresholds().map((t) => {
      const unit = this.model.metricById.get(t.metric).unit;
      return el('tr', { dataset: { metric: t.metric } }, [
        el('td', { text: t.metric }), el('td', { text: formatValue(t.warn, unit) }),
        el('td', { text: formatValue(t.crit, unit) }), el('td', { text: t.direction }),
      ]);
    }));
  }

  renderMessage() {
    this.message.textContent = this.model.message.text;
    this.message.className = `form-message ${this.model.message.kind}`;
  }
}
