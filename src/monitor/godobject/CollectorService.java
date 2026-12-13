package sasps.monitor.godobject;

import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;
import oshi.hardware.GlobalMemory;
import oshi.software.os.OSFileStore;
import sasps.monitor.metric.MetricSample;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

// Intentionally combines hardware access, metric formatting, scheduling and publication.
public final class CollectorService implements AutoCloseable {
    private volatile List<MetricSample> latestSamples = List.of();
    private volatile Instant latestSamplesTime;
    private final Path diskPath;
    private final long periodMs;
    private final boolean useOshi;
    private final com.sun.management.OperatingSystemMXBean bean;
    private final CentralProcessor processor;
    private final GlobalMemory memory;
    private final OSFileStore diskStore;
    private long[] previousCpuTicks;
    private final List<Consumer<List<MetricSample>>> listeners =
            new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor();
    private boolean started;
    private boolean closed;

    public CollectorService() {
        this(Path.of(".").toAbsolutePath(), 1_000, false);
    }

    public CollectorService(Path diskPath, long periodMs, boolean useOshi) {
        if (periodMs <= 0) {
            throw new IllegalArgumentException("Collection period must be positive");
        }
        this.diskPath = Objects.requireNonNull(diskPath, "diskPath").toAbsolutePath().normalize();
        this.periodMs = periodMs;
        this.useOshi = useOshi;
        if (useOshi) {
            SystemInfo systemInfo = new SystemInfo();
            processor = systemInfo.getHardware().getProcessor();
            memory = systemInfo.getHardware().getMemory();
            previousCpuTicks = processor.getSystemCpuLoadTicks();
            // Select the most specific mount containing the requested path.
            OSFileStore selected = null;
            int mountLength = -1;
            for (OSFileStore store : systemInfo.getOperatingSystem().getFileSystem().getFileStores()) {
                Path mount = Path.of(store.getMount()).toAbsolutePath().normalize();
                if (this.diskPath.startsWith(mount) && mount.getNameCount() > mountLength) {
                    selected = store;
                    mountLength = mount.getNameCount();
                }
            }
            diskStore = selected;
            bean = null;
        } else {
            var operatingSystemBean = ManagementFactory.getOperatingSystemMXBean();
            if (!(operatingSystemBean instanceof com.sun.management.OperatingSystemMXBean supportedBean)) {
                throw new IllegalStateException("CPU and RAM metrics are unavailable through the JDK");
            }
            bean = supportedBean;
            processor = null;
            memory = null;
            diskStore = null;
        }
    }

    public List<MetricSample> getLatestSamples() {
        return latestSamples;
    }

    public Instant getLatestSamplesTime() {
        return latestSamplesTime;
    }

    public void addListener(Consumer<List<MetricSample>> listener) {
        listeners.add(Objects.requireNonNull(listener));
    }

    public void removeListener(Consumer<List<MetricSample>> listener) {
        listeners.remove(listener);
    }

    public synchronized void start() {
        if (closed) {
            throw new IllegalStateException("Service is closed");
        }
        if (started) {
            return;
        }
        started = true;
        scheduler.scheduleWithFixedDelay(this::collectAndPublish,
                periodMs, periodMs, TimeUnit.MILLISECONDS);
    }

    private void collectAndPublish() {
        List<MetricSample> samples = new ArrayList<>();
        String[] names = useOshi
                ? new String[]{"cpu.usage", "ram.total", "cpu.threads", "ram.occupied",
                    "disk.size", "disk.occupied", "cpu.physical.cores", "cpu.frequency"}
                : new String[]{"cpu.usage", "ram.total", "cpu.threads", "ram.occupied",
                    "disk.size", "disk.occupied"};
        for (String name : names) {
            try {
                double value;
                String unit;
                switch (name) {
                    case "cpu.usage" -> {
                        double load;
                        if (useOshi) {
                            long[] currentTicks = processor.getSystemCpuLoadTicks();
                            load = processor.getSystemCpuLoadBetweenTicks(previousCpuTicks, currentTicks);
                            previousCpuTicks = currentTicks;
                        } else {
                            load = bean.getCpuLoad();
                        }
                        if (!Double.isFinite(load) || load < 0 || load > 1) {
                            throw new IllegalStateException("CPU usage is currently unavailable");
                        }
                        value = load * 100.0;
                        unit = "percent";
                    }
                    case "ram.total" -> {
                        value = useOshi ? memory.getTotal() : bean.getTotalMemorySize();
                        unit = "Bytes";
                    }
                    case "ram.occupied" -> {
                        long total = useOshi ? memory.getTotal() : bean.getTotalMemorySize();
                        long free = useOshi ? memory.getAvailable() : bean.getFreeMemorySize();
                        if (total < 0 || free < 0 || free > total) {
                            throw new IllegalStateException("RAM usage is currently unavailable");
                        }
                        value = total - free;
                        unit = "Bytes";
                    }
                    case "cpu.threads" -> {
                        value = useOshi ? processor.getLogicalProcessorCount()
                                : Runtime.getRuntime().availableProcessors();
                        unit = "count";
                    }
                    case "disk.size", "disk.occupied" -> {
                        long total;
                        long free;
                        if (useOshi) {
                            if (diskStore == null || !diskStore.updateAttributes()) {
                                throw new IllegalStateException("Disk metrics are currently unavailable");
                            }
                            total = diskStore.getTotalSpace();
                            free = diskStore.getFreeSpace();
                        } else {
                            var store = Files.getFileStore(diskPath);
                            total = store.getTotalSpace();
                            free = store.getUnallocatedSpace();
                        }
                        value = name.equals("disk.size") ? total : total - free;
                        unit = "Bytes";
                    }
                    case "cpu.physical.cores" -> {
                        value = processor.getPhysicalProcessorCount();
                        unit = "count";
                    }
                    case "cpu.frequency" -> {
                        double total = 0;
                        int count = 0;
                        for (long frequency : processor.getCurrentFreq()) {
                            if (frequency > 0) {
                                total += frequency;
                                count++;
                            }
                        }
                        if (count == 0) {
                            throw new IllegalStateException("CPU frequency is currently unavailable");
                        }
                        value = total / count;
                        unit = "Hz";
                    }
                    default -> throw new IllegalStateException("Unknown metric: " + name);
                }
                samples.add(new MetricSample(name, value, unit, Instant.now()));
            } catch (Exception e) {
                System.err.println("Collection failed for " + name);
                e.printStackTrace(System.err);
            }
        }
        List<MetricSample> batch = List.copyOf(samples);
        latestSamples = batch;
        latestSamplesTime = Instant.now();
        for (Consumer<List<MetricSample>> listener : listeners) {
            try {
                listener.accept(batch);
            } catch (RuntimeException e) {
                System.err.println("Collector listener failed");
                e.printStackTrace(System.err);
            }
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        scheduler.shutdownNow();
    }
}
