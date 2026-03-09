# 风控模块 (Risk Management)

## 概述

风控模块是量化框架的安全网，负责在订单提交前进行各种安全检查，防止过度交易、异常订单和灾难性损失。

## 功能清单

### 1. 仓位管理 (Position Sizing)

#### 1.1 仓位数据模型

```kotlin
enum class PositionDirection {
    LONG,   // 多头
    SHORT,  // 空头
    FLAT    // 无仓位
}

data class Position(
    val symbol: String,
    val exchange: Exchange,
    val direction: PositionDirection,
    val quantity: BigDecimal,
    val entryPrice: BigDecimal,
    val markPrice: BigDecimal,        // 标记价格
    val unrealizedPnl: BigDecimal,    // 未实现盈亏
    val realizedPnl: BigDecimal = BigDecimal.ZERO, // 已实现盈亏
    val leverage: Int = 1,            // 杠杆倍数
    val liquidationPrice: BigDecimal? = null, // 强平价格
    val margin: BigDecimal,           // 保证金
    val updatedAt: Instant
) {
    val notionalValue: BigDecimal
        get() = quantity * markPrice
    
    val pnlPercent: Double
        get() = if (entryPrice != BigDecimal.ZERO) {
            (markPrice - entryPrice).divide(entryPrice, 8, RoundingMode.HALF_UP)
                .toDouble() * if (direction == PositionDirection.SHORT) -1 else 1
        } else 0.0
}
```

#### 1.2 仓位计算器

```kotlin
interface PositionSizer {
    fun calculateSize(
        signal: Signal,
        context: RiskContext
    ): BigDecimal
}

/**
 * 固定金额仓位
 */
class FixedAmountSizer(
    private val amount: BigDecimal
) : PositionSizer {
    override fun calculateSize(signal: Signal, context: RiskContext): BigDecimal {
        return amount.divide(context.currentPrice, 8, RoundingMode.DOWN)
    }
}

/**
 * 固定百分比仓位
 */
class PercentageSizer(
    private val percentage: Double  // e.g., 0.02 = 2%
) : PositionSizer {
    override fun calculateSize(signal: Signal, context: RiskContext): BigDecimal {
        val positionValue = context.totalEquity * BigDecimal(percentage)
        return positionValue.divide(context.currentPrice, 8, RoundingMode.DOWN)
    }
}

/**
 * 波动率调整仓位 (Volatility-Adjusted)
 * 波动率高 → 仓位小，波动率低 → 仓位大
 */
class VolatilityAdjustedSizer(
    private val targetVolatility: Double = 0.02, // 目标波动率 2%
    private val lookbackPeriod: Int = 20
) : PositionSizer {
    override fun calculateSize(signal: Signal, context: RiskContext): BigDecimal {
        val returns = context.recentReturns.takeLast(lookbackPeriod)
        val volatility = calculateVolatility(returns)
        
        val positionFraction = targetVolatility / volatility
        val positionValue = context.totalEquity * BigDecimal(positionFraction.coerceIn(0.0, 1.0))
        
        return positionValue.divide(context.currentPrice, 8, RoundingMode.DOWN)
    }
    
    private fun calculateVolatility(returns: List<Double>): Double {
        val mean = returns.average()
        val variance = returns.map { (it - mean).pow(2) }.average()
        return sqrt(variance) * sqrt(252.0)  // 年化
    }
}

/**
 * Kelly Criterion 仓位
 * f* = (p * b - q) / b
 * p = 胜率, q = 败率, b = 盈亏比
 */
class KellySizer(
    private val kellyFraction: Double = 0.5  // 使用半 Kelly，更保守
) : PositionSizer {
    override fun calculateSize(signal: Signal, context: RiskContext): BigDecimal {
        val winRate = context.winRate
        val avgWin = context.avgWin
        val avgLoss = context.avgLoss
        
        val lossRate = 1.0 - winRate
        val winLossRatio = if (avgLoss > 0) avgWin / avgLoss else 1.0
        
        // Kelly 公式
        val kelly = (winRate * winLossRatio - lossRate) / winLossRatio
        val adjustedKelly = kelly * kellyFraction
        
        val positionValue = context.totalEquity * BigDecimal(adjustedKelly.coerceIn(0.0, 0.25))
        
        return positionValue.divide(context.currentPrice, 8, RoundingMode.DOWN)
    }
}

/**
 * 风险平价 (Risk Parity)
 * 根据资产波动率分配仓位，使每个资产的风险贡献相等
 */
class RiskParitySizer(
    private val targetRisk: Double = 0.02
) : PositionSizer {
    override fun calculateSize(signal: Signal, context: RiskContext): BigDecimal {
        val assetVolatility = context.assetVolatility
        val riskContribution = targetRisk / assetVolatility
        
        val positionValue = context.totalEquity * BigDecimal(riskContribution)
        return positionValue.divide(context.currentPrice, 8, RoundingMode.DOWN)
    }
}
```

