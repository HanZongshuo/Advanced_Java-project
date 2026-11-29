# MIA Parking

机场停车场模拟课程项目。程序根据 XML 生成机场布局，在 MySQL 中保存停车状态和虚拟事件，通过 JavaFX 展示车辆入场、分配车位、停入、驶离车位和出场的完整过程。

## 当前进度

| 模块 | 进度 |
| --- | --- |
| 机场布局 | 已实现 XML 校验和确定性生成。MIA 有 4 座航站楼、10,000 个车位，HIA 有 3 座航站楼、1,000 个车位。支持通过配置文件添加机场。 |
| 模拟数据 | 已实现跨机场共享的 50,010 名虚构用户、55,011 辆车、20,008 条订阅和 19,216 条航班模板。航站楼在使用当前机场布局时确定。 |
| 停车模拟 | 已实现身份和订阅资格验证、车辆尺寸与设施筛选。按步行距离、周边拥堵和车位匹配程度加权分配，并模拟车位释放和出口通行。停车时长按虚拟停入和驶离时间计算。 |
| 数据与恢复 | 已实现虚拟时钟、航班和车辆快照、停车会话及持久化事件队列。在隔离 MySQL 中验证过 JVM 强制终止后续跑及 MySQL 进程重启后的恢复。 |
| JavaFX 界面 | 已实现全场、区域和分类占用率、车道拥堵、预警与限入、车位详情、离场车辆、播放暂停、调速、单步、只读历史回放及停车账单查询。 |
| 费用与账单（第一阶段） | 已实现可配置演示费率、用户优惠、包月覆盖判断及账单持久化。账单与驶离事件同事务提交，支持重复调用、并发出账和恢复。已接入英文 JavaFX Bills 页面，支持搜索、类别与结算方式筛选、分页、费用汇总和单张账单明细；另提供独立演示与只读命令行查询。支付、扣款和月结执行待开发。 |
| 后续工作 | 接入违规停车、停车超时和设备故障的具体触发规则及通知。审校演示费率，开发支付、月结扣款、结算后放行及更长时间的高负载测试。 |

## 运行环境

- JDK 21
- Maven 3.x，或 IntelliJ IDEA 的内置 Maven
- MySQL 8.4，已启动并可通过 TCP 访问
- 使用 JavaFX 桌面界面需要图形环境

### 启动方式选择

| 使用场景 | 启动方式 | 前置条件 |
| --- | --- | --- |
| 本机已准备好项目专属运行环境 | `run-local.cmd` | 已存在 `.local` 中的 MySQL 运行程序、JavaFX/JDBC 依赖和本机配置，且 JDK 命令可用 |
| 队友首次从 GitHub 克隆，或在另一台电脑部署 | 按下文第1～3节配置后，用 IntelliJ 或 `mvn clean javafx:run` 启动 | JDK 21、Maven 3.x、已启动的 MySQL 8.4，以及本机数据库和应用账号 |

### 已准备好环境的这台 Windows 电脑

本地运行环境现已放在项目自己的 `.local` 目录，使用 MySQL 8.4.13（官方8.4.13.1分发包）、HIA示例机场和项目专属端口，默认 `33308`。
双击项目根目录的 `run-local.cmd`，或在 PowerShell 中运行：

```powershell
.\run-local.cmd
```

它会启动专属数据库、编译项目并打开原有 JavaFX 窗口。数据库文件、运行依赖、日志及本地连接配置都在被 Git 忽略的 `.local` 中；应用密码随机生成并使用当前 Windows 用户的保护机制保存。
没有安装系统服务，也没有覆盖原来的 MySQL；原 `airports.properties` 保留，通过本地资源覆盖文件连接这个专属实例。
应用按 Java 21 目标编译，本机实际运行使用已有 JDK 25。第一次启动会导入示例用户、订阅及航班，后续启动保留数据并继续已有进度。

