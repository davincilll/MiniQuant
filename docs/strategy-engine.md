# 策略引擎模块 (Strategy Engine)

## 概述

策略引擎是量化框架的核心，负责管理策略生命周期、指标计算、信号生成和组合管理。

## 功能清单

### 1. 策略接口设计 (Strategy Interface)

#### 1.1 策略生命周期

```kotlin
abstract class Strategy(protected val config: StrategyConfig) {
    
    /**
     * 策略初始化 (仅调用一次)
     * - 注册指标
     * - 订阅数据
     * - 加载历史状态
     */
    open suspend fun onInit() {}
    
    /**
     * 策略启动
     * - 开始接收数据
     */
    open suspend fun onStart() {}
    
    /**
     * K 线数据回调
     */
    open suspend fun onBar(bar: Bar) {}
    
    /**
     * 逐笔成交回调 (高频策略)
     */
    open suspend fun onTick(tick: Tick) {}
    
    /**
     * 盘口更新回调 (做市策略)
     */
    open suspend fun onOrderBook(orderBook: OrderBook) {}
    
    /**
     * 订单状态更新
     */
    open suspend fun onOrderUpdate(order: Order) {}
    
    /**
     * 成交回调
     */
    open suspend fun onFill(fill: Fill) {}
    
    /**
     * 策略停止
     * - 撤销所有挂单
     * - 保存状态
     */
    open suspend fun onStop() {}
    
    /**
     * 状态持久化
     */
    open fun onSave(): Map<String, Any> = emptyMap()
    
    /**
     * 状态恢复
     */
    open fun onLoad(state: Map<String, Any>) {}
}
```

#### 1.2 策略配置

```kotlin
@Validated
data class StrategyConfig(
    val strategyId: String,           // 策略实例 ID
    val name: String,                 // 策略名称
    val symbols: List<String>,        // 交易对列表
    val intervals: List<Interval>,    // K 线周期
    val params: Map<String, Any>,     // 策略参数
    val enabled: Boolean = true
)

// 示例: 双均线策略配置
data class DualMAStrategyConfig(
    override val strategyId: String,
    override val symbols: List<String>,
    val fastPeriod: Int = 10,         // 快线周期
    val slowPeriod: Int = 20,         // 慢线周期
    val positionSize: BigDecimal = BigDecimal("0.1")
) : StrategyConfig(...)
```

#### 1.3 策略上下文

```kotlin
interface StrategyContext {
    /**
     * 获取当前持仓
     */
    fun getPosition(symbol: String): Position?
    
    /**
     * 获取所有持仓
     */
    fun getAllPositions(): List<Position>
    
    /**
     * 获取账户余额
     */
    fun getBalance(): Balance
    
    /**
     * 获取当前挂单
     */
    fun getOpenOrders(symbol: String? = null): List<Order>
    
    /**
     * 获取历史 K 线
     */
    suspend fun getBars(symbol: String, interval: Interval, count: Int): List<Bar>
    
    /**
     * 获取指标值
     */
    fun getIndicatorValue(indicator: Indicator): Any?
    
    /**
     * 提交订单
     */
    suspend fun submitOrder(order: OrderRequest): OrderResult
    
    /**
     * 撤销订单
     */
    suspend fun cancelOrder(orderId: String): Boolean
    
    /**
     * 撤销所有订单
     */
    suspend fun cancelAllOrders(symbol: String? = null)
    
    /**
     * 日志
     */
    fun log(level: LogLevel, message: String)
}
```

---

### 2. 指标库架构 (Indicator Library)

#### 2.1 指标接口

```kotlin
interface Indicator {
    val name: String
    val period: Int
    val isReady: Boolean
    
    /**
     * 更新指标值
     */
    fun update(bar: Bar)
    
    /**
     * 重置指标
     */
    fun reset()
    
    /**
     * 获取当前值
     */
    fun value(): BigDecimal?
    
    /**
     * 获取历史值
     */
    fun history(count: Int): List<BigDecimal>
}
```

#### 2.2 内置指标

| 类别 | 指标 | 说明 |
|------|------|------|
| 趋势 | SMA, EMA, WMA | 移动平均 |
| 趋势 | MACD | 指数平滑异同移动平均 |
| 趋势 | ADX | 平均趋向指标 |
| 动量 | RSI | 相对强弱指数 |
| 动量 | Stochastic | 随机指标 |
| 动量 | CCI | 商品通道指数 |
| 波动 | Bollinger Bands | 布林带 |
| 波动 | ATR | 真实波幅 |
| 波动 | Keltner Channel | 肯特纳通道 |
| 成交量 | OBV | 能量潮 |
| 成交量 | VWAP | 成交量加权均价 |
| 成交量 | MFI | 资金流量指标 |

#### 2.3 指标组合 (Composition)