---

### 2. 风险限制器 (Risk Limiters)

#### 2.1 最大回撤限制

```kotlin
class MaxDrawdownLimiter(
    private val maxDrawdown: Double = 0.20  // 20% 最大回撤
) : RiskLimiter {
    
    override fun validate(order: Order, context: RiskContext): ValidationResult {
        val currentDrawdown = context.currentDrawdown
        
        return if (currentDrawdown >= maxDrawdown) {
            ValidationResult.Rejected(
                reason = "Max drawdown exceeded: ${currentDrawdown * 100}% >= ${maxDrawdown * 100}%",
                action = RiskAction.STOP_TRADING
            )
        } else {
            ValidationResult.Approved
        }
    }
}
```

#### 2.2 仓位集中度限制

```kotlin
class ConcentrationLimiter(
    private val maxSinglePosition: Double = 0.25,  // 单资产最大 25%
    private val maxSectorPosition: Double = 0.40   // 单板块最大 40%
) : RiskLimiter {
    
    override fun validate(order: Order, context: RiskContext): ValidationResult {
        val newPositionValue = order.quantity * order.price ?: context.currentPrice
        val positionRatio = newPositionValue.divide(context.totalEquity, 8, RoundingMode.HALF_UP)
        
        // 检查单资产集中度
        if (positionRatio.toDouble() > maxSinglePosition) {
            return ValidationResult.Rejected(
                reason = "Position too concentrated in ${order.symbol}: ${positionRatio.toDouble() * 100}% > ${maxSinglePosition * 100}%",
                action = RiskAction.REDUCE_SIZE
            )
        }
        
        // 检查板块集中度
        val sector = getSector(order.symbol)
        val sectorExposure = context.portfolio
            .filter { getSector(it.symbol) == sector }
            .sumOf { it.notionalValue.toDouble() } + newPositionValue.toDouble()
        
        if (sectorExposure / context.totalEquity.toDouble() > maxSectorPosition) {
            return ValidationResult.Rejected(
                reason = "Sector $sector too concentrated: ${sectorExposure / context.totalEquity.toDouble() * 100}% > ${maxSectorPosition * 100}%",
                action = RiskAction.REDUCE_SIZE
            )
        }
        
        return ValidationResult.Approved
    }
}
```

#### 2.3 日内亏损限制

```kotlin
class DailyLossLimiter(
    private val maxDailyLoss: Double = 0.05  // 日内最大亏损 5%
) : RiskLimiter {
    
    override fun validate(order: Order, context: RiskContext): ValidationResult {
        val dailyPnlPercent = context.dailyPnl.divide(context.startOfDayEquity, 8, RoundingMode.HALF_UP)
            .toDouble()
        
        return if (dailyPnlPercent <= -maxDailyLoss) {
            ValidationResult.Rejected(
                reason = "Daily loss Limit reached: ${dailyPnlPercent * 100}% <= -${maxDailyLoss * 100}%",
                action = RiskAction.STOP_TRADING
            )
        } else {
            ValidationResult.Approved
        }
    }
}
```

#### 2.4 杠杆限制

```kotlin
class LeverageLimiter(
    private val maxLeverage: Int = 10
) : RiskLimiter {
    
    override fun validate(order: Order, context: RiskContext): ValidationResult {
        val totalExposure = context.portfolio.sumOf { it.notionalValue } + 
            (order.quantity * (order.price ?: context.currentPrice))
        val leverage = totalExposure.divide(context.totalEquity, 2, RoundingMode.HALF_UP).toInt()
        
        return if (leverage > maxLeverage) {
            ValidationResult.Rejected(
                reason = "Leverage too high: ${leverage}x > ${maxLeverage}x",
                action = RiskAction.REDUCE_SIZE
            )
        } else {
            ValidationResult.Approved
        }
    }
}
```

---

### 3. 订单验证器 (Order Validator)

#### 3.1 Fat-Finger 检查

防止误操作（价格偏离过大）：

```kotlin
class FatFingerValidator(
    private val maxPriceDeviation: Double = 0.05  // 最大价格偏离 5%
) : OrderValidator {
    
    override fun validate(order: Order, context: RiskContext): ValidationResult {
        val currentPrice = context.currentPrice
        val orderPrice = order.price ?: return ValidationResult.Approved  // 市价单不检查
        
        val deviation = (orderPrice - currentPrice).abs()
            .divide(currentPrice, 8, RoundingMode.HALF_UP)
            .toDouble()
        
        return if (deviation > maxPriceDeviation) {
            ValidationResult.Rejected(
                reason = "Price deviation too large: ${deviation * 100}% > ${maxPriceDeviation * 100}% (order: $orderPrice, market: $currentPrice)",
                action = RiskAction.REJECT_ORDER
            )
        } else {
            ValidationResult.Approved
        }
    }
}
```

