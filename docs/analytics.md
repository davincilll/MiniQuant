# 分析报表模块 (Analytics)

## 概述

分析报表模块负责策略绩效分析、可视化展示和报告生成，帮助用户理解策略表现和风险特征。

## 功能清单

### 1. 绩效指标 (Performance Metrics)

#### 1.1 完整指标集

```kotlin
data class ComprehensiveMetrics(
    // ===== 收益指标 =====
    val totalReturn: Double,                    // 总收益率
    val annualizedReturn: Double,               // 年化收益率
    val monthlyReturns: Map<YearMonth, Double>, // 月度收益
    val dailyReturns: List<DailyReturn>,        // 日收益序列
    val cumulativeReturn: Double,               // 累计收益
    
    // ===== 风险指标 =====
    val maxDrawdown: MaxDrawdownResult,         // 最大回撤详情
    val avgDrawdown: Double,                    // 平均回撤
    val maxDrawdownDuration: Duration,          // 最大回撤持续时间
    val volatility: VolatilityMetrics,          // 波动率指标
    val valueAtRisk: VaRMetrics,                // VaR 指标
    
    // ===== 风险调整收益 =====
    val sharpeRatio: Double,                    // 夏普比率
    val sortinoRatio: Double,                   // 索提诺比率
    val calmarRatio: Double,                    // 卡玛比率
    val treynorRatio: Double?,                  // 特雷诺比率 (需要 Beta)
    val informationRatio: Double?,              // 信息比率
    val omegaRatio: Double,                     // Omega 比率
    
    // ===== 交易统计 =====
    val tradeStatistics: TradeStatistics,
    
    // ===== 持仓分析 =====
    val holdingAnalysis: HoldingAnalysis,
    
    // ===== 基准对比 =====
    val benchmarkComparison: BenchmarkComparison?
)

data class VolatilityMetrics(
    val dailyVolatility: Double,       // 日波动率
    val annualizedVolatility: Double,  // 年化波动率
    val downsideDeviation: Double,     // 下行偏差
    val upsideVolatility: Double       // 上行波动率
)

data class VaRMetrics(
    val var95: Double,      // 95% 置信度 VaR
    val var99: Double,      // 99% 置信度 VaR
    val cvar95: Double,     // 95% CVaR (条件 VaR)
    val cvar99: Double      // 99% CVaR
)

data class TradeStatistics(
    val totalTrades: Int,              // 总交易次数
    val winningTrades: Int,            // 盈利次数
    val losingTrades: Int,             // 亏损次数
    val winRate: Double,               // 胜率
    val avgWin: Double,                // 平均盈利
    val avgLoss: Double,               // 平均亏损
    val maxWin: Double,                // 最大单笔盈利
    val maxLoss: Double,               // 最大单笔亏损
    val profitFactor: Double,          // 盈亏比
    val payoffRatio: Double,           // 平均盈亏比
    val expectancy: Double,            // 期望值
    val maxConsecutiveWins: Int,       // 最大连胜
    val maxConsecutiveLosses: Int,     // 最大连亏
    val avgTradesPerDay: Double,       // 日均交易次数
    val avgTradesPerMonth: Double      // 月均交易次数
)

data class HoldingAnalysis(
    val avgHoldingTime: Duration,      // 平均持仓时间
    val medianHoldingTime: Duration,   // 中位数持仓时间
    val maxHoldingTime: Duration,      // 最长持仓时间
    val minHoldingTime: Duration,      // 最短持仓时间
    val avgWinHoldingTime: Duration,   // 盈利持仓时间
    val avgLossHoldingTime: Duration   // 亏损持仓时间
)

data class BenchmarkComparison(
    val benchmark: String,             // 基准名称 (e.g., "BTC Buy & Hold")
    val alpha: Double,                 // Alpha
    val beta: Double,                  // Beta
    val correlation: Double,           // 相关系数
    val trackingError: Double,         // 跟踪误差
    val excessReturn: Double,          // 超额收益
    val informationRatio: Double       // 信息比率
)
```

#### 1.2 指标计算器

