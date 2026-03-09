# 持久化层设计 (Persistence)

## 概述

MiniQuant 使用 **Spring Data JPA** 作为持久化框架，默认使用 **SQLite** 作为嵌入式数据库，提供零配置、便携的数据存储方案。

## 技术选型

### 为什么选择 SQLite?

| 特性 | SQLite | MySQL/PostgreSQL |
|------|--------|------------------|
| 部署复杂度 | 零配置，无需安装服务 | 需要安装和配置服务 |
| 便携性 | 单文件，易于备份和迁移 | 需要导出/导入 |
| 资源占用 | 极低 | 较高 |
| 并发写入 | 单写入者 | 多写入者 |
| 适用场景 | 本地回测、单机策略 | 多用户、高并发 |

**选择 SQLite 的原因**:
1. **量化交易通常是单机运行** - 不需要多用户并发
2. **回测数据本地化** - 数据文件可以随身携带
3. **零配置** - 开箱即用，降低使用门槛
4. **易于备份** - 复制单个 .db 文件即可

### Maven 依赖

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
    
    <!-- Spring Data JPA Kotlin 扩展 -->
    <dependency>
        <groupId>org.jetbrains.kotlinx</groupId>
        <artifactId>kotlinx-coroutines-core</artifactId>
    </dependency>
</dependencies>
```

---

## 数据库配置

### application.yml

```yaml
spring:
  datasource:
    url: jdbc:sqlite:${user.home}/.miniquant/data/miniquant.db
    driver-class-name: org.sqlite.JDBC
    # SQLite 不需要用户名密码
    username: 
    password:
    
    # 连接池配置 (SQLite 单连接)
    hikari:
      maximum-pool-size: 1
      
  jpa:
    database-platform: org.hibernate.community.dialect.SQLiteDialect
    hibernate:
      ddl-auto: update  # 自动更新表结构
    show-sql: false
    properties:
      hibernate:
        format_sql: true
        jdbc:
          batch_size: 50  # 批量写入优化

# 自定义配置
miniquant:
  persistence:
    data-dir: ${user.home}/.miniquant/data
    backup-enabled: true
    backup-interval: 24h
```

---

## 实体设计

### 1. 市场数据实体

#### Bar (K线数据)

```kotlin
/**
 * K线数据实体
 */
@Entity
@Table(
    name = "bars",
    indexes = [
        Index(name = "idx_bars_symbol_time", columnList = "symbol, openTime"),
        Index(name = "idx_bars_exchange_interval", columnList = "exchange, interval")
    ]
)
data class BarEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    
    @Column(nullable = false, length = 20)
    val symbol: String,
    
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val exchange: Exchange,
    
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    val interval: Interval,
    
    @Column(nullable = false)
    val openTime: Instant,
    
    @Column(nullable = false)
    val closeTime: Instant,
    
    @Column(nullable = false, precision = 20, scale = 8)
    val open: BigDecimal,
    
    @Column(nullable = false, precision = 20, scale = 8)
    val high: BigDecimal,
    
    @Column(nullable = false, precision = 20, scale = 8)
    val low: BigDecimal,
    
    @Column(nullable = false, precision = 20, scale = 8)
    val close: BigDecimal,
    
    @Column(nullable = false, precision = 30, scale = 8)
    val volume: BigDecimal,
    
    @Column(precision = 30, scale = 8)
    val quoteVolume: BigDecimal? = null,
    
    @Column
    val trades: Int? = null,
    
    @Column(precision = 20, scale = 8)
    val takerBuyVolume: BigDecimal? = null,
    
    @Column(precision = 20, scale = 8)
    val takerBuyQuoteVolume: BigDecimal? = null,
    
    @Column(updatable = false)
    val createdAt: Instant = Instant.now()
) {
    /**
     * 复合唯一约束
     */
    companion object {
        const val UNIQUE_CONSTRAINT = "uk_bars_symbol_exchange_interval_time"
    }
}

/**
 * K线数据复合主键 (可选方案)
 */
@Embeddable
data class BarId(
    val symbol: String,
    val exchange: Exchange,
    val interval: Interval,
    val openTime: Instant
) : Serializable
```

#### OrderBook (盘口快照)

```kotlin
/**
 * 盘口快照实体
 */
