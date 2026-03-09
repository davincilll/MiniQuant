# 整体架构设计

## 架构概览

MiniQuant 采用 **Gateway 抽象层** + **事件驱动架构 (EDA)** 设计，通过 DataGateway 和 TradeGateway 解耦数据源与交易执行，确保回测与实盘使用完全相同的策略代码。

### 核心理念

```
┌─────────────────────────────────────────────────────────────────────┐
│                         Strategy Layer                               │
│    (策略代码完全不感知数据来源和交易执行方式)                          │
└───────────────────────────┬─────────────────────────────────────────┘
                            │
              ┌─────────────┴─────────────┐
              │                           │
              ▼                           ▼
┌─────────────────────────┐   ┌─────────────────────────┐
│      DataGateway        │   │      TradeGateway       │
│    (数据网关抽象层)       │   │    (交易网关抽象层)      │
└───────────┬─────────────┘   └───────────┬─────────────┘
            │                             │
    ┌───────┼───────┬───────┐     ┌───────┼───────┬───────┐
    ▼       ▼       ▼       ▼     ▼       ▼       ▼       ▼
┌──────┐┌──────┐┌──────┐┌──────┐ ┌──────┐┌──────┐┌──────┐┌──────┐
│Live  ││Back  ││File  ││Mock  │ │Live  ││Paper ││Back  ││Mock  │
│Market││test  ││Data  ││Data  │ │Trade ││Trade ││test  ││Trade │
│Data  ││Data  ││Gate  ││Gate  │ │Gate  ││Gate  ││Trade ││Gate  │
│Gate  ││Gate  ││way   ││way   │ │way   ││way   ││Gate  ││way   │
└──────┘└──────┘└──────┘└──────┘ └──────┘└──────┘└──────┘└──────┘
```

---

## 系统架构图

```
┌─────────────────────────────────────────────────────────────────────────┐
│                          MiniQuant Framework                             │
├─────────────────────────────────────────────────────────────────────────┤
│                                                                          │
│  ┌───────────────────────────────────────────────────────────────────┐  │
│  │                        Application Layer                           │  │
│  │  ┌─────────────┐  ┌─────────────┐  ┌─────────────────────────┐   │  │
│  │  │   Config    │  │  Analytics  │  │      Optimization       │   │  │
│  │  │   Manager   │  │   & Report  │  │     (Optuna Bridge)     │   │  │
│  │  └─────────────┘  └─────────────┘  └─────────────────────────┘   │  │
│  └───────────────────────────────────────────────────────────────────┘  │
│                                                                          │
│  ┌───────────────────────────────────────────────────────────────────┐  │
│  │                         Strategy Layer                             │  │
│  │  ┌───────────┐  ┌───────────┐  ┌───────────┐  ┌─────────────┐   │  │
│  │  │  Strategy │  │ Indicator │  │   Signal  │  │  Portfolio  │   │  │
│  │  │   Base    │  │  Library  │  │  Generator│  │ Constructor │   │  │
│  │  └───────────┘  └───────────┘  └───────────┘  └─────────────┘   │  │
│  └───────────────────────────────────────────────────────────────────┘  │
│                                                                          │
│  ┌───────────────────────────────────────────────────────────────────┐  │
│  │                       Risk Management                              │  │
│  │  ┌─────────────┐  ┌─────────────┐  ┌─────────────────────────┐   │  │
│  │  │  Position   │  │   Drawdown  │  │     Order Validator     │   │  │
│  │  │   Sizer     │  │   Limiter   │  │   (Fat-finger check)    │   │  │
│  │  └─────────────┘  └─────────────┘  └─────────────────────────┘   │  │
│  └───────────────────────────────────────────────────────────────────┘  │
│                                                                          │
│  ┌───────────────────────────────────────────────────────────────────┐  │
│  │                          Gateway Layer                             │  │
│  │  ┌─────────────────────────┐  ┌─────────────────────────────┐   │  │
│  │  │      DataGateway        │  │       TradeGateway          │   │  │
│  │  │  ┌───────────────────┐  │  │  ┌─────────────────────┐   │   │  │
│  │  │  │  LiveDataGateway  │  │  │  │  LiveTradeGateway   │   │   │  │
│  │  │  │  (XChange/Binance)│  │  │  │  (XChange/Binance)  │   │   │  │
│  │  │  └───────────────────┘  │  │  └─────────────────────┘   │   │  │
│  │  │  ┌───────────────────┐  │  │  ┌─────────────────────┐   │   │  │
│  │  │  │BacktestDataGateway│  │  │  │BacktestTradeGateway │   │   │  │
│  │  │  │  (Historical DB)  │  │  │  │  (Simulated Match)  │   │   │  │
│  │  │  └───────────────────┘  │  │  └─────────────────────┘   │   │  │
│  │  │  ┌───────────────────┐  │  │  ┌─────────────────────┐   │   │  │
│  │  │  │ PaperDataGateway  │  │  │  │ PaperTradeGateway   │   │   │  │
│  │  │  │  (Live + Mock)    │  │  │  │  (Live Price, No Ex)│   │   │  │
│  │  │  └───────────────────┘  │  │  └─────────────────────┘   │   │  │
│  │  └─────────────────────────┘  └─────────────────────────────┘   │  │
│  └───────────────────────────────────────────────────────────────────┘  │
│                                                                          │
│  ┌───────────────────────────────────────────────────────────────────┐  │
│  │                          Event Bus                                 │  │
│  │  ┌─────────────────────────────────────────────────────────────┐  │  │
│  │  │  MarketEvent | SignalEvent | OrderEvent | FillEvent | ...  │  │  │
│  │  └─────────────────────────────────────────────────────────────┘  │  │
│  └───────────────────────────────────────────────────────────────────┘  │
│                                                                          │
└─────────────────────────────────────────────────────────────────────────┘
```

