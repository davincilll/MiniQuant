# Gateway 网关层设计

## 概述

Gateway 是 MiniQuant 的核心抽象层，通过 **DataGateway** 和 **TradeGateway** 两个接口解耦数据源与交易执行，使策略代码完全不需要关心运行模式。

## 设计理念

```
┌─────────────────────────────────────────────────────────────────┐
│                     Strategy (策略代码)                           │
│           只依赖 StrategyContext，不关心运行模式                   │
└───────────────────────────┬─────────────────────────────────────┘
                            │ StrategyContext
                            ▼
┌─────────────────────────────────────────────────────────────────┐
│                      StrategyContext                             │
│     ┌─────────────────────────────────────────────────────┐    │
│     │  getData() / subscribeBars() / getBars()            │    │
│     │  submitOrder() / cancelOrder() / getPosition()      │    │
│     └─────────────────────────────────────────────────────┘    │
│                            │                                     │
│              ┌─────────────┴─────────────┐                     │
│              │                           │                     │
│              ▼                           ▼                     │
│     ┌─────────────────┐       ┌─────────────────┐             │
│     │  DataGateway    │       │  TradeGateway   │             │
│     └────────┬────────┘       └────────┬────────┘             │
└──────────────┼─────────────────────────┼──────────────────────┘
               │                         │
     ┌─────────┼─────────┐      ┌────────┼─────────┐
     ▼         ▼         ▼      ▼        ▼         ▼
  ┌─────┐  ┌─────┐  ┌─────┐  ┌─────┐  ┌─────┐  ┌─────┐
  │Live │  │Back │  │Mock │  │Live │  │Back │  │Mock │
  │Data │  │test │  │Data │  │Trade│  │test │  │Trade│
  │Gate │  │Data │  │Gate │  │Gate │  │Trade│  │Gate │
  └─────┘  │Gate │  └─────┘  └─────┘  │Gate │  └─────┘
           └─────┘                     └─────┘
```

---

## DataGateway (数据网关)

### 接口定义

```kotlin
/**
 * 数据网关接口
 * 所有数据源必须实现此接口
 */
interface DataGateway {
    
    // ===== 元信息 =====
    
    /**
     * 网关唯一标识
     */
    val gatewayId: String
    
    /**
     * 网关类型
     */
    val gatewayType: DataGatewayType
    
    /**
     * 支持的数据类型
     */
    val supportedDataTypes: Set<DataType>
    
    // ===== 生命周期 =====
    
    /**
     * 连接数据源
     */
    suspend fun connect(config: DataGatewayConfig): Result<Unit>
    
    /**
     * 断开连接
     */
    suspend fun disconnect()
    
    /**
     * 连接状态流
     */
    val connectionState: Flow<ConnectionState>
    
    /**
     * 是否已连接
     */
    val isConnected: Boolean
    
    // ===== 实时数据订阅 =====
    
    /**
     * 订阅 K 线数据
     * @return Subscription 用于取消订阅
     */
    fun subscribeBars(
        symbol: String,
        interval: Interval,
        callback: (Bar) -> Unit
    ): Subscription
    
    /**
     * 订阅逐笔成交
     */
    fun subscribeTrades(
        symbol: String,
        callback: (Trade) -> Unit
    ): Subscription
    
    /**
     * 订阅盘口深度
     */
    fun subscribeOrderBook(
        symbol: String,
        depth: Int = 20,
        callback: (OrderBook) -> Unit
    ): Subscription
    
    /**
     * 订阅资金费率 (永续合约)
     */
    fun subscribeFundingRate(
        symbol: String,
        callback: (FundingRate) -> Unit
    ): Subscription
    
    /**
     * 取消所有订阅
     */
    fun unsubscribeAll()
    
    // ===== 历史数据查询 =====
    
    /**
     * 获取历史 K 线
     */
    suspend fun getBars(
        symbol: String,
        interval: Interval,
        start: Instant,
        end: Instant,
        limit: Int = 1000
    ): Result<List<Bar>>
    
    /**
     * 获取最近 N 根 K 线
     */
    suspend fun getRecentBars(
        symbol: String,
        interval: Interval,
        count: Int
    ): Result<List<Bar>>
    
    /**
     * 获取历史盘口快照
     */
    suspend fun getOrderBookSnapshot(
        symbol: String,
        timestamp: Instant,
        depth: Int = 20
    ): Result<OrderBook?>
    
    // ===== 市场信息 =====
    
    /**
     * 获取当前价格
     */
    suspend fun getCurrentPrice(symbol: String): Result<BigDecimal>
    
    /**
     * 获取最新行情
     */
    suspend fun getTicker(symbol: String): Result<Ticker>
    
    /**
     * 获取支持的交易对列表
     */
    suspend fun getSymbols(): Result<List<SymbolInfo>>
}

/**
 * 数据类型枚举
 */
enum class DataType {
    BAR,            // K 线
    TRADE,          // 逐笔成交
    ORDER_BOOK,     // 盘口深度
    FUNDING_RATE,   // 资金费率
    LIQUIDATION,    // 强平事件
    TICKER          // 行情快照
}

/**
 * 数据网关类型
 */
enum class DataGatewayType {
    LIVE,           // 实时数据 (WebSocket/REST)
    BACKTEST,       // 回测历史数据
    PAPER,          // 模拟数据 (实时行情 + Mock)
    FILE,           // 文件导入
    MOCK            // 测试 Mock
}

/**
 * 连接状态
 */
sealed class ConnectionState {
    object Disconnected : ConnectionState()
    object Connecting : ConnectionState()
    object Connected : ConnectionState()
    data class Error(val message: String) : ConnectionState()
}

/**
 * 订阅句柄
 */
interface Subscription {
    val id: String
    val symbol: String
    val dataType: DataType
    fun cancel()
    val isActive: Boolean
}
```

