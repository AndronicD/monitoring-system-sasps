package sasps.stats;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Descriptive statistics and the Mann-Whitney U test used to compare pattern and anti-pattern runs. */
public final class Stats {
    private static final int EXACT_LIMIT = 30;
    private static final int PERMUTATION_LIMIT = 20;

    private Stats() {
    }

    /** Linear-interpolated percentile (0..100); NaN for an empty input. */
    public static double percentile(double[] values, double p) {
        if (values.length == 0) {
            return Double.NaN;
        }
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        double rank = p / 100.0 * (sorted.length - 1);
        int low = (int) Math.floor(rank);
        int high = (int) Math.ceil(rank);
        return sorted[low] + (sorted[high] - sorted[low]) * (rank - low);
    }

    public static double median(double[] values) {
        return percentile(values, 50);
    }

    public static double iqr(double[] values) {
        return percentile(values, 75) - percentile(values, 25);
    }

    /**
     * Holm-Bonferroni step-down adjusted p-values, in input order. NaN entries are not part of the
     * family and stay NaN. Compare the adjusted values directly with alpha.
     */
    public static double[] holm(double[] p) {
        Integer[] order = new Integer[p.length];
        int m = 0;
        for (int i = 0; i < p.length; i++) {
            if (!Double.isNaN(p[i])) {
                order[m++] = i;
            }
        }
        Integer[] family = Arrays.copyOf(order, m);
        Arrays.sort(family, (x, y) -> Double.compare(p[x], p[y]));
        double[] adjusted = new double[p.length];
        Arrays.fill(adjusted, Double.NaN);
        double running = 0;
        for (int k = 0; k < m; k++) {
            running = Math.max(running, Math.min(1, (m - k) * p[family[k]]));
            adjusted[family[k]] = running;
        }
        return adjusted;
    }

    /**
     * Two-sided Mann-Whitney U test. Uses the exact null distribution for samples without ties
     * (each n <= 30), an exact permutation over tied ranks when n1 + n2 <= 20, otherwise the normal
     * approximation with tie and continuity corrections.
     */
    public static MannWhitney mannWhitney(double[] a, double[] b) {
        int n1 = a.length;
        int n2 = b.length;
        if (n1 == 0 || n2 == 0) {
            return new MannWhitney(Double.NaN, Double.NaN, "insufficient data");
        }
        double[] all = new double[n1 + n2];
        System.arraycopy(a, 0, all, 0, n1);
        System.arraycopy(b, 0, all, n1, n2);
        double[] sorted = all.clone();
        Arrays.sort(sorted);
        Map<Double, Double> ranks = new HashMap<>();
        double tieTerm = 0;
        for (int i = 0; i < sorted.length; ) {
            int j = i;
            while (j < sorted.length && sorted[j] == sorted[i]) {
                j++;
            }
            int ties = j - i;
            ranks.put(sorted[i], (i + 1 + j) / 2.0);
            tieTerm += (double) ties * ties * ties - ties;
            i = j;
        }
        double rankSumA = 0;
        for (double value : a) {
            rankSumA += ranks.get(value);
        }
        double u1 = rankSumA - n1 * (n1 + 1) / 2.0;
        double u = Math.min(u1, (double) n1 * n2 - u1);
        if (tieTerm == 0 && n1 <= EXACT_LIMIT && n2 <= EXACT_LIMIT) {
            return new MannWhitney(u1, Math.min(1.0, 2 * exactCdf(n1, n2, (int) u)), "exact");
        }
        if (n1 + n2 <= PERMUTATION_LIMIT) {
            double[] allRanks = new double[n1 + n2];
            for (int i = 0; i < all.length; i++) {
                allRanks[i] = ranks.get(all[i]);
            }
            double observed = Math.abs(rankSumA - n1 * (n1 + n2 + 1) / 2.0);
            long[] counts = new long[2];
            permute(allRanks, 0, n1, 0, n1 * (n1 + n2 + 1) / 2.0, observed, counts);
            return new MannWhitney(u1, (double) counts[0] / counts[1], "exact-permutation");
        }
        double n = n1 + n2;
        double mean = n1 * n2 / 2.0;
        double variance = n1 * n2 / 12.0 * ((n + 1) - tieTerm / (n * (n - 1)));
        if (variance == 0) {
            return new MannWhitney(u1, 1.0, "normal");
        }
        double z = (Math.abs(u1 - mean) - 0.5) / Math.sqrt(variance);
        return new MannWhitney(u1, Math.min(1.0, 2 * (1 - normalCdf(Math.max(z, 0)))), "normal");
    }

    /** Enumerates every split of the pooled ranks; counts[0] = splits at least as extreme, counts[1] = all. */
    private static void permute(double[] ranks, int from, int left, double sum, double expected,
                                double observed, long[] counts) {
        if (left == 0) {
            counts[1]++;
            if (Math.abs(sum - expected) >= observed - 1e-9) {
                counts[0]++;
            }
            return;
        }
        for (int i = from; i <= ranks.length - left; i++) {
            permute(ranks, i + 1, left - 1, sum + ranks[i], expected, observed, counts);
        }
    }

    /** P(U <= u) under H0 for sample sizes m, n without ties. */
    private static double exactCdf(int m, int n, int u) {
        double[][][] memo = new double[m + 1][n + 1][];
        double count = 0;
        for (int k = 0; k <= u; k++) {
            count += ways(m, n, k, memo);
        }
        double total = 1;
        for (int i = 1; i <= m; i++) {
            total = total * (n + i) / i;
        }
        return count / total;
    }

    private static double ways(int m, int n, int u, double[][][] memo) {
        if (u < 0 || u > m * n) {
            return 0;
        }
        if (m == 0 || n == 0) {
            return u == 0 ? 1 : 0;
        }
        if (memo[m][n] == null) {
            memo[m][n] = new double[m * n + 1];
            Arrays.fill(memo[m][n], -1);
        }
        if (memo[m][n][u] < 0) {
            memo[m][n][u] = ways(m - 1, n, u - n, memo) + ways(m, n - 1, u, memo);
        }
        return memo[m][n][u];
    }

    /** Standard normal CDF (Abramowitz-Stegun 7.1.26 erf approximation, error below 1.5e-7). */
    static double normalCdf(double z) {
        double x = Math.abs(z) / Math.sqrt(2);
        double t = 1 / (1 + 0.3275911 * x);
        double erf = 1 - t * (0.254829592 + t * (-0.284496736 + t * (1.421413741
            + t * (-1.453152027 + t * 1.061405429)))) * Math.exp(-x * x);
        return z >= 0 ? 0.5 * (1 + erf) : 0.5 * (1 - erf);
    }

    /** u is U for the first sample; p is two-sided. */
    public record MannWhitney(double u, double p, String method) {
        public boolean significant(double alpha) {
            return p < alpha;
        }
    }
}
