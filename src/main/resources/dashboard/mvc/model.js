import { matchesFilter } from '../shared/format.js';

async function request(url, options = {}) {
  const response = await fetch(url, { cache: 'no-store', ...options });
  const body = await response.json().catch(() => ({}));
  if (!response.ok) {
    throw new Error(body.error || `HTTP ${response.status}`);
  }
  return body;
}

/** Gateway to the server's JSON API (model layer); only the controller calls it. */
export const api = {
  metadata: () => request('/metadata'),
  history: (since = 0) => request(since > 0 ? `/history?since=${since}` : '/history'),
  status: () => request('/dashboard/api/status'),
  saveThreshold: (threshold) => request('/dashboard/api/thresholds', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(threshold),
  }),
  deleteThreshold: (metric) => request(`/dashboard/api/thresholds?metric=${encodeURIComponent(metric)}`, {
    method: 'DELETE',
  }),
};

function sameThreshold(a, b) {
  if (!a || !b) return a === b;
  return a.warn === b.warn && a.crit === b.crit && a.direction === b.direction;
}

function sameEntry(a, b) {
  return a.value === b.value && a.status === b.status && a.sinceSequence === b.sinceSequence
    && a.unavailableReason === b.unavailableReason && sameThreshold(a.threshold, b.threshold);
}

/**
 * Model: client-side state. Views never fetch or mutate it; they subscribe to its change events:
 * metadata, status ({changed, summaryChanged, thresholdsChanged}), series, filter, pins, edit,
 * message, connection.
 */
export class DashboardModel extends EventTarget {
  constructor(pins) {
    super();
    this.metrics = [];
    this.metricById = new Map();
    this.capacity = 60;
    this.statusById = new Map();
    this.summary = { sequence: 0, timestamp: null, overall: 'NONE', counts: {} };
    this.series = new Map();
    this.lastSampleSequence = 0;
    this.filter = { scope: 'all', text: '' };
    this.pins = new Set(pins);
    this.editing = null;
    this.message = { text: '', kind: '' };
    this.connectionError = null;
  }

  emit(type, detail = {}) {
    this.dispatchEvent(new CustomEvent(type, { detail }));
  }

  setMetadata(metadata) {
    this.metrics = metadata.metrics;
    this.metricById = new Map(this.metrics.map((m) => [m.id, m]));
    this.capacity = metadata.historyCapacity;
    this.pins = new Set([...this.pins].filter((id) => this.metricById.has(id)));
    for (const metric of this.metrics) this.series.set(metric.id, { labels: [], values: [] });
    this.emit('metadata');
  }

  applyStatus(status) {
    const changed = new Set();
    let thresholdsChanged = false;
    for (const entry of status.metrics) {
      const previous = this.statusById.get(entry.id);
      if (!previous || !sameEntry(previous, entry)) changed.add(entry.id);
      if (!previous || !sameThreshold(previous.threshold, entry.threshold)) thresholdsChanged = true;
      this.statusById.set(entry.id, entry);
    }
    const summaryChanged = status.sequence !== this.summary.sequence || status.overall !== this.summary.overall
      || JSON.stringify(status.counts) !== JSON.stringify(this.summary.counts);
    this.summary = { sequence: status.sequence, timestamp: status.timestamp, overall: status.overall, counts: status.counts };
    if (changed.size > 0 || summaryChanged) {
      this.emit('status', { changed, summaryChanged, thresholdsChanged });
    }
  }

  appendSamples(samples) {
    const fresh = samples.filter((s) => s.sequence > this.lastSampleSequence);
    if (fresh.length === 0) return;
    for (const sample of fresh) {
      const label = new Date(sample.timestamp).toLocaleTimeString('en-GB', { hour12: false });
      for (const [id, points] of this.series) {
        points.labels.push(label);
        points.values.push(sample.readings[id]?.value ?? null);
        if (points.labels.length > this.capacity) {
          points.labels.shift();
          points.values.shift();
        }
      }
    }
    this.lastSampleSequence = fresh[fresh.length - 1].sequence;
    this.emit('series', { added: fresh.length });
  }

  /** A restarted server numbers samples from 1 again; drop the old series instead of waiting. */
  resetSeries() {
    for (const points of this.series.values()) {
      points.labels.length = 0;
      points.values.length = 0;
    }
    this.lastSampleSequence = 0;
  }

  setFilter(partial) {
    this.filter = { ...this.filter, ...partial };
    this.emit('filter');
  }

  togglePin(id) {
    if (this.pins.has(id)) this.pins.delete(id); else this.pins.add(id);
    this.emit('pins', { id });
  }

  setEditing(id) {
    this.editing = id;
    this.emit('edit');
  }

  setMessage(text, kind) {
    this.message = { text, kind };
    this.emit('message');
  }

  setConnectionError(error) {
    if (error === this.connectionError) return;
    this.connectionError = error;
    this.emit('connection');
  }

  isVisible(id) {
    return matchesFilter(this.metricById.get(id), this.filter);
  }

  thresholds() {
    return this.metrics.map((m) => this.statusById.get(m.id)?.threshold).filter(Boolean);
  }
}