---

## TradeGateway (交易网关)

### 接口定义

```kotlin
/**
 * 交易网关接口
 * 所有交易执行必须实现此接口
 */
interface TradeGateway {
    
    // ===== 元信息 =====
    
    /**
     * 网关唯一标识
     */
    val gatewayId: String
    
    /**
     * 网关类型
     */
    val gatewayType: TradeGatewayType
    
    /**
     * 支持的订单类型
     */
    val supportedOrderTypes: Set<OrderType>
    
    // ===== 生命周期 =====
    
    /**
     * 连接交易所/模拟器
     */
    suspend fun connect(config: TradeGatewayConfig): Result<Unit>
    
    /**
     * 断开连接
     */
    suspend fun disconnect()
    
    /**
     * 连接状态流
     */
    val connectionState: Flow<ConnectionState>
    
    /**
     * 是否已连接
     */
    val isConnected: Boolean
    
    // ===== 订单操作 =====
    
    /**
     * 提交订单
     */
    suspend fun submitOrder(request: OrderRequest): Result<Order>
    
    /**
     * 撤销订单
     */
    suspend fun cancelOrder(orderId: String): Result<Boolean>
    
    /**
     * 批量撤销订单
     */
    suspend fun cancelAllOrders(symbol: String? = null): Result<Int>
    
    /**
     * 修改订单
     */
    suspend fun amendOrder(
        orderId: String,
        newQuantity: BigDecimal? = null,
        newPrice: BigDecimal? = null
    ): Result<Order>
    
    /**
     * 查询订单
     */
    suspend fun getOrder(orderId: String): Result<Order?>
    
    /**
     * 查询活跃订单
     */
    suspend fun getOpenOrders(symbol: String? = null): Result<List<Order>>
    
    /**
     * 查询历史订单
     */
    suspend fun getOrderHistory(
        symbol: String? = null,
        start: Instant? = null,
        end: Instant? = null,
        limit: Int = 100
    ): Result<List<Order>>
    
    // ===== 持仓与账户 =====
    
    /**
     * 获取当前持仓
     */
    suspend fun getPosition(symbol: String): Result<Position?>
    
    /**
     * 获取所有持仓
     */
    suspend fun getAllPositions(): Result<List<Position>>
    
    /**
     * 获取账户余额
     */
    suspend fun getBalance(): Result<Balance>
    
    /**
     * 获取账户信息
     */
    suspend fun getAccountInfo(): Result<AccountInfo>
    
    // ===== 事件订阅 =====
    
    /**
     * 订阅订单状态更新
     */
    fun subscribeOrderUpdates(callback: (Order) -> Unit): Subscription
    
    /**
     * 订阅成交事件
     */
    fun subscribeFills(callback: (Fill) -> Unit): Subscription
    
    /**
     * 订阅持仓变化
     */
    fun subscribePositionUpdates(callback: (Position) -> Unit): Subscription
    
    /**
     * 订阅余额变化
     */
    fun subscribeBalanceUpdates(callback: (Balance) -> Unit): Subscription
}

/**
 * 交易网关类型
 */
enum class TradeGatewayType {
    LIVE,           // 实盘交易 (真实交易所)
    PAPER,          // 模拟交易 (实时价格，虚拟撮合)
    BACKTEST,       // 回测交易 (历史价格，模拟撮合)
    MOCK            // 测试 Mock
}
```