```kotlin
class MetricsCalculator {
    
    fun calculate(equityCurve: List<EquityPoint>, trades: List<TradeRecord>): ComprehensiveMetrics {
        val returns = calculateReturns(equityCurve)
        
        return ComprehensiveMetrics(
            totalReturn = calculateTotalReturn(equityCurve),
            annualizedReturn = calculateAnnualizedReturn(returns),
            monthlyReturns = calculateMonthlyReturns(returns),
            dailyReturns = returns,
            cumulativeReturn = calculateCumulativeReturn(equityCurve),
            
            maxDrawdown = calculateMaxDrawdown(equityCurve),
            avgDrawdown = calculateAvgDrawdown(equityCurve),
            maxDrawdownDuration = calculateMaxDrawdownDuration(equityCurve),
            volatility = calculateVolatility(returns),
            valueAtRisk = calculateVaR(returns),
            
            sharpeRatio = calculateSharpeRatio(returns),
            sortinoRatio = calculateSortinoRatio(returns),
            calmarRatio = calculateCalmarRatio(returns),
            treynorRatio = null, // 需要 Beta
            informationRatio = null,
            omegaRatio = calculateOmegaRatio(returns),
            
            tradeStatistics = calculateTradeStatistics(trades),
            holdingAnalysis = calculateHoldingAnalysis(trades),
            benchmarkComparison = null
        )
    }
    
    /**
     * 计算夏普比率
     */
    fun calculateSharpeRatio(
        returns: List<Double>,
        riskFreeRate: Double = 0.02
    ): Double {
        if (returns.isEmpty()) return 0.0
        
        val avgReturn = returns.average()
        val stdDev = returns.standardDeviation()
        
        if (stdDev == 0.0) return 0.0
        
        val annualizedReturn = avgReturn * 252
        val annualizedStdDev = stdDev * sqrt(252.0)
        
        return (annualizedReturn - riskFreeRate) / annualizedStdDev
    }
    
    /**
     * 计算索提诺比率
     */
    fun calculateSortinoRatio(
        returns: List<Double>,
        targetReturn: Double = 0.0,
        riskFreeRate: Double = 0.02
    ): Double {
        if (returns.isEmpty()) return 0.0
        
        val avgReturn = returns.average()
        val downsideReturns = returns.filter { it < targetReturn }
        
        if (downsideReturns.isEmpty()) return Double.POSITIVE_INFINITY
        
        val downsideDeviation = sqrt(
            downsideReturns.map { (targetReturn - it).pow(2) }.average()
        )
        
        val annualizedReturn = avgReturn * 252
        val annualizedDownsideDev = downsideDeviation * sqrt(252.0)
        
        return (annualizedReturn - riskFreeRate) / annualizedDownsideDev
    }
    
    /**
     * 计算最大回撤
     */
    fun calculateMaxDrawdown(equityCurve: List<EquityPoint>): MaxDrawdownResult {
        var peak = BigDecimal.ZERO
        var peakTime = Instant.now()
        var maxDrawdown = 0.0
        var maxDrawdownStart = Instant.now()
        var maxDrawdownEnd = Instant.now()
        var currentDrawdownStart = Instant.now()
        
        equityCurve.forEach { point ->
            if (point.equity > peak) {
                peak = point.equity
                peakTime = point.timestamp
                currentDrawdownStart = point.timestamp
            }
            
            val drawdown = if (peak > BigDecimal.ZERO) {
                (peak - point.equity).divide(peak, 8, RoundingMode.HALF_UP).toDouble()
            } else 0.0
            
            if (drawdown > maxDrawdown) {
                maxDrawdown = drawdown
                maxDrawdownStart = peakTime
                maxDrawdownEnd = point.timestamp
            }
        }
        
        return MaxDrawdownResult(
            maxDrawdown = maxDrawdown,
            startTime = maxDrawdownStart,
            endTime = maxDrawdownEnd,
            peakEquity = peak,
            troughEquity = equityCurve.find { it.timestamp == maxDrawdownEnd }?.equity ?: BigDecimal.ZERO
        )
    }
    
    /**
     * 计算 VaR
     */
    fun calculateVaR(returns: List<Double>, confidence: Double = 0.95): Double {
        val sortedReturns = returns.sorted()
        val index = ((1 - confidence) * sortedReturns.size).toInt()
        return -sortedReturns.getOrElse(index) { 0.0 }
    }
    
    /**
     * 计算 CVaR (Expected Shortfall)
     */
    fun calculateCVaR(returns: List<Double>, confidence: Double = 0.95): Double {
        val var = calculateVaR(returns, confidence)
        return -returns.filter { it < -var }.average()
    }
    
    /**
     * 计算 Omega 比率
     */
    fun calculateOmegaRatio(returns: List<Double>, threshold: Double = 0.0): Double {
        val gains = returns.filter { it > threshold }.sumOf { it - threshold }
        val losses = returns.filter { it <= threshold }.sumOf { threshold - it }
        
        return if (losses > 0.0) gains / losses else Double.POSITIVE_INFINITY
    }
    
    /**
     * 计算交易统计
     */
    fun calculateTradeStatistics(trades: List<TradeRecord>): TradeStatistics {
        if (trades.isEmpty()) {
            return TradeStatistics(
                totalTrades = 0, winningTrades = 0, losingTrades = 0,
                winRate = 0.0, avgWin = 0.0, avgLoss = 0.0,
                maxWin = 0.0, maxLoss = 0.0, profitFactor = 0.0,
                payoffRatio = 0.0, expectancy = 0.0,
                maxConsecutiveWins = 0, maxConsecutiveLosses = 0,
                avgTradesPerDay = 0.0, avgTradesPerMonth = 0.0
            )
        }
        
        val pnls = trades.map { it.pnlPercent }
        val wins = pnls.filter { it > 0 }
        val losses = pnls.filter { it < 0 }
        
        return TradeStatistics(
            totalTrades = trades.size,
            winningTrades = wins.size,
            losingTrades = losses.size,
            winRate = wins.size.toDouble() / trades.size,
            avgWin = if (wins.isNotEmpty()) wins.average() else 0.0,
            avgLoss = if (losses.isNotEmpty()) losses.average().let { it } else 0.0,
            maxWin = pnls.maxOrNull() ?: 0.0,
            maxLoss = pnls.minOrNull() ?: 0.0,
            profitFactor = calculateProfitFactor(trades),
            payoffRatio = if (losses.isNotEmpty()) wins.average() / losses.average().let { kotlin.math.abs(it) } else Double.POSITIVE_INFINITY,
            expectancy = calculateExpectancy(trades),
            maxConsecutiveWins = calculateMaxConsecutive(pnls) { it > 0 },
            maxConsecutiveLosses = calculateMaxConsecutive(pnls) { it < 0 },
            avgTradesPerDay = trades.size.toDouble() / calculateTradingDays(trades),
            avgTradesPerMonth = trades.size.toDouble() / calculateTradingMonths(trades)
        )
    }
}
```

