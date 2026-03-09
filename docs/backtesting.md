# 回测系统模块 (Backtesting)

## 概述

回测系统用于在历史数据上验证策略表现，是量化交易的核心验证环节。MiniQuant 采用 **事件驱动架构**，确保回测与实盘逻辑完全一致。

## 功能清单

### 1. 回测引擎 (Backtest Engine)

#### 1.1 架构设计

```
┌─────────────────────────────────────────────────────────────┐
│                     BacktestEngine                          │
├─────────────────────────────────────────────────────────────┤
│  ┌───────────────┐    ┌───────────────┐    ┌─────────────┐ │
│  │ HistoricalData │ → │  EventLoop    │ → │  Strategy   │ │
│  │   Provider    │    │  (PriorityQ)  │    │   Engine    │ │
│  └───────────────┘    └───────────────┘    └─────────────┘ │
│                              ↓                              │
│  ┌───────────────┐    ┌───────────────┐    ┌─────────────┐ │
│  │  RiskManager  │ ← │ OrderExecutor │ ← │  Simulated  │ │
│  │               │    │   (Mock)      │    │   Exchange  │ │
│  └───────────────┘    └───────────────┘    └─────────────┘ │
│                              ↓                              │
│                     ┌───────────────┐                       │
│                     │  Performance  │                       │
│                     │   Analyzer    │                       │
│                     └───────────────┘                       │
└─────────────────────────────────────────────────────────────┘
```

#### 1.2 回测配置

```kotlin
data class BacktestConfig(
    val strategyConfig: StrategyConfig,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val initialCapital: BigDecimal = BigDecimal("10000"),
    val commission: CommissionConfig = CommissionConfig(),
    val slippage: SlippageConfig = SlippageConfig(),
    val dataConfig: DataConfig = DataConfig()
)

data class CommissionConfig(
    val makerFee: Double = 0.001,      // 0.1% Maker
    val takerFee: Double = 0.001,      // 0.1% Taker
    val minFee: BigDecimal = BigDecimal("0.01")
)

data class SlippageConfig(
    val model: SlippageModel = SlippageModel.PERCENTAGE,
    val value: Double = 0.0005         // 0.05%
)

enum class SlippageModel {
    NONE,           // 无滑点
    FIXED,          // 固定金额
    PERCENTAGE,     // 百分比
    VOLUME_BASED,   // 基于成交量
    ALMGREN_CHRISS  // Almgren-Chriss 模型
}
```

#### 1.3 事件驱动循环

```kotlin
class BacktestEngine(
    private val dataProvider: HistoricalDataProvider,
    private val strategy: Strategy,
    private val riskManager: RiskManager,
    private val simulatedExchange: SimulatedExchange,
    private val performanceAnalyzer: PerformanceAnalyzer
) {
    private val eventQueue = PriorityQueue<BacktestEvent>(
        compareBy { it.timestamp }
    )
    
    suspend fun run(config: BacktestConfig): BacktestResult {
        // 1. 加载历史数据
        val bars = dataProvider.loadBars(config.dataConfig)
        
        // 2. 将 K 线转换为事件
        bars.forEach { bar ->
            eventQueue.add(BarEvent(bar))
        }
        
        // 3. 初始化策略
        strategy.onInit()
        strategy.onStart()
        
        // 4. 事件循环
        while (eventQueue.isNotEmpty()) {
            val event = eventQueue.poll()
            
            when (event) {
                is BarEvent -> {
                    // 更新模拟交易所
                    simulatedExchange.onBar(event.bar)
                    // 触发策略回调
                    strategy.onBar(event.bar)
                }
                is SignalEvent -> {
                    // 信号处理
                    riskManager.validate(event)?.let {
                        simulatedExchange.execute(it)
                    }
                }
                is OrderEvent -> {
                    // 订单状态更新
                    strategy.onOrderUpdate(event.order)
                }
                is FillEvent -> {
                    // 成交处理
                    performanceAnalyzer.onFill(event)
                    strategy.onFill(event.fill)
                }
            }
        }
        
        // 5. 生成结果
        return performanceAnalyzer.generateResult()
    }
}
```

---

### 2. 滑点模型 (Slippage Models)

#### 2.1 固定滑点

```kotlin
class FixedSlippageModel(
    private val slippageAmount: BigDecimal
) : SlippageModel {
    override fun calculate(order: Order, currentPrice: BigDecimal): BigDecimal {
        return when (order.side) {
            OrderSide.BUY -> currentPrice + slippageAmount
            OrderSide.SELL -> currentPrice - slippageAmount
        }
    }
}
```

#### 2.2 百分比滑点