---

## Gateway 实现类

### 1. LiveDataGateway (实时数据网关)

基于 XChange SDK 实现实时行情订阅：

```kotlin
/**
 * 实时数据网关
 * 使用 XChange SDK 连接交易所 WebSocket
 */
class LiveDataGateway(
    private val exchangeFactory: ExchangeFactory
) : DataGateway {
    
    override val gatewayType = DataGatewayType.LIVE
    override val supportedDataTypes = setOf(
        DataType.BAR, DataType.TRADE, DataType.ORDER_BOOK, 
        DataType.FUNDING_RATE, DataType.TICKER
    )
    
    private var streamingExchange: StreamingExchange? = null
    private val subscriptions = ConcurrentHashMap<String, Subscription>()
    
    override suspend fun connect(config: DataGatewayConfig): Result<Unit> {
        return try {
            // 使用 XChange Factory 创建 Streaming Exchange
            val exchangeSpec = ExchangeSpecification(
                when (config.exchange) {
                    Exchange.BINANCE -> BinanceStreamingExchange::class.java
                    Exchange.OKX -> OkxStreamingExchange::class.java
                    else -> throw UnsupportedOperationException("Unsupported exchange")
                }
            ).apply {
                apiKey = config.apiKey
                secretKey = config.secretKey
            }
            
            streamingExchange = ExchangeFactory.INSTANCE.createExchange(exchangeSpec) as StreamingExchange
            streamingExchange?.connect()?.blockingAwait()
            
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    override fun subscribeBars(
        symbol: String,
        interval: Interval,
        callback: (Bar) -> Unit
    ): Subscription {
        val currencyPair = CurrencyPair(symbol.replace("USDT", "/USDT"))
        val klineInterval = interval.toXChangeKlineInterval()
        
        val disposable = streamingExchange?.streamingMarketDataService
            ?.getKlines(currencyPair, klineInterval)
            ?.subscribe { kline ->
                callback(
                    Bar(
                        symbol = symbol,
                        exchange = config.exchange,
                        interval = interval,
                        openTime = kline.openTime.toInstant(),
                        closeTime = kline.closeTime.toInstant(),
                        open = kline.open,
                        high = kline.high,
                        low = kline.low,
                        close = kline.close,
                        volume = kline.volume
                    )
                )
            }
        
        val subscription = SubscriptionImpl(
            id = UUID.randomUUID().toString(),
            symbol = symbol,
            dataType = DataType.BAR,
            cancelAction = { disposable?.dispose() }
        )
        
        subscriptions[subscription.id] = subscription
        return subscription
    }
    
    override suspend fun getBars(
        symbol: String,
        interval: Interval,
        start: Instant,
        end: Instant,
        limit: Int
    ): Result<List<Bar>> {
        return try {
            val currencyPair = CurrencyPair(symbol.replace("USDT", "/USDT"))
            val klines = streamingExchange?.marketDataService
                ?.getKlines(currencyPair, interval.toXChangeKlineInterval(), null, Date.from(start), Date.from(end))
                ?: emptyList()
            
            Result.success(klines.map { kline ->
                Bar(
                    symbol = symbol,
                    exchange = config.exchange,
                    interval = interval,
                    openTime = kline.openTime.toInstant(),
                    closeTime = kline.closeTime.toInstant(),
                    open = kline.open,
                    high = kline.high,
                    low = kline.low,
                    close = kline.close,
                    volume = kline.volume
                )
            })
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    // ... 其他方法实现
}
```

### 2. BacktestDataGateway (回测数据网关)

从数据库读取历史数据：