关闭界面后，如需停止后台数据库，可运行 `stop-local.cmd`。关闭数据库不会删除数据。
启动错误见 `.local/logs`，最近一次程序日志路径记录在 `.local/latest-logs.json`。
`run-local.cmd` 会使用已准备好的依赖启动程序，**不会自动下载 MySQL、JavaFX 或 JDBC 驱动**。`.local` 不随 Git 提交，因此队友仅克隆源码后不能直接依赖此脚本启动。
本地凭据和数据库目录不应作为源码提交或直接拷贝给其他 Windows 用户；账号密码的保护数据与当前 Windows 用户绑定。

### 队友首次从 GitHub 部署

在用于存放项目的目录克隆仓库，然后进入项目根目录。已有仓库的队友先获取并切换到包含本次 Bills 功能的分支，再执行下面的部署步骤。

```bash
git clone https://github.com/HanZongshuo/Advanced_Java-project.git
cd Advanced_Java-project
```

仓库提供源码、费率配置、建表与模拟数据 SQL，以及 Maven 依赖声明。队友在自己的电脑上准备 JDK 21、Maven 3.x 和 MySQL 8.4，然后依次：

1. 按第1节创建数据库、导入示例数据并授权应用账号。
2. 按第2节配置本机 MySQL 地址、端口及 `MIA_DB_USER` / `MIA_DB_PASSWORD`。
3. 按第3节通过 IntelliJ 或 Maven 启动；Maven 按 `pom.xml` 下载 JavaFX 和 JDBC 依赖。
4. 点击 **Bills** 查看账单。新数据库初次启动时没有已出账单，使用 **Play / Step** 推进模拟，车辆驶离车位后自动生成账单。

每台电脑使用自己的 MySQL 账号和密码。本机的已有模拟进度与账单保存在 `.local/mysql/data`，不会随 GitHub 源码同步。

## 1. 创建数据库、导入数据并授权

在项目根目录打开终端，用 MySQL 管理员账号登录。macOS 使用官方安装包、且 `mysql` 未加入 PATH 时，可用 `/usr/local/mysql/bin/mysql -u root -p`。

```bash
mysql -u root -p
```

下列语句在 **`mysql>`** 提示符下执行。首次创建应用账号时，先将 `REPLACE_WITH_YOUR_PASSWORD` 换成你自己设置的密码。已有的 `mia_app` 账号继续使用它原来的密码。

```sql
CREATE DATABASE IF NOT EXISTS mia_parking CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE DATABASE IF NOT EXISTS harbor_parking CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE DATABASE IF NOT EXISTS parking_simulation CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE USER IF NOT EXISTS 'mia_app'@'127.0.0.1'
  IDENTIFIED BY 'REPLACE_WITH_YOUR_PASSWORD';

GRANT SELECT, INSERT, UPDATE, CREATE, REFERENCES ON mia_parking.* TO 'mia_app'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, CREATE, REFERENCES ON harbor_parking.* TO 'mia_app'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, CREATE, REFERENCES ON parking_simulation.* TO 'mia_app'@'127.0.0.1';

SOURCE src/main/resources/parking-users.sql
SOURCE src/main/resources/parking-flights.sql

GRANT SELECT ON parking_users.* TO 'mia_app'@'127.0.0.1';
GRANT SELECT ON parking_flights.* TO 'mia_app'@'127.0.0.1';
```

两个 `SOURCE` 命令会创建并填充共享用户库和航班库，种子脚本可重复执行。应用首次启动时初始化所选机场的停车库，首次运行模拟时初始化 `parking_simulation` 中的表。五个数据库放在**同一台 MySQL 实例**上，车位状态和运行事件才能用同一个事务提交。

| 数据库 | 内容 |
| --- | --- |
| `mia_parking` / `harbor_parking` | 各机场的航站楼、区域、车道、车位、状态和步行距离 |
| `parking_users` | 共享的模拟用户、车牌和订阅 |
| `parking_flights` | 共享的虚构航班模板，预置时刻覆盖 2026 年 12 月 1–30 日，使用 UTC |
| `parking_simulation` | 各机场独立的运行批次、虚拟时钟、快照、停车会话、待执行事件和停车账单 |

## 2. 选择机场并配置连接