---

## Gateway 抽象层设计

### 1. DataGateway (数据网关)

**职责**: 统一的市场数据接入层，对策略层屏蔽数据来源

```kotlin
/**
 * 数据网关接口
 * 所有数据源必须实现此接口
 */
interface DataGateway {
    
    /**
     * 网关标识
     */
    val gatewayId: String
    val gatewayType: DataGatewayType
    
    /**
     * 网关生命周期
     */
    suspend fun connect()
    suspend fun disconnect()
    val isConnected: Flow<Boolean>
    
    /**
     * 订阅市场数据
     */
    fun subscribeBars(
        symbol: String,
        interval: Interval,
        callback: (Bar) -> Unit
    ): Subscription
    
    fun subscribeTicks(
        symbol: String,
        callback: (Tick) -> Unit
    ): Subscription
    
    fun subscribeOrderBook(
        symbol: String,
        depth: Int,
        callback: (OrderBook) -> Unit
    ): Subscription
    
    /**
     * 获取历史数据
     */
    suspend fun getBars(
        symbol: String,
        interval: Interval,
        start: Instant,
        end: Instant
    ): List<Bar>
    
    /**
     * 取消订阅
     */
    fun unsubscribe(subscriptionId: String)
    
    /**
     * 获取当前快照
     */
    suspend fun getSnapshot(symbol: String): MarketSnapshot?
}

enum class DataGatewayType {
    LIVE,       // 实时行情
    BACKTEST,   // 回测历史数据
    PAPER,      // 模拟 (实时行情但不执行)
    FILE,       // 文件导入
    MOCK        // 测试用 Mock
}
```

#### 1.1 LiveDataGateway (实时数据网关)

```kotlin
/**
 * 实时数据网关 - 基于 XChange
 */
class LiveDataGateway(
    private val exchange: Exchange,
    private val xchangeAdapter: XChangeAdapter,
    private val dataStorage: DataStorage
) : DataGateway {
    
    override val gatewayType = DataGatewayType.LIVE
    
    private val subscriptions = ConcurrentHashMap<String, Subscription>()
    
    override suspend fun connect() {
        xchangeAdapter.connect()
        // 可选: 连接 XChange-stream WebSocket
    }
    
    override fun subscribeBars(
        symbol: String,
        interval: Interval,
        callback: (Bar) -> Unit
    ): Subscription {
        val subscriptionId = "${symbol}_${interval}_${UUID.randomUUID()}"
        
        // 通过 XChange WebSocket 订阅
        val disposable = xchangeAdapter.subscribeBars(symbol, interval) { bar ->
            // 1. 持久化到存储
            dataStorage.saveBar(bar)
            // 2. 回调给策略
            callback(bar)
        }
        
        val subscription = Subscription(subscriptionId, disposable)
        subscriptions[subscriptionId] = subscription
        
        return subscription
    }
    
    override suspend fun getBars(
        symbol: String,
        interval: Interval,
        start: Instant,
        end: Instant
    ): List<Bar> {
        // 优先从本地存储获取，不足部分从交易所 API 补充
        val localBars = dataStorage.getBars(symbol, interval, start, end)
        
        if (localBars.size < calculateExpectedBars(interval, start, end)) {
            // 从交易所 API 补充缺失数据
            val remoteBars = xchangeAdapter.getBars(symbol, interval, start, end)
            dataStorage.saveBars(remoteBars)
            return remoteBars
        }
        
        return localBars
    }
}
```

#### 1.2 BacktestDataGateway (回测数据网关)

