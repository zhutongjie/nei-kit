package cr.chromapie.neikit;

import java.util.function.LongFunction;

/** Probes must start from the same stock, returning null when a complete batch cannot fit. */
final class WholeRounds {
    private WholeRounds() {}

    static <T> T best(long limit, LongFunction<T> probe) {
        if (limit < 1) return null;
        T full = probe.apply(limit);
        if (full != null || limit == 1) return full;
        T best = probe.apply(1);
        if (best == null) return null;
        long low = 1, high = limit;
        while (high - low > 1) {
            long mid = low + (high - low) / 2;
            T attempt = probe.apply(mid);
            if (attempt == null) high = mid;
            else {
                best = attempt;
                low = mid;
            }
        }
        return best;
    }
}
