package sasps.monitor.readers;

import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;

public class OshiCpuFrequencyReader implements CpuFrequencyReader {
    private final CentralProcessor processor = new SystemInfo().getHardware().getProcessor();

    @Override
    public double readValue() {
        long[] frequencies = processor.getCurrentFreq();
        if (frequencies.length == 0) {
            throw new IllegalStateException("CPU frequency is currently unavailable");
        }
        double total = 0;
        int availableFrequencies = 0;
        for (long frequency : frequencies) {
            if (frequency > 0) {
                total += frequency;
                availableFrequencies++;
            }
        }
        if (availableFrequencies == 0) {
            throw new IllegalStateException("CPU frequency is currently unavailable");
        }
        // OSHI returns one frequency per logical processor; average available readings.
        return total / availableFrequencies;
    }
}