```kotlin
/**
 * 回测数据网关 - 从历史数据库读取
 */
class BacktestDataGateway(
    private val dataStorage: DataStorage,
    private val backtestConfig: BacktestConfig
) : DataGateway {
    
    override val gatewayType = DataGatewayType.BACKTEST
    
    private var currentTime: Instant = backtestConfig.startDate.atStartOfDay().toInstant(ZoneOffset.UTC)
    private var endDate: Instant = backtestConfig.endDate.atTime(23, 59, 59).toInstant(ZoneOffset.UTC)
    
    // 预加载所有需要的数据
    private val dataCache = mutableMapOf<String, List<Bar>>()
    
    override suspend fun connect() {
        // 预加载数据到内存
        backtestConfig.symbols.forEach { symbol ->
            dataCache[symbol] = dataStorage.getBars(
                symbol,
                backtestConfig.interval,
                currentTime,
                endDate
            )
        }
    }
    
    /**
     * 回测模式下，订阅变为"注册回调"
     * 当 replay 推进时会触发回调
     */
    override fun subscribeBars(
        symbol: String,
        interval: Interval,
        callback: (Bar) -> Unit
    ): Subscription {
        val subscriptionId = "backtest_${symbol}_${interval}"
        
        // 返回一个特殊的订阅，实际触发由 replay 控制
        return Subscription(subscriptionId) {
            // No-op for backtest
        }
    }
    
    /**
     * 获取历史数据 - 回测模式下直接从缓存返回
     */
    override suspend fun getBars(
        symbol: String,
        interval: Interval,
        start: Instant,
        end: Instant
    ): List<Bar> {
        return dataCache[symbol]?.filter { 
            it.openTime >= start && it.closeTime <= end 
        } ?: emptyList()
    }
    
    /**
     * 回测专用: 推进时间并触发回调
     */
    fun advanceTime(duration: Duration): List<Bar> {
        val newTime = currentTime + duration
        val triggeredBars = mutableListOf<Bar>()
        
        dataCache.forEach { (symbol, bars) ->
            bars.filter { it.openTime >= currentTime && it.openTime < newTime }
                .forEach { bar ->
                    triggeredBars.add(bar)
                }
        }
        
        currentTime = newTime
        return triggeredBars.sortedBy { it.openTime }
    }
    
    fun isFinished(): Boolean = currentTime >= endDate
}
```

#### 1.3 PaperDataGateway (模拟数据网关)

```kotlin
/**
 * 模拟数据网关 - 使用实时数据但不执行交易
 * 用于策略验证
 */
class PaperDataGateway(
    private val liveGateway: LiveDataGateway
) : DataGateway {
    
    override val gatewayType = DataGatewayType.PAPER
    
    // 委托给 LiveGateway，但打上 PAPER 标记
    override fun subscribeBars(
        symbol: String,
        interval: Interval,
        callback: (Bar) -> Unit
    ): Subscription {
        return liveGateway.subscribeBars(symbol, interval) { bar ->
            // 可以在这里添加模拟数据特征
            callback(bar.copy(metadata = mapOf("mode" to "paper")))
        }
    }
    
    override suspend fun getBars(
        symbol: String,
        interval: Interval,
        start: Instant,
        end: Instant
    ): List<Bar> {
        return liveGateway.getBars(symbol, interval, start, end)
    }
    
    // ... 其他方法委托给 liveGateway
}
```

---

### 2. TradeGateway (交易网关)

**职责**: 统一的交易执行层，对策略层屏蔽订单执行方式

```kotlin
/**
 * 交易网关接口
 * 所有交易执行方式必须实现此接口
 */
interface TradeGateway {
    
    /**
     * 网关标识
     */
    val gatewayId: String
    val gatewayType: TradeGatewayType
    
    /**
     * 网关生命周期
     */
    suspend fun connect()
    suspend fun disconnect()
    val isConnected: Flow<Boolean>
    
    /**
     * 订单操作
     */
    suspend fun submitOrder(request: OrderRequest): Result<Order>
    suspend fun cancelOrder(orderId: String): Result<Boolean>
    suspend fun amendOrder(orderId: String, newPrice: BigDecimal?, newQuantity: BigDecimal?): Result<Order>
    
    /**
     * 订单查询
     */
    suspend fun getOrder(orderId: String): Order?
    suspend fun getOpenOrders(symbol: String? = null): List<Order>
    suspend fun getOrderHistory(symbol: String? = null, start: Instant?, end: Instant?): List<Order>
    
    /**
     * 账户信息
     */
    suspend fun getBalance(): List<Balance>
    suspend fun getPosition(symbol: String): Position?
    suspend fun getPositions(): List<Position>
    
    /**
     * 订单状态订阅
     */
    fun subscribeOrderUpdates(callback: (Order) -> Unit): Subscription
    fun subscribePositionUpdates(callback: (Position) -> Unit): Subscription
    
    /**
     * 网关能力
     */
    fun getCapabilities(): TradeGatewayCapabilities
}

enum class TradeGatewayType {
    LIVE,       // 实盘交易
    PAPER,      // 模拟交易 (实时价格，不执行)
    BACKTEST,   // 回测模拟
    MOCK        // 测试用 Mock
}

data class TradeGatewayCapabilities(
    val supportedOrderTypes: Set<OrderType>,
    val supportedTimeInForce: Set<TimeInForce>,
    val supportsMargin: Boolean,
    val supportsFutures: Boolean,
    val supportsOptions: Boolean,
    val maxLeverage: Int
)
```

