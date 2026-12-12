import sasps.monitor.collectors.*;
import sasps.monitor.metric.MetricSample;
import sasps.monitor.readers.*;
import com.sun.management.OperatingSystemMXBean;
import sasps.monitor.collectors.Collector;
import sasps.monitor.collectors.CpuUsageCollector;
import sasps.monitor.collectors.RamTotalCollector;
import sasps.monitor.readers.JdkRamTotalReader;
import sasps.monitor.readers.MxBeanCpuUsageReader;
import sasps.monitor.services.CollectorService;

//TIP To <b>Run</b> code, press <shortcut actionId="Run"/> or
// click the <icon src="AllIcons.Actions.Execute"/> icon in the gutter.
Consumer<List<MetricSample>> consoleListener = samples -> {
    for(MetricSample sample : samples) {
//        System.out.printf("%s: %.2f %s\n",sample.name(),sample.value(),sample.unit());
        IO.println(sample.name()+": "+sample.value()+" "+sample.unit());
    }
};
void main() throws Exception{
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
    CollectorService collectorService = new CollectorService(List.of(cpuUsg,ramTot));
    collectorService.addListener(consoleListener);
    collectorService.start();
}

        private OperatingSystemMXBean os;