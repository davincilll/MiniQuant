# 执行引擎模块 (Execution Engine)

## 概述

执行引擎负责订单的生命周期管理、智能执行算法和交易所适配，是策略信号与实际成交之间的桥梁。

**技术选型**: 使用 [XChange](https://github.com/knowm/XChange) SDK 作为交易所统一接口层。

## 功能清单

### 1. 订单管理 (Order Management)

#### 1.1 订单数据模型

```kotlin
enum class OrderType {
    MARKET,         // 市价单
    LIMIT,          // 限价单
    STOP_MARKET,    // 止损市价单
    STOP_LIMIT,     // 止损限价单
    TAKE_PROFIT,    // 止盈单
    TRAILING_STOP   // 追踪止损
}

enum class OrderSide {
    BUY,
    SELL
}

enum class OrderStatus {
    PENDING,        // 待提交
    SUBMITTED,      // 已提交
    PARTIALLY_FILLED, // 部分成交
    FILLED,         // 完全成交
    CANCELLED,      // 已撤销
    REJECTED,       // 被拒绝
    EXPIRED         // 已过期
}

enum class TimeInForce {
    GTC,            // Good Till Cancelled - 直到撤销
    IOC,            // Immediate Or Cancel - 立即成交或撤销
    FOK,            // Fill Or Kill - 全部成交或撤销
    GTD             // Good Till Date - 到期前有效
}

data class Order(
    val orderId: String,
    val clientOrderId: String,      // 客户端订单ID
    val strategyId: String,
    val symbol: String,
    val exchange: Exchange,
    val type: OrderType,
    val side: OrderSide,
    val status: OrderStatus,
    val quantity: BigDecimal,
    val filledQuantity: BigDecimal = BigDecimal.ZERO,
    val price: BigDecimal? = null,  // 限价单价格
    val stopPrice: BigDecimal? = null, // 止损触发价
    val timeInForce: TimeInForce = TimeInForce.GTC,
    val createdAt: Instant,
    val updatedAt: Instant,
    val expiresAt: Instant? = null,
    val metadata: Map<String, Any> = emptyMap()
)

data class Fill(
    val fillId: String,
    val orderId: String,
    val symbol: String,
    val side: OrderSide,
    val price: BigDecimal,
    val quantity: BigDecimal,
    val commission: BigDecimal,
    val timestamp: Instant
)
```

#### 1.2 订单请求

```kotlin
sealed class OrderRequest {
    abstract val symbol: String
    abstract val side: OrderSide
    abstract val quantity: BigDecimal
    abstract val strategyId: String
    
    data class Market(
        override val symbol: String,
        override val side: OrderSide,
        override val quantity: BigDecimal,
        override val strategyId: String
    ) : OrderRequest()
    
    data class Limit(
        override val symbol: String,
        override val side: OrderSide,
        override val quantity: BigDecimal,
        val price: BigDecimal,
        override val strategyId: String,
        val timeInForce: TimeInForce = TimeInForce.GTC
    ) : OrderRequest()
    
    data class StopMarket(
        override val symbol: String,
        override val side: OrderSide,
        override val quantity: BigDecimal,
        val stopPrice: BigDecimal,
        override val strategyId: String
    ) : OrderRequest()
    
    data class StopLimit(
        override val symbol: String,
        override val side: OrderSide,
        override val quantity: BigDecimal,
        val price: BigDecimal,
        val stopPrice: BigDecimal,
        override val strategyId: String
    ) : OrderRequest()
    
    companion object {
        fun marketBuy(symbol: String, quantity: BigDecimal, strategyId: String = "") =
            Market(symbol, OrderSide.BUY, quantity, strategyId)
        
        fun marketSell(symbol: String, quantity: BigDecimal, strategyId: String = "") =
            Market(symbol, OrderSide.SELL, quantity, strategyId)
        
        fun limitBuy(symbol: String, quantity: BigDecimal, price: BigDecimal, strategyId: String = "") =
            Limit(symbol, OrderSide.BUY, quantity, price, strategyId)
        
        fun limitSell(symbol: String, quantity: BigDecimal, price: BigDecimal, strategyId: String = "") =
            Limit(symbol, OrderSide.SELL, quantity, price, strategyId)
    }
}
```

#### 1.3 订单管理器

```kotlin
class OrderManager(
    private val exchangeAdapter: ExchangeAdapter,
    private val orderRepository: OrderRepository
) {
    private val activeOrders = ConcurrentHashMap<String, Order>()
    
    /**
     * 提交订单
     */
    suspend fun submitOrder(request: OrderRequest): Result<Order> {
        // 生成订单
        val order = Order(
            orderId = generateOrderId(),
            clientOrderId = generateClientOrderId(),
            strategyId = request.strategyId,
            symbol = request.symbol,
            exchange = exchangeAdapter.exchange,
            type = when (request) {
                is OrderRequest.Market -> OrderType.MARKET
                is OrderRequest.Limit -> OrderType.LIMIT
                is OrderRequest.StopMarket -> OrderType.STOP_MARKET
                is OrderRequest.StopLimit -> OrderType.STOP_LIMIT
            },
            side = request.side,
            status = OrderStatus.PENDING,
            quantity = request.quantity,
            price = (request as? OrderRequest.Limit)?.price 
                ?: (request as? OrderRequest.StopLimit)?.price,
            stopPrice = (request as? OrderRequest.StopMarket)?.stopPrice 
                ?: (request as? OrderRequest.StopLimit)?.stopPrice,
            timeInForce = (request as? OrderRequest.Limit)?.timeInForce ?: TimeInForce.GTC,
            createdAt = Instant.now(),
            updatedAt = Instant.now()
        )
        
        // 持久化
        orderRepository.save(order)
        
        // 提交到交易所
        return try {
            val submittedOrder = exchangeAdapter.submitOrder(order)
            activeOrders[submittedOrder.orderId] = submittedOrder
            orderRepository.update(submittedOrder)
            Result.success(submittedOrder)
        } catch (e: Exception) {
            val failedOrder = order.copy(
                status = OrderStatus.REJECTED,
                updatedAt = Instant.now()
            )
            orderRepository.update(failedOrder)
            Result.failure(e)
        }
    }
    
    /**
     * 撤销订单
     */
    suspend fun cancelOrder(orderId: String): Result<Boolean> {
        val order = activeOrders[orderId] 
            ?: return Result.failure(OrderNotFoundException(orderId))
        
        return try {
            exchangeAdapter.cancelOrder(orderId)
            activeOrders.remove(orderId)
            val cancelledOrder = order.copy(
                status = OrderStatus.CANCELLED,
                updatedAt = Instant.now()
            )
            orderRepository.update(cancelledOrder)
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    /**
     * 批量撤销订单
     */
    suspend fun cancelAllOrders(symbol: String? = null): List<Result<Boolean>> {
        val ordersToCancel = if (symbol != null) {
            activeOrders.values.filter { it.symbol == symbol }
        } else {
            activeOrders.values.toList()
        }
        
        return ordersToCancel.map { cancelOrder(it.orderId) }
    }
    
    /**
     * 获取活跃订单
     */
    fun getActiveOrders(symbol: String? = null): List<Order> {
        return if (symbol != null) {
            activeOrders.values.filter { it.symbol == symbol }
        } else {
            activeOrders.values.toList()
        }
    }
    
    /**
     * 更新订单状态 (由 ExchangeAdapter 调用)
     */
    fun updateOrderStatus(orderId: String, status: OrderStatus, filledQuantity: BigDecimal? = null) {
        activeOrders[orderId]?.let { order ->
            val updatedOrder = order.copy(
                status = status,
                filledQuantity = filledQuantity ?: order.filledQuantity,
                updatedAt = Instant.now()
            )
            activeOrders[orderId] = updatedOrder
            orderRepository.update(updatedOrder)
            
            if (status in listOf(OrderStatus.FILLED, OrderStatus.CANCELLED, OrderStatus.REJECTED, OrderStatus.EXPIRED)) {
                activeOrders.remove(orderId)
            }
        }
    }
}
```

---

### 2. 订单状态机 (Order State Machine)

```
                    ┌──────────────┐
                    │   PENDING    │
                    └──────┬───────┘
                           │ submit
                           ▼
                    ┌──────────────┐
          ┌────────│  SUBMITTED   │────────┐
          │        └──────────────┘        │
          │ reject                         │ partial fill
          ▼                                ▼
    ┌─────────────┐                 ┌───────────────────┐
    │  REJECTED   │                 │ PARTIALLY_FILLED  │
    └─────────────┘                 └─────────┬─────────┘
                                             │
                                    fill     │ cancel
                                             ▼
                                    ┌──────────────┐
                                    │   FILLED     │
                                    └──────────────┘
                                             ▲
                                             │
                    ┌──────────────┐         │
                    │   CANCELLED  │─────────┘
                    └──────────────┘  (partial cancel)
```

```kotlin
class OrderStateMachine {
    
    private val transitions = mapOf(
        OrderStatus.PENDING to setOf(OrderStatus.SUBMITTED, OrderStatus.REJECTED),
        OrderStatus.SUBMITTED to setOf(
            OrderStatus.PARTIALLY_FILLED,
            OrderStatus.FILLED,
            OrderStatus.CANCELLED,
            OrderStatus.REJECTED,
            OrderStatus.EXPIRED
        ),
        OrderStatus.PARTIALLY_FILLED to setOf(
            OrderStatus.FILLED,
            OrderStatus.CANCELLED
        )
    )
    
    fun canTransition(from: OrderStatus, to: OrderStatus): Boolean {
        return transitions[from]?.contains(to) == true
    }
    
    fun transition(order: Order, newStatus: OrderStatus): Order {
        if (!canTransition(order.status, newStatus)) {
            throw InvalidStateTransitionException(order.status, newStatus)
        }
        return order.copy(status = newStatus, updatedAt = Instant.now())
    }
}
```

---

### 3. 智能路由 (Smart Router)

#### 3.1 TWAP (Time-Weighted Average Price)

将大单拆分为小单，在时间窗口内均匀执行：

```kotlin
class TWAPExecutor(
    private val orderManager: OrderManager,
    private val scheduler: Scheduler
) {
    /**
     * @param totalQuantity 总数量
     * @param duration 总执行时长
     * @param slices 切片数量
     */
    suspend fun execute(
        symbol: String,
        side: OrderSide,
        totalQuantity: BigDecimal,
        duration: Duration,
        slices: Int = 10,
        strategyId: String
    ): List<Order> {
        val sliceQuantity = totalQuantity.divide(BigDecimal(slices), 8, RoundingMode.DOWN)
        val sliceInterval = duration.dividedBy(slices.toLong())
        val orders = mutableListOf<Order>()
        
        for (i in 0 until slices) {
            val order = orderManager.submitOrder(
                OrderRequest.Market(
                    symbol = symbol,
                    side = side,
                    quantity = if (i == slices - 1) {
                        // 最后一片用剩余数量，避免精度问题
                        totalQuantity - sliceQuantity * BigDecimal(slices - 1)
                    } else sliceQuantity,
                    strategyId = strategyId
                )
            ).getOrThrow()
            
            orders.add(order)
            
            if (i < slices - 1) {
                delay(sliceInterval.toMillis())
            }
        }
        
        return orders
    }
}
```

#### 3.2 VWAP (Volume-Weighted Average Price)

根据历史成交量分布执行：

```kotlin
class VWAPExecutor(
    private val orderManager: OrderManager,
    private val volumeProfileProvider: VolumeProfileProvider
) {
    suspend fun execute(
        symbol: String,
        side: OrderSide,
        totalQuantity: BigDecimal,
        duration: Duration,
        strategyId: String
    ): List<Order> {
        // 获取历史成交量分布
        val volumeProfile = volumeProfileProvider.getProfile(symbol, duration)
        
        val orders = mutableListOf<Order>()
        var remainingQuantity = totalQuantity
        
        volumeProfile.slices.forEach { slice ->
            if (remainingQuantity > BigDecimal.ZERO) {
                val sliceQuantity = totalQuantity * slice.weight
                    .min(remainingQuantity)
                
                val order = orderManager.submitOrder(
                    OrderRequest.Market(
                        symbol = symbol,
                        side = side,
                        quantity = sliceQuantity,
                        strategyId = strategyId
                    )
                ).getOrThrow()
                
                orders.add(order)
                remainingQuantity -= sliceQuantity
                
                delay(slice.duration.toMillis())
            }
        }
        
        return orders
    }
}
```

#### 3.3 Iceberg (冰山订单)

隐藏真实订单规模：

```kotlin
class IcebergExecutor(
    private val orderManager: OrderManager,
    private val priceProvider: PriceProvider
) {
    /**
     * @param displayQuantity 显示数量 (可见部分)
     * @param hiddenQuantity 隐藏数量
     */
    suspend fun execute(
        symbol: String,
        side: OrderSide,
        totalQuantity: BigDecimal,
        displayQuantity: BigDecimal,
        price: BigDecimal? = null,
        strategyId: String
    ) {
        var remainingQuantity = totalQuantity
        
        while (remainingQuantity > BigDecimal.ZERO) {
            val currentDisplayQty = displayQuantity.min(remainingQuantity)
            
            // 获取当前市场价格
            val currentPrice = price ?: priceProvider.getMidPrice(symbol)
            // 稍微优于市场价以确保成交
            val orderPrice = when (side) {
                OrderSide.BUY -> currentPrice * BigDecimal("0.999")  // 低于市价 0.1%
                OrderSide.SELL -> currentPrice * BigDecimal("1.001") // 高于市价 0.1%
            }
            
            val order = orderManager.submitOrder(
                OrderRequest.Limit(
                    symbol = symbol,
                    side = side,
                    quantity = currentDisplayQty,
                    price = orderPrice,
                    strategyId = strategyId
                )
            ).getOrThrow()
            
            // 等待成交
            waitForFill(order.orderId)
            
            remainingQuantity -= currentDisplayQty
        }
    }
}
```

---

### 4. XChange 交易所适配器

#### 4.1 XChange 简介

[XChange](https://github.com/knowm/XChange) 是一个成熟的 Java/Kotlin 库，提供统一的 API 来访问 60+ 加密货币交易所。

**优势**:
- 统一的 API 接口，无需为每个交易所单独实现
- 支持 REST API 和 WebSocket
- 活跃的社区维护
- 支持 Binance, OKX, Bybit, Coinbase, Kraken, Huobi 等主流交易所

**Maven 依赖**:

```xml
<!-- 核心库 -->
<dependency>
    <groupId>org.knowm.xchange</groupId>
    <artifactId>xchange-core</artifactId>
    <version>5.2.0</version>
</dependency>

<!-- 交易所模块 (按需添加) -->
<dependency>
    <groupId>org.knowm.xchange</groupId>
    <artifactId>xchange-binance</artifactId>
    <version>5.2.0</version>
</dependency>

<dependency>
    <groupId>org.knowm.xchange</groupId>
    <artifactId>xchange-okex</artifactId>
    <version>5.2.0</version>
</dependency>

<dependency>
    <groupId>org.knowm.xchange</groupId>
    <artifactId>xchange-bybit</artifactId>
    <version>5.2.0</version>
</dependency>
```

#### 4.2 适配器接口

```kotlin
interface ExchangeAdapter {
    val exchange: Exchange
    val xchangeInstance: org.knowm.xchange.Exchange
    
    // 订单操作
    suspend fun submitOrder(order: Order): Order
    suspend fun cancelOrder(orderId: String): Boolean
    suspend fun getOrder(orderId: String): Order?
    suspend fun getOpenOrders(symbol: String? = null): List<Order>
    
    // 账户信息
    suspend fun getBalance(): List<Balance>
    suspend fun getPosition(symbol: String): Position?
    suspend fun getPositions(): List<Position>
    
    // 市场数据
    suspend fun getTicker(symbol: String): Ticker
    suspend fun getOrderBook(symbol: String, depth: Int = 20): OrderBook
    
    // 连接管理
    suspend fun connect()
    suspend fun disconnect()
    val isConnected: Flow<Boolean>
}
```

#### 4.3 XChange 通用适配器实现

```kotlin
class XChangeAdapter(
    override val exchange: Exchange,
    private val config: ExchangeConfig
) : ExchangeAdapter {
    
    override lateinit var xchangeInstance: org.knowm.xchange.Exchange
    
    private val tradeService: TradeService by lazy { xchangeInstance.tradeService }
    private val accountService: AccountService by lazy { xchangeInstance.accountService }
    private val marketDataService: MarketDataService by lazy { xchangeInstance.marketDataService }
    
    override suspend fun connect() {
        // 使用 XChange Factory 创建交易所实例
        val exchangeClass = when (exchange) {
            Exchange.BINANCE -> BinanceExchange::class.java
            Exchange.OKX -> OkexExchange::class.java
            Exchange.BYBIT -> BybitExchange::class.java
            Exchange.COINBASE -> CoinbaseExchange::class.java
            Exchange.KRAKEN -> KrakenExchange::class.java
            else -> throw UnsupportedOperationException("Exchange $exchange not supported")
        }
        
        val exchangeSpec = ExchangeSpecification(exchangeClass).apply {
            apiKey = config.apiKey
            secretKey = config.secretKey
            // 交易所特定配置
            when (exchange) {
                Exchange.OKX -> {
                    // OKX 需要 passphrase
                    setExchangeSpecificParametersItem("passphrase", config.passphrase)
                }
                Exchange.BINANCE -> {
                    if (config.testnet) {
                        sslUri = "https://testnet.binance.vision"
                    }
                }
            }
        }
        
        xchangeInstance = ExchangeFactory.INSTANCE.createExchange(exchangeSpec)
    }
    
    override suspend fun submitOrder(order: Order): Order {
        val currencyPair = CurrencyPair(order.symbol.replace("USDT", "/USDT"))
        
        // 构建 XChange 订单
        val xchangeOrder = when (order.type) {
            OrderType.MARKET -> {
                MarketOrder(
                    when (order.side) {
                        OrderSide.BUY -> org.knowm.xchange.dto.Order.OrderType.BID
                        OrderSide.SELL -> org.knowm.xchange.dto.Order.OrderType.ASK
                    },
                    order.quantity,
                    currencyPair,
                    order.clientOrderId,
                    null
                )
            }
            OrderType.LIMIT -> {
                LimitOrder(
                    when (order.side) {
                        OrderSide.BUY -> org.knowm.xchange.dto.Order.OrderType.BID
                        OrderSide.SELL -> org.knowm.xchange.dto.Order.OrderType.ASK
                    },
                    order.quantity,
                    currencyPair,
                    order.clientOrderId,
                    null,
                    order.price
                ).apply {
                    // 设置 TimeInForce
                    order.timeInForce?.let { tif ->
                        val orderFlags = when (tif) {
                            TimeInForce.GTC -> listOf(BinanceOrderFlags.IOC)
                            TimeInForce.IOC -> listOf(BinanceOrderFlags.IOC)
                            TimeInForce.FOK -> listOf(BinanceOrderFlags.FOK)
                            else -> emptyList()
                        }
                        orderFlags.forEach { setOrderFlag(it) }
                    }
                }
            }
            OrderType.STOP_MARKET -> {
                StopOrder(
                    when (order.side) {
                        OrderSide.BUY -> org.knowm.xchange.dto.Order.OrderType.BID
                        OrderSide.SELL -> org.knowm.xchange.dto.Order.OrderType.ASK
                    },
                    order.quantity,
                    currencyPair,
                    order.clientOrderId,
                    null,
                    null,
                    order.stopPrice!!,
                    StopOrder.Intention.STOP_LOSS
                )
            }
            OrderType.STOP_LIMIT -> {
                StopOrder(
                    when (order.side) {
                        OrderSide.BUY -> org.knowm.xchange.dto.Order.OrderType.BID
                        OrderSide.SELL -> org.knowm.xchange.dto.Order.OrderType.ASK
                    },
                    order.quantity,
                    currencyPair,
                    order.clientOrderId,
                    null,
                    order.price,
                    order.stopPrice!!,
                    StopOrder.Intention.STOP_LOSS
                )
            }
            else -> throw UnsupportedOperationException("Order type ${order.type} not supported")
        }
        
        // 提交订单
        val orderId = tradeService.placeLimitOrder(xchangeOrder as LimitOrder)
        
        return order.copy(
            orderId = orderId,
            status = OrderStatus.SUBMITTED,
            updatedAt = Instant.now()
        )
    }
    
    override suspend fun cancelOrder(orderId: String): Boolean {
        return try {
            tradeService.cancelOrder(orderId)
            true
        } catch (e: Exception) {
            log.warn("Failed to cancel order $orderId", e)
            false
        }
    }
    
    override suspend fun getOrder(orderId: String): Order? {
        return try {
            val xchangeOrder = tradeService.getOrder(orderId)
            mapToOrder(xchangeOrder)
        } catch (e: Exception) {
            null
        }
    }
    
    override suspend fun getOpenOrders(symbol: String?): List<Order> {
        val currencyPair = symbol?.let { 
            CurrencyPair(it.replace("USDT", "/USDT")) 
        }
        
        val openOrders = if (currencyPair != null) {
            tradeService.getOpenOrders(currencyPair)
        } else {
            tradeService.getOpenOrders()
        }
        
        return openOrders.map { mapToOrder(it) }
    }
    
    override suspend fun getBalance(): List<Balance> {
        val wallet = accountService.accountInfo?.wallet
        return wallet?.balances?.map { (currency, balance) ->
            Balance(
                currency = currency.currencyCode,
                available = balance.available,
                frozen = balance.frozen,
                total = balance.total
            )
        } ?: emptyList()
    }
    
    override suspend fun getTicker(symbol: String): Ticker {
        val currencyPair = CurrencyPair(symbol.replace("USDT", "/USDT"))
        val ticker = marketDataService.getTicker(currencyPair)
        
        return Ticker(
            symbol = symbol,
            exchange = exchange,
            lastPrice = ticker.last,
            bidPrice = ticker.bid,
            askPrice = ticker.ask,
            volume = ticker.volume,
            timestamp = ticker.timestamp.toInstant()
        )
    }
    
    override suspend fun getOrderBook(symbol: String, depth: Int): OrderBook {
        val currencyPair = CurrencyPair(symbol.replace("USDT", "/USDT"))
        val ob = marketDataService.getOrderBook(currencyPair, depth)
        
        return OrderBook(
            symbol = symbol,
            exchange = exchange,
            timestamp = ob.timeStamp.toInstant(),
            bids = ob.bids.map { OrderBookLevel(it.limitPrice, it.remainingAmount) },
            asks = ob.asks.map { OrderBookLevel(it.limitPrice, it.remainingAmount) },
            sequence = 0
        )
    }
    
    // 将 XChange 订单映射到内部订单模型
    private fun mapToOrder(xchangeOrder: org.knowm.xchange.dto.Order): Order {
        return Order(
            orderId = xchangeOrder.id,
            clientOrderId = xchangeOrder.userReference ?: "",
            strategyId = "",
            symbol = xchangeOrder.instrument.toString().replace("/", ""),
            exchange = exchange,
            type = when (xchangeOrder.type) {
                org.knowm.xchange.dto.Order.OrderType.BID -> OrderType.LIMIT // 简化
                org.knowm.xchange.dto.Order.OrderType.ASK -> OrderType.LIMIT
                else -> OrderType.LIMIT
            },
            side = when (xchangeOrder.type) {
                org.knowm.xchange.dto.Order.OrderType.BID -> OrderSide.BUY
                org.knowm.xchange.dto.Order.OrderType.ASK -> OrderSide.SELL
                org.knowm.xchange.dto.Order.OrderType.EXIT_BID -> OrderSide.SELL
                org.knowm.xchange.dto.Order.OrderType.EXIT_ASK -> OrderSide.BUY
            },
            status = mapOrderStatus(xchangeOrder.status),
            quantity = xchangeOrder.originalAmount,
            filledQuantity = xchangeOrder.cumulativeAmount,
            price = (xchangeOrder as? LimitOrder)?.limitPrice,
            createdAt = xchangeOrder.timestamp.toInstant(),
            updatedAt = Instant.now()
        )
    }
    
    private fun mapOrderStatus(status: org.knowm.xchange.dto.Order.OrderStatus): OrderStatus {
        return when (status) {
            org.knowm.xchange.dto.Order.OrderStatus.NEW -> OrderStatus.SUBMITTED
            org.knowm.xchange.dto.Order.OrderStatus.PARTIALLY_FILLED -> OrderStatus.PARTIALLY_FILLED
            org.knowm.xchange.dto.Order.OrderStatus.FILLED -> OrderStatus.FILLED
            org.knowm.xchange.dto.Order.OrderStatus.CANCELED -> OrderStatus.CANCELLED
            org.knowm.xchange.dto.Order.OrderStatus.REJECTED -> OrderStatus.REJECTED
            org.knowm.xchange.dto.Order.OrderStatus.EXPIRED -> OrderStatus.EXPIRED
            else -> OrderStatus.PENDING
        }
    }
}
```

#### 4.4 交易所特定适配器 (扩展示例)

对于需要特殊处理的交易所，可以继承 `XChangeAdapter`：

```kotlin
/**
 * Binance 适配器 - 支持 Binance 特有功能
 */
class BinanceXChangeAdapter(
    config: ExchangeConfig
) : XChangeAdapter(Exchange.BINANCE, config) {
    
    private val binanceTradeService: BinanceTradeService 
        by lazy { xchangeInstance.tradeService as BinanceTradeService }
    
    /**
     * 获取 Binance 特有的 OCO (One-Cancels-Other) 订单支持
     */
    suspend fun placeOCOOrder(
        symbol: String,
        side: OrderSide,
        quantity: BigDecimal,
        price: BigDecimal,
        stopPrice: BigDecimal,
        stopLimitPrice: BigDecimal
    ): String {
        // Binance OCO 订单实现
        // ...
    }
    
    /**
     * 获取 Binance 账户状态
     */
    suspend fun getAccountStatus(): BinanceAccountInformation {
        return binanceTradeService.account
    }
}

/**
 * OKX 适配器 - 支持 OKX 特有功能
 */
class OkxXChangeAdapter(
    config: ExchangeConfig
) : XChangeAdapter(Exchange.OKX, config) {
    
    /**
     * 设置 OKX 杠杆
     */
    suspend fun setLeverage(
        symbol: String,
        leverage: Int,
        marginMode: MarginMode
    ): Boolean {
        // OKX 杠杆设置实现
        // ...
    }
}
```

#### 4.5 适配器工厂

```kotlin
class ExchangeAdapterFactory(
    private val configs: Map<Exchange, ExchangeConfig>
) {
    private val adapters = ConcurrentHashMap<Exchange, ExchangeAdapter>()
    
    fun create(exchange: Exchange): ExchangeAdapter {
        return adapters.getOrPut(exchange) {
            // 对于需要特殊处理的交易所使用专用适配器
            when (exchange) {
                Exchange.BINANCE -> BinanceXChangeAdapter(configs[exchange]!!)
                Exchange.OKX -> OkxXChangeAdapter(configs[exchange]!!)
                else -> XChangeAdapter(exchange, configs[exchange]!!)
            }
        }
    }
    
    fun getAllEnabled(): List<ExchangeAdapter> {
        return configs
            .filter { it.value.enabled }
            .keys
            .map { create(it) }
    }
}
```

---

### 5. XChange WebSocket 流式数据 (可选扩展)

XChange 部分交易所支持 WebSocket，可以使用 `xchange-stream` 模块：

```xml
<!-- WebSocket 支持模块 -->
<dependency>
    <groupId>info.bitrich.xchange-stream</groupId>
    <artifactId>xchange-stream-binance</artifactId>
    <version>5.2.0</version>
</dependency>
```

```kotlin
class XChangeStreamingAdapter(
    private val exchange: Exchange
) {
    private lateinit var streamingExchange: StreamingExchange
    
    suspend fun connect() {
        val exchangeClass = when (exchange) {
            Exchange.BINANCE -> BinanceStreamingExchange::class.java
            else -> throw UnsupportedOperationException("Streaming not supported for $exchange")
        }
        
        streamingExchange = ExchangeFactory.INSTANCE.createExchange(
            exchangeClass
        ) as StreamingExchange
        
        streamingExchange.connect().blockingAwait()
    }
    
    /**
     * 订阅实时 K 线
     */
    fun subscribeBars(
        symbol: String,
        interval: String,
        callback: (Bar) -> Unit
    ): Disposable {
        val currencyPair = CurrencyPair(symbol.replace("USDT", "/USDT"))
        
        return streamingExchange.streamingMarketDataService
            .getKlines(currencyPair, KlineInterval.valueOf(interval))
            .subscribe { kline ->
                callback(
                    Bar(
                        symbol = symbol,
                        exchange = exchange,
                        interval = Interval.valueOf(interval),
                        openTime = kline.openTime,
                        closeTime = kline.closeTime,
                        open = kline.open,
                        high = kline.high,
                        low = kline.low,
                        close = kline.close,
                        volume = kline.volume
                    )
                )
            }
    }
    
    /**
     * 订阅订单更新
     */
    fun subscribeOrderUpdates(callback: (Order) -> Unit): Disposable {
        return streamingExchange.streamingTradeService
            .getOrderChanges()
            .subscribe { order ->
                callback(mapToOrder(order))
            }
    }
    
    /**
     * 订阅账户余额变化
     */
    fun subscribeBalanceUpdates(callback: (Balance) -> Unit): Disposable {
        return streamingExchange.streamingAccountService
            .getBalanceChanges()
            .subscribe { balance ->
                callback(
                    Balance(
                        currency = balance.currency.currencyCode,
                        available = balance.available,
                        frozen = balance.frozen,
                        total = balance.total
                    )
                )
            }
    }
    
    suspend fun disconnect() {
        streamingExchange.disconnect().blockingAwait()
    }
}
```

---

### 6. 订单重试与容错

#### 6.1 重试策略

```kotlin
class OrderRetryPolicy(
    private val maxRetries: Int = 3,
    private val initialDelay: Duration = Duration.ofSeconds(1),
    private val maxDelay: Duration = Duration.ofSeconds(30)
) {
    suspend fun <T> executeWithRetry(
        operation: suspend () -> T,
        shouldRetry: (Exception) -> Boolean = { it is RateLimitExceededException || it is IOException }
    ): Result<T> {
        var currentDelay = initialDelay
        
        repeat(maxRetries) { attempt ->
            try {
                return Result.success(operation())
            } catch (e: Exception) {
                if (!shouldRetry(e) || attempt == maxRetries - 1) {
                    return Result.failure(e)
                }
                log.warn("Retry attempt ${attempt + 1} after error: ${e.message}")
                delay(currentDelay.toMillis())
                currentDelay = (currentDelay * 2).coerceAtMost(maxDelay)
            }
        }
        
        return Result.failure(MaxRetriesExceededException())
    }
}
```

#### 6.2 限流控制

```kotlin
class RateLimiter(
    private val maxRequestsPerSecond: Int = 50,
    private val maxOrdersPerSecond: Int = 10
) {
    private val requestSemaphore = Semaphore(maxRequestsPerSecond)
    private val orderSemaphore = Semaphore(maxOrdersPerSecond)
    
    suspend fun <T> withRateLimit(isOrder: Boolean = false, block: suspend () -> T): T {
        val semaphore = if (isOrder) orderSemaphore else requestSemaphore
        
        return semaphore.withPermit {
            block()
        }
    }
}
```

---

### 7. 支持的交易所列表

MiniQuant 通过 XChange 支持以下交易所：

| 交易所 | XChange 模块 | 现货 | 合约 | WebSocket |
|--------|-------------|------|------|-----------|
| Binance | xchange-binance | ✅ | ✅ | ✅ |
| OKX | xchange-okex | ✅ | ✅ | ✅ |
| Bybit | xchange-bybit | ✅ | ✅ | ✅ |
| Coinbase | xchange-coinbase | ✅ | ❌ | ✅ |
| Kraken | xchange-kraken | ✅ | ✅ | ✅ |
| Huobi | xchange-huobi | ✅ | ✅ | ✅ |
| Bitstamp | xchange-bitstamp | ✅ | ❌ | ✅ |
| Gate.io | xchange-gateio | ✅ | ✅ | ⚠️ |

> 注: ✅ 完全支持, ⚠️ 部分支持, ❌ 不支持

---

## 实现计划

### Phase 1: 基础订单管理 (1 周)

- [ ] Order 数据模型
- [ ] OrderRequest 工厂
- [ ] OrderManager 基础实现
- [ ] OrderStateMachine

### Phase 2: XChange 集成 (2 周)

- [ ] 添加 XChange Maven 依赖
- [ ] XChangeAdapter 通用实现
- [ ] Binance 适配器测试
- [ ] OKX 适配器测试
- [ ] 适配器工厂

### Phase 3: 智能执行 (1 周)

- [ ] TWAP 执行器
- [ ] VWAP 执行器
- [ ] Iceberg 执行器

### Phase 4: WebSocket & 容错 (1 周)

- [ ] XChange-stream 集成
- [ ] 重试策略
- [ ] 限流控制
- [ ] 订单状态同步

---

## 配置示例

```yaml
miniquant:
  execution:
    # XChange 交易所配置
    exchange:
      binance:
        enabled: true
        api-key: ${BINANCE_API_KEY}
        secret-key: ${BINANCE_SECRET_KEY}
        testnet: false
        rate-limit: 1200       # 请求权重限制/分钟
        
      okx:
        enabled: false
        api-key: ${OKX_API_KEY}
        secret-key: ${OKX_SECRET_KEY}
        passphrase: ${OKX_PASSPHRASE}
        
      bybit:
        enabled: false
        api-key: ${BYBIT_API_KEY}
        secret-key: ${BYBIT_SECRET_KEY}
    
    retry:
      max-retries: 3
      initial-delay: 1s
      max-delay: 30s
    
    rate-limit:
      requests-per-second: 50
      orders-per-second: 10
    
    smart-routing:
      twap:
        default-slices: 10
        default-duration: 5m
      
      iceberg:
        display-ratio: 0.1  # 显示 10%
```

---

## 参考资料

- [XChange GitHub](https://github.com/knowm/XChange)
- [XChange 文档](https://knowm.github.io/xchange/)
- [XChange-stream (WebSocket)](https://github.com/bitrich-info/xchange-stream)
- [Binance API 文档](https://binance-docs.github.io/apidocs/)
- [OKX API 文档](https://www.okx.com/docs-v5/)
