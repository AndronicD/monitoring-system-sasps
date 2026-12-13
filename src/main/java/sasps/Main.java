package sasps;

import sasps.alerts.AlertMonitor;
import sasps.alerts.AlertRule;
import sasps.bench.BenchProbe;
import sasps.bench.SyntheticCollector;
import sasps.config.Options;
import sasps.contracts.Metric;
import sasps.contracts.MetricCollector;
import sasps.dashboard.god.GodDashboardController;
import sasps.dashboard.mvc.DashboardController;
import sasps.dashboard.mvc.DashboardModel;
import sasps.dashboard.mvc.DashboardView;
import sasps.distribution.EventDistributor;
import sasps.distribution.EventDistributors;
import sasps.metrics.CpuCollector;
import sasps.metrics.GcCollector;
import sasps.metrics.MemoryCollector;
import sasps.metrics.NetworkCollector;
import sasps.metrics.ThreadCollector;
import sasps.metrics.UptimeCollector;
import sasps.monitoring.demo.MetricService;
import sasps.monitoring.demo.SampleHistory;
import sasps.server.Json;
import sasps.server.MonitorServer;

import com.sun.management.OperatingSystemMXBean;
import com.sun.net.httpserver.HttpHandler;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

public final class Main {
    private static final String TEXT = "text/plain; charset=utf-8";
    private static final String JSON = "application/json; charset=utf-8";

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        Options options = Options.parse(args);
        if (!(ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean os)) {
            throw new IllegalStateException("This JDK does not expose com.sun.management.OperatingSystemMXBean");
        }
        String interfaceName = options.syntheticOnly() ? "none"
            : NetworkCollector.selectInterface(options.requestedInterface());
        List<MetricCollector> collectors = new ArrayList<>();
        if (!options.syntheticOnly()) {
            collectors.addAll(List.of(new CpuCollector(os), new MemoryCollector(os), new GcCollector(),
                new UptimeCollector(ManagementFactory.getRuntimeMXBean()),
                new ThreadCollector(ManagementFactory.getThreadMXBean()), new NetworkCollector(interfaceName)));
        }
        List<AlertRule> rules = new ArrayList<>(options.alertRules());
        SyntheticCollector synthetic = null;
        if (options.benchmark()) {
            synthetic = new SyntheticCollector(options.syntheticMetrics());
            collectors.add(synthetic);
            rules.add(new AlertRule(SyntheticCollector.SPIKE, 0));
        }

        EventDistributor distributor = EventDistributors.create(
            options.variant("event-distribution"), options.pollIntervalMs());
        SampleHistory history = new SampleHistory(60);
        AlertMonitor alerts = new AlertMonitor(rules, 100);
        distributor.subscribe("history", history);
        distributor.subscribe("alerts", alerts);
        LongAdder extraSink = new LongAdder();
        for (int i = 0; i < options.extraSubscribers(); i++) {
            distributor.subscribe("extra-" + i, sample -> extraSink.add(sample.sequence()));
        }

        MetricService service = new MetricService(collectors, distributor, options.intervalMs());
        MonitorServer server = new MonitorServer(options.bindAddress(), options.port(), history, service,
            Json.metadata(collectors, options.intervalMs(), history.capacity(), interfaceName,
                options.variants()));
        server.addRoute("/alerts", JSON, () -> Json.alerts(alerts.recent(), alerts.total()));
        List<Metric> metrics = collectors.stream().flatMap(c -> c.metrics().stream()).toList();
        server.addHandler("/dashboard", dashboard(options.variant("dashboard"), history, metrics));
        BenchProbe probe = null;
        if (synthetic != null) {
            BenchProbe benchProbe = new BenchProbe(distributor, synthetic, options.intervalMs());
            alerts.onAlert(benchProbe::onAlert);
            server.addRoute("/bench/reset", TEXT, benchProbe::reset);
            server.addRoute("/bench/report", TEXT, benchProbe::report);
            benchProbe.startSpikes(options.spikeEveryMs());
            probe = benchProbe;
        }
        BenchProbe startedProbe = probe;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.close();
            if (startedProbe != null) {
                startedProbe.close();
            }
            service.close();
            distributor.close();
        }));
        service.start();
        server.start();
        System.out.println("LISTENING http://" + options.bindAddress() + ":" + server.port()
            + " interface=" + interfaceName + " variants=" + options.variants()
            + (options.benchmark() ? " benchmark=on" : ""));
    }

    /** Builds the dashboard handler for one variant; shared by startup and the contract tests. */
    public static HttpHandler dashboard(String variant, SampleHistory history, List<Metric> metrics) {
        if (variant.equals("god")) {
            return new GodDashboardController(history, metrics);
        }
        return new DashboardController(new DashboardModel(history, metrics),
            new DashboardView(DashboardController.VARIANT));
    }
}