@Entity
@Table(name = "order_books")
data class OrderBookEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    
    @Column(nullable = false, length = 20)
    val symbol: String,
    
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val exchange: Exchange,
    
    @Column(nullable = false)
    val timestamp: Instant,
    
    @Column(nullable = false, columnDefinition = "TEXT")
    @Convert(converter = OrderBookLevelsConverter::class)
    val bids: List<OrderBookLevel>,
    
    @Column(nullable = false, columnDefinition = "TEXT")
    @Convert(converter = OrderBookLevelsConverter::class)
    val asks: List<OrderBookLevel>,
    
    val sequence: Long? = null,
    
    @Column(updatable = false)
    val createdAt: Instant = Instant.now()
)

/**
 * 盘口层级
 */
@Embeddable
data class OrderBookLevel(
    val price: BigDecimal,
    val quantity: BigDecimal
)

/**
 * JPA 属性转换器 - 盘口层级列表 <-> JSON
 */
@Converter(autoApply = false)
class OrderBookLevelsConverter : AttributeConverter<List<OrderBookLevel>, String> {
    private val mapper = jacksonObjectMapper()
    
    override fun convertToDatabaseColumn(attribute: List<OrderBookLevel>?): String {
        return mapper.writeValueAsString(attribute ?: emptyList())
    }
    
    override fun convertToEntityAttribute(dbData: String?): List<OrderBookLevel> {
        return if (dbData.isNullOrBlank()) emptyList()
        else mapper.readValue(dbData)
    }
}
```

---

### 2. 订单与成交实体

#### Order (订单)

```kotlin
/**
 * 订单实体
 */
@Entity
@Table(
    name = "orders",
    indexes = [
        Index(name = "idx_orders_strategy", columnList = "strategyId"),
        Index(name = "idx_orders_symbol_status", columnList = "symbol, status"),
        Index(name = "idx_orders_created", columnList = "createdAt")
    ]
)
data class OrderEntity(
    @Id
    @Column(length = 50)
    val orderId: String,
    
    @Column(length = 50)
    val clientOrderId: String? = null,
    
    @Column(length = 50)
    val strategyId: String,
    
    @Column(nullable = false, length = 20)
    val symbol: String,
    
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val exchange: Exchange,
    
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val type: OrderType,
    
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    val side: OrderSide,
    
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: OrderStatus,
    
    @Column(nullable = false, precision = 30, scale = 8)
    val quantity: BigDecimal,
    
    @Column(precision = 30, scale = 8)
    var filledQuantity: BigDecimal = BigDecimal.ZERO,
    
    @Column(precision = 20, scale = 8)
    val price: BigDecimal? = null,
    
    @Column(precision = 20, scale = 8)
    val stopPrice: BigDecimal? = null,
    
    @Enumerated(EnumType.STRING)
    @Column(length = 10)
    val timeInForce: TimeInForce? = TimeInForce.GTC,
    
    @Column(nullable = false)
    val createdAt: Instant,
    
    @Column(nullable = false)
    var updatedAt: Instant,
    
    val expiresAt: Instant? = null,
    
    @Column(columnDefinition = "TEXT")
    @Convert(converter = JsonMapConverter::class)
    val metadata: Map<String, Any> = emptyMap()
)

/**
 * 订单类型枚举
 */
enum class OrderType {
    MARKET,
    LIMIT,
    STOP_MARKET,
    STOP_LIMIT,
    TAKE_PROFIT,
    TRAILING_STOP
}

/**
 * 订单方向
 */
enum class OrderSide {
    BUY,
    SELL
}

/**
 * 订单状态
 */
enum class OrderStatus {
    PENDING,
    SUBMITTED,
    PARTIALLY_FILLED,
    FILLED,
    CANCELLED,
    REJECTED,
    EXPIRED
}

/**
 * 有效期类型
 */
enum class TimeInForce {
    GTC,  // Good Till Cancelled
    IOC,  // Immediate Or Cancel
    FOK,  // Fill Or Kill
    GTD   // Good Till Date
}
```

#### Fill (成交)

```kotlin
/**
 * 成交记录实体
 */