```kotlin
/**
 * 回测数据网关
 * 从数据库按时间顺序读取历史数据
 */
class BacktestDataGateway(
    private val dataStorage: DataStorage,
    private val config: BacktestConfig
) : DataGateway {
    
    override val gatewayType = DataGatewayType.BACKTEST
    override val supportedDataTypes = setOf(DataType.BAR)
    
    private var currentTime: Instant = config.startTime
    private var allBars: List<Bar> = emptyList()
    private var currentIndex: Int = 0
    
    // 缓存预热数据
    private val warmupCache = ConcurrentHashMap<String, CircularBuffer<Bar>>()
    
    override suspend fun connect(config: DataGatewayConfig): Result<Unit> {
        return try {
            // 预加载所有需要的历史数据
            val symbols = (config as BacktestDataGatewayConfig).symbols
            val interval = config.interval
            
            allBars = dataStorage.queryBars(
                symbols = symbols,
                interval = interval,
                start = config.startTime,
                end = config.endTime
            ).sortedBy { it.openTime }
            
            currentTime = config.startTime
            currentIndex = 0
            
            // 预热缓存
            symbols.forEach { symbol ->
                warmupCache[symbol] = CircularBuffer(1000)
            }
            
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    /**
     * 推进时间 - 回测专用方法
     * @return 当前时间点的所有 K 线
     */
    fun advanceTime(duration: Duration): List<Bar> {
        val newTime = currentTime + duration
        val bars = mutableListOf<Bar>()
        
        // 收集当前时间点的所有 K 线
        while (currentIndex < allBars.size && allBars[currentIndex].openTime < newTime) {
            val bar = allBars[currentIndex]
            bars.add(bar)
            
            // 更新预热缓存
            warmupCache[bar.symbol]?.add(bar)
            
            currentIndex++
        }
        
        currentTime = newTime
        return bars
    }
    
    /**
     * 是否已完成
     */
    fun isFinished(): Boolean {
        return currentIndex >= allBars.size
    }
    
    /**
     * 获取当前回测时间
     */
    fun getCurrentTime(): Instant = currentTime
    
    /**
     * 获取进度
     */
    fun getProgress(): Double {
        if (allBars.isEmpty()) return 0.0
        return currentIndex.toDouble() / allBars.size
    }
    
    // 实时订阅在回测模式下不支持
    override fun subscribeBars(symbol: String, interval: Interval, callback: (Bar) -> Unit): Subscription {
        throw UnsupportedOperationException("Backtest mode does not support real-time subscription")
    }
    
    override suspend fun getBars(
        symbol: String,
        interval: Interval,
        start: Instant,
        end: Instant,
        limit: Int
    ): Result<List<Bar>> {
        // 只返回当前时间之前的数据 (防止 look-ahead bias)
        val safeEnd = minOf(end, currentTime)
        
        return Result.success(
            allBars.filter { 
                it.symbol == symbol && 
                it.interval == interval &&
                it.openTime >= start &&
                it.openTime <= safeEnd
            }.takeLast(limit)
        )
    }
    
    override suspend fun getRecentBars(symbol: String, interval: Interval, count: Int): Result<List<Bar>> {
        // 从预热缓存获取
        val cache = warmupCache[symbol]
        return if (cache != null && cache.size >= count) {
            Result.success(cache.toList().takeLast(count))
        } else {
            // 从数据库加载
            val bars = dataStorage.queryBars(
                symbols = listOf(symbol),
                interval = interval,
                start = currentTime.minus(interval.duration.multipliedBy(count.toLong() * 2)),
                end = currentTime
            ).takeLast(count)
            Result.success(bars)
        }
    }
}
```

### 3. LiveTradeGateway (实盘交易网关)

基于 XChange SDK 实现真实交易：