#### 2.1 LiveTradeGateway (实盘交易网关)

```kotlin
/**
 * 实盘交易网关 - 基于 XChange
 */
class LiveTradeGateway(
    private val exchange: Exchange,
    private val xchangeAdapter: XChangeAdapter,
    private val orderRepository: OrderRepository
) : TradeGateway {
    
    override val gatewayType = TradeGatewayType.LIVE
    
    override suspend fun submitOrder(request: OrderRequest): Result<Order> {
        // 1. 构建订单
        val order = buildOrder(request)
        
        // 2. 持久化
        orderRepository.save(order.copy(status = OrderStatus.PENDING))
        
        // 3. 提交到交易所
        return try {
            val submittedOrder = xchangeAdapter.submitOrder(order)
            orderRepository.update(submittedOrder)
            Result.success(submittedOrder)
        } catch (e: Exception) {
            val failedOrder = order.copy(status = OrderStatus.REJECTED)
            orderRepository.update(failedOrder)
            Result.failure(e)
        }
    }
    
    override suspend fun cancelOrder(orderId: String): Result<Boolean> {
        return try {
            xchangeAdapter.cancelOrder(orderId)
            orderRepository.updateStatus(orderId, OrderStatus.CANCELLED)
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    override suspend fun getBalance(): List<Balance> {
        return xchangeAdapter.getBalance()
    }
    
    override fun subscribeOrderUpdates(callback: (Order) -> Unit): Subscription {
        return xchangeAdapter.subscribeOrderUpdates { order ->
            orderRepository.update(order)
            callback(order)
        }
    }
    
    override fun getCapabilities(): TradeGatewayCapabilities {
        return when (exchange) {
            Exchange.BINANCE -> TradeGatewayCapabilities(
                supportedOrderTypes = setOf(OrderType.MARKET, OrderType.LIMIT, OrderType.STOP_LIMIT),
                supportedTimeInForce = setOf(TimeInForce.GTC, TimeInForce.IOC, TimeInForce.FOK),
                supportsMargin = true,
                supportsFutures = true,
                supportsOptions = false,
                maxLeverage = 125
            )
            // ... 其他交易所
            else -> TradeGatewayCapabilities(
                supportedOrderTypes = setOf(OrderType.MARKET, OrderType.LIMIT),
                supportedTimeInForce = setOf(TimeInForce.GTC),
                supportsMargin = false,
                supportsFutures = false,
                supportsOptions = false,
                maxLeverage = 1
            )
        }
    }
}
```

#### 2.2 BacktestTradeGateway (回测交易网关)

```kotlin
/**
 * 回测交易网关 - 模拟订单撮合
 */
class BacktestTradeGateway(
    private val backtestConfig: BacktestConfig,
    private val slippageModel: SlippageModel,
    private val feeModel: FeeModel
) : TradeGateway {
    
    override val gatewayType = TradeGatewayType.BACKTEST
    
    // 模拟账户状态
    private var cash = backtestConfig.initialCapital
    private val positions = mutableMapOf<String, Position>()
    private val orders = mutableMapOf<String, Order>()
    private var orderIdCounter = 0L
    
    // 当前市场数据 (用于撮合)
    private var currentPrices = mutableMapOf<String, BigDecimal>()
    private var currentOrderBooks = mutableMapOf<String, OrderBook>()
    
    /**
     * 更新当前市场价格 (由 BacktestEngine 调用)
     */
    fun updateMarketData(bar: Bar) {
        currentPrices[bar.symbol] = bar.close
    }
    
    fun updateOrderBook(orderBook: OrderBook) {
        currentOrderBooks[orderBook.symbol] = orderBook
    }
    
    override suspend fun submitOrder(request: OrderRequest): Result<Order> {
        val orderId = "BT_${orderIdCounter++}"
        val currentPrice = currentPrices[request.symbol] 
            ?: return Result.failure(NoPriceDataException(request.symbol))
        
        val order = Order(
            orderId = orderId,
            clientOrderId = orderId,
            strategyId = request.strategyId,
            symbol = request.symbol,
            exchange = Exchange.BACKTEST,
            type = when (request) {
                is OrderRequest.Market -> OrderType.MARKET
                is OrderRequest.Limit -> OrderType.LIMIT
                is OrderRequest.StopMarket -> OrderType.STOP_MARKET
                is OrderRequest.StopLimit -> OrderType.STOP_LIMIT
            },
            side = request.side,
            status = OrderStatus.SUBMITTED,
            quantity = request.quantity,
            price = (request as? OrderRequest.Limit)?.price,
            createdAt = Instant.now(),
            updatedAt = Instant.now()
        )
        
        orders[orderId] = order
        
        // 市价单立即撮合
        if (order.type == OrderType.MARKET) {
            return matchOrder(order, currentPrice)
        }
        
        // 限价单进入待撮合队列
        return Result.success(order)
    }
    
    /**
     * 撮合订单
     */
    private fun matchOrder(order: Order, currentPrice: BigDecimal): Result<Order> {
        // 1. 计算成交价 (应用滑点)
        val fillPrice = slippageModel.calculate(order, currentPrice)
        
        // 2. 计算手续费
        val fee = feeModel.calculate(order, fillPrice, order.quantity)
        
        // 3. 更新账户
        when (order.side) {
            OrderSide.BUY -> {
                val cost = fillPrice * order.quantity + fee
                if (cost > cash) {
                    return Result.failure(InsufficientFundsException())
                }
                cash -= cost
                positions[order.symbol] = positions[order.symbol]?.let {
                    it.copy(quantity = it.quantity + order.quantity)
                } ?: Position(
                    symbol = order.symbol,
                    exchange = Exchange.BACKTEST,
                    direction = PositionDirection.LONG,
                    quantity = order.quantity,
                    entryPrice = fillPrice,
                    markPrice = fillPrice,
                    margin = cost
                )
            }
            OrderSide.SELL -> {
                val position = positions[order.symbol]
                if (position == null || position.quantity < order.quantity) {
                    return Result.failure(InsufficientPositionException())
                }
                val proceeds = fillPrice * order.quantity - fee
                cash += proceeds
                val newQty = position.quantity - order.quantity
                if (newQty > BigDecimal.ZERO) {
                    positions[order.symbol] = position.copy(quantity = newQty)
                } else {
                    positions.remove(order.symbol)
                }
            }
        }
        
        // 4. 更新订单状态
        val filledOrder = order.copy(
            status = OrderStatus.FILLED,
            filledQuantity = order.quantity,
            updatedAt = Instant.now()
        )
        orders[orderId] = filledOrder
        
        return Result.success(filledOrder)
    }
    
    /**
     * 尝试撮合挂单 (每根 K 线后调用)
     */
    fun tryMatchPendingOrders() {
        orders.values
            .filter { it.status == OrderStatus.SUBMITTED && it.type == OrderType.LIMIT }
            .forEach { order ->
                val currentPrice = currentPrices[order.symbol] ?: return@forEach
                val limitPrice = order.price ?: return@forEach
                
                // 检查是否触发限价单
                val shouldFill = when (order.side) {
                    OrderSide.BUY -> currentPrice <= limitPrice
                    OrderSide.SELL -> currentPrice >= limitPrice
                }
                
                if (shouldFill) {
                    matchOrder(order, limitPrice)
                }
            }
        
        // 检查止损单
        orders.values
            .filter { it.status == OrderStatus.SUBMITTED && it.type in listOf(OrderType.STOP_MARKET, OrderType.STOP_LIMIT) }
            .forEach { order ->
                val currentPrice = currentPrices[order.symbol] ?: return@forEach
                val stopPrice = order.stopPrice ?: return@forEach
                
                val shouldTrigger = when (order.side) {
                    OrderSide.BUY -> currentPrice >= stopPrice
                    OrderSide.SELL -> currentPrice <= stopPrice
                }
                
                if (shouldTrigger) {
                    val fillPrice = if (order.type == OrderType.STOP_LIMIT) {
                        order.price ?: currentPrice
                    } else {
                        currentPrice
                    }
                    matchOrder(order, fillPrice)
                }
            }
    }
    
    override suspend fun getBalance(): List<Balance> {
        return listOf(
            Balance(
                currency = "USDT",
                available = cash,
                frozen = BigDecimal.ZERO,
                total = cash
            )
        )
    }
    
    override suspend fun getPosition(symbol: String): Position? = positions[symbol]
    
    override suspend fun getPositions(): List<Position> = positions.values.toList()
    
    override fun getCapabilities(): TradeGatewayCapabilities {
        return TradeGatewayCapabilities(
            supportedOrderTypes = setOf(
                OrderType.MARKET, 
                OrderType.LIMIT, 
                OrderType.STOP_MARKET, 
                OrderType.STOP_LIMIT
            ),
            supportedTimeInForce = setOf(TimeInForce.GTC),
            supportsMargin = false,
            supportsFutures = false,
            supportsOptions = false,
            maxLeverage = 1
        )
    }
}
```

#### 2.3 PaperTradeGateway (模拟交易网关)

```kotlin
/**
 * 模拟交易网关 - 使用实时价格，但不实际执行
 * 用于策略验证和演示
 */
class PaperTradeGateway(
    private val liveDataGateway: LiveDataGateway,
    private val initialCapital: BigDecimal = BigDecimal("10000")
) : TradeGateway {
    
    override val gatewayType = TradeGatewayType.PAPER
    
    // 使用 BacktestTradeGateway 的模拟撮合逻辑
    private val simulator = BacktestTradeGateway(
        BacktestConfig(initialCapital = initialCapital),
        SlippageModel.Percentage(0.001),
        FeeModel.Percentage(0.001)
    )
    
    // 从实时数据获取当前价格
    fun updatePriceFromLiveData(bar: Bar) {
        simulator.updateMarketData(bar)
        simulator.tryMatchPendingOrders()
    }
    
    override suspend fun submitOrder(request: OrderRequest): Result<Order> {
        // 记录日志
        log.info("[PAPER] Submit order: $request")
        return simulator.submitOrder(request)
    }
    
    // ... 其他方法委托给 simulator
}
```

---

### 3. GatewayManager (网关管理器)

```kotlin
/**
 * 网关管理器 - 统一管理所有 Gateway
 */
class GatewayManager {
    
    private val dataGateways = ConcurrentHashMap<String, DataGateway>()
    private val tradeGateways = ConcurrentHashMap<String, TradeGateway>()
    
    /**
     * 注册数据网关
     */
    fun registerDataGateway(gateway: DataGateway) {
        dataGateways[gateway.gatewayId] = gateway
    }
    
    /**
     * 注册交易网关
     */
    fun registerTradeGateway(gateway: TradeGateway) {
        tradeGateways[gateway.gatewayId] = gateway
    }
    
    /**
     * 获取数据网关
     */
    fun getDataGateway(gatewayId: String): DataGateway? = dataGateways[gatewayId]
    
    /**
     * 获取交易网关
     */
    fun getTradeGateway(gatewayId: String): TradeGateway? = tradeGateways[gatewayId]
    
    /**
     * 根据运行模式获取默认网关
     */
    fun getDefaultGateways(mode: RunMode): Pair<DataGateway, TradeGateway> {
        return when (mode) {
            RunMode.LIVE -> {
                dataGateways.values.find { it.gatewayType == DataGatewayType.LIVE }!!
                to tradeGateways.values.find { it.gatewayType == TradeGatewayType.LIVE }!!
            }
            RunMode.PAPER -> {
                dataGateways.values.find { it.gatewayType == DataGatewayType.PAPER }!!
                to tradeGateways.values.find { it.gatewayType == TradeGatewayType.PAPER }!!
            }
            RunMode.BACKTEST -> {
                dataGateways.values.find { it.gatewayType == DataGatewayType.BACKTEST }!!
                to tradeGateways.values.find { it.gatewayType == TradeGatewayType.BACKTEST }!!
            }
        }
    }
    
    /**
     * 连接所有网关
     */
    suspend fun connectAll() {
        dataGateways.values.forEach { it.connect() }
        tradeGateways.values.forEach { it.connect() }
    }
    
    /**
     * 断开所有网关
     */
    suspend fun disconnectAll() {
        dataGateways.values.forEach { it.disconnect() }
        tradeGateways.values.forEach { it.disconnect() }
    }
}

enum class RunMode {
    LIVE,       // 实盘
    PAPER,      // 模拟盘
    BACKTEST    // 回测
}
```

---

### 4. StrategyContext (策略上下文)

策略通过 Context 访问 Gateway，完全不知道底层实现：

```kotlin
/**
 * 策略上下文 - 策略通过此接口与外部交互
 */
interface StrategyContext {
    
    // ===== 数据访问 =====
    /**
     * 订阅数据
     */
    fun subscribeBars(symbol: String, interval: Interval, callback: (Bar) -> Unit): Subscription
    
    /**
     * 获取历史数据
     */
    suspend fun getBars(symbol: String, interval: Interval, count: Int): List<Bar>
    
    /**
     * 获取当前价格
     */
    fun getCurrentPrice(symbol: String): BigDecimal?
    
    // ===== 交易操作 =====
    /**
     * 提交订单
     */
    suspend fun submitOrder(request: OrderRequest): Result<Order>
    
    /**
     * 撤销订单
     */
    suspend fun cancelOrder(orderId: String): Result<Boolean>
    
    /**
     * 获取持仓
     */
    fun getPosition(symbol: String): Position?
    fun getAllPositions(): List<Position>
    
    /**
     * 获取账户余额
     */
    fun getBalance(): Balance
    
    /**
     * 获取挂单
     */
    fun getOpenOrders(symbol: String? = null): List<Order>
    
    // ===== 策略状态 =====
    val strategyId: String
    val mode: RunMode
    val startTime: Instant
}

/**
 * 策略上下文实现 - 委托给 Gateway
 */
class StrategyContextImpl(
    override val strategyId: String,
    private val dataGateway: DataGateway,
    private val tradeGateway: TradeGateway,
    override val mode: RunMode
) : StrategyContext {
    
    override val startTime: Instant = Instant.now()
    
    override fun subscribeBars(
        symbol: String, 
        interval: Interval, 
        callback: (Bar) -> Unit
    ): Subscription {
        return dataGateway.subscribeBars(symbol, interval, callback)
    }
    
    override suspend fun getBars(
        symbol: String, 
        interval: Interval, 
        count: Int
    ): List<Bar> {
        val end = Instant.now()
        val start = end.minus(interval.duration.multipliedBy(count.toLong()))
        return dataGateway.getBars(symbol, interval, start, end)
    }
    
    override suspend fun submitOrder(request: OrderRequest): Result<Order> {
        return tradeGateway.submitOrder(request.copy(strategyId = strategyId))
    }
    
    override fun getPosition(symbol: String): Position? {
        return runBlocking { tradeGateway.getPosition(symbol) }
    }
    
    // ... 其他方法委托给对应 Gateway
}
```