#### 3.2 订单大小限制

```kotlin
class OrderSizeValidator(
    private val minOrderSize: BigDecimal = BigDecimal("0.001"),
    private val maxOrderSize: BigDecimal = BigDecimal("1000")
) : OrderValidator {
    
    override fun validate(order: Order, context: RiskContext): ValidationResult {
        return when {
            order.quantity < minOrderSize -> ValidationResult.Rejected(
                reason = "Order size too small: ${order.quantity} < $minOrderSize",
                action = RiskAction.REJECT_ORDER
            )
            order.quantity > maxOrderSize -> ValidationResult.Rejected(
                reason = "Order size too large: ${order.quantity} > $maxOrderSize",
                action = RiskAction.REJECT_ORDER
            )
            else -> ValidationResult.Approved
        }
    }
}
```

#### 3.3 订单频率限制

```kotlin
class OrderFrequencyValidator(
    private val maxOrdersPerMinute: Int = 30,
    private val maxOrdersPerHour: Int = 500
) : OrderValidator {
    
    private val recentOrders = mutableListOf<Instant>()
    
    override fun validate(order: Order, context: RiskContext): ValidationResult {
        val now = Instant.now()
        
        // 清理过期记录
        recentOrders.removeAll { Duration.between(it, now).toMinutes() > 60 }
        
        val ordersLastMinute = recentOrders.count { 
            Duration.between(it, now).toMinutes() < 1 
        }
        val ordersLastHour = recentOrders.size
        
        return when {
            ordersLastMinute >= maxOrdersPerMinute -> ValidationResult.Rejected(
                reason = "Order frequency too high: $ordersLastMinute orders/min >= $maxOrdersPerMinute",
                action = RiskAction.THROTTLE
            )
            ordersLastHour >= maxOrdersPerHour -> ValidationResult.Rejected(
                reason = "Hourly order limit reached: $ordersLastHour orders/hour >= $maxOrdersPerHour",
                action = RiskAction.THROTTLE
            )
            else -> {
                recentOrders.add(now)
                ValidationResult.Approved
            }
        }
    }
}
```

---

### 4. Triple Barrier Method (三重屏障法)

每笔交易必须有明确的退出条件：

```kotlin
data class TripleBarrier(
    val takeProfitPrice: BigDecimal?,   // 止盈价格
    val stopLossPrice: BigDecimal?,     // 止损价格
    val timeExit: Duration?             // 时间退出
)

class TripleBarrierManager(
    private val orderManager: OrderManager
) {
    private val barriers = ConcurrentHashMap<String, TripleBarrier>()
    
    /**
     * 设置三重屏障
     */
    fun setBarriers(positionId: String, barrier: TripleBarrier) {
        barriers[positionId] = barrier
    }
    
    /**
     * 检查并执行退出
     */
    suspend fun checkAndExit(position: Position, currentPrice: BigDecimal) {
        val barrier = barriers[position.symbol] ?: return
        
        val shouldExit = when {
            // 止盈触发
            barrier.takeProfitPrice != null && 
                ((position.direction == PositionDirection.LONG && currentPrice >= barrier.takeProfitPrice) ||
                 (position.direction == PositionDirection.SHORT && currentPrice <= barrier.takeProfitPrice)) -> {
                ExitReason.TAKE_PROFIT
            }
            // 止损触发
            barrier.stopLossPrice != null &&
                ((position.direction == PositionDirection.LONG && currentPrice <= barrier.stopLossPrice) ||
                 (position.direction == PositionDirection.SHORT && currentPrice >= barrier.stopLossPrice)) -> {
                ExitReason.STOP_LOSS
            }
            // 时间退出
            barrier.timeExit != null && 
                Duration.between(position.updatedAt, Instant.now()) > barrier.timeExit -> {
                ExitReason.TIME_EXIT
            }
            else -> null
        }
        
        shouldExit?.let {
            executeExit(position, it)
        }
    }
    
    private suspend fun executeExit(position: Position, reason: ExitReason) {
        orderManager.submitOrder(
            OrderRequest.Market(
                symbol = position.symbol,
                side = when (position.direction) {
                    PositionDirection.LONG -> OrderSide.SELL
                    PositionDirection.SHORT -> OrderSide.BUY
                    PositionDirection.FLAT -> return
                },
                quantity = position.quantity,
                strategyId = "RISK_MANAGER"
            )
        )
        
        barriers.remove(position.symbol)
    }
}
```

---

### 5. 风控管理器 (Risk Manager)

#### 5.1 风控上下文