```kotlin
/**
 * 实盘交易网关
 * 使用 XChange SDK 连接交易所进行真实交易
 */
class LiveTradeGateway(
    private val exchangeFactory: ExchangeFactory
) : TradeGateway {
    
    override val gatewayType = TradeGatewayType.LIVE
    override val supportedOrderTypes = setOf(
        OrderType.MARKET, OrderType.LIMIT, 
        OrderType.STOP_MARKET, OrderType.STOP_LIMIT
    )
    
    private var exchange: Exchange? = null
    private val orderCache = ConcurrentHashMap<String, Order>()
    
    override suspend fun connect(config: TradeGatewayConfig): Result<Unit> {
        return try {
            exchange = exchangeFactory.createExchange(config.exchange, config.apiKey, config.secretKey)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    override suspend fun submitOrder(request: OrderRequest): Result<Order> {
        return try {
            val tradeService = exchange?.tradeService ?: return Result.failure(NotConnectedException())
            
            val currencyPair = CurrencyPair(request.symbol.replace("USDT", "/USDT"))
            
            val xchangeOrder = when (request) {
                is OrderRequest.Market -> MarketOrder(
                    request.side.toXChangeSide(),
                    request.quantity,
                    currencyPair,
                    null,
                    null
                )
                is OrderRequest.Limit -> LimitOrder(
                    request.side.toXChangeSide(),
                    request.quantity,
                    currencyPair,
                    null,
                    null,
                    request.price
                )
                // ... 其他订单类型
                else -> throw UnsupportedOperationException("Unsupported order type")
            }
            
            val orderId = tradeService.placeLimitOrder(xchangeOrder as LimitOrder)
            
            val order = Order(
                orderId = orderId,
                clientOrderId = xchangeOrder.userReference ?: "",
                strategyId = request.strategyId,
                symbol = request.symbol,
                exchange = exchange?.exchangeSpecification?.exchangeName?.let { Exchange.valueOf(it) } ?: Exchange.BINANCE,
                type = request.toOrderType(),
                side = request.side,
                status = OrderStatus.SUBMITTED,
                quantity = request.quantity,
                price = (request as? OrderRequest.Limit)?.price,
                createdAt = Instant.now(),
                updatedAt = Instant.now()
            )
            
            orderCache[orderId] = order
            Result.success(order)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    override suspend fun cancelOrder(orderId: String): Result<Boolean> {
        return try {
            val tradeService = exchange?.tradeService ?: return Result.failure(NotConnectedException())
            tradeService.cancelOrder(orderId)
            orderCache.remove(orderId)
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    override suspend fun getPosition(symbol: String): Result<Position?> {
        return try {
            val accountService = exchange?.accountService ?: return Result.failure(NotConnectedException())
            // XChange 获取持仓逻辑
            // ...
            Result.success(null) // 简化实现
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    override fun subscribeOrderUpdates(callback: (Order) -> Unit): Subscription {
        // 使用 XChange streaming API 订阅订单更新
        // ...
    }
    
    // ... 其他方法实现
}
```

### 4. BacktestTradeGateway (回测交易网关)

模拟撮合引擎：