```kotlin
// 指标组合: SMA(RSI(14), 5)
val rsi = RSI(period = 14)
val smaOfRsi = SMA(source = rsi, period = 5)

// 自动更新链
class CompositeIndicator(
    private val inner: Indicator,
    private val outer: Indicator
) : Indicator {
    override fun update(bar: Bar) {
        inner.update(bar)
        inner.value()?.let { 
            outer.update(it) 
        }
    }
}
```

#### 2.4 指标缓存

```kotlin
class IndicatorCache {
    private val cache = mutableMapOf<String, Indicator>()
    
    /**
     * 获取或创建指标
     */
    fun <T : Indicator> getOrCreate(
        key: String,
        factory: () -> T
    ): T {
        return cache.getOrPut(key) { factory() } as T
    }
    
    /**
     * 预热指标
     */
    suspend fun warmup(indicator: Indicator, bars: List<Bar>) {
        bars.forEach { indicator.update(it) }
    }
}
```

---

### 3. 信号生成 (Signal Generator)

#### 3.1 信号类型

```kotlin
enum class SignalDirection {
    LONG,       // 做多
    SHORT,      // 做空
    EXIT_LONG,  // 平多
    EXIT_SHORT, // 平空
    HOLD        // 持有
}

data class Signal(
    val timestamp: Instant,
    val strategyId: String,
    val symbol: String,
    val direction: SignalDirection,
    val strength: Double = 1.0,       // 信号强度 [0, 1]
    val price: BigDecimal? = null,    // 目标价格
    val stopLoss: BigDecimal? = null, // 止损价
    val takeProfit: BigDecimal? = null, // 止盈价
    val metadata: Map<String, Any> = emptyMap()
)
```

#### 3.2 信号过滤器

```kotlin
interface SignalFilter {
    fun filter(signal: Signal): Signal?
}

// 示例: 信号强度过滤
class StrengthFilter(private val minStrength: Double) : SignalFilter {
    override fun filter(signal: Signal): Signal? {
        return if (signal.strength >= minStrength) signal else null
    }
}

// 示例: 信号冷却期
class CooldownFilter(private val cooldownPeriod: Duration) : SignalFilter {
    private val lastSignalTime = mutableMapOf<String, Instant>()
    
    override fun filter(signal: Signal): Signal? {
        val key = "${signal.strategyId}:${signal.symbol}"
        val lastTime = lastSignalTime[key]
        val now = Instant.now()
        
        return if (lastTime == null || Duration.between(lastTime, now) > cooldownPeriod) {
            lastSignalTime[key] = now
            signal
        } else null
    }
}
```

---

### 4. 策略组合模式 (Strategy Composition)

#### 4.1 Alpha + Portfolio 模式

将信号生成与仓位分配解耦：

```kotlin
/**
 * Alpha 模块: 生成信号
 */
interface Alpha {
    fun generateSignals(context: StrategyContext): List<Signal>
}

/**
 * 仓位构建器: 根据信号分配仓位
 */
interface PortfolioConstructor {
    fun construct(signals: List<Signal>, context: StrategyContext): List<PositionRequest>
}

// 示例: 等权分配
class EqualWeightPortfolio(
    private val maxPositions: Int
) : PortfolioConstructor {
    override fun construct(signals: List<Signal>, context: StrategyContext): List<PositionRequest> {
        val topSignals = signals.sortedByDescending { it.strength }.take(maxPositions)
        val weight = BigDecimal.ONE.divide(BigDecimal(maxPositions))
        
        return topSignals.map { signal ->
            PositionRequest(
                symbol = signal.symbol,
                targetWeight = weight,
                signal = signal
            )
        }
    }
}
```

#### 4.2 多时间周期策略

```kotlin
class MultiTimeframeStrategy(
    config: StrategyConfig
) : Strategy(config) {
    
    private val shortTermMA = EMA(10)
    private val longTermMA = EMA(50)
    
    override suspend fun onBar(bar: Bar) {
        // 根据周期区分处理逻辑
        when (bar.interval) {
            Interval.MINUTE_5 -> {
                shortTermMA.update(bar)
                checkShortTermSignal(bar)
            }
            Interval.HOUR_1 -> {
                longTermMA.update(bar)
                checkLongTermTrend(bar)
            }
        }
    }
    
    private fun checkShortTermSignal(bar: Bar) {
        // 短周期信号
    }
    
    private fun checkLongTermTrend(bar: Bar) {
        // 长周期趋势过滤
    }
}
```

---

### 5. 策略模板 (Strategy Templates)

#### 5.1 趋势跟踪模板

```kotlin
class TrendFollowingTemplate(
    config: TrendFollowingConfig
) : Strategy(config) {
    
    private val fastMA = EMA(config.fastPeriod)
    private val slowMA = EMA(config.slowPeriod)
    
    override suspend fun onBar(bar: Bar) {
        fastMA.update(bar)
        slowMA.update(bar)
        
        if (!fastMA.isReady || !slowMA.isReady) return
        
        val position = context.getPosition(bar.symbol)
        
        when {
            fastMA.value() > slowMA.value() && position == null -> {
                // 金叉做多
                context.submitOrder(OrderRequest.marketBuy(bar.symbol, config.positionSize))
            }
            fastMA.value() < slowMA.value() && position?.direction == PositionDirection.LONG -> {
                // 死叉平仓
                context.submitOrder(OrderRequest.marketSell(bar.symbol, position.quantity))
            }
        }
    }
}
```

