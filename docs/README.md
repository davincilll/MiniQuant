# MiniQuant 功能文档

> 加密货币量化交易框架 - 基于 Gateway 抽象层的模块化设计

## 核心设计

### Gateway 抽象层

MiniQuant 的核心设计理念是通过 **DataGateway** 和 **TradeGateway** 抽象层解耦数据源与交易执行：

```
┌─────────────────────────────────────────────────────────────┐
│                     Strategy Layer                           │
│         (策略代码完全不感知数据来源和交易执行方式)            │
└───────────────────────┬─────────────────────────────────────┘
                        │
          ┌─────────────┴─────────────┐
          │                           │
          ▼                           ▼
┌─────────────────────┐   ┌─────────────────────┐
│    DataGateway      │   │    TradeGateway     │
│  ┌───────────────┐  │   │  ┌───────────────┐  │
│  │ Live          │  │   │  │ Live          │  │
│  │ Backtest      │  │   │  │ Backtest      │  │
│  │ Paper         │  │   │  │ Paper         │  │
│  │ File          │  │   │  │ Mock          │  │
│  │ Mock          │  │   │  └───────────────┘  │
│  └───────────────┘  │   └─────────────────────┘
└─────────────────────┘
```

**优势**:
- 策略代码 100% 复用（回测/模拟/实盘完全一致）
- 灵活组合不同数据源和交易执行方式
- 易于测试和扩展

## 文档索引

| 模块 | 文档 | 说明 |
|------|------|------|
| 整体架构 | [architecture.md](./architecture.md) | **Gateway 抽象层**、模块划分 |
| Gateway 实现 | [gateway.md](./gateway.md) | DataGateway/TradeGateway 接口与实现 |
| **持久化层** | **[persistence.md](./persistence.md)** | **JPA + SQLite 完体设计** |
| 数据管道 | [data-pipeline.md](./data-pipeline.md) | 数据采集、清洗、XChange 集成 |
| 策略引擎 | [strategy-engine.md](./strategy-engine.md) | 策略生命周期、指标库、组合模式 |
| 回测系统 | [backtesting.md](./backtesting.md) | 回测引擎、滑点模型、绩效指标 |
| 执行引擎 | [execution-engine.md](./execution-engine.md) | 订单管理、智能路由、状态机 |
| 风控模块 | [risk-management.md](./risk-management.md) | 安全检查、仓位控制、止损止盈 |
| 参数优化 | [optimization.md](./optimization.md) | **Optuna 桥接**、参数空间定义 |
| 分析报表 | [analytics.md](./analytics.md) | 绩效分析、可视化、报告生成 |

## 核心设计原则

1. **模块化**: 各模块独立可测试，通过接口解耦
2. **事件驱动**: 统一的事件总线，支持实时与回测一致性
3. **类型安全**: Kotlin 强类型约束，避免运行时错误
4. **可扩展**: 策略、指标、数据源均可插件化扩展

## 技术栈

### 核心框架

| 组件 | 技术 | 说明 |
|------|------|------|
| **语言** | Kotlin 2.2+ | 主开发语言 |
| **框架** | Spring Boot 4.x | 应用框架 |
| **持久化** | **Spring Data JPA + SQLite** | **ORM 框架 + 嵌入式数据库** |
| **Gateway 层** | DataGateway + TradeGateway | 核心抽象层 |

### 交易所集成

| 组件 | 技术 | 说明 |
|------|------|------|
| **交易所 SDK** | [XChange](https://github.com/knowm/XChange) 5.2+ | 统一 API，支持 60+ 交易所 |
| **WebSocket** | XChange-stream | 实时数据流 |

### 优化与分析

| 组件 | 技术 | 说明 |
|------|------|------|
| **参数优化** | [Optuna](https://optuna.org/) (Python) | 超参数优化框架 |
| **指标计算** | 自研 | Kotlin 实现 |
| **可视化** | 自研 / Plotly | 可选扩展 |

### 为什么选择 SQLite?

| 特性 | SQLite | 传统数据库 |
|------|--------|----------|
| 部署复杂度 | **零配置** | 需要安装配置服务 |
| 便携性 | **单文件** | 需要导出/导入 |
| 资源占用 | **极低** | 较高 |
| 适用场景 | **本地回测、单机策略** | 多用户、高并发 |

## Maven 依赖

```xml
<!-- XChange 核心库 -->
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

<!-- WebSocket 流式数据支持 -->
<dependency>
    <groupId>info.bitrich.xchange-stream</groupId>
    <artifactId>xchange-stream-binance</artifactId>
    <version>5.2.0</version>
</dependency>
```

## 快速开始

```bash
# 构建项目
./mvnw clean package

# 运行回测示例
java -jar target/MiniQuant-0.0.1-SNAPSHOT.jar --mode=backtest
```

## 参考框架

| 框架 | 语言 | 特点 |
|------|------|------|
| [Hummingbot](https://github.com/hummingbot/hummingbot) | Python | 做市商专用，V2 架构解耦策略与执行 |
| [Freqtrade](https://github.com/freqtrade/freqtrade) | Python | 插件化策略，Hyperopt 参数优化 |
| [NautilusTrader](https://github.com/nautechsystems/nautilus_trader) | Python/Rust | 高性能事件驱动，生产级 |
| [QuantConnect LEAN](https://github.com/QuantConnect/Lean) | C# | 多资产支持，回测保真度高 |