---

## 运行模式切换

通过 Gateway 抽象，策略代码完全不需要关心运行模式：

```kotlin
/**
 * 策略启动器
 */
class StrategyRunner(
    private val gatewayManager: GatewayManager,
    private val riskManager: RiskManager
) {
    
    suspend fun run(
        strategy: Strategy,
        mode: RunMode,
        config: StrategyConfig
    ) {
        // 1. 根据 mode 获取对应的 Gateway
        val (dataGateway, tradeGateway) = gatewayManager.getDefaultGateways(mode)
        
        // 2. 创建策略上下文
        val context = StrategyContextImpl(
            strategyId = config.strategyId,
            dataGateway = dataGateway,
            tradeGateway = tradeGateway,
            mode = mode
        )
        
        // 3. 注入上下文到策略
        strategy.setContext(context)
        
        // 4. 初始化策略
        strategy.onInit()
        strategy.onStart()
        
        // 5. 根据模式运行
        when (mode) {
            RunMode.LIVE, RunMode.PAPER -> {
                // 实时运行，由 Gateway 回调驱动
                // 等待外部停止信号
            }
            RunMode.BACKTEST -> {
                // 回测模式，主动驱动
                val backtestDG = dataGateway as BacktestDataGateway
                val backtestTG = tradeGateway as BacktestTradeGateway
                
                while (!backtestDG.isFinished()) {
                    // 推进一根 K 线
                    val bars = backtestDG.advanceTime(config.interval.duration)
                    
                    bars.forEach { bar ->
                        // 更新交易网关的价格
                        backtestTG.updateMarketData(bar)
                        
                        // 触发策略回调
                        strategy.onBar(bar)
                        
                        // 尝试撮合挂单
                        backtestTG.tryMatchPendingOrders()
                    }
                }
                
                strategy.onStop()
            }
        }
    }
}
```

**使用示例**:

```kotlin
// 同一个策略，三种模式无缝切换
val strategy = DualMAStrategy(DualMAConfig(
    fastPeriod = 10,
    slowPeriod = 30
))

// 回测
runner.run(strategy, RunMode.BACKTEST, config)

// 模拟盘
runner.run(strategy, RunMode.PAPER, config)

// 实盘
runner.run(strategy, RunMode.LIVE, config)
```

---

## Gateway 组合模式

可以灵活组合不同的 DataGateway 和 TradeGateway：

| 场景 | DataGateway | TradeGateway | 说明 |
|------|-------------|--------------|------|
| 标准回测 | BacktestDataGateway | BacktestTradeGateway | 纯历史模拟 |
| 实盘交易 | LiveDataGateway | LiveTradeGateway | 真实交易 |
| 模拟盘 | LiveDataGateway | PaperTradeGateway | 实时行情，模拟撮合 |
| 策略验证 | PaperDataGateway | PaperTradeGateway | 完全模拟 |
| 压力测试 | MockDataGateway | MockTradeGateway | 高频数据模拟 |

---

## 目录结构

```
src/main/kotlin/io/alone/miniquant/
├── MiniQuantApplication.kt
├── common/
│   ├── event/                 # 事件定义
│   ├── types/                 # 值对象 (Bar, Tick, Order, etc.)
│   └── utils/                 # 工具类
│
├── gateway/                   # ===== Gateway 层 =====
│   ├── DataGateway.kt         # 数据网关接口
│   ├── TradeGateway.kt        # 交易网关接口
│   ├── GatewayManager.kt      # 网关管理器
│   │
│   ├── data/                  # 数据网关实现
│   │   ├── LiveDataGateway.kt       # 实时数据
│   │   ├── BacktestDataGateway.kt   # 回测数据
│   │   ├── PaperDataGateway.kt      # 模拟数据
│   │   ├── FileDataGateway.kt       # 文件导入
│   │   └── MockDataGateway.kt       # 测试 Mock
│   │
│   └── trade/                 # 交易网关实现
│       ├── LiveTradeGateway.kt      # 实盘交易
│       ├── BacktestTradeGateway.kt  # 回测撮合
│       ├── PaperTradeGateway.kt     # 模拟交易
│       └── MockTradeGateway.kt      # 测试 Mock
│
├── persistence/               # ===== 持久化层 (JPA) =====
│   ├── entity/                # JPA 实体
│   │   ├── BarEntity.kt           # K 线数据
│   │   ├── TradeEntity.kt         # 逐笔成交
│   │   ├── OrderEntity.kt         # 订单
│   │   ├── PositionEntity.kt      # 持仓
│   │   ├── BalanceEntity.kt       # 账户余额
│   │   └── StrategyConfigEntity.kt # 策略配置
│   │
│   ├── repository/             # JPA Repository
│   │   ├── BarRepository.kt
│   │   ├── OrderRepository.kt
│   │   ├── PositionRepository.kt
│   │   └── ...
│   │
│   ├── service/                # 数据服务层
│   │   ├── BarService.kt
│   │   ├── OrderService.kt
│   │   └── ...
│   │
│   └── converter/              # 实体转换器
│       ├── BarConverter.kt
│       └── ...
│
├── strategy/                  # 策略层
│   ├── base/
│   │   ├── Strategy.kt              # 策略基类
│   │   └── StrategyContext.kt       # 策略上下文
│   ├── indicator/                   # 指标库
│   └── templates/                   # 策略模板
│
├── risk/                       # 风控层
│   ├── RiskManager.kt
│   ├── sizer/
│   ├── limiter/
│   └── validator/
│
├── backtest/                   # 回测引擎 (协调 Gateway)
│   ├── BacktestEngine.kt
│   ├── SlippageModel.kt
│   ├── FeeModel.kt
│   └── PerformanceAnalyzer.kt
│
├── optimization/               # Optuna 桥接
│   ├── OptunaBridge.kt
│   └── OptunaController.kt
│
└── analytics/                  # 分析报表
    ├── MetricsCalculator.kt
    └── ReportGenerator.kt
```