@Entity
@Table(
    name = "fills",
    indexes = [
        Index(name = "idx_fills_order", columnList = "orderId"),
        Index(name = "idx_fills_symbol_time", columnList = "symbol, timestamp")
    ]
)
data class FillEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    
    @Column(length = 50)
    val fillId: String,
    
    @Column(nullable = false, length = 50)
    val orderId: String,
    
    @Column(nullable = false, length = 20)
    val symbol: String,
    
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    val side: OrderSide,
    
    @Column(nullable = false, precision = 20, scale = 8)
    val price: BigDecimal,
    
    @Column(nullable = false, precision = 30, scale = 8)
    val quantity: BigDecimal,
    
    @Column(nullable = false, precision = 20, scale = 8)
    val commission: BigDecimal,
    
    @Column(length = 10)
    val commissionAsset: String? = null,
    
    @Column(nullable = false)
    val timestamp: Instant,
    
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "orderId", insertable = false, updatable = false)
    val order: OrderEntity? = null
)
```

---

### 3. 持仓与账户实体

#### Position (持仓)

```kotlin
/**
 * 持仓实体
 */
@Entity
@Table(
    name = "positions",
    indexes = [
        Index(name = "idx_positions_strategy_symbol", columnList = "strategyId, symbol", unique = true)
    ]
)
data class PositionEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    
    @Column(length = 50)
    val strategyId: String,
    
    @Column(nullable = false, length = 20)
    val symbol: String,
    
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    val direction: PositionDirection,
    
    @Column(nullable = false, precision = 30, scale = 8)
    var quantity: BigDecimal,
    
    @Column(nullable = false, precision = 20, scale = 8)
    val entryPrice: BigDecimal,
    
    @Column(nullable = false, precision = 20, scale = 8)
    var markPrice: BigDecimal,
    
    @Column(precision = 20, scale = 8)
    var unrealizedPnl: BigDecimal = BigDecimal.ZERO,
    
    @Column(precision = 20, scale = 8)
    var realizedPnl: BigDecimal = BigDecimal.ZERO,
    
    @Column
    var leverage: Int = 1,
    
    @Column(precision = 20, scale = 8)
    var liquidationPrice: BigDecimal? = null,
    
    @Column(nullable = false, precision = 20, scale = 8)
    var margin: BigDecimal,
    
    @Column(nullable = false)
    var updatedAt: Instant = Instant.now(),
    
    @Column(nullable = false)
    val openedAt: Instant
)

enum class PositionDirection {
    LONG,
    SHORT,
    FLAT
}
```

#### Balance (账户余额)

```kotlin
/**
 * 账户余额实体
 */
@Entity
@Table(
    name = "balances",
    indexes = [
        Index(name = "idx_balances_strategy_asset", columnList = "strategyId, asset", unique = true)
    ]
)
data class BalanceEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    
    @Column(length = 50)
    val strategyId: String,
    
    @Column(nullable = false, length = 20)
    val asset: String,
    
    @Column(nullable = false, precision = 30, scale = 8)
    var available: BigDecimal,
    
    @Column(nullable = false, precision = 30, scale = 8)
    var frozen: BigDecimal = BigDecimal.ZERO,
    
    @Column(nullable = false, precision = 30, scale = 8)
    var total: BigDecimal,
    
    @Column(nullable = false)
    var updatedAt: Instant = Instant.now()
)
```

---

### 4. 策略配置实体

#### StrategyConfig (策略配置)

```kotlin
/**
 * 策略配置实体
 */
@Entity
@Table(name = "strategy_configs")
data class StrategyConfigEntity(
    @Id
    @Column(length = 50)
    val strategyId: String,
    
    @Column(nullable = false, length = 100)
    val name: String,
    
    @Column(length = 100)
    val className: String,
    
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val mode: RunMode,
    
    @Column(nullable = false)
    var enabled: Boolean = true,
    
    @Column(columnDefinition = "TEXT")
    @Convert(converter = JsonMapConverter::class)
    var params: Map<String, Any> = emptyMap(),
    
    @Column(columnDefinition = "TEXT")
    @Convert(converter = StringListConverter::class)
    val symbols: List<String> = emptyList(),
    
    @Column(nullable = false)
    val createdAt: Instant = Instant.now(),
    
    @Column(nullable = false)
    var updatedAt: Instant = Instant.now()
)

enum class RunMode {
    LIVE,
    PAPER,
    BACKTEST
}
```

---

### 5. 回测结果实体

#### BacktestResult (回测结果)

```kotlin
/**
 * 回测结果实体
 */