```kotlin
/**
 * 回测交易网关
 * 模拟订单撮合，支持滑点和手续费
 */
class BacktestTradeGateway(
    private val config: BacktestConfig
) : TradeGateway {
    
    override val gatewayType = TradeGatewayType.BACKTEST
    override val supportedOrderTypes = setOf(
        OrderType.MARKET, OrderType.LIMIT, 
        OrderType.STOP_MARKET, OrderType.STOP_LIMIT
    )
    
    // 模拟账户
    private var cashBalance: BigDecimal = config.initialCapital
    private val positions = ConcurrentHashMap<String, Position>()
    private val openOrders = ConcurrentHashMap<String, Order>()
    private val orderHistory = mutableListOf<Order>()
    private val fills = mutableListOf<Fill>()
    
    // 当前市场数据
    private val currentPrices = ConcurrentHashMap<String, BigDecimal>()
    private val currentOrderBooks = ConcurrentHashMap<String, OrderBook>()
    
    // 模型
    private val slippageModel: SlippageModel = when (config.slippageModel) {
        SlippageModelType.NONE -> NoSlippageModel()
        SlippageModelType.FIXED -> FixedSlippageModel(config.slippageValue)
        SlippageModelType.PERCENTAGE -> PercentageSlippageModel(config.slippageValue)
        SlippageModelType.VOLUME -> VolumeBasedSlippageModel(config.slippageValue)
    }
    
    private val feeModel = SimpleFeeModel(config.makerFee, config.takerFee)
    
    /**
     * 更新市场数据 - 由 BacktestDataGateway 驱动
     */
    fun updateMarketData(bar: Bar) {
        currentPrices[bar.symbol] = bar.close
        
        // 简单模拟盘口
        currentOrderBooks[bar.symbol] = OrderBook(
            symbol = bar.symbol,
            exchange = bar.exchange,
            timestamp = bar.closeTime,
            bids = listOf(OrderBookLevel(bar.close * BigDecimal("0.9999"), BigDecimal("100"))),
            asks = listOf(OrderBookLevel(bar.close * BigDecimal("1.0001"), BigDecimal("100"))),
            sequence = 0
        )
    }
    
    /**
     * 尝试撮合挂单 - 每根 K 线后调用
     */
    fun tryMatchPendingOrders(): List<Fill> {
        val matchedFills = mutableListOf<Fill>()
        
        openOrders.values.toList().forEach { order ->
            val fill = tryMatchOrder(order)
            if (fill != null) {
                matchedFills.add(fill)
            }
        }
        
        return matchedFills
    }
    
    private fun tryMatchOrder(order: Order): Fill? {
        val currentPrice = currentPrices[order.symbol] ?: return null
        
        return when (order.type) {
            OrderType.MARKET -> {
                // 市价单立即成交
                executeOrder(order, currentPrice)
            }
            OrderType.LIMIT -> {
                // 限价单检查价格
                val limitPrice = order.price ?: return null
                val canFill = when (order.side) {
                    OrderSide.BUY -> currentPrice <= limitPrice
                    OrderSide.SELL -> currentPrice >= limitPrice
                }
                if (canFill) executeOrder(order, limitPrice) else null
            }
            OrderType.STOP_MARKET -> {
                // 止损市价单
                val stopPrice = order.stopPrice ?: return null
                val triggered = when (order.side) {
                    OrderSide.BUY -> currentPrice >= stopPrice
                    OrderSide.SELL -> currentPrice <= stopPrice
                }
                if (triggered) executeOrder(order, currentPrice) else null
            }
            OrderType.STOP_LIMIT -> {
                // 止损限价单
                val stopPrice = order.stopPrice ?: return null
                val limitPrice = order.price ?: return null
                
                val triggered = when (order.side) {
                    OrderSide.BUY -> currentPrice >= stopPrice
                    OrderSide.SELL -> currentPrice <= stopPrice
                }
                
                if (triggered && canFillAtLimit(order, limitPrice, currentPrice)) {
                    executeOrder(order, limitPrice)
                } else null
            }
            else -> null
        }
    }
    
    private fun executeOrder(order: Order, price: BigDecimal): Fill {
        // 计算滑点
        val fillPrice = slippageModel.calculate(order, price)
        
        // 计算手续费
        val fee = feeModel.calculate(order, fillPrice, order.quantity)
        
        // 更新持仓
        updatePosition(order, fillPrice, order.quantity, fee)
        
        // 更新余额
        when (order.side) {
            OrderSide.BUY -> {
                cashBalance -= fillPrice * order.quantity + fee
            }
            OrderSide.SELL -> {
                cashBalance += fillPrice * order.quantity - fee
            }
        }
        
        // 创建成交记录
        val fill = Fill(
            fillId = UUID.randomUUID().toString(),
            orderId = order.orderId,
            symbol = order.symbol,
            side = order.side,
            price = fillPrice,
            quantity = order.quantity,
            commission = fee,
            timestamp = Instant.now()
        )
        
        fills.add(fill)
        
        // 更新订单状态
        val filledOrder = order.copy(
            status = OrderStatus.FILLED,
            filledQuantity = order.quantity,
            updatedAt = Instant.now()
        )
        openOrders.remove(order.orderId)
        orderHistory.add(filledOrder)
        
        return fill
    }
    
    private fun updatePosition(order: Order, price: BigDecimal, quantity: BigDecimal, fee: BigDecimal) {
        val position = positions.getOrPut(order.symbol) {
            Position(
                symbol = order.symbol,
                exchange = order.exchange,
                direction = PositionDirection.FLAT,
                quantity = BigDecimal.ZERO,
                entryPrice = BigDecimal.ZERO,
                markPrice = price,
                unrealizedPnl = BigDecimal.ZERO,
                margin = BigDecimal.ZERO,
                updatedAt = Instant.now()
            )
        }
        
        when (order.side) {
            OrderSide.BUY -> {
                if (position.direction == PositionDirection.FLAT) {
                    // 开多
                    positions[order.symbol] = position.copy(
                        direction = PositionDirection.LONG,
                        quantity = quantity,
                        entryPrice = price,
                        markPrice = price,
                        updatedAt = Instant.now()
                    )
                } else if (position.direction == PositionDirection.LONG) {
                    // 加多
                    val newQty = position.quantity + quantity
                    val newAvgPrice = (position.entryPrice * position.quantity + price * quantity) / newQty
                    positions[order.symbol] = position.copy(
                        quantity = newQty,
                        entryPrice = newAvgPrice,
                        markPrice = price,
                        updatedAt = Instant.now()
                    )
                } else {
                    // 平空
                    val newQty = position.quantity - quantity
                    if (newQty <= BigDecimal.ZERO) {
                        positions.remove(order.symbol)
                    } else {
                        positions[order.symbol] = position.copy(
                            quantity = newQty,
                            markPrice = price,
                            updatedAt = Instant.now()
                        )
                    }
                }
            }
            OrderSide.SELL -> {
                // 类似处理...
            }
        }
    }
    
    override suspend fun submitOrder(request: OrderRequest): Result<Order> {
        val order = Order(
            orderId = UUID.randomUUID().toString(),
            clientOrderId = UUID.randomUUID().toString(),
            strategyId = request.strategyId,
            symbol = request.symbol,
            exchange = Exchange.BINANCE, // 回测不关心具体交易所
            type = when (request) {
                is OrderRequest.Market -> OrderType.MARKET
                is OrderRequest.Limit -> OrderType.LIMIT
                is OrderRequest.StopMarket -> OrderType.STOP_MARKET
                is OrderRequest.StopLimit -> OrderType.STOP_LIMIT
            },
            side = request.side,
            status = OrderStatus.PENDING,
            quantity = request.quantity,
            price = (request as? OrderRequest.Limit)?.price ?: (request as? OrderRequest.StopLimit)?.price,
            stopPrice = (request as? OrderRequest.StopMarket)?.stopPrice ?: (request as? OrderRequest.StopLimit)?.stopPrice,
            createdAt = Instant.now(),
            updatedAt = Instant.now()
        )
        
        openOrders[order.orderId] = order
        return Result.success(order)
    }
    
    override suspend fun cancelOrder(orderId: String): Result<Boolean> {
        val removed = openOrders.remove(orderId)
        return Result.success(removed != null)
    }
    
    override suspend fun getPosition(symbol: String): Result<Position?> {
        return Result.success(positions[symbol])
    }
    
    override suspend fun getBalance(): Result<Balance> {
        return Result.success(
            Balance(
                currency = "USDT",
                available = cashBalance,
                frozen = BigDecimal.ZERO,
                total = cashBalance
            )
        )
    }
    
    // ... 其他方法实现
    
    /**
     * 获取回测结果
     */
    fun getBacktestResult(): BacktestResult {
        return BacktestResult(
            initialCapital = config.initialCapital,
            finalCapital = cashBalance,
            fills = fills.toList(),
            orderHistory = orderHistory.toList(),
            positions = positions.values.toList()
        )
    }
}
```

