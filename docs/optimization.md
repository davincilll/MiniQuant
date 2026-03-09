# 参数优化模块 (Optimization)

## 概述

参数优化模块通过与 **[Optuna](https://optuna.org/)** 桥接实现策略参数寻优。Optuna 是一个功能强大的开源超参数优化框架，支持多种采样算法、剪枝策略和分布式优化。

**为什么不自己实现?**
- Optuna 是成熟的开源框架，持续维护
- 支持多种先进算法 (TPE, CMA-ES, Grid, Random)
- 内置剪枝功能 (Median Pruner, Percentile Pruner 等)
- 支持分布式优化
- 丰富的可视化工具

## 架构设计

```
┌─────────────────────────────────────────────────────────────┐
│                      Optuna Server                          │
│  ┌───────────┐  ┌───────────┐  ┌─────────────────────┐   │
│  │  Sampler   │  │  Pruner   │  │  Study Dashboard   │   │
│  │ (TPE/CMA) │  │ (Median)  │  │   (Visualization)   │   │
│  └───────────┘  └───────────┘  └─────────────────────┘   │
└─────────────────────────────────────────────────────────────┘
                          │
                          │ HTTP/gRPC
                          ▼
┌─────────────────────────────────────────────────────────────┐
│                     MiniQuant Server                         │
│  ┌───────────────────────────────────────────────────────┐ │
│  │                  Optimization API                       │ │
│  │  POST /optuna/trial       → 创建 Trial                │ │
│  │  POST /optuna/evaluate    → 运行回测并返回指标       │ │
│  │  GET  /optuna/params      → 获取参数空间定义         │ │
│  └───────────────────────────────────────────────────────┘ │
│                          │                                  │
│                          ▼                                  │
│  ┌───────────────────────────────────────────────────────┐ │
│  │                  Backtest Engine                        │ │
│  └───────────────────────────────────────────────────────┘ │
└─────────────────────────────────────────────────────────────┘
```

## 功能清单

### 1. Optuna 集成方式

#### 1.1 集成模式

MiniQuant 提供两种与 Optuna 的集成方式:

| 模式 | 说明 | 适用场景 |
|------|------|----------|
| **REST API** | MiniQuant 作为 Optuna 的 Study Server | 推荐，Optuna 主导优化流程 |
| **gRPC** | 高性能双向通信 | 大规模分布式优化 |

#### 1.2 REST API 接口

```kotlin
/**
 * Optuna 集成 REST API
 */
@RestController
@RequestMapping("/api/v1/optuna")
class OptunaController(
    private val optunaBridge: OptunaBridge,
    private val backtestEngine: BacktestEngine
) {
    
    /**
     * 获取参数空间定义
     * Optuna 调用此接口了解可优化参数
     */
    @GetMapping("/search-space")
    fun getSearchSpace(
        @RequestParam strategyType: String
    ): SearchSpaceResponse {
        return optunaBridge.getSearchSpace(strategyType)
    }
    
    /**
     * 创建新的 Trial
     * Optuna 请求开始一次新的评估
     */
    @PostMapping("/trial/create")
    fun createTrial(
        @RequestBody request: CreateTrialRequest
    ): TrialResponse {
        val trialId = optunaBridge.createTrial(request.studyName)
        return TrialResponse(trialId = trialId)
    }
    
    /**
     * 评估 Trial
     * 核心接口: 运行回测并返回目标值
     */
    @PostMapping("/trial/evaluate")
    suspend fun evaluateTrial(
        @RequestBody request: EvaluateTrialRequest
    ): EvaluateTrialResponse {
        // 1. 解析参数
        val params = request.params
        
        // 2. 构建回测配置
        val backtestConfig = optunaBridge.buildBacktestConfig(
            request.strategyType,
            params
        )
        
        // 3. 运行回测
        val result = backtestEngine.run(backtestConfig)
        
        // 4. 提取目标值
        val objectiveValue = optunaBridge.extractObjective(
            result,
            request.objective
        )
        
        // 5. 返回结果
        return EvaluateTrialResponse(
            trialId = request.trialId,
            value = objectiveValue,
            metrics = mapOf(
                "sharpe_ratio" to result.metrics.sharpeRatio,
                "max_drawdown" to result.metrics.maxDrawdown,
                "total_return" to result.metrics.totalReturn
            )
        )
    }
    
    /**
     * 报告 Trial 状态
     * 用于剪枝: 报告中间结果
     */
    @PostMapping("/trial/report")
    fun reportTrial(
        @RequestBody request: ReportTrialRequest
    ): ReportTrialResponse {
        val shouldPrune = optunaBridge.shouldPrune(
            request.trialId,
            request.step,
            request.intermediateValue
        )
        return ReportTrialResponse(shouldPrune = shouldPrune)
    }
    
    /**
     * 获取最佳参数
     */
    @GetMapping("/study/{studyName}/best-params")
    fun getBestParams(
        @PathVariable studyName: String
    ): BestParamsResponse {
        return optunaBridge.getBestParams(studyName)
    }
}
```

#### 1.3 数据模型

```kotlin
/**
 * 参数空间定义
 */
data class SearchSpaceResponse(
    val params: List<ParamDefinition>
)

data class ParamDefinition(
    val name: String,
    val type: ParamType,
    val defaultValue: Any,
    val constraints: Map<String, Any>  // min, max, choices, etc.
)

enum class ParamType {
    INT,        // 整数
    FLOAT,      // 浮点数
    CATEGORICAL, // 分类
    BOOLEAN     // 布尔
}

/**
 * Trial 请求/响应
 */
data class CreateTrialRequest(
    val studyName: String
)

data class TrialResponse(
    val trialId: String
)

data class EvaluateTrialRequest(
    val trialId: String,
    val studyName: String,
    val strategyType: String,
    val params: Map<String, Any>,
    val objective: ObjectiveType = ObjectiveType.SHARPE_RATIO,
    val backtestConfig: BacktestConfigSummary
)

data class EvaluateTrialResponse(
    val trialId: String,
    val value: Double,
    val metrics: Map<String, Double>
)

enum class ObjectiveType {
    SHARPE_RATIO,
    SORTINO_RATIO,
    CALMAR_RATIO,
    TOTAL_RETURN,
    CUSTOM  // 用户自定义
}

data class BacktestConfigSummary(
    val startDate: LocalDate,
    val endDate: LocalDate,
    val initialCapital: BigDecimal,
    val symbols: List<String>
)

/**
 * 最佳参数
 */
data class BestParamsResponse(
    val studyName: String,
    val bestParams: Map<String, Any>,
    val bestValue: Double,
    val nTrials: Int
)
```

---

### 2. 参数空间定义

#### 2.1 策略参数注册

```kotlin
/**
 * 策略参数空间定义
 * 对应 Optuna 的 suggest_* 方法
 */
interface StrategyParamSpace {
    /**
     * 定义策略的可优化参数
     */
    fun defineParams(searchSpace: SearchSpaceBuilder)
}

/**
 * 参数空间构建器
 */
class SearchSpaceBuilder {
    private val params = mutableListOf<ParamDefinition>()
    
    /**
     * 整数参数 (对应 optuna.suggest_int)
     */
    fun int(
        name: String,
        defaultValue: Int,
        min: Int,
        max: Int,
        step: Int = 1
    ): SearchSpaceBuilder {
        params.add(
            ParamDefinition(
                name = name,
                type = ParamType.INT,
                defaultValue = defaultValue,
                constraints = mapOf(
                    "min" to min,
                    "max" to max,
                    "step" to step
                )
            )
        )
        return this
    }
    
    /**
     * 浮点数参数 (对应 optuna.suggest_float)
     */
    fun float(
        name: String,
        defaultValue: Double,
        min: Double,
        max: Double,
        log: Boolean = false  // 对数尺度
    ): SearchSpaceBuilder {
        params.add(
            ParamDefinition(
                name = name,
                type = ParamType.FLOAT,
                defaultValue = defaultValue,
                constraints = mapOf(
                    "min" to min,
                    "max" to max,
                    "log" to log
                )
            )
        )
        return this
    }
    
    /**
     * 分类参数 (对应 optuna.suggest_categorical)
     */
    fun <T> categorical(
        name: String,
        defaultValue: T,
        choices: List<T>
    ): SearchSpaceBuilder {
        params.add(
            ParamDefinition(
                name = name,
                type = ParamType.CATEGORICAL,
                defaultValue = defaultValue as Any,
                constraints = mapOf("choices" to choices)
            )
        )
        return this
    }
    
    /**
     * 布尔参数 (对应 optuna.suggest_categorical with [True, False])
     */
    fun boolean(
        name: String,
        defaultValue: Boolean
    ): SearchSpaceBuilder {
        return categorical(name, defaultValue, listOf(true, false))
    }
    
    fun build(): List<ParamDefinition> = params.toList()
}
```

#### 2.2 策略参数示例

```kotlin
/**
 * 双均线策略参数空间
 */
class DualMAStrategyParamSpace : StrategyParamSpace {
    
    override fun defineParams(builder: SearchSpaceBuilder) {
        builder
            .int("fastPeriod", defaultValue = 10, min = 5, max = 50)
            .int("slowPeriod", defaultValue = 30, min = 20, max = 100)
            .float("stopLoss", defaultValue = 0.02, min = 0.01, max = 0.10)
            .float("takeProfit", defaultValue = 0.05, min = 0.02, max = 0.20)
            .boolean("useTrailingStop", defaultValue = true)
            .categorical("maType", defaultValue = "EMA", choices = listOf("SMA", "EMA", "WMA"))
    }
}

/**
 * 网格策略参数空间
 */
class GridStrategyParamSpace : StrategyParamSpace {
    
    override fun defineParams(builder: SearchSpaceBuilder) {
        builder
            .int("gridLevels", defaultValue = 10, min = 5, max = 30)
            .float("gridSpacing", defaultValue = 0.005, min = 0.001, max = 0.02, log = true)
            .float("orderSize", defaultValue = 0.1, min = 0.01, max = 1.0)
            .float("rebalanceThreshold", defaultValue = 0.01, min = 0.005, max = 0.05)
    }
}
```

---

### 3. Optuna Bridge 实现

#### 3.1 核心桥接类
```kotlin
/**
 * Optuna 桥接服务
 * 负责与 Optuna 服务器的通信
 */
@Service
class OptunaBridge(
    private val strategyRegistry: StrategyRegistry,
    private val backtestConfigBuilder: BacktestConfigBuilder
) {
    
    private val trialCache = ConcurrentHashMap<String, TrialContext>()
    
    /**
     * 获取策略的参数空间
     */
    fun getSearchSpace(strategyType: String): SearchSpaceResponse {
        val paramSpace = strategyRegistry.getParamSpace(strategyType)
        val builder = SearchSpaceBuilder()
        paramSpace.defineParams(builder)
        
        return SearchSpaceResponse(params = builder.build())
    }
    
    /**
     * 创建新的 Trial
     */
    fun createTrial(studyName: String): String {
        val trialId = UUID.randomUUID().toString()
        trialCache[trialId] = TrialContext(
            trialId = trialId,
            studyName = studyName,
            createdAt = Instant.now()
        )
        return trialId
    }
    
    /**
     * 构建回测配置
     */
    fun buildBacktestConfig(
        strategyType: String,
        params: Map<String, Any>
    ): BacktestConfig {
        return backtestConfigBuilder.build(strategyType, params)
    }
    
    /**
     * 从回测结果提取目标值
     */
    fun extractObjective(
        result: BacktestResult,
        objective: ObjectiveType
    ): Double {
        return when (objective) {
            ObjectiveType.SHARPE_RATIO -> result.metrics.sharpeRatio
            ObjectiveType.SORTINO_RATIO -> result.metrics.sortinoRatio
            ObjectiveType.CALMAR_RATIO -> result.metrics.calmarRatio
            ObjectiveType.TOTAL_RETURN -> result.metrics.totalReturn
            ObjectiveType.CUSTOM -> {
                // 自定义目标函数
                // 可以是多个指标的组合
                result.metrics.sharpeRatio - 0.5 * result.metrics.maxDrawdown
            }
        }
    }
    
    /**
     * 判断是否应该剪枝
     * 基于中间结果
     */
    fun shouldPrune(
        trialId: String,
        step: Int,
        intermediateValue: Double
    ): Boolean {
        // 这里实现剪枝逻辑
        // 实际剪枝决策由 Optuna 服务器做出
        // 此方法仅供参考
        return false
    }
    
    /**
     * 获取最佳参数
     */
    fun getBestParams(studyName: String): BestParamsResponse {
        // 从 Optuna 服务器获取
        // 这里需要调用 Optuna 的 API
        TODO("Implement Optuna API call")
    }
}

data class TrialContext(
    val trialId: String,
    val studyName: String,
    val createdAt: Instant
)
```

---

### 4. Optuna 客户端脚本
#### 4.1 Python 客户端示例
```python
"""
Optuna 优化脚本
运行此脚本启动优化过程
"""
import optuna
import requests

# MiniQuant API 配置
MINIQUANT_API = "http://localhost:8080/api/v1/optuna"
STUDY_NAME = "dual_ma_optimization"

class MiniQuantSampler:
    """MiniQuant Study Sampler"""
    
    def __init__(self, strategy_type: str, backtest_config: dict):
        self.strategy_type = strategy_type
        self.backtest_config = backtest_config
        
        # 获取参数空间
        response = requests.get(
            f"{MINIQUANT_API}/search-space",
            params={"strategyType": strategy_type}
        )
        self.search_space = response.json()["params"]
    
    def suggest_params(self, trial: optuna.Trial) -> dict:
        """根据参数空间生成参数"""
        params = {}
        
        for param_def in self.search_space:
            name = param_def["name"]
            param_type = param_def["type"]
            constraints = param_def["constraints"]
            
            if param_type == "INT":
                params[name] = trial.suggest_int(
                    name,
                    constraints["min"],
                    constraints["max"],
                    step=constraints.get("step", 1)
                )
            elif param_type == "FLOAT":
                params[name] = trial.suggest_float(
                    name,
                    constraints["min"],
                    constraints["max"],
                    log=constraints.get("log", False)
                )
            elif param_type == "CATEGORICAL":
                params[name] = trial.suggest_categorical(
                    name,
                    constraints["choices"]
                )
            elif param_type == "BOOLEAN":
                params[name] = trial.suggest_categorical(
                    name,
                    [True, False]
                )
        
        return params
    
    def evaluate(self, trial: optuna.Trial, params: dict) -> float:
        """调用 MiniQuant API 评估参数"""
        response = requests.post(
            f"{MINIQUANT_API}/trial/evaluate",
            json={
                "trialId": trial.number,
                "studyName": STUDY_NAME,
                "strategyType": self.strategy_type,
                "params": params,
                "objective": "SHARPE_RATIO",
                "backtestConfig": self.backtest_config
            }
        )
        
        result = response.json()
        return result["value"]

def objective(trial: optuna.Trial) -> float:
    """Optuna 目标函数"""
    sampler = MiniQuantSampler(
        strategy_type="DualMAStrategy",
        backtest_config={
            "startDate": "2022-01-01",
            "endDate": "2023-12-31",
            "initialCapital": 10000,
            "symbols": ["BTCUSDT"]
        }
    )
    
    # 生成参数
    params = sampler.suggest_params(trial)
    
    # 评估
    value = sampler.evaluate(trial, params)
    
    return value

def run_optimization():
    """运行优化"""
    # 创建 Study
    study = optuna.create_study(
        study_name=STUDY_NAME,
        direction="maximize",  # 最大化夏普比率
        sampler=optuna.samplers.TPESampler(seed=42),
        pruner=optuna.pruners.MedianPruner()
    )
    
    # 运行优化
    study.optimize(
        objective,
        n_trials=100,
        timeout=3600,  # 1小时超时
        n_jobs=4  # 并行 4 个 Trial
    )
    
    # 输出结果
    print("Best params:", study.best_params)
    print("Best value:", study.best_value)
    print("Best trial:", study.best_trial)
    
    # 可视化
    fig = optuna.visualization.plot_optimization_history(study)
    fig.show()
    
    fig = optuna.visualization.plot_param_importances(study)
    fig.show()
    
    return study

if __name__ == "__main__":
    run_optimization()
```

#### 4.2 高级功能示例

```python
"""
高级 Optuna 功能示例
"""
import optuna
from optuna.integration import PyTorchLightningPruningCallback

class AdvancedOptimization:
    
    def __init__(self, study_name: str):
        self.study_name = study_name
    
    def run_with_pruning(self):
        """带剪枝的优化"""
        study = optuna.create_study(
            study_name=self.study_name,
            direction="maximize",
            sampler=optuna.samplers.TPESampler(),
            pruner=optuna.pruners.PercentilePruner(
                percentile=25.0,  # 剪掉最差的 25%
                n_startup_trials=10,
                n_warmup_steps=5
            )
        )
        
        study.optimize(
            self.objective_with_pruning,
            n_trials=100
        )
        
        return study
    
    def objective_with_pruning(self, trial: optuna.Trial) -> float:
        """支持剪枝的目标函数"""
        # ... 生成参数 ...
        
        # 分阶段评估 (用于剪枝)
        total_steps = 10
        for step in range(total_steps):
            # 运行部分回测
            intermediate_value = self.run_partial_backtest(trial, step)
            
            # 报告中间结果
            trial.report(intermediate_value, step)
            
            # 检查是否应该剪枝
            if trial.should_prune():
                raise optuna.TrialPruned()
        
        # 运行完整回测
        return self.run_full_backtest(trial)
    
    def run_distributed_optimization(self):
        """分布式优化"""
        # 使用 MySQL/PostgreSQL 作为存储后端
        storage = "postgresql://user:pass@localhost/optuna"
        
        study = optuna.create_study(
            study_name=self.study_name,
            storage=storage,
            direction="maximize",
            load_if_exists=True
        )
        
        # 可以在多个进程/机器上运行
        study.optimize(
            self.objective,
            n_trials=100
        )
        
        return study
    
    def run_multi_objective(self):
        """多目标优化"""
        # 同时优化夏普比率和最大回撤
        study = optuna.create_study(
            study_name=f"{self.study_name}_multi",
            directions=["maximize", "minimize"]  # 最大化夏普, 最小化回撤
        )
        
        study.optimize(
            self.multi_objective_func,
            n_trials=100
        )
        
        # 获取帕累托前沿
        pareto_front = study.best_trials
        
        return study, pareto_front
    
    def multi_objective_func(self, trial: optuna.Trial) -> tuple:
        """多目标函数"""
        # ... 运行回测 ...
        
        sharpe = result["metrics"]["sharpeRatio"]
        max_drawdown = result["metrics"]["maxDrawdown"]
        
        return sharpe, max_drawdown
```

---

### 5. 配置与部署
#### 5.1 Maven 依赖
```xml
<!-- Optuna 客户端不需要 Java 依赖 -->
<!-- Python 端需要安装 -->
<!-- pip install optuna optuna-integration requests -->
```

#### 5.2 配置文件

```yaml
# application.yml
miniquant:
  optimization:
    # Optuna 集成配置
    optuna:
      enabled: true
      
      # MiniQuant 作为 Study Server 的配置
      server:
        host: 0.0.0.0
        port: 8080
      
      # 或者连接外部 Optuna 服务器
      client:
        url: http://optuna-server:8080
      
    # 回测配置
    backtest:
      default-initial-capital: 10000
      default-fee-rate: 0.001
      default-slippage: 0.0005
    
    # 优化目标配置
    objectives:
      - name: sharpe_ratio
        direction: maximize
        weight: 1.0
      - name: max_drawdown
        direction: minimize
        weight: 0.5
```

#### 5.3 Docker Compose 部署

```yaml
# docker-compose.yml
version: '3.8'

services:
  miniquant:
    build: .
    ports:
      - "8080:8080"
    environment:
      - SPRING_PROFILES_ACTIVE=optuna
    depends_on:
      - timescaledb
  
  # Optuna Dashboard (可选，用于可视化)
  optuna-dashboard:
    image: optuna/optuna-dashboard:latest
    ports:
      - "8081:8080"
    environment:
      - OPTUNA_DASHBOARD_STORAGE=postgresql://user:pass@timescaledb:5432/optuna
    depends_on:
      - timescaledb
  
  timescaledb:
    image: timescale/timescaledb:latest-pg14
    ports:
      - "5432:5432"
    environment:
      - POSTGRES_USER=user
      - POSTGRES_PASSWORD=pass
      - POSTGRES_DB=optuna
```

---

## 实现计划

### Phase 1: API 框架 (1 周)
- [ ] Optuna REST API 接口定义
- [ ] SearchSpaceBuilder 参数空间构建器
- [ ] 策略参数空间注册机制
- [ ] 基础 API 实现

### Phase 2: 桥接实现 (1 周)
- [ ] OptunaBridge 核心实现
- [ ] 目标函数提取器
- [ ] Trial 状态管理
- [ ] 回测配置构建器

### Phase 3: Python 客户端 (1 周)
- [ ] Optuna 优化脚本模板
- [ ] MiniQuantSampler 实现
- [ ] 剪枝支持
- [ ] 多目标优化支持

### Phase 4: 高级功能 (1 周)
- [ ] 分布式优化支持
- [ ] Walk-Forward Analysis 桥接
- [ ] Optuna Dashboard 集成
- [ ] 可视化报告生成

---

## 使用流程

1. **定义策略参数空间**:
   ```kotlin
   class MyStrategyParamSpace : StrategyParamSpace {
       override fun defineParams(builder: SearchSpaceBuilder) {
           builder
               .int("period", 20, min = 5, max = 50)
               .float("threshold", 0.02, min = 0.01, max = 0.1)
       }
   }
   ```

2. **注册策略**:
   ```kotlin
   strategyRegistry.register("MyStrategy", MyStrategyParamSpace())
   ```

3. **启动 MiniQuant 服务**:
   ```bash
   java -jar miniquant.jar --spring.profiles.active=optuna
   ```

4. **运行 Optuna 优化**:
   ```bash
   python optimize.py
   ```

5. **查看结果**:
   - 通过 Optuna Dashboard 查看优化进度
   - 通过 MiniQuant API 获取最佳参数

---

## 参考资料

- [Optuna 官方文档](https://optuna.readthedocs.io/)
- [Optuna GitHub](https://github.com/optuna/optuna)
- [Optuna Dashboard](https://github.com/optuna/optuna-dashboard)
- [Optuna 采样器](https://optuna.readthedocs.io/en/stable/reference/samplers.html)
- [Optuna 剪枝器](https://optuna.readthedocs.io/en/stable/reference/pruners.html)
- [分布式优化](https://optuna.readthedocs.io/en/stable/tutorial/20_recipes/001_distributed.html)