@Entity
@Table(name = "backtest_results")
data class BacktestResultEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    
    @Column(length = 50)
    val strategyId: String,
    
    @Column(nullable = false)
    val startTime: Instant,
    
    @Column(nullable = false)
    val endTime: Instant,
    
    @Column(nullable = false)
    val startDate: LocalDate,
    
    @Column(nullable = false)
    val endDate: LocalDate,
    
    @Column(nullable = false, precision = 20, scale = 8)
    val initialCapital: BigDecimal,
    
    @Column(nullable = false, precision = 20, scale = 8)
    val finalCapital: BigDecimal,
    
    // 绩效指标
    @Column(nullable = false)
    val totalReturn: Double,
    
    @Column(nullable = false)
    val annualizedReturn: Double,
    
    @Column(nullable = false)
    val maxDrawdown: Double,
    
    @Column(nullable = false)
    val sharpeRatio: Double,
    
    @Column(nullable = false)
    val sortinoRatio: Double,
    
    @Column(nullable = false)
    val calmarRatio: Double,
    
    @Column(nullable = false)
    val winRate: Double,
    
    @Column(nullable = false)
    val profitFactor: Double,
    
    @Column(nullable = false)
    val totalTrades: Int,
    
    @Column(columnDefinition = "TEXT")
    @Convert(converter = JsonMapConverter::class)
    val params: Map<String, Any> = emptyMap(),
    
    @Column(nullable = false)
    val createdAt: Instant = Instant.now()
)
```

---

## Repository 接口

### 基础 Repository

```kotlin
/**
 * K线数据 Repository
 */
interface BarRepository : JpaRepository<BarEntity, Long> {
    
    /**
     * 按复合条件查询
     */
    fun findBySymbolAndExchangeAndIntervalAndOpenTimeBetweenOrderByOpenTimeAsc(
        symbol: String,
        exchange: Exchange,
        interval: Interval,
        startTime: Instant,
        endTime: Instant
    ): List<BarEntity>
    
    /**
     * 获取最近的 K 线
     */
    @Query("""
        SELECT b FROM BarEntity b 
        WHERE b.symbol = :symbol 
          AND b.exchange = :exchange 
          AND b.interval = :interval
        ORDER BY b.openTime DESC
        LIMIT :limit
    """)
    fun findRecentBars(
        symbol: String,
        exchange: Exchange,
        interval: Interval,
        limit: Int
    ): List<BarEntity>
    
    /**
     * 批量插入 (优化)
     */
    @Modifying
    @Query("INSERT INTO bars (...) VALUES (...)")
    fun batchInsert(bars: List<BarEntity>): Int
}

/**
 * 订单 Repository
 */
interface OrderRepository : JpaRepository<OrderEntity, String> {
    
    fun findByStrategyId(strategyId: String): List<OrderEntity>
    
    fun findBySymbolAndStatusIn(symbol: String, statuses: List<OrderStatus>): List<OrderEntity>
    
    fun findByStatusIn(statuses: List<OrderStatus>): List<OrderEntity>
    
    @Query("SELECT o FROM OrderEntity o WHERE o.createdAt BETWEEN :start AND :end")
    fun findByCreatedAtBetween(start: Instant, end: Instant): List<OrderEntity>
}

/**
 * 持仓 Repository
 */
interface PositionRepository : JpaRepository<PositionEntity, Long> {
    
    fun findByStrategyIdAndSymbol(strategyId: String, symbol: String): PositionEntity?
    
    fun findByStrategyId(strategyId: String): List<PositionEntity>
    
    @Modifying
    @Query("UPDATE PositionEntity p SET p.quantity = :quantity, p.markPrice = :markPrice, p.updatedAt = :updatedAt WHERE p.id = :id")
    fun updateQuantityAndMarkPrice(id: Long, quantity: BigDecimal, markPrice: BigDecimal, updatedAt: Instant): Int
}

/**
 * 回测结果 Repository
 */
interface BacktestResultRepository : JpaRepository<BacktestResultEntity, Long> {
    
    fun findByStrategyIdOrderByCreatedAtDesc(strategyId: String): List<BacktestResultEntity>
    
    @Query("SELECT b FROM BacktestResultEntity b WHERE b.strategyId = :strategyId AND b.sharpeRatio > :minSharpe ORDER BY b.sharpeRatio DESC")
    fun findTopResults(strategyId: String, minSharpe: Double): List<BacktestResultEntity>
}
```

---

## Service 层

### BarDataService

```kotlin
/**
 * K线数据服务
 */