```kotlin
class PercentageSlippageModel(
    private val percentage: Double  // e.g., 0.001 = 0.1%
) : SlippageModel {
    override fun calculate(order: Order, currentPrice: BigDecimal): BigDecimal {
        val slippage = currentPrice * BigDecimal(percentage)
        return when (order.side) {
            OrderSide.BUY -> currentPrice + slippage
            OrderSide.SELL -> currentPrice - slippage
        }
    }
}
```

#### 2.3 基于成交量的滑点

```kotlin
class VolumeBasedSlippageModel(
    private val volumeImpactFactor: Double
) : SlippageModel {
    override fun calculate(
        order: Order, 
        currentPrice: BigDecimal,
        marketVolume: BigDecimal
    ): BigDecimal {
        // 滑点 = 基础滑点 × (订单量 / 市场成交量)
        val volumeRatio = order.quantity.divide(marketVolume, 8, RoundingMode.HALF_UP)
        val slippageRate = volumeImpactFactor * volumeRatio.toDouble()
        val slippage = currentPrice * BigDecimal(slippageRate)
        
        return when (order.side) {
            OrderSide.BUY -> currentPrice + slippage
            OrderSide.SELL -> currentPrice - slippage
        }
    }
}
```

#### 2.4 Almgren-Chriss 模型 (高级)

```kotlin
/**
 * Almgren-Chriss 市场冲击模型
 * 参考: https://en.wikipedia.org/wiki/Almgren%E2%80%93Chriss_model
 */
class AlmgrenChrissSlippageModel(
    private val volatility: Double,      // 年化波动率
    private val dailyVolume: BigDecimal, // 日均成交量
    private val temporaryImpact: Double = 0.1,  // 临时冲击系数
    private val permanentImpact: Double = 0.1   // 永久冲击系数
) : SlippageModel {
    
    override fun calculate(
        order: Order,
        currentPrice: BigDecimal,
        executionTime: Duration = Duration.ofMinutes(5)
    ): BigDecimal {
        // 计算交易速率
        val volumeRate = order.quantity.divide(dailyVolume, 8, RoundingMode.HALF_UP)
        val timeFraction = executionTime.toSeconds() / 86400.0 // 占一天的比例
        
        // 临时冲击: σ × (v/V)^α × T
        val tempImpact = volatility * 
            Math.pow(volumeRate.toDouble(), 0.5) * 
            Math.sqrt(timeFraction) * 
            temporaryImpact
        
        // 永久冲击: σ × γ × (v/V)
        val permImpact = volatility * permanentImpact * volumeRate.toDouble()
        
        val totalImpact = currentPrice * BigDecimal(tempImpact + permImpact)
        
        return when (order.side) {
            OrderSide.BUY -> currentPrice + totalImpact
            OrderSide.SELL -> currentPrice - totalImpact
        }
    }
}
```

---

### 3. 交易成本模型 (Transaction Cost)

#### 3.1 手续费模型

```kotlin
interface FeeModel {
    fun calculate(order: Order, fillPrice: BigDecimal, fillQuantity: BigDecimal): BigDecimal
}

class ExchangeFeeModel(
    private val makerFee: Double,
    private val takerFee: Double,
    private val minFee: BigDecimal = BigDecimal.ZERO
) : FeeModel {
    override fun calculate(
        order: Order, 
        fillPrice: BigDecimal, 
        fillQuantity: BigDecimal
    ): BigDecimal {
        val feeRate = when (order.type) {
            OrderType.LIMIT -> makerFee  // 限价单通常为 Maker
            OrderType.MARKET -> takerFee // 市价单为 Taker
        }
        
        val fee = fillPrice * fillQuantity * BigDecimal(feeRate)
        return fee.max(minFee)
    }
}

// Binance 手续费模型
class BinanceFeeModel : FeeModel by ExchangeFeeModel(
    makerFee = 0.001,   // 0.1% (VIP 0)
    takerFee = 0.001,
    minFee = BigDecimal("0.01")
)
```

#### 3.2 资金费率 (永续合约)

```kotlin
class FundingRateCalculator {
    /**
     * 计算资金费率成本
     * 永续合约每 8 小时结算一次
     */
    fun calculateFundingCost(
        position: Position,
        fundingRates: List<FundingRate>,
        startTime: Instant,
        endTime: Instant
    ): BigDecimal {
        var totalCost = BigDecimal.ZERO
        
        fundingRates
            .filter { it.timestamp in startTime..endTime }
            .forEach { rate ->
                val cost = position.quantity * position.entryPrice * rate.rate
                totalCost += when (position.direction) {
                    PositionDirection.LONG -> -cost  // 正费率时多头付给空头
                    PositionDirection.SHORT -> cost
                }
            }
        
        return totalCost
    }
}
```