在 [`src/main/resources/airports.properties`](src/main/resources/airports.properties) 中设置 `activeAirport`。仓库中的初始值为 `HIA`。自定义机场也使用 XML 根元素的 `id`。

```properties
activeAirport=HIA

HIA.xml=harbor-airport.xml
HIA.jdbcUrl=jdbc:mysql://127.0.0.1:3306/harbor_parking

MIA.xml=mia-airport.xml
MIA.jdbcUrl=jdbc:mysql://127.0.0.1:3306/mia_parking
```

在 IntelliJ 中以 Maven 项目打开仓库，选择 JDK 21，重新加载 Maven。为主类 `org.example.Main` 建立 **Application** 运行配置，设置以下环境变量：

| 变量 | 值 |
| --- | --- |
| `MIA_DB_USER` | `mia_app` |
| `MIA_DB_PASSWORD` | 创建 `mia_app` 时设置的密码 |

密码在本机运行配置或终端环境中填写。连接地址由所选机场的 `jdbcUrl` 提供；MySQL 使用不同端口时，修改该值。

## 3. 启动和试跑

### 打开桌面界面

完成第1～2节后，在 IntelliJ 运行 `org.example.Main`，将 **Program arguments** 留空。也可在项目根目录通过 Maven 启动。

Windows PowerShell：

```powershell
$taskDbCredential = Get-Credential -UserName 'mia_app' -Message 'Enter your local MySQL application password'
$env:MIA_DB_USER = $taskDbCredential.UserName
$env:MIA_DB_PASSWORD = $taskDbCredential.GetNetworkCredential().Password
mvn clean javafx:run
```

上面的密码提示中填写第1节创建应用账号时设置的密码。环境变量只用于当前 PowerShell 会话及其启动的程序。

Bash / Zsh：

```bash
export MIA_DB_USER=mia_app
printf 'MySQL password: '
read -rs MIA_DB_PASSWORD
printf '\n'
export MIA_DB_PASSWORD
mvn clean javafx:run
```

- **Overview** 查看航站楼、停车区、全场及分类占用率。区域预警和限入按已停入与已分配车位的合计比例计算，具体阈值来自机场数据。
- **Zone detail** 按区域、车道组或车位编号查看。灰色为空闲，闪烁绿为已分配，实心绿为已停入，黑色为不可用。点击车位可查看车辆、航班和订阅。
- **Live / Replay** 用 **Play**、**Pause**、**Step** 和 **Speed** 控制虚拟时间。车辆驶离车位后，车位释放，车辆沿示意环路驶向出口。回放可查看历史状态，**Return to live** 回到当前已提交进度。
- **Bills** 使用英文显示停车账单，支持搜索、筛选、分页、汇总和费用明细，操作见第4节。

### 批量推进事件

在 IntelliJ 的 **Program arguments** 填 `--simulate=1000`。程序会处理最多 1,000 个事件，终端会显示已提交的事件数和 UTC 虚拟时间。同一机场再次运行会继续已有批次。使用 `--simulate` 时，默认推进 200 个事件。

### 添加自己的机场

将 XML 放到 `src/main/resources`，格式参考 [HIA 示例](src/main/resources/harbor-airport.xml)。每区车位总数须能被 100 整除，以保持当前的精确车位比例。为新机场创建空库，并授予应用账号与 `harbor_parking` 相同的权限；随后加入 `<ID>.xml` 和 `<ID>.jdbcUrl`，把 `activeAirport` 指向新 ID。各机场可复用已有用户与航班模板。程序从已有机场数据库恢复布局和状态；测试改动后的布局时，使用新空库。

### 常见问题

- **Access denied** 时，核对运行配置里的 `MIA_DB_PASSWORD`，并确认授权账号是 `'mia_app'@'127.0.0.1'`。可用 `mysql --protocol=TCP -h 127.0.0.1 -u mia_app -p harbor_parking` 单独测试。
- **Unknown database** 时，核对 `jdbcUrl` 里的库名，并完成前面的建库步骤。
- **模拟报缺少用户或航班数据**时，确认两条 `SOURCE` 命令已执行成功，且应用账号拥有共享库的 `SELECT` 权限。
- **`run-local.cmd` 提示运行程序或依赖缺失**时，检查是否已准备该电脑的 `.local` 环境。首次克隆的队友按第1～3节使用 Maven / IntelliJ 部署；Maven 启动不依赖 `.local`。