@Service
class BarDataService(
    private val barRepository: BarRepository
) {
    
    /**
     * 批量保存 K 线 (去重)
     */
    @Transactional
    suspend fun saveBars(bars: List<Bar>): Int {
        val entities = bars.map { bar ->
            BarEntity(
                symbol = bar.symbol,
                exchange = bar.exchange,
                interval = bar.interval,
                openTime = bar.openTime,
                closeTime = bar.closeTime,
                open = bar.open,
                high = bar.high,
                low = bar.low,
                close = bar.close,
                volume = bar.volume,
                quoteVolume = bar.quoteVolume,
                trades = bar.trades
            )
        }
        
        // 批量保存
        return try {
            barRepository.saveAll(entities).size
        } catch (e: DataIntegrityViolationException) {
            // 忽略重复数据
            log.warn("Duplicate bars detected, skipping")
            0
        }
    }
    
    /**
     * 查询 K 线
     */
    suspend fun getBars(
        symbol: String,
        exchange: Exchange,
        interval: Interval,
        start: Instant,
        end: Instant
    ): List<Bar> {
        return barRepository
            .findBySymbolAndExchangeAndIntervalAndOpenTimeBetweenOrderByOpenTimeAsc(
                symbol, exchange, interval, start, end
            )
            .map { it.toBar() }
    }
    
    /**
     * 获取最近 N 根 K 线
     */
    suspend fun getRecentBars(
        symbol: String,
        exchange: Exchange,
        interval: Interval,
        count: Int
    ): List<Bar> {
        return barRepository
            .findRecentBars(symbol, exchange, interval, count)
            .map { it.toBar() }
    }
}
```

---

## 数据库迁移

### 使用 Flyway

```xml
<dependency>
    <groupId>org.flywaydb</groupId>
    <artifactId>flyway-core</artifactId>
</dependency>
```

### 迁移脚本

`src/main/resources/db/migration/V1__Initial_schema.sql`:

```sql
-- K线数据表
CREATE TABLE bars (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    symbol VARCHAR(20) NOT NULL,
    exchange VARCHAR(20) NOT NULL,
    interval VARCHAR(10) NOT NULL,
    open_time TIMESTAMP NOT NULL,
    close_time TIMESTAMP NOT NULL,
    open DECIMAL(20, 8) NOT NULL,
    high DECIMAL(20, 8) NOT NULL,
    low DECIMAL(20, 8) NOT NULL,
    close DECIMAL(20, 8) NOT NULL,
    volume DECIMAL(30, 8) NOT NULL,
    quote_volume DECIMAL(30, 8),
    trades INTEGER,
    taker_buy_volume DECIMAL(20, 8),
    taker_buy_quote_volume DECIMAL(20, 8),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(symbol, exchange, interval, open_time)
);

CREATE INDEX idx_bars_symbol_time ON bars (symbol, open_time);
CREATE INDEX idx_bars_exchange_interval ON bars (exchange, interval);

-- 订单表
CREATE TABLE orders (
    order_id VARCHAR(50) PRIMARY KEY,
    client_order_id VARCHAR(50),
    strategy_id VARCHAR(50) NOT NULL,
    symbol VARCHAR(20) NOT NULL,
    exchange VARCHAR(20) NOT NULL,
    type VARCHAR(20) NOT NULL,
    side VARCHAR(10) NOT NULL,
    status VARCHAR(20) NOT NULL,
    quantity DECIMAL(30, 8) NOT NULL,
    filled_quantity DECIMAL(30, 8) DEFAULT 0,
    price DECIMAL(20, 8),
    stop_price DECIMAL(20, 8),
    time_in_force VARCHAR(10),
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    expires_at TIMESTAMP,
    metadata TEXT
);

CREATE INDEX idx_orders_strategy ON orders (strategy_id);
CREATE INDEX idx_orders_symbol_status ON orders (symbol, status);
CREATE INDEX idx_orders_created ON orders (created_at);

-- 成交表
CREATE TABLE fills (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    fill_id VARCHAR(50) NOT NULL,
    order_id VARCHAR(50) NOT NULL,
    symbol VARCHAR(20) NOT NULL,
    side VARCHAR(10) NOT NULL,
    price DECIMAL(20, 8) NOT NULL,
    quantity DECIMAL(30, 8) NOT NULL,
    commission DECIMAL(20, 8) NOT NULL,
    commission_asset VARCHAR(10),
    timestamp TIMESTAMP NOT NULL
);

CREATE INDEX idx_fills_order ON fills (order_id);
CREATE INDEX idx_fills_symbol_time ON fills (symbol, timestamp);