---

## GatewayManager (网关管理器)

```kotlin
/**
 * 网关管理器
 * 负责创建和管理不同模式的 Gateway 组合
 */
class GatewayManager(
    private val dataStorage: DataStorage,
    private val exchangeFactory: ExchangeFactory
) {
    
    private val dataGateways = ConcurrentHashMap<String, DataGateway>()
    private val tradeGateways = ConcurrentHashMap<String, TradeGateway>()
    
    /**
     * 获取指定模式的 Gateway 组合
     */
    fun getGateways(mode: RunMode, config: GatewayConfig): Pair<DataGateway, TradeGateway> {
        return when (mode) {
            RunMode.LIVE -> {
                val dataGateway = getOrCreateLiveDataGateway(config)
                val tradeGateway = getOrCreateLiveTradeGateway(config)
                Pair(dataGateway, tradeGateway)
            }
            RunMode.PAPER -> {
                val dataGateway = getOrCreateLiveDataGateway(config)
                val tradeGateway = getOrCreatePaperTradeGateway(config)
                Pair(dataGateway, tradeGateway)
            }
            RunMode.BACKTEST -> {
                val dataGateway = getOrCreateBacktestDataGateway(config)
                val tradeGateway = getOrCreateBacktestTradeGateway(config)
                Pair(dataGateway, tradeGateway)
            }
        }
    }
    
    private fun getOrCreateLiveDataGateway(config: GatewayConfig): DataGateway {
        return dataGateways.getOrPut("live_data_${config.exchange}") {
            LiveDataGateway(exchangeFactory)
        }
    }
    
    private fun getOrCreateLiveTradeGateway(config: GatewayConfig): TradeGateway {
        return tradeGateways.getOrPut("live_trade_${config.exchange}") {
            LiveTradeGateway(exchangeFactory)
        }
    }
    
    private fun getOrCreateBacktestDataGateway(config: GatewayConfig): BacktestDataGateway {
        return BacktestDataGateway(
            dataStorage = dataStorage,
            config = config.backtest
        )
    }
    
    private fun getOrCreateBacktestTradeGateway(config: GatewayConfig): BacktestTradeGateway {
        return BacktestTradeGateway(
            config = config.backtest
        )
    }
    
    /**
     * 关闭所有 Gateway
     */
    suspend fun shutdown() {
        dataGateways.values.forEach { it.disconnect() }
        tradeGateways.values.forEach { it.disconnect() }
        dataGateways.clear()
        tradeGateways.clear()
    }
}

/**
 * 运行模式
 */
enum class RunMode {
    LIVE,       // 实盘
    PAPER,      // 模拟盘
    BACKTEST    // 回测
}
```