## 4. 费用计算与账单：第一阶段

本阶段在 `org.example.billing` 中新增费用计算和账单功能，使用独立的 `BillingPanel` 展示账单。通过以下接入点连接原有模拟与界面：

- `SimulationRunner`：在事件事务开始前初始化独立账单表、加载费率并传入服务。
- `ParkingLifecycleSimulator`：车辆驶离车位后，使用原有连接和事务生成账单。
- `MysqlAirportRepository`：在后台线程使用只读事务查询当前机场的账单及汇总。
- `AirportDashboard`：新增 **Bills** 导航入口，复用原有后台线程和模拟刷新机制。

现有布局、分配算法、车位类型、事件类型和原有数据库表结构保持原样。JavaFX 界面新增独立账单页，原有页面保留。
新增表为 `parking_simulation.billing_invoice`，建表文件为 `src/main/resources/billing-schema.sql`。
原 README 的应用账号权限已包含该表初始化及使用所需的权限。

### 不连接数据库即可审校费率

Windows PowerShell 或命令提示符进入项目目录后运行：

```powershell
.\billing.cmd
```

需要 JDK 21 或更高版本。脚本直接使用 `javac/java`，不执行 `.ps1`，无需 Maven、JavaFX 或数据库即可查看费用样例。
界面和其他项目功能仍按前文的原有方式启动。本阶段没有增加支付按钮或修改出口放行条件。

### 在界面查看账单

按第3节通过 IntelliJ / Maven 启动，或在已准备好专属环境的本机运行 `run-local.cmd`，然后在顶部点击 **Bills**（账单页使用英文）：

- 列表显示当前机场已生成的账单，每页50条。点击一行，右侧展示实际停车时长、计费单位、原价、优惠、套餐覆盖及费率版本。
- 搜索框支持车牌片段；输入 `#93` 可精确查询第93号账单。可同时按用户类别和结算方式筛选，点击 **Reset** 恢复全部。
- 顶部汇总随筛选变化，统计全部匹配记录。不同币种分别显示，待人工确认的未知金额不计入停车费合计；这些金额不代表已收款。
- **Play / Step** 继续原有模拟，车辆驶离车位时自动出账，账单页随已提交的虚拟时间刷新。回放页仍只读，不产生账单。
- 当前采用演示费率，支付、扣款及月结尚未执行。升级前没有账单的历史离场记录不会自动补账。

此页使用纯 JavaFX 和 JDBC，查询限制在当前机场及其布局数据库，按页读取；所有数据库查询仍在原有后台线程执行。

### 演示费率与边界

费率文件为 `src/main/resources/billing-rates.properties`。**以下金额、CNY 币种、取整及封顶均为演示规则，非老师规定的单价。**

| 项目 | 演示规则 |
| --- | --- |
| 少于24小时 | 不足整小时向上取整；第1～2小时每小时10，第3～6小时每小时8，之后每小时5。封顶为首日费用。 |
| 24小时至不足7天 | 不足整天向上取整；第1天60，第2～3天每天50，第4天起每天45。封顶为一周费用。该规则明确覆盖原说明未给出的4～6天。 |
| 一周及以上 | 完整周数每周300，剩余时间按上面的小时/日规则计算。例如2周加2天为710。 |
| 零停车时长 | 停车费用为0，不因入口或出口行驶时间收费。 |
| 金额精度 | 使用 `BigDecimal`，优惠金额先按四舍五入保留两位小数，再从原价扣除。 |

用户规则按实际停车时长计算：

- 偶尔用户全价；有效普通订阅八折，失效订阅按全价数字支付处理。
- 已核验身份的机场员工停车严格少于24小时时五折，达到24小时后按全价；航空公司员工始终五折。
- 员工优惠依据已核验的员工身份类别，普通订阅及专业运输包月依据有效订阅快照。
- 有效专业运输包月在单次不超过24小时时覆盖本次停车费，覆盖金额与折扣分开记录。
- 未核验身份、无有效专业运输订阅或专业运输实际超过24小时，会生成 `REVIEW_REQUIRED` 记录。由于超限收费规则未确定，停车金额为 `NULL`，不冒充免费或擅自增加罚款。