```kotlin
data class RiskContext(
    val totalEquity: BigDecimal,
    val startOfDayEquity: BigDecimal,
    val dailyPnl: BigDecimal,
    val currentDrawdown: Double,
    val currentPrice: BigDecimal,
    val portfolio: List<Position>,
    val recentReturns: List<Double>,
    val assetVolatility: Double,
    val winRate: Double,
    val avgWin: Double,
    val avgLoss: Double
)
```

#### 5.2 风控结果

```kotlin
sealed class ValidationResult {
    object Approved : ValidationResult()
    
    data class Rejected(
        val reason: String,
        val action: RiskAction
    ) : ValidationResult()
}

enum class RiskAction {
    REJECT_ORDER,       // 拒绝订单
    REDUCE_SIZE,        // 减少仓位
    STOP_TRADING,       // 停止交易
    THROTTLE,           // 限流
    ALERT_ONLY          // 仅告警
}
```

#### 5.3 风控管理器实现

```kotlin
class RiskManager(
    private val positionSizer: PositionSizer,
    private val limiters: List<RiskLimiter>,
    private val validators: List<OrderValidator>,
    private val tripleBarrierManager: TripleBarrierManager
) {
    
    /**
     * 验证订单
     * 所有订单必须经过风控验证
     */
    suspend fun validate(order: Order, context: RiskContext): ValidationResult {
        // 1. 运行所有限制器
        for (limiter in limiters) {
            when (val result = limiter.validate(order, context)) {
                is ValidationResult.Rejected -> return result
                is ValidationResult.Approved -> continue
            }
        }
        
        // 2. 运行所有验证器
        for (validator in validators) {
            when (val result = validator.validate(order, context)) {
                is ValidationResult.Rejected -> return result
                is ValidationResult.Approved -> continue
            }
        }
        
        return ValidationResult.Approved
    }
    
    /**
     * 计算建议仓位
     */
    fun calculatePositionSize(signal: Signal, context: RiskContext): BigDecimal {
        return positionSizer.calculateSize(signal, context)
    }
    
    /**
     * 设置止损止盈
     */
    fun setStopLossTakeProfit(
        positionId: String,
        takeProfitPercent: Double? = null,
        stopLossPercent: Double? = null,
        timeExit: Duration? = null
    ) {
        val position = getPosition(positionId)
        
        val takeProfitPrice = takeProfitPercent?.let { pct ->
            position.entryPrice * (BigDecimal.ONE + BigDecimal(pct * 
                if (position.direction == PositionDirection.LONG) 1 else -1))
        }
        
        val stopLossPrice = stopLossPercent?.let { pct ->
            position.entryPrice * (BigDecimal.ONE - BigDecimal(pct * 
                if (position.direction == PositionDirection.LONG) 1 else -1))
        }
        
        tripleBarrierManager.setBarriers(
            positionId,
            TripleBarrier(takeProfitPrice, stopLossPrice, timeExit)
        )
    }
    
    /**
     * 检查所有持仓的退出条件
     */
    suspend fun checkAllPositions(currentPrices: Map<String, BigDecimal>) {
        getAllPositions().forEach { position ->
            currentPrices[position.symbol]?.let { price ->
                tripleBarrierManager.checkAndExit(position, price)
            }
        }
    }
}
```

---

## 实现计划

### Phase 1: 基础风控 (1 周)

- [ ] Position 数据模型
- [ ] RiskContext 构建
- [ ] 基础 PositionSizer (Fixed, Percentage)
- [ ] RiskManager 框架

### Phase 2: 风险限制 (1 周)

- [ ] MaxDrawdownLimiter
- [ ] ConcentrationLimiter
- [ ] DailyLossLimiter
- [ ] LeverageLimiter

### Phase 3: 订单验证 (1 周)

- [ ] FatFingerValidator
- [ ] OrderSizeValidator
- [ ] OrderFrequencyValidator
- [ ] TripleBarrierManager

### Phase 4: 高级功能 (1 周)

- [ ] KellySizer
- [ ] VolatilityAdjustedSizer
- [ ] RiskParitySizer
- [ ] 风控报表与告警

---

## 配置示例

```yaml
miniquant:
  risk:
    position-sizing:
      type: percentage  # fixed, percentage, kelly, volatility-adjusted
      percentage: 0.02  # 2% per position
      kelly-fraction: 0.5
    
    limits:
      max-drawdown: 0.20        # 20%
      max-single-position: 0.25 # 25%
      max-sector-position: 0.40 # 40%
      max-daily-loss: 0.05      # 5%
      max-leverage: 10
    
    validation:
      fat-finger-deviation: 0.05  # 5%
      min-order-size: 0.001
      max-order-size: 1000
      max-orders-per-minute: 30
      max-orders-per-hour: 500
    
    triple-barrier:
      default-take-profit: 0.05   # 5%
      default-stop-loss: 0.02     # 2%
      default-time-exit: 24h
```