-- 持仓表
CREATE TABLE positions (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    strategy_id VARCHAR(50) NOT NULL,
    symbol VARCHAR(20) NOT NULL,
    direction VARCHAR(10) NOT NULL,
    quantity DECIMAL(30, 8) NOT NULL,
    entry_price DECIMAL(20, 8) NOT NULL,
    mark_price DECIMAL(20, 8) NOT NULL,
    unrealized_pnl DECIMAL(20, 8) DEFAULT 0,
    realized_pnl DECIMAL(20, 8) DEFAULT 0,
    leverage INTEGER DEFAULT 1,
    liquidation_price DECIMAL(20, 8),
    margin DECIMAL(20, 8) NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    opened_at TIMESTAMP NOT NULL,
    UNIQUE(strategy_id, symbol)
);

-- 账户余额表
CREATE TABLE balances (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    strategy_id VARCHAR(50) NOT NULL,
    asset VARCHAR(20) NOT NULL,
    available DECIMAL(30, 8) NOT NULL,
    frozen DECIMAL(30, 8) DEFAULT 0,
    total DECIMAL(30, 8) NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    UNIQUE(strategy_id, asset)
);

-- 策略配置表
CREATE TABLE strategy_configs (
    strategy_id VARCHAR(50) PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    class_name VARCHAR(100),
    mode VARCHAR(20) NOT NULL,
    enabled BOOLEAN DEFAULT TRUE,
    params TEXT,
    symbols TEXT,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL
);

-- 回测结果表
CREATE TABLE backtest_results (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    strategy_id VARCHAR(50) NOT NULL,
    start_time TIMESTAMP NOT NULL,
    end_time TIMESTAMP NOT NULL,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    initial_capital DECIMAL(20, 8) NOT NULL,
    final_capital DECIMAL(20, 8) NOT NULL,
    total_return DOUBLE NOT NULL,
    annualized_return DOUBLE NOT NULL,
    max_drawdown DOUBLE NOT NULL,
    sharpe_ratio DOUBLE NOT NULL,
    sortino_ratio DOUBLE NOT NULL,
    calmar_ratio DOUBLE NOT NULL,
    win_rate DOUBLE NOT NULL,
    profit_factor DOUBLE NOT NULL,
    total_trades INTEGER NOT NULL,
    params TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_backtest_strategy ON backtest_results (strategy_id);
```

---

## 数据库备份

```kotlin
/**
 * 数据库备份服务
 */
@Service
class DatabaseBackupService(
    @Value("\${miniquant.persistence.data-dir}")
    private val dataDir: String,
    
    @Value("\${miniquant.persistence.backup-enabled:true}")
    private val backupEnabled: Boolean
) {
    
    private val log = LoggerFactory.getLogger(javaClass)
    
    /**
     * 执行备份
     */
    fun backup(): String? {
        if (!backupEnabled) return null
        
        val dbFile = File("$dataDir/miniquant.db")
        if (!dbFile.exists()) {
            log.warn("Database file not found: ${dbFile.absolutePath}")
            return null
        }
        
        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        val backupFile = File("$dataDir/backup/miniquant_$timestamp.db")
        
        backupFile.parentFile.mkdirs()
        
        return try {
            dbFile.copyTo(backupFile, overwrite = false)
            log.info("Database backed up to: ${backupFile.absolutePath}")
            backupFile.absolutePath
        } catch (e: Exception) {
            log.error("Failed to backup database", e)
            null
        }
    }
    
    /**
     * 清理旧备份 (保留最近 30 天)
     */
    fun cleanupOldBackups() {
        val backupDir = File("$dataDir/backup")
        if (!backupDir.exists()) return
        
        val cutoffTime = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        
        backupDir.listFiles()?.forEach { file ->
            if (file.lastModified() < cutoffTime) {
                file.delete()
                log.info("Deleted old backup: ${file.name}")
            }
        }
    }
}
```

---

## 实现计划

### Phase 1: 基础设施 (1 周)

- [ ] 添加 JPA + SQLite 依赖
- [ ] 配置数据源
- [ ] 定义基础实体
- [ ] Flyway 迁移脚本

### Phase 2: 核心实体 (1 周)

- [ ] BarEntity + BarRepository
- [ ] OrderEntity + OrderRepository
- [ ] FillEntity + FillRepository
- [ ] PositionEntity + PositionRepository

### Phase 3: 服务层 (1 周)

- [ ] BarDataService
- [ ] OrderDataService
- [ ] PositionDataService
- [ ] 备份服务

### Phase 4: 优化 (1 周)

- [ ] 批量写入优化
- [ ] 索引优化
- [ ] 查询优化
- [ ] 缓存层
