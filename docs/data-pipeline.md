# 数据管道模块 (Data Pipeline)

## 概述

数据管道负责市场数据的采集、清洗、标准化、存储和分发，是整个量化框架的基石。

## 功能清单

### 1. 实时数据订阅 (Market Data Feed)

#### 1.1 支持的数据类型

| 数据类型 | 说明 | 使用场景 |
|----------|------|----------|
| OHLCV (K线) | 开高低收成交量 | 趋势策略、指标计算 |
| Tick (逐笔) | 每笔成交价格/数量 | 高频策略、滑点分析 |
| OrderBook (盘口) | L2/L3 深度数据 | 做市策略、流动性分析 |
| Funding Rate | 资金费率 | 永续合约套利 |
| Liquidations | 强平事件 | 情绪分析、波动预警 |

#### 1.2 WebSocket 连接管理

```kotlin
interface MarketDataFeed {
    /**
     * 订阅 K 线数据
     * @param symbol 交易对 (e.g., "BTCUSDT")
     * @param interval K线周期 (e.g., "1m", "5m", "1h")
     */
    fun subscribeBars(symbol: String, interval: String, callback: (Bar) -> Unit)
    
    /**
     * 订阅逐笔成交
     */
    fun subscribeTrades(symbol: String, callback: (Trade) -> Unit)
    
    /**
     * 订阅盘口深度
     */
    fun subscribeOrderBook(symbol: String, depth: Int, callback: (OrderBook) -> Unit)
    
    /**
     * 订阅资金费率 (永续合约)
     */
    fun subscribeFundingRate(symbol: String, callback: (FundingRate) -> Unit)
    
    /**
     * 取消订阅
     */
    fun unsubscribe(subscriptionId: String)
    
    /**
     * 连接状态
     */
    val connectionState: Flow<ConnectionState>
}
```

**实现要点**:
- **自动重连**: WebSocket 断开后指数退避重连
- **心跳机制**: 定期发送 ping/pong 保持连接
- **数据去重**: 通过 sequence number 检测丢包/重复

#### 1.3 数据标准化

不同交易所的数据格式差异需要统一：

```kotlin
data class Bar(
    val symbol: String,           // 统一格式: "BTCUSDT"
    val exchange: Exchange,       // BINANCE, OKX, BYBIT
    val interval: Interval,       // MINUTE_1, HOUR_1, DAY_1
    val openTime: Instant,        // UTC 时间戳
    val closeTime: Instant,
    val open: BigDecimal,
    val high: BigDecimal,
    val low: BigDecimal,
    val close: BigDecimal,
    val volume: BigDecimal,
    val quoteVolume: BigDecimal,  // 成交额
    val trades: Int               // 成交笔数
)

data class OrderBook(
    val symbol: String,
    val exchange: Exchange,
    val timestamp: Instant,
    val bids: List<OrderBookLevel>,  // 买单 [price, quantity]
    val asks: List<OrderBookLevel>,  // 卖单
    val sequence: Long                // 序列号
)
```

---

### 2. 历史数据管理 (Historical Data Provider)

#### 2.1 数据源

| 数据源 | 数据类型 | 时间范围 | 说明 |
|--------|----------|----------|------|
| XChange SDK | OHLCV, OrderBook | 近 1-2 年 | 统一交易所 API (推荐) |
| CryptoCompare | OHLCV | 全历史 | 付费 API |
| 本地 CSV | 自定义 | 任意 | 手动导入 |

