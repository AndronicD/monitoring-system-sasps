package sasps.stats;

import static sasps.TestSuite.check;

public final class StatsTests {
    private StatsTests() {
    }

    public static void run() {
        double[] values = {4, 1, 3, 2, 5};
        check(Stats.median(values) == 3 && Stats.percentile(values, 0) == 1 && Stats.percentile(values, 100) == 5,
            "Percentile endpoints and median");
        check(Stats.percentile(new double[] {1, 2, 3, 4}, 50) == 2.5, "Percentile interpolates");
        check(Stats.iqr(new double[] {1, 2, 3, 4, 5}) == 2, "IQR");
        check(Double.isNaN(Stats.median(new double[0])), "Empty data has no median");
        check(values[0] == 4, "Statistics do not reorder caller data");

        Stats.MannWhitney three = Stats.mannWhitney(new double[] {1, 2, 3}, new double[] {4, 5, 6});
        check(three.method().equals("exact") && three.u() == 0 && close(three.p(), 0.1),
            "Exact test: fully separated n=3 groups give p = 2/20");
        Stats.MannWhitney five = Stats.mannWhitney(new double[] {1, 2, 3, 4, 5}, new double[] {6, 7, 8, 9, 10});
        check(close(five.p(), 2.0 / 252) && five.significant(0.05), "Exact test: separated n=5 groups significant");
        check(close(Stats.mannWhitney(new double[] {1, 3, 5}, new double[] {2, 4, 6}).p(), 0.7),
            "Exact test: interleaved groups not significant");
        Stats.MannWhitney ties = Stats.mannWhitney(new double[] {1, 1, 2, 2}, new double[] {2, 3, 3, 3});
        check(ties.method().equals("exact-permutation") && close(ties.p(), 6.0 / 70),
            "Small tied samples use the exact permutation distribution");
        check(close(Stats.mannWhitney(new double[] {12, 12, 12}, new double[] {14, 14, 14}).p(), 0.1),
            "Constant but different n=3 groups cannot reach significance");
        double[] left = new double[15];
        double[] right = new double[15];
        for (int i = 0; i < 15; i++) {
            left[i] = i / 3;
            right[i] = 10 + i / 3;
        }
        Stats.MannWhitney large = Stats.mannWhitney(left, right);
        check(large.method().equals("normal") && large.p() < 0.001, "Large tied samples use the normal approximation");
        check(Stats.mannWhitney(new double[] {7, 7}, new double[] {7, 7}).p() == 1, "Identical groups give p = 1");
        check(Double.isNaN(Stats.mannWhitney(new double[0], new double[] {1}).p()), "Empty group gives no p");
        check(close(Stats.normalCdf(1.959964), 0.975) && close(Stats.normalCdf(0), 0.5), "Normal CDF");
        double[] holm = Stats.holm(new double[] {0.01, 0.04, 0.03, Double.NaN, 0.005});
        check(close(holm[0], 0.03) && close(holm[1], 0.06) && close(holm[2], 0.06) && Double.isNaN(holm[3])
            && close(holm[4], 0.02), "Holm step-down adjustment is monotone and skips NaN");
        check(close(Stats.holm(new double[] {0.6, 0.7})[0], 1.0), "Holm caps adjusted p at 1");
    }

    private static boolean close(double actual, double expected) {
        return Math.abs(actual - expected) < 1e-4;
    }
}