#### 5.2 均值回归模板

```kotlin
class MeanReversionTemplate(
    config: MeanReversionConfig
) : Strategy(config) {
    
    private val bb = BollingerBands(config.period, config.stdDev)
    
    override suspend fun onBar(bar: Bar) {
        bb.update(bar)
        
        if (!bb.isReady) return
        
        when {
            bar.close < bb.lowerBand -> {
                // 价格触及下轨，买入
                context.submitOrder(OrderRequest.marketBuy(bar.symbol, config.positionSize))
            }
            bar.close > bb.upperBand -> {
                // 价格触及上轨，卖出
                context.submitOrder(OrderRequest.marketSell(bar.symbol, config.positionSize))
            }
            bar.close > bb.middleBand -> {
                // 回归中轨，平仓
                context.cancelAllOrders(bar.symbol)
            }
        }
    }
}
```

#### 5.3 网格交易模板

```kotlin
class GridTradingTemplate(
    config: GridTradingConfig
) : Strategy(config) {
    
    private val gridLevels: List<BigDecimal>
    private val activeOrders = mutableMapOf<BigDecimal, Order>()
    
    init {
        // 计算网格价格
        gridLevels = generateGridLevels(config.centerPrice, config.gridSpacing, config.gridCount)
    }
    
    override suspend fun onStart() {
        // 初始化网格订单
        gridLevels.forEach { price ->
            val order = context.submitOrder(
                OrderRequest.limitBuy(config.symbol, config.orderSize, price)
            )
            activeOrders[price] = order
        }
    }
    
    override suspend fun onFill(fill: Fill) {
        // 成交后在反方向挂单
        val filledLevel = activeOrders.entries.find { it.value.id == fill.orderId }?.key
        filledLevel?.let { level ->
            val oppositeLevel = level + config.gridSpacing
            if (fill.side == OrderSide.BUY) {
                context.submitOrder(
                    OrderRequest.limitSell(config.symbol, config.orderSize, oppositeLevel)
                )
            } else {
                context.submitOrder(
                    OrderRequest.limitBuy(config.symbol, config.orderSize, oppositeLevel)
                )
            }
        }
    }
}
```

---

### 6. 状态管理 (State Management)

#### 6.1 策略状态持久化

```kotlin
interface StateRepository {
    suspend fun save(strategyId: String, state: Map<String, Any>)
    suspend fun load(strategyId: String): Map<String, Any>?
    suspend fun delete(strategyId: String)
}

// 策略重启时自动恢复
class StrategyManager(
    private val stateRepository: StateRepository
) {
    suspend fun startStrategy(strategy: Strategy) {
        // 恢复状态
        stateRepository.load(strategy.config.strategyId)?.let {
            strategy.onLoad(it)
        }
        strategy.onStart()
    }
    
    suspend fun stopStrategy(strategy: Strategy) {
        strategy.onStop()
        // 保存状态
        stateRepository.save(strategy.config.strategyId, strategy.onSave())
    }
}
```

#### 6.2 中心化缓存

```kotlin
class StrategyCache {
    private val positions = ConcurrentHashMap<String, Position>()
    private val orders = ConcurrentHashMap<String, Order>()
    private val bars = ConcurrentHashMap<String, CircularBuffer<Bar>>()
    
    fun updatePosition(symbol: String, position: Position) {
        positions[symbol] = position
    }
    
    fun getPosition(symbol: String): Position? = positions[symbol]
    
    fun addBar(symbol: String, bar: Bar) {
        bars.getOrPut(symbol) { CircularBuffer(1000) }.add(bar)
    }
}
```

---

## 实现计划

### Phase 1: 核心框架 (2 周)

- [ ] Strategy 基类与生命周期
- [ ] StrategyContext 接口
- [ ] 基础指标实现 (SMA, EMA, RSI, MACD)

### Phase 2: 指标库完善 (2 周)

- [ ] 完整指标库 (参考 TA-Lib)
- [ ] 指标组合与缓存
- [ ] 自定义指标 API

### Phase 3: 策略模板 (1 周)

- [ ] 趋势跟踪模板
- [ ] 均值回归模板
- [ ] 网格交易模板

### Phase 4: 高级功能 (1 周)

- [ ] 状态持久化
- [ ] 多时间周期支持
- [ ] 策略组合模式

---

## 配置示例

```yaml
miniquant:
  strategy:
    default:
      position-mode: one-way  # one-way / hedge
      order-timeout: 60s
      max-open-orders: 10
    
    templates:
      trend-following:
        fast-period: 10
        slow-period: 30
        position-size: 0.1
      
      grid-trading:
        grid-count: 20
        grid-spacing: 0.001  # 0.1%
        order-size: 0.05
```