账单中的 `DIGITAL_PAYMENT`、`AUTOMATIC_DEBIT`、`MONTHLY_ACCOUNT` 和 `SUBSCRIPTION_COVERED` 表示后续结算方式，**不表示已经完成支付、扣款或月结**。
本阶段计算停车费，不包含尚未接入的违规罚款、包月套餐购置费或真实支付。

每次修改费率应更新 `policy.id`。已开账单保存停车事实、费率版本及完整配置快照，不会被新配置重算。

### 在原有模拟中生成与查询账单

按前文启动更新后的原有模拟，车辆发生 `LEAVE_SPOT` 事件时自动生成账单：

```text
原有驶离事件 → 更新实际停车时长并释放车位 → 新增账单 → 同一事务提交
```

任何一步存储失败，账单、停车状态和事件处理结果一起回滚；以 `session_id` 为主键并锁定原停车记录，防止同一次停车重复出账。
升级前已经驶离车位的历史记录不会自动补账。已有批次中未来发生的驶离事件会正常出账。

Windows 独立查询使用已有 MySQL JDBC 驱动，通过环境变量提供驱动和账号：

```powershell
$env:MIA_JDBC_JAR = '你的 mysql-connector-j.jar 完整路径'
$env:MIA_DB_USER = 'mia_app'
# MIA_DB_PASSWORD 沿用本机已有的环境配置；IntelliJ 中的配置不会自动传给另开的 PowerShell。
.\billing.cmd --session=123
.\billing.cmd --run=1
```

默认连接 `airports.properties` 的当前机场，也可追加 `--jdbc=jdbc:mysql://127.0.0.1:3306/harbor_parking` 指定连接地址。
查询只读，不会创建账单或改变停车状态。按运行批次查询最多显示最近100张账单。

### 验证与限制

无需数据库的计算验收：

```powershell
.\billing-test.cmd
```

覆盖计费边界、所有用户类别、订阅失效、24小时限制、金额舍入、配置校验以及默认费率递增检查。
测试使用纯 Java 主方法；`mvn test` 不会自动执行这些独立验收入口。

MySQL 集成验收入口为 `org.example.simulation.BillingIntegrationTest`。必须使用独立测试实例，数据目录置于本项目 `target/mysql-billing-it/data`，并设置：

```powershell
$env:MIA_JDBC_JAR = '测试用 mysql-connector-j.jar 完整路径'
$env:MIA_BILLING_TEST_URL = 'jdbc:mysql://127.0.0.1:测试端口/?serverTimezone=UTC'
$env:MIA_BILLING_TEST_DATADIR = (Resolve-Path '.\target\mysql-billing-it\data').Path
# 可选：MIA_BILLING_TEST_USER / MIA_BILLING_TEST_PASSWORD；隔离测试实例默认使用 root 与空密码。
.\billing-test.cmd --mysql
```

测试会核对服务器的实际数据目录及测试标识，拒绝对未指定的实例或非测试模拟库运行。
它会在该独立实例中创建测试库，保留测试结果供核查。覆盖并发出账、重复调用、费率快照、失败回滚、JVM强制终止前后恢复、原模拟器1000个事件加200个续跑事件，以及界面查询的分页、筛选、时间截止、机场/数据库隔离和多币种汇总。

最新验证在 JDK 25 上以 Java 21 目标编译，使用独立 MySQL 8.4.13 和项目原定的 Connector/J 26.10.0，通过1020项计算检查和10组数据库集成场景。测试数据保留在被 Git 忽略的 `target/view-tests/target/mysql-billing-it/data`，测试服务器已停止。
本地 HIA JavaFX 窗口已运行并验证账单显示、查询及原有导航；项目运行数据库位于 `.local/mysql/data`，与测试实例分开。未修改原 `pom.xml` 的依赖。
