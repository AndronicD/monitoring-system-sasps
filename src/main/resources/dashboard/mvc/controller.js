import { DEFAULT_PINS, pollIntervalMs } from '../shared/format.js';
import { DashboardModel, api } from './model.js';
import { CardsView, ChartsView, HeaderView, ThresholdView, ToolbarView, el } from './view.js';

/** Controller: turns user intents and timer ticks into API calls and model updates. */
export class DashboardController {
  constructor(model, gateway, pollMs) {
    this.model = model;
    this.api = gateway;
    this.pollMs = pollMs;
    this.intents = {
      filterScope: (scope) => model.setFilter({ scope }),
      filterText: (text) => model.setFilter({ text }),
      togglePin: (id) => model.togglePin(id),
      edit: (id) => model.setEditing(id),
      save: (form) => this.save(form),
      remove: (id) => this.remove(id),
    };
  }

  async start() {
    for (;;) {
      try {
        const [metadata, history] = await Promise.all([this.api.metadata(), this.api.history()]);
        this.model.setMetadata(metadata);
        this.model.appendSamples(history);
        break;
      } catch (error) {
        this.model.setConnectionError(error.message);
        await new Promise((resolve) => setTimeout(resolve, this.pollMs));
      }
    }
    await this.refresh();
    this.model.setEditing(this.model.metrics[0]?.id ?? null);
    this.schedule();
  }

  schedule() {
    setTimeout(async () => {
      await this.refresh();
      this.schedule();
    }, this.pollMs);
  }

  async refresh() {
    try {
      const [status, newer] = await Promise.all([
        this.api.status(), this.api.history(this.model.lastSampleSequence),
      ]);
      let samples = newer;
      if (status.sequence < this.model.lastSampleSequence) {
        this.model.resetSeries();
        samples = await this.api.history();
      }
      this.model.applyStatus(status);
      this.model.appendSamples(samples);
      this.model.setConnectionError(null);
    } catch (error) {
      this.model.setConnectionError(error.message);
    }
  }

  async save({ metric, warn, crit, direction }) {
    if (warn === '' || crit === '') {
      this.model.setMessage('Warn and crit are required', 'error');
      return;
    }
    try {
      await this.api.saveThreshold({ metric, warn: Number(warn), crit: Number(crit), direction });
      this.model.setMessage(`Saved threshold for ${metric}`, 'success');
      await this.refresh();
    } catch (error) {
      this.model.setMessage(error.message, 'error');
    }
  }

  async remove(metric) {
    try {
      await this.api.deleteThreshold(metric);
      this.model.setMessage(`Removed threshold for ${metric}`, 'success');
      await this.refresh();
      this.model.setEditing(metric);
    } catch (error) {
      this.model.setMessage(error.message, 'error');
    }
  }
}

const app = document.getElementById('app');
app.replaceChildren();
const model = new DashboardModel(DEFAULT_PINS);
const controller = new DashboardController(model, api, pollIntervalMs());
new HeaderView(app, model);
new ToolbarView(app, model, controller.intents);
const layout = el('main', { class: 'layout' });
const side = el('aside', { class: 'side' });
app.append(layout);
new CardsView(layout, model, controller.intents);
layout.append(side);
new ChartsView(side, model);
new ThresholdView(side, model, controller.intents);
controller.start();