**技术选型**: 使用 [XChange](https://github.com/knowm/XChange) SDK 作为统一的数据获取层，支持 60+ 交易所。

#### 2.2 XChange 数据提供者实现

```kotlin
/**
 * 基于 XChange 的历史数据提供者
 */
class XChangeHistoricalDataProvider(
    private val exchangeAdapter: XChangeAdapter
) : HistoricalDataProvider {
    
    private val marketDataService: MarketDataService 
        by lazy { exchangeAdapter.xchangeInstance.marketDataService }
    
    override suspend fun getBars(
        symbol: String,
        interval: Interval,
        start: Instant,
        end: Instant
    ): List<Bar> {
        val currencyPair = CurrencyPair(symbol.replace("USDT", "/USDT"))
        
        // 将 Interval 转换为 XChange 的 KLineInterval
        val klineInterval = interval.toXChangeKlineInterval()
        
        // 获取历史 K 线
        val klines = marketDataService.getKlines(
            currencyPair,
            klineInterval,
            null,
            Date.from(start),
            Date.from(end)
        )
        
        return klines.map { kline ->
            Bar(
                symbol = symbol,
                exchange = exchangeAdapter.exchange,
                interval = interval,
                openTime = kline.openTime.toInstant(),
                closeTime = kline.closeTime.toInstant(),
                open = kline.open,
                high = kline.high,
                low = kline.low,
                close = kline.close,
                volume = kline.volume,
                quoteVolume = kline.volumeQuoteAsset,
                trades = kline.numberOfTrades ?: 0
            )
        }
    }
    
    override suspend fun getOrderBook(
        symbol: String,
        depth: Int = 20
    ): OrderBook {
        val currencyPair = CurrencyPair(symbol.replace("USDT", "/USDT"))
        val ob = marketDataService.getOrderBook(currencyPair, depth)
        
        return OrderBook(
            symbol = symbol,
            exchange = exchangeAdapter.exchange,
            timestamp = ob.timeStamp.toInstant(),
            bids = ob.bids.take(depth).map { 
                OrderBookLevel(it.limitPrice, it.remainingAmount) 
            },
            asks = ob.asks.take(depth).map { 
                OrderBookLevel(it.limitPrice, it.remainingAmount) 
            },
            sequence = 0
        )
    }
    
    override suspend fun getFundingRates(
        symbol: String,
        start: Instant,
        end: Instant
    ): List<FundingRate> {
        // 合约资金费率需要使用合约 API (部分交易所在 XChange 中支持)
        // 如 Binance Futures, OKX Futures
        // ...
    }
    
    override suspend fun downloadAndCache(
        symbols: List<String>,
        interval: Interval,
        start: Instant,
        end: Instant
    ) {
        symbols.forEach { symbol ->
            try {
                val bars = getBars(symbol, interval, start, end)
                dataStorage.saveBars(bars)
            } catch (e: Exception) {
                log.warn("Failed to download data for $symbol", e)
            }
        }
    }
}

// Interval 转换扩展
fun Interval.toXChangeKlineInterval(): KlineInterval {
    return when (this) {
        Interval.MINUTE_1 -> KlineInterval.m1
        Interval.MINUTE_3 -> KlineInterval.m3
        Interval.MINUTE_5 -> KlineInterval.m5
        Interval.MINUTE_15 -> KlineInterval.m15
        Interval.MINUTE_30 -> KlineInterval.m30
        Interval.HOUR_1 -> KlineInterval.h1
        Interval.HOUR_2 -> KlineInterval.h2
        Interval.HOUR_4 -> KlineInterval.h4
        Interval.HOUR_6 -> KlineInterval.h6
        Interval.HOUR_8 -> KlineInterval.h8
        Interval.HOUR_12 -> KlineInterval.h12
        Interval.DAY_1 -> KlineInterval.d1
        Interval.DAY_3 -> KlineInterval.d3
        Interval.WEEK_1 -> KlineInterval.w1
        Interval.MONTH_1 -> KlineInterval.M1
    }
}
```

#### 2.3 数据下载接口

```kotlin
interface HistoricalDataProvider {
    /**
     * 获取历史 K 线
     * @param symbol 交易对
     * @param interval K线周期
     * @param start 开始时间
     * @param end 结束时间
     */
    suspend fun getBars(
        symbol: String,
        interval: Interval,
        start: Instant,
        end: Instant
    ): List<Bar>
    
    /**
     * 获取历史盘口快照
     */
    suspend fun getOrderBook(
        symbol: String,
        depth: Int = 20
    ): OrderBook
    
    /**
     * 获取历史资金费率
     */
    suspend fun getFundingRates(
        symbol: String,
        start: Instant,
        end: Instant
    ): List<FundingRate>
    
    /**
     * 批量下载并缓存
     */
    suspend fun downloadAndCache(
        symbols: List<String>,
        interval: Interval,
        start: Instant,
        end: Instant
    )
}
```

#### 2.3 Point-in-Time (PIT) 数据

**问题**: 回测时如果使用"当前 Top 100 交易对"，会存在幸存者偏差

**解决方案**: PIT 宇宙数据

```kotlin
data class PITUniverse(
    val date: LocalDate,
    val symbols: List<String>,  // 该日期实际存在的交易对
    val marketCaps: Map<String, BigDecimal>  // 当时的市值
)

interface UniverseProvider {
    /**
     * 获取某个时间点的交易对列表
     */
    fun getUniverse(date: LocalDate): PITUniverse
}
```

---

### 3. 数据存储 (Data Storage)

#### 3.1 存储选型

MiniQuant 使用 **JPA + SQLite** 作为默认持久化方案。

| 特性 | SQLite | 其他数据库 |
|------|--------|----------|
| 配置复杂度 | 零配置， 需安装配置 |
| 便携性 | 单文件， 易于迁移 |
| 资源占用 | 极低 | 较高 |
| 并发写入 | 单写入者 | 多写入者 |
| 适用场景 | **本地回测、 单机策略** | 多用户、 高并发 |

**技术栈**:
- **Spring Data JPA** - ORM 框架
- **SQLite** - 嵌入式数据库
- **Hibernate** - JPA 实现

**为什么选择 SQLite**:
1. 量化交易通常是单机运行
2. 回测数据本地化
3. 零配置， 开箱即用
4. 易于备份 - 复制单个 .db 文件

#### 3.2 Maven 依赖

```xml
<dependencies>
    <!-- Spring Data JPA -->
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-data-jpa</artifactId>
    </dependency>
    
    <!-- SQLite JDBC Driver -->
    <dependency>
        <groupId>org.xerial</groupId>
        <artifactId>sqlite-jdbc</artifactId>
        <version>3.46.0.0</version>
    </dependency>
    
    <!-- SQLite Hibernate Dialect -->
    <dependency>
        <groupId>org.hibernate.orm</groupId>
        <artifactId>hibernate-community-dialects</artifactId>
    </dependency>
</dependencies>
```

#### 3.3 配置

```yaml
# application.yml
spring:
  datasource:
    url: jdbc:sqlite:${user.home}/.miniquant/data/miniquant.db
    driver-class-name: org.sqlite.JDBC
    hikari:
      maximum-pool-size: 1  # SQLite 单连接
    
  jpa:
    database-platform: org.hibernate.community.dialect.SQLiteDialect
    hibernate:
      ddl-auto: update
    show-sql: false
    properties:
      hibernate.jdbc.batch_size: 50

miniquant:
  persistence:
    data-dir: ${user.home}/.miniquant/data
    backup-enabled: true
    backup-interval: 24h
```

> **注意**: 详细的 JPA 完体设计请参考 [persistence.md](./persistence.md)

#### 3.4 数据访问层

```kotlin
/**
 * 数据存储接口
 */
interface DataStorage {
    /**
     * 批量写入 K 线
     suspend fun saveBars(bars: List<Bar>)
    
    /**
     * 查询 K 线
     suspend fun queryBars(
        symbol: String,
        interval: Interval,
        start: Instant,
        end: Instant,
        limit: Int = 10000
    ): List<Bar>
    
    /**
     * 获取最近 N 根 K 线
     suspend fun getRecentBars(
        symbol: String,
        interval: Interval,
        count: Int
    ): List<Bar>
    
    /**
     * 检测数据缺失
     */
    suspend fun detectGaps(
        symbol: String,
        interval: Interval,
        start: Instant,
        end: Instant
    ): List<TimeRange>
}
```

#### 3.3 数据访问层

```kotlin
interface DataStorage {
    /**
     * 批量写入 K 线
     */
    suspend fun saveBars(bars: List<Bar>)
    
    /**
     * 查询 K 线
     */
    suspend fun queryBars(
        symbol: String,
        interval: Interval,
        start: Instant,
        end: Instant,
        limit: Int = 10000
    ): List<Bar>
    
    /**
     * 获取最近 N 根 K 线
     */
    suspend fun getRecentBars(
        symbol: String,
        interval: Interval,
        count: Int
    ): List<Bar>
    
    /**
     * 检测数据缺失
     */
    suspend fun detectGaps(
        symbol: String,
        interval: Interval,
        start: Instant,
        end: Instant
    ): List<TimeRange>
}
```

---

### 4. 数据清洗 (Data Cleaner)

#### 4.1 常见数据问题

| 问题 | 说明 | 处理方式 |
|------|------|----------|
| 缺失数据 | 交易所宕机、维护 | 插值或标记 |
| 异常价格 | Flash crash、错误 tick | 过滤或修正 |
| 时区问题 | 不同交易所时区差异 | 统一转 UTC |
| 精度丢失 | 浮点数精度 | 使用 BigDecimal |
| 重复数据 | WebSocket 重连导致 | 去重 |

#### 4.2 数据清洗接口

```kotlin
interface DataCleaner {
    /**
     * 检测并修复缺失数据
     */
    fun fillGaps(bars: List<Bar>, interval: Interval): List<Bar>
    
    /**
     * 过滤异常价格
     * @param threshold 价格偏离阈值 (e.g., 0.1 = 10%)
     */
    fun filterOutliers(bars: List<Bar>, threshold: Double): List<Bar>
    
    /**
     * 去重
     */
    fun deduplicate(bars: List<Bar>): List<Bar>
}
```

---

### 5. 数据缓存 (Data Cache)

#### 5.1 热数据缓存

```kotlin
interface DataCache {
    /**
     * 获取最近 K 线 (内存缓存)
     */
    fun getRecentBars(symbol: String, interval: Interval): List<Bar>?
    
    /**
     * 更新缓存
     */
    fun updateCache(symbol: String, interval: Interval, bar: Bar)
    
    /**
     * 预热缓存
     */
    suspend fun warmup(symbols: List<String>, intervals: List<Interval>)
}
```

**实现建议**: 使用 Caffeine 或 Redis 作为缓存层

---

## 实现计划

### Phase 1: 基础数据能力 (2 周)

- [ ] 定义数据模型 (Bar, Tick, OrderBook)
- [ ] 实现 Binance REST API 适配器
- [ ] 实现 Binance WebSocket 适配器
- [ ] SQLite 存储实现

### Phase 2: 数据管道完善 (2 周)

- [ ] TimescaleDB 存储实现
- [ ] 数据清洗与缺失检测
- [ ] 多交易所适配 (OKX, Bybit)
- [ ] 内存缓存层

### Phase 3: 高级功能 (1 周)

- [ ] PIT 宇宙数据支持
- [ ] 资金费率数据
- [ ] 历史数据批量导入工具

---

## 配置示例

```yaml
# application.yml
miniquant:
  data:
    storage:
      type: timescaledb
      url: jdbc:postgresql://localhost:5432/miniquant
      username: postgres
      password: ${DB_PASSWORD}
    
    feeds:
      binance:
        enabled: true
        ws-url: wss://stream.binance.com:9443/ws
        rest-url: https://api.binance.com
      
      okx:
        enabled: false
        ws-url: wss://ws.okx.com:8443/ws/v5/public
        rest-url: https://www.okx.com
    
    cache:
      type: caffeine
      max-size: 10000
      expire-after: 5m
```

---

## 参考资料

- [XChange SDK](https://github.com/knowm/XChange) - **推荐** - 统一交易所 API，支持 60+ 交易所
- [XChange-stream](https://github.com/bitrich-info/xchange-stream) - XChange WebSocket 扩展
- [Binance API 文档](https://binance-docs.github.io/apidocs/)
- [OKX API 文档](https://www.okx.com/docs-v5/)
- [TimescaleDB 最佳实践](https://docs.timescale.com/timescaledb/latest/how-to-guides/)
