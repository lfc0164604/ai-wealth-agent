package com.bank.wealth.mcp.calc;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 统一计算口径（公式版本 {@value #FORMULA_VERSION}）。所有收益与回撤指标只在这里计算，智能体只负责解释结果。
 *
 * <ul>
 *   <li>近 N 日收益：结束日为最新净值日，起点为结束日回溯 N 个自然日；起点当日无净值时取其之前最近一个净值日。</li>
 *   <li>成立不足一年：不输出近一年收益，只输出成立以来及有完整数据的区间。</li>
 *   <li>最大回撤：内部保留负值，对外同时给出正数幅度。</li>
 * </ul>
 */
public final class PerformanceCalculator {
    public static final String FORMULA_VERSION = "perf_v1";

    private PerformanceCalculator() {}

    public record Window(String label, Integer days, Double value, String startDate, String endDate, String status) {}

    public record Result(
            String productCode,
            String navDate,
            double latestNav,
            LocalDate firstNavDate,
            List<Window> returns,
            List<Window> maxDrawdowns,
            Double volatility1y,
            String formulaVersion) {}

    /** series：按日期升序的 [epochDay, 复权净值]。 */
    public static Result compute(String code, List<double[]> series) {
        int lastIdx = series.size() - 1;
        long lastDay = (long) series.get(lastIdx)[0];
        double lastNav = series.get(lastIdx)[1];
        LocalDate first = LocalDate.ofEpochDay((long) series.get(0)[0]);

        List<Window> returns = new ArrayList<>();
        returns.add(window("since_inception", null, series, lastIdx));
        for (int d : new int[] {30, 90, 180, 365, 1095}) {
            returns.add(window(label(d), d, series, lastIdx));
        }
        List<Window> mdds = new ArrayList<>();
        for (int d : new int[] {365, 1095}) {
            mdds.add(drawdown(label(d), d, series, lastIdx));
        }
        mdds.add(drawdown("since_inception", null, series, lastIdx));
        return new Result(code, LocalDate.ofEpochDay(lastDay).toString(), lastNav, first,
                returns, mdds, volatility(series, lastIdx, 365), FORMULA_VERSION);
    }

    static String label(int days) {
        return switch (days) {
            case 30 -> "1m";
            case 90 -> "3m";
            case 180 -> "6m";
            case 365 -> "1y";
            case 1095 -> "3y";
            default -> String.valueOf(days);
        };
    }

    static Window window(String label, Integer days, List<double[]> s, int lastIdx) {
        long endDay = (long) s.get(lastIdx)[0];
        int startIdx = 0;
        String status = "ok";
        if (days != null) {
            long anchor = endDay - days;
            startIdx = floorIndex(s, anchor);
            if (startIdx < 0) {
                // 起点之前没有任何净值：数据不足，不计算。
                return new Window(label, days, null, null, LocalDate.ofEpochDay(endDay).toString(),
                        "insufficient_history");
            }
            if (LocalDate.ofEpochDay((long) s.get(startIdx)[0]).isBefore(LocalDate.ofEpochDay(anchor).minusDays(15))) {
                status = "anchor_fallback";
            }
        }
        if (lastIdx - startIdx < 2) {
            return new Window(label, days, null, null, LocalDate.ofEpochDay(endDay).toString(),
                    "insufficient_history");
        }
        double v = s.get(lastIdx)[1] / s.get(startIdx)[1] - 1;
        return new Window(label, days, v, LocalDate.ofEpochDay((long) s.get(startIdx)[0]).toString(),
                LocalDate.ofEpochDay(endDay).toString(), status);
    }

    static Window drawdown(String label, Integer days, List<double[]> s, int lastIdx) {
        int startIdx = 0;
        if (days != null) {
            startIdx = floorIndex(s, (long) s.get(lastIdx)[0] - days);
            if (startIdx < 0) {
                return new Window(label, days, null, null, null, "insufficient_history");
            }
        }
        double peak = Double.NEGATIVE_INFINITY;
        double mdd = 0;
        for (int i = startIdx; i <= lastIdx; i++) {
            peak = Math.max(peak, s.get(i)[1]);
            mdd = Math.min(mdd, s.get(i)[1] / peak - 1);
        }
        return new Window(label, days, mdd, LocalDate.ofEpochDay((long) s.get(startIdx)[0]).toString(),
                LocalDate.ofEpochDay((long) s.get(lastIdx)[0]).toString(), "ok");
    }

    static Double volatility(List<double[]> s, int lastIdx, int days) {
        int startIdx = floorIndex(s, (long) s.get(lastIdx)[0] - days);
        if (startIdx < 0 || lastIdx - startIdx < 20) {
            return null;
        }
        double[] r = new double[lastIdx - startIdx];
        for (int i = startIdx + 1; i <= lastIdx; i++) {
            r[i - startIdx - 1] = s.get(i)[1] / s.get(i - 1)[1] - 1;
        }
        double mean = 0;
        for (double x : r) {
            mean += x;
        }
        mean /= r.length;
        double var = 0;
        for (double x : r) {
            var += (x - mean) * (x - mean);
        }
        var /= r.length - 1;
        return Math.sqrt(var) * Math.sqrt(252);
    }

    /** 不晚于 day 的最后一个下标；不存在返回 -1。 */
    static int floorIndex(List<double[]> s, long day) {
        int lo = 0;
        int hi = s.size() - 1;
        int ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if ((long) s.get(mid)[0] <= day) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ans;
    }
}
