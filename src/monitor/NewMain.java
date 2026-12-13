package sasps.monitor;
import sasps.monitor.metric.MetricSample;
import sasps.monitor.godobject.CollectorService;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

//TIP To <b>Run</b> code, press <shortcut actionId="Run"/> or
// click the <icon src="AllIcons.Actions.Execute"/> icon in the gutter.
public final class NewMain {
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
    // false preserves the original JDK-only selection; true selects OSHI.
    boolean useOshi = false;
    CollectorService collectorService = new CollectorService(
            Path.of(".").toAbsolutePath(), 1_000, useOshi);
    IO.println("Running service: " + collectorService.getClass().getName());
    IO.println("Metric backend: " + (useOshi ? "OSHI" : "JDK"));
    collectorService.addListener(consoleListener);
    collectorService.start();
}
}