---

### 2. 资金曲线 (Equity Curve)

#### 2.1 曲线数据

```kotlin
data class EquityPoint(
    val timestamp: Instant,
    val equity: BigDecimal,
    val cash: BigDecimal,
    val positionValue: BigDecimal,
    val drawdown: Double,
    val dailyReturn: Double
)

data class EquityCurve(
    val points: List<EquityPoint>,
    val benchmarkPoints: List<EquityPoint>? = null
) {
    val timestamps: List<Instant> get() = points.map { it.timestamp }
    val equities: List<BigDecimal> get() = points.map { it.equity }
    val drawdowns: List<Double> get() = points.map { it.drawdown }
    val dailyReturns: List<Double> get() = points.map { it.dailyReturn }
    
    /**
     * 重采样到指定频率
     */
    fun resample(freq: Frequency): EquityCurve {
        return when (freq) {
            Frequency.DAILY -> this
            Frequency.WEEKLY -> resampleByWeek()
            Frequency.MONTHLY -> resampleByMonth()
        }
    }
}
```

#### 2.2 曲线生成器

```kotlin
class EquityCurveGenerator {
    
    fun generate(
        initialCapital: BigDecimal,
        trades: List<TradeRecord>,
        feeModel: FeeModel
    ): EquityCurve {
        val points = mutableListOf<EquityPoint>()
        var currentEquity = initialCapital
        var cash = initialCapital
        var positionValue = BigDecimal.ZERO
        var peakEquity = initialCapital
        
        // 按时间排序交易
        val sortedTrades = trades.sortedBy { it.entryTime }
        
        // 生成每日资金点
        // (简化实现，实际应考虑持仓市值变化)
        sortedTrades.forEach { trade ->
            // 更新资金
            currentEquity += trade.pnl
            cash += trade.pnl - trade.fees
            positionValue = BigDecimal.ZERO  // 简化
            
            // 计算回撤
            if (currentEquity > peakEquity) {
                peakEquity = currentEquity
            }
            val drawdown = if (peakEquity > BigDecimal.ZERO) {
                (peakEquity - currentEquity).divide(peakEquity, 8, RoundingMode.HALF_UP).toDouble()
            } else 0.0
            
            points.add(
                EquityPoint(
                    timestamp = trade.exitTime,
                    equity = currentEquity,
                    cash = cash,
                    positionValue = positionValue,
                    drawdown = drawdown,
                    dailyReturn = 0.0 // 需要计算
                )
            )
        }
        
        return EquityCurve(points)
    }
}
```

