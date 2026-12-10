package com.bank.wealth.mcp.data;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;

/**
 * 确定性净值序列生成器。数据为测试用模拟数据：同一产品参数在任何环境下生成完全相同的序列，
 * 保证评测结果可复现。
 */
public final class NavGenerator {
    public static final LocalDate MARKET_DATE = LocalDate.of(2026, 12, 4);
    private static final int TRADING_DAYS_PER_YEAR = 252;

    private NavGenerator() {}

    /** 返回按日期升序的 [epochDay, 复权净值] 序列。 */
    public static List<double[]> generate(Product p) {
        LocalDate start = LocalDate.parse(p.establishDate);
        if (!start.isBefore(MARKET_DATE)) {
            start = MARKET_DATE.minusDays(7);
        }
        List<LocalDate> dates = tradingDays(start, MARKET_DATE);
        int n = dates.size();
        double[] nav = new double[n];
        nav[0] = 1.0;
        RandomGenerator rng = RandomGeneratorFactory.of("L128X1024MixRandom").create(p.nav.seed);
        List<Double> tail = p.nav.lastReturns;
        for (int i = 1; i < n; i++) {
            int tailIndex = i - (n - tail.size());
            double r;
            if (!tail.isEmpty() && tailIndex >= 0 && tailIndex < tail.size()) {
                r = tail.get(tailIndex);
            } else {
                double z = rng.nextGaussian();
                r = p.nav.annualDrift / TRADING_DAYS_PER_YEAR
                        + p.nav.annualVol / Math.sqrt(TRADING_DAYS_PER_YEAR) * z;
            }
            // 净值按 4 位小数生成，与真实净值披露精度一致；业绩指标基于披露值计算，
            // 保证对外返回的净值序列与内部计算使用的是同一组数据
            nav[i] = Math.round(Math.max(0.05, nav[i - 1] * (1 + r)) * 10000d) / 10000d;
        }
        List<double[]> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(new double[] {dates.get(i).toEpochDay(), nav[i]});
        }
        return out;
    }

    static List<LocalDate> tradingDays(LocalDate start, LocalDate end) {
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                days.add(d);
            }
        }
        return days;
    }
}