---

## 核心模块说明

### 1. Gateway Layer (网关层)

**职责**: 提供数据接入和交易执行的统一抽象

| 组件 | 功能 |
|------|------|
| DataGateway | 数据网关接口，定义数据订阅和历史数据获取 |
| TradeGateway | 交易网关接口，定义订单提交和账户查询 |
| GatewayManager | 网关生命周期管理和模式切换 |

**关键设计**:
- 策略层只依赖接口，不关心具体实现
- 回测、模拟、实盘通过不同 Gateway 实现切换
- 支持多 Gateway 组合

### 2. Strategy Layer (策略层)

**职责**: 策略逻辑、指标计算、信号生成

| 组件 | 功能 |
|------|------|
| Strategy | 策略基类，定义生命周期钩子 |
| StrategyContext | 策略上下文，封装 Gateway 调用 |
| IndicatorLibrary | 指标库 |

**关键设计**:
- 通过 StrategyContext 访问数据和交易
- 完全不知道运行模式
- 回测/实盘代码 100% 一致

### 3. Risk Management (风控层)

**职责**: 订单校验、仓位控制、风险限制

| 组件 | 功能 |
|------|------|
| RiskManager | 风控管理器，拦截所有订单 |
| PositionSizer | 仓位计算 |
| OrderValidator | 订单校验 |

### 4. Backtest Engine (回测引擎)

**职责**: 协调 BacktestDataGateway 和 BacktestTradeGateway

| 组件 | 功能 |
|------|------|
| BacktestEngine | 回测主循环，驱动时间推进 |
| SlippageModel | 滑点模拟 |
| FeeModel | 手续费模拟 |
| PerformanceAnalyzer | 绩效计算 |

**关键设计**:
- 回测只是特殊的 Gateway 组合
- 与实盘使用相同的策略代码
- 高保真模拟 (滑点、手续费、部分成交)

---

## 事件总线设计

```kotlin
sealed class Event {
    abstract val timestamp: Instant
    abstract val source: String  // 来源 Gateway ID
}

data class MarketEvent(
    override val timestamp: Instant,
    override val source: String,
    val symbol: String,
    val bar: Bar? = null,
    val tick: Tick? = null,
    val orderBook: OrderBook? = null
) : Event()

data class OrderEvent(
    override val timestamp: Instant,
    override val source: String,
    val orderId: String,
    val status: OrderStatus,
    val filledQuantity: BigDecimal = BigDecimal.ZERO
) : Event()

data class FillEvent(
    override val timestamp: Instant,
    override val source: String,
    val orderId: String,
    val fillPrice: BigDecimal,
    val fillQuantity: BigDecimal,
    val commission: BigDecimal
) : Event()
```

---

## 配置示例

```yaml
miniquant:
  mode: backtest  # live, paper, backtest
  
  gateway:
    data:
      type: backtest  # live, backtest, paper, file, mock
      backtest:
        data-source: timescaledb
        cache-size: 10000
      live:
        exchange: binance
        use-websocket: true
    
    trade:
      type: backtest  # live, paper, backtest, mock
      backtest:
        initial-capital: 10000
        slippage-model: percentage
        slippage-value: 0.001
        fee-rate: 0.001
      live:
        exchange: binance
        testnet: false
  
  risk:
    max-drawdown: 0.20
    max-position-size: 0.25
  
  strategy:
    default:
      interval: 1m
      position-mode: one-way
```

---

## 下一步

1. 阅读 Gateway 详细实现
2. 从 Gateway 接口开始实现
3. 实现 BacktestDataGateway 和 BacktestTradeGateway
4. 验证回测流程
5. 实现 LiveDataGateway 和 LiveTradeGateway