---

### 3. 可视化 (Visualization)

#### 3.1 图表类型

```kotlin
enum class ChartType {
    EQUITY_CURVE,           // 资金曲线
    DRAWDOWN,               // 回撤图
    MONTHLY_RETURNS,        // 月度收益柱状图
    DAILY_RETURNS_DIST,     // 日收益分布
    TRADES_SCATTER,         // 交易散点图
    UNDERWATER,             // 水下图
    ROLLING_SHARPE,         // 滚动夏普
    ROLLING_VOLATILITY,     // 滚动波动率
    SECTOR_EXPOSURE,        // 板块暴露
    POSITION_CONCENTRATION  // 仓位集中度
}

data class Chart(
    val type: ChartType,
    val title: String,
    val data: ChartData,
    val options: ChartOptions = ChartOptions()
)

data class ChartOptions(
    val width: Int = 800,
    val height: Int = 400,
    val showLegend: Boolean = true,
    val showGrid: Boolean = true,
    val colors: List<String> = listOf("#2196F3", "#F44336", "#4CAF50"),
    val xAxisLabel: String? = null,
    val yAxisLabel: String? = null
)
```

#### 3.2 图表生成器

```kotlin
class ChartGenerator {
    
    fun generateEquityCurveChart(
        equityCurve: EquityCurve,
        benchmarkCurve: EquityCurve? = null
    ): Chart {
        val data = mutableListOf<Series>()
        
        // 策略曲线
        data.add(
            Series.Line(
                name = "Strategy",
                x = equityCurve.timestamps,
                y = equityCurve.equities
            )
        )
        
        // 基准曲线
        benchmarkCurve?.let { bench ->
            data.add(
                Series.Line(
                    name = "Benchmark",
                    x = bench.timestamps,
                    y = bench.equities,
                    style = LineStyle(dash = DashType.DASHED)
                )
            )
        }
        
        return Chart(
            type = ChartType.EQUITY_CURVE,
            title = "Equity Curve",
            data = ChartData.MultiSeries(data),
            options = ChartOptions(
                yAxisLabel = "Equity ($)",
                xAxisLabel = "Date"
            )
        )
    }
    
    fun generateDrawdownChart(equityCurve: EquityCurve): Chart {
        return Chart(
            type = ChartType.DRAWDOWN,
            title = "Drawdown",
            data = ChartData.SingleSeries(
                x = equityCurve.timestamps,
                y = equityCurve.drawdowns.map { -it * 100 }  // 显示为负百分比
            ),
            options = ChartOptions(
                colors = listOf("#F44336"),
                yAxisLabel = "Drawdown (%)",
                xAxisLabel = "Date"
            )
        )
    }
    
    fun generateMonthlyReturnsChart(monthlyReturns: Map<YearMonth, Double>): Chart {
        val sortedReturns = monthlyReturns.toSortedMap()
        
        return Chart(
            type = ChartType.MONTHLY_RETURNS,
            title = "Monthly Returns",
            data = ChartData.Bar(
                categories = sortedReturns.keys.map { it.toString() },
                values = sortedReturns.values.map { it * 100 },
                colors = sortedReturns.values.map { 
                    if (it >= 0) "#4CAF50" else "#F44336" 
                }
            ),
            options = ChartOptions(
                yAxisLabel = "Return (%)",
                xAxisLabel = "Month"
            )
        )
    }
    
    fun generateTradeScatterChart(trades: List<TradeRecord>): Chart {
        return Chart(
            type = ChartType.TRADES_SCATTER,
            title = "Trade PnL Distribution",
            data = ChartData.Scatter(
                x = trades.map { it.holdingTime.toHours() },
                y = trades.map { it.pnlPercent * 100 },
                colors = trades.map { 
                    if (it.pnlPercent >= 0) "#4CAF50" else "#F44336" 
                }
            ),
            options = ChartOptions(
                xAxisLabel = "Holding Time (hours)",
                yAxisLabel = "PnL (%)"
            )
        )
    }
}
```