---

### 4. 偏差防护 (Bias Prevention)

#### 4.1 前视偏差 (Look-Ahead Bias)

**问题**: 在 t 时刻使用 t 时刻的收盘价下单

**解决方案**:

```kotlin
class LookAheadBiasPrevention {
    /**
     * 信号生成时间 → 执行时间
     * 必须有至少 1 根 K 线的延迟
     */
    fun validateSignalTime(signal: Signal, currentBarTime: Instant): Boolean {
        // 信号只能在下一根 K 线的开盘价执行
        return signal.timestamp < currentBarTime
    }
}

// 在回测引擎中强制检查
when {
    signal.timestamp >= currentBar.closeTime -> {
        // 不能在当前 K 线执行，延迟到下一根
        eventQueue.add(DelayedSignalEvent(signal, nextBarOpenTime))
    }
}
```

#### 4.2 幸存者偏差 (Survivorship Bias)

**问题**: 只测试当前存在的币种，忽略已退市币种

**解决方案**: 使用 Point-in-Time 宇宙数据

```kotlin
class SurvivorshipBiasFreeBacktest(
    private val universeProvider: UniverseProvider
) {
    suspend fun run(config: BacktestConfig) {
        var currentDate = config.startDate
        
        while (currentDate <= config.endDate) {
            // 获取该日期实际存在的交易对
            val universe = universeProvider.getUniverse(currentDate)
            
            // 只交易当时存在的币种
            val bars = dataProvider.getBars(
                symbols = universe.symbols,
                date = currentDate
            )
            
            // ... 回测逻辑
            
            currentDate = currentDate.plusDays(1)
        }
    }
}
```

---

### 5. 绩效指标 (Performance Metrics)

#### 5.1 核心指标

```kotlin
data class PerformanceMetrics(
    // 收益指标
    val totalReturn: Double,           // 总收益率
    val annualizedReturn: Double,      // 年化收益率
    val monthlyReturns: List<Double>,  // 月度收益
    
    // 风险指标
    val maxDrawdown: Double,           // 最大回撤
    val maxDrawdownDuration: Duration, // 最大回撤持续时间
    val volatility: Double,            // 年化波动率
    val downsideDeviation: Double,     // 下行偏差
    
    // 风险调整收益
    val sharpeRatio: Double,           // 夏普比率
    val sortinoRatio: Double,          // 索提诺比率
    val calmarRatio: Double,           // 卡玛比率
    
    // 交易统计
    val totalTrades: Int,              // 总交易次数
    val winRate: Double,               // 胜率
    val profitFactor: Double,          // 盈亏比
    val avgWin: Double,                // 平均盈利
    val avgLoss: Double,               // 平均亏损
    val maxConsecutiveWins: Int,       // 最大连胜
    val maxConsecutiveLosses: Int,     // 最大连亏
    
    // 其他
    val avgHoldingTime: Duration,      // 平均持仓时间
    val turnoverRate: Double           // 换手率
)
```

#### 5.2 指标计算

```kotlin
class MetricsCalculator {
    
    /**
     * 计算夏普比率
     * Sharpe = (Rp - Rf) / σp
     */
    fun calculateSharpeRatio(
        returns: List<Double>,
        riskFreeRate: Double = 0.02  // 无风险利率 (年化)
    ): Double {
        val avgReturn = returns.average()
        val stdDev = returns.standardDeviation()
        val annualizedStdDev = stdDev * sqrt(252.0)  // 假设日频数据
        
        return (avgReturn * 252 - riskFreeRate) / annualizedStdDev
    }
    
    /**
     * 计算索提诺比率
     * Sortino = (Rp - Rf) / σd
     * 只考虑下行风险
     */
    fun calculateSortinoRatio(
        returns: List<Double>,
        targetReturn: Double = 0.0,
        riskFreeRate: Double = 0.02
    ): Double {
        val avgReturn = returns.average()
        val downsideReturns = returns.filter { it < targetReturn }
        val downsideDeviation = sqrt(
            downsideReturns.map { (targetReturn - it).pow(2) }.average()
        )
        
        return (avgReturn * 252 - riskFreeRate) / (downsideDeviation * sqrt(252))
    }
    
    /**
     * 计算最大回撤
     */
    fun calculateMaxDrawdown(equityCurve: List<BigDecimal>): DrawdownResult {
        var peak = BigDecimal.ZERO
        var maxDrawdown = 0.0
        var maxDrawdownStart = 0
        var maxDrawdownEnd = 0
        var currentDrawdownStart = 0
        
        equityCurve.forEachIndexed { i, equity ->
            if (equity > peak) {
                peak = equity
                currentDrawdownStart = i
            }
            
            val drawdown = (peak - equity).divide(peak, 8, RoundingMode.HALF_UP).toDouble()
            if (drawdown > maxDrawdown) {
                maxDrawdown = drawdown
                maxDrawdownStart = currentDrawdownStart
                maxDrawdownEnd = i
            }
        }
        
        return DrawdownResult(
            maxDrawdown = maxDrawdown,
            startTime = equityCurve[maxDrawdownStart].timestamp,
            endTime = equityCurve[maxDrawdownEnd].timestamp,
            duration = Duration.between(
                equityCurve[maxDrawdownStart].timestamp,
                equityCurve[maxDrawdownEnd].timestamp
            )
        )
    }
    
    /**
     * 计算盈亏比
     * Profit Factor = Gross Profit / Gross Loss
     */
    fun calculateProfitFactor(trades: List<Trade>): Double {
        val grossProfit = trades.filter { it.pnl > 0 }.sumOf { it.pnl }
        val grossLoss = trades.filter { it.pnl < 0 }.sumOf { it.pnl.abs() }
        
        return if (grossLoss > BigDecimal.ZERO) {
            grossProfit.divide(grossLoss, 4, RoundingMode.HALF_UP).toDouble()
        } else Double.POSITIVE_INFINITY
    }
}
```

