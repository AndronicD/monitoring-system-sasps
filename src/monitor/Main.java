package sasps.monitor;
import sasps.monitor.collectors.*;
import sasps.monitor.metric.MetricSample;
import sasps.monitor.readers.*;
import sasps.monitor.services.CollectorService;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

//TIP To <b>Run</b> code, press <shortcut actionId="Run"/> or
// click the <icon src="AllIcons.Actions.Execute"/> icon in the gutter.
public final class Main {
    public static void main(String[] args) throws Exception {
Consumer<List<MetricSample>> consoleListener = samples -> {
    for(MetricSample sample : samples) {
//        System.out.printf("%s: %.2f %s\n",sample.name(),sample.value(),sample.unit());
        IO.println(sample.name()+": "+sample.value()+" "+sample.unit());
    }
};
    //TIP Press <shortcut actionId="ShowIntentionActions"/> with your caret at the highlighted text
    // to see how IntelliJ IDEA suggests fixing it.
    IO.println("Hello and welcome!");

    for (int i = 1; i <= 10; i++) {
        //TIP Press <shortcut actionId="Debug"/> to start debugging your code. We have set one <icon src="AllIcons.Debugger.Db_set_breakpoint"/> breakpoint
        // for you, but you can always add more by pressing <shortcut actionId="ToggleLineBreakpoint"/>.
        IO.println("i = " + i);
    }
//    var bean = ManagementFactory.getOperatingSystemMXBean();
//    if (bean instanceof com.sun.management.OperatingSystemMXBean os) {
//    double cpuLoad = os.getCpuLoad();
//    IO.println("CPU load is "+ cpuLoad*100);
//    }
    sasps.monitor.collectors.Collector cpuUsg = new CpuUsageCollector(new MxBeanCpuUsageReader());
    IO.println("CPU load is "+cpuUsg.collect().value());
    Collector ramTot= new RamTotalCollector(new JdkRamTotalReader());
    IO.println("RAM total is "+(long)ramTot.collect().value());
    Collector cpuThreads = new CpuThreadsCollector(new JdkCpuThreadsReader());
    Collector ramOccupied = new RamOccupiedCollector(new JdkRamOccupiedReader());
    // Measure the filesystem containing the working directory, without assuming a drive letter.
    Path diskPath = Path.of(".").toAbsolutePath();
    Collector diskSize = new DiskSizeCollector(new JdkDiskSizeReader(diskPath));
    Collector diskOccupied = new DiskOccupiedCollector(new JdkDiskOccupiedReader(diskPath));
    // Physical core count and frequency are not exposed by the JDK; use OSHI for those metrics.
    CollectorService collectorService = new CollectorService(List.of(
            cpuUsg, ramTot, cpuThreads, ramOccupied, diskSize, diskOccupied));
    collectorService.addListener(consoleListener);
    collectorService.start();
}
}