---

### 4. 报告生成 (Report Generation)

#### 4.1 报告结构

```kotlin
data class BacktestReport(
    val metadata: ReportMetadata,
    val summary: SummarySection,
    val performance: PerformanceSection,
    val risk: RiskSection,
    val trades: TradesSection,
    val charts: List<Chart>,
    val generatedAt: Instant
)

data class ReportMetadata(
    val strategyName: String,
    val symbol: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val initialCapital: BigDecimal,
    val currency: String = "USDT",
    val parameters: Map<String, Any>
)

data class SummarySection(
    val headline: String,
    val keyMetrics: Map<String, String>,
    val verdict: Verdict
)

enum class Verdict {
    EXCELLENT,  // 夏普 > 2, 回撤 < 10%
    GOOD,       // 夏普 > 1, 回撤 < 20%
    MODERATE,   // 夏普 > 0.5, 回撤 < 30%
    POOR        // 其他
}

data class PerformanceSection(
    val metrics: ComprehensiveMetrics,
    val equityCurve: EquityCurve,
    val monthlyReturns: Map<YearMonth, Double>
)

data class RiskSection(
    val maxDrawdown: MaxDrawdownResult,
    val varMetrics: VaRMetrics,
    val volatilityMetrics: VolatilityMetrics,
    val worstDays: List<WorstDay>
)

data class TradesSection(
    val statistics: TradeStatistics,
    val allTrades: List<TradeRecord>,
    val topWins: List<TradeRecord>,
    val topLosses: List<TradeRecord>
)
```

#### 4.2 HTML 报告生成器

```kotlin
class HtmlReportGenerator {
    
    fun generate(report: BacktestReport): String {
        return """
            <!DOCTYPE html>
            <html>
            <head>
                <title>Backtest Report - ${report.metadata.strategyName}</title>
                <style>
                    ${generateStyles()}
                </style>
            </head>
            <body>
                <div class="container">
                    ${generateHeader(report.metadata)}
                    ${generateSummary(report.summary)}
                    ${generatePerformanceSection(report.performance)}
                    ${generateRiskSection(report.risk)}
                    ${generateTradesSection(report.trades)}
                    ${generateCharts(report.charts)}
                    ${generateFooter(report.generatedAt)}
                </div>
                <script>
                    ${generateChartScripts(report.charts)}
                </script>
            </body>
            </html>
        """.trimIndent()
    }
    
    private fun generateSummary(summary: SummarySection): String {
        return """
            <div class="summary">
                <h2>${summary.headline}</h2>
                <div class="verdict ${summary.verdict.name.lowercase()}">
                    ${summary.verdict}
                </div>
                <div class="key-metrics">
                    ${summary.keyMetrics.map { (key, value) ->
                        "<div class='metric'><span class='label'>$key</span><span class='value'>$value</span></div>"
                    }.joinToString("\n")}
                </div>
            </div>
        """.trimIndent()
    }
    
    // ... 其他生成方法
}
```

---

### 5. 实时监控 (Real-time Monitoring)

#### 5.1 实时指标