---

### 6. 回测报告 (Backtest Report)

#### 6.1 资金曲线

```kotlin
data class EquityCurve(
    val timestamps: List<Instant>,
    val equity: List<BigDecimal>,
    val drawdown: List<Double>,
    val benchmark: List<BigDecimal>? = null  // 基准 (如 BTC buy & hold)
)
```

#### 6.2 交易记录

```kotlin
data class TradeRecord(
    val tradeId: String,
    val symbol: String,
    val direction: TradeDirection,
    val entryTime: Instant,
    val entryPrice: BigDecimal,
    val exitTime: Instant,
    val exitPrice: BigDecimal,
    val quantity: BigDecimal,
    val pnl: BigDecimal,
    val pnlPercent: Double,
    val fees: BigDecimal,
    val holdingTime: Duration,
    val exitReason: ExitReason  // SIGNAL, STOP_LOSS, TAKE_PROFIT, TIME_EXIT
)
```

#### 6.3 报告生成器

```kotlin
interface ReportGenerator {
    fun generate(result: BacktestResult): Report
    fun exportPdf(report: Report, outputPath: String)
    fun exportHtml(report: Report, outputPath: String)
}

data class BacktestReport(
    val config: BacktestConfig,
    val metrics: PerformanceMetrics,
    val equityCurve: EquityCurve,
    val trades: List<TradeRecord>,
    val monthlyReturns: Map<YearMonth, Double>,
    val symbolPerformance: Map<String, SymbolMetrics>,
    val generatedAt: Instant
)
```

---

## 实现计划

### Phase 1: 基础回测能力 (2 周)

- [ ] BacktestEngine 核心框架
- [ ] SimulatedExchange 实现
- [ ] 固定/百分比滑点模型
- [ ] 基础手续费模型
- [ ] 前视偏差防护

### Phase 2: 绩效分析 (1 周)

- [ ] MetricsCalculator 实现
- [ ] 资金曲线生成
- [ ] 交易记录统计
- [ ] HTML 报告生成

### Phase 3: 高级功能 (2 周)

- [ ] Volume-Based 滑点模型
- [ ] Almgren-Chriss 模型
- [ ] 资金费率计算
- [ ] 幸存者偏差处理
- [ ] 多资产组合回测

---

## 使用示例

```kotlin
// 配置回测
val config = BacktestConfig(
    strategyConfig = DualMAStrategyConfig(
        strategyId = "dual_ma_btc",
        symbols = listOf("BTCUSDT"),
        fastPeriod = 10,
        slowPeriod = 30
    ),
    startDate = LocalDate.of(2023, 1, 1),
    endDate = LocalDate.of(2024, 1, 1),
    initialCapital = BigDecimal("10000"),
    commission = CommissionConfig(makerFee = 0.001, takerFee = 0.001),
    slippage = SlippageConfig(model = SlippageModel.PERCENTAGE, value = 0.0005)
)

// 运行回测
val engine = BacktestEngine(...)
val result = engine.run(config)

// 查看结果
println("总收益: ${result.metrics.totalReturn * 100}%")
println("最大回撤: ${result.metrics.maxDrawdown * 100}%")
println("夏普比率: ${result.metrics.sharpeRatio}")

// 导出报告
ReportGenerator().exportHtml(result.report, "backtest_report.html")
```