---

## 使用示例

### 1. 回测模式

```kotlin
val config = GatewayConfig(
    mode = RunMode.BACKTEST,
    backtest = BacktestConfig(
        symbols = listOf("BTCUSDT"),
        interval = Interval.MINUTE_1,
        startTime = LocalDate.of(2023, 1, 1).atStartOfDay().toInstant(ZoneOffset.UTC),
        endTime = LocalDate.of(2023, 12, 31).atStartOfDay().toInstant(ZoneOffset.UTC),
        initialCapital = BigDecimal("10000"),
        slippageModel = SlippageModelType.PERCENTAGE,
        slippageValue = 0.001,
        makerFee = 0.001,
        takerFee = 0.001
    )
)

val (dataGateway, tradeGateway) = gatewayManager.getGateways(RunMode.BACKTEST, config)

// 连接
dataGateway.connect(config)
tradeGateway.connect(config)

// 运行回测
val backtestDG = dataGateway as BacktestDataGateway
val backtestTG = tradeGateway as BacktestTradeGateway

val strategy = MyStrategy()

while (!backtestDG.isFinished()) {
    // 推进时间
    val bars = backtestDG.advanceTime(Duration.ofMinutes(1))
    
    bars.forEach { bar ->
        // 更新交易网关价格
        backtestTG.updateMarketData(bar)
        
        // 触发策略
        strategy.onBar(bar)
        
        // 尝试撮合挂单
        backtestTG.tryMatchPendingOrders()
    }
    
    // 显示进度
    println("Progress: ${(backtestDG.getProgress() * 100).format(1)}%")
}

// 获取结果
val result = backtestTG.getBacktestResult()
println("Final Capital: ${result.finalCapital}")
```

### 2. 实盘模式

```kotlin
val config = GatewayConfig(
    mode = RunMode.LIVE,
    exchange = Exchange.BINANCE,
    apiKey = "xxx",
    secretKey = "xxx"
)

val (dataGateway, tradeGateway) = gatewayManager.getGateways(RunMode.LIVE, config)

// 连接
dataGateway.connect(config)
tradeGateway.connect(config)

// 订阅数据
dataGateway.subscribeBars("BTCUSDT", Interval.MINUTE_1) { bar ->
    strategy.onBar(bar)
}

// 策略中提交订单
class MyStrategy : Strategy() {
    override suspend fun onBar(bar: Bar) {
        if (shouldBuy()) {
            context.submitOrder(
                OrderRequest.Market(
                    symbol = bar.symbol,
                    side = OrderSide.BUY,
                    quantity = BigDecimal("0.01"),
                    strategyId = "my_strategy"
                )
            )
        }
    }
}
```

---

## 配置示例

```yaml
miniquant:
  mode: backtest
  
  gateway:
    data:
      live:
        exchange: binance
        use-websocket: true
        reconnect-interval: 5s
      backtest:
        data-source: timescaledb
        cache-size: 10000
    
    trade:
      live:
        exchange: binance
        testnet: false
      backtest:
        initial-capital: 10000
        slippage-model: percentage
        slippage-value: 0.001
        maker-fee: 0.001
        taker-fee: 0.001
```

---

## 实现计划

### Phase 1: 接口定义 (1 周)

- [ ] DataGateway 接口
- [ ] TradeGateway 接口
- [ ] Subscription 接口
- [ ] 相关数据类型定义

### Phase 2: 回测 Gateway (2 周)

- [ ] BacktestDataGateway
- [ ] BacktestTradeGateway
- [ ] 滑点模型
- [ ] 手续费模型

### Phase 3: 实盘 Gateway (2 周)

- [ ] LiveDataGateway (基于 XChange-stream)
- [ ] LiveTradeGateway (基于 XChange)
- [ ] WebSocket 连接管理

### Phase 4: GatewayManager (1 周)

- [ ] GatewayManager 实现
- [ ] 配置加载
- [ ] 生命周期管理

### Phase 5: 扩展 Gateway (可选)

- [ ] PaperTradeGateway
- [ ] FileDataGateway
- [ ] MockDataGateway / MockTradeGateway