```kotlin
class RealtimeMonitor(
    private val metricsCalculator: MetricsCalculator
) {
    private val recentEquity = CircularBuffer<EquityPoint>(252)  // 近一年
    private val recentReturns = CircularBuffer<Double>(252)
    
    @Scheduled(fixedRate = 60000)  // 每分钟更新
    fun updateMetrics() {
        val currentEquity = calculateCurrentEquity()
        val lastEquity = recentEquity.lastOrNull()?.equity ?: currentEquity
        
        val dailyReturn = (currentEquity - lastEquity)
            .divide(lastEquity, 8, RoundingMode.HALF_UP)
            .toDouble()
        
        recentEquity.add(
            EquityPoint(
                timestamp = Instant.now(),
                equity = currentEquity,
                cash = calculateCash(),
                positionValue = calculatePositionValue(),
                drawdown = calculateDrawdown(currentEquity),
                dailyReturn = dailyReturn
            )
        )
        
        recentReturns.add(dailyReturn)
        
        // 触发告警检查
        checkAlerts()
    }
    
    fun getCurrentMetrics(): RealtimeMetrics {
        return RealtimeMetrics(
            currentEquity = recentEquity.lastOrNull()?.equity ?: BigDecimal.ZERO,
            dailyPnl = calculateDailyPnl(),
            dailyPnlPercent = recentReturns.lastOrNull() ?: 0.0,
            unrealizedPnl = calculateUnrealizedPnl(),
            currentDrawdown = recentEquity.lastOrNull()?.drawdown ?: 0.0,
            rollingSharpe = calculateRollingSharpe(30),  // 30日滚动夏普
            rollingVolatility = calculateRollingVolatility(30)
        )
    }
    
    private fun checkAlerts() {
        val metrics = getCurrentMetrics()
        
        // 检查回撤告警
        if (metrics.currentDrawdown > 0.15) {
            AlertManager.sendAlert(
                AlertLevel.WARNING,
                "Drawdown Alert: ${(metrics.currentDrawdown * 100).format(2)}%"
            )
        }
        
        // 检查日亏损告警
        if (metrics.dailyPnlPercent < -0.05) {
            AlertManager.sendAlert(
                AlertLevel.ERROR,
                "Daily Loss Alert: ${(metrics.dailyPnlPercent * 100).format(2)}%"
            )
        }
    }
}
```

#### 5.2 Dashboard API

```kotlin
@RestController
@RequestMapping("/api/analytics")
class AnalyticsController(
    private val realtimeMonitor: RealtimeMonitor,
    private val metricsCalculator: MetricsCalculator
) {
    
    @GetMapping("/realtime")
    fun getRealtimeMetrics(): RealtimeMetrics {
        return realtimeMonitor.getCurrentMetrics()
    }
    
    @GetMapping("/equity-curve")
    fun getEquityCurve(
        @RequestParam period: Duration = Duration.ofDays(30)
    ): EquityCurve {
        return realtimeMonitor.getEquityCurve(period)
    }
    
    @GetMapping("/performance")
    fun getPerformance(
        @RequestParam startDate: LocalDate,
        @RequestParam endDate: LocalDate
    ): ComprehensiveMetrics {
        return metricsCalculator.calculate(
            getEquityCurve(startDate, endDate),
            getTrades(startDate, endDate)
        )
    }
}
```

---

## 实现计划

### Phase 1: 核心指标 (1 周)

- [ ] MetricsCalculator 基础实现
- [ ] 收益/风险/风险调整指标
- [ ] TradeStatistics 计算

### Phase 2: 资金曲线 (1 周)

- [ ] EquityCurveGenerator
- [ ] 回撤计算
- [ ] 日收益计算

### Phase 3: 可视化 (1 周)

- [ ] ChartGenerator
- [ ] 主要图表类型
- [ ] Plotly/ECharts 集成

### Phase 4: 报告生成 (1 周)

- [ ] HtmlReportGenerator
- [ ] PDF 导出
- [ ] 邮件发送

### Phase 5: 实时监控 (1 周)

- [ ] RealtimeMonitor
- [ ] Dashboard API
- [ ] 告警系统

---

## 配置示例

```yaml
miniquant:
  analytics:
    report:
      output-dir: ./reports
      format: html
      include-trades: true
      max-trades-display: 100
    
    monitoring:
      update-interval: 60s
      alert:
        drawdown-warning: 0.15
        drawdown-critical: 0.20
        daily-loss-warning: 0.05
        daily-loss-critical: 0.10
    
    charts:
      theme: light
      default-width: 800
      default-height: 400
```
