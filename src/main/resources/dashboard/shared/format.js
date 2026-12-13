// Display formatting shared by both variants so they show byte-identical text.

const BYTE_UNITS = ['B', 'KiB', 'MiB', 'GiB', 'TiB'];

function bytes(value) {
  let scaled = value;
  let unit = 0;
  while (Math.abs(scaled) >= 1024 && unit < BYTE_UNITS.length - 1) {
    scaled /= 1024;
    unit++;
  }
  return `${scaled.toFixed(unit === 0 ? 0 : 1)} ${BYTE_UNITS[unit]}`;
}

function duration(ms) {
  if (ms < 1000) return `${ms.toFixed(0)} ms`;
  const seconds = Math.floor(ms / 1000);
  if (seconds < 60) return `${(ms / 1000).toFixed(1)} s`;
  const h = Math.floor(seconds / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  const s = seconds % 60;
  return h > 0 ? `${h}h ${String(m).padStart(2, '0')}m` : `${m}m ${String(s).padStart(2, '0')}s`;
}

export function formatValue(value, unit) {
  if (value === null || value === undefined) return 'n/a';
  switch (unit) {
    case '%': return `${value.toFixed(1)} %`;
    case 'bytes': return bytes(value);
    case 'bytes/s': return `${bytes(value)}/s`;
    case 'ms': return duration(value);
    default: return `${Math.round(value).toLocaleString('en-US')} ${unit}`;
  }
}

export function formatThreshold(threshold, unit) {
  if (!threshold) return 'no threshold';
  const sign = threshold.direction === 'above' ? '≥' : '≤';
  return `warn ${sign} ${formatValue(threshold.warn, unit)} · crit ${sign} ${formatValue(threshold.crit, unit)}`;
}

export function formatTime(iso) {
  return new Date(iso).toLocaleTimeString('en-GB', { hour12: false });
}

export function topScopes(metrics) {
  return ['all', ...new Set(metrics.map((m) => m.scope))];
}

export function matchesFilter(metric, filter) {
  const inScope = filter.scope === 'all' || metric.scope === filter.scope
    || metric.scope.startsWith(`${filter.scope}/`);
  const text = filter.text.trim().toLowerCase();
  return inScope && (text === '' || metric.id.toLowerCase().includes(text));
}

export const STATUS_ORDER = ['OK', 'WARN', 'CRIT', 'UNKNOWN', 'NONE'];

export const DEFAULT_PINS = ['host.cpu.percent', 'process.cpu.percent', 'jvm.heap.used.bytes', 'jvm.threads.live'];

export function pollIntervalMs() {
  const requested = Number(new URLSearchParams(window.location.search).get('poll'));
  return Number.isFinite(requested) && requested >= 100 ? requested : 1000;
}

export function chartOptions(unit) {
  return {
    animation: false,
    responsive: true,
    maintainAspectRatio: false,
    plugins: { legend: { display: false } },
    elements: { point: { radius: 0 }, line: { borderWidth: 2, tension: 0.2 } },
    scales: {
      x: { ticks: { maxTicksLimit: 4 } },
      y: { beginAtZero: true, ticks: { maxTicksLimit: 4, callback: (value) => formatValue(value, unit) } },
    },
  };
}
