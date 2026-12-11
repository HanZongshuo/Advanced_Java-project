# MIA Parking

Airport parking management and event-driven simulation project using Java 21, JavaFX and MySQL. The default airport, Meridian International Airport (MIA), contains four terminals and 10,000 parking spaces.

### 1. Setup

Requirements: JDK 21, Maven 3.x (or IntelliJ IDEA's bundled Maven), MySQL 8.4 and a graphical desktop environment.

```bash
git clone https://github.com/HanZongshuo/Advanced_Java-project.git
cd Advanced_Java-project
mysql -u root -p
```

Run the following commands at the `mysql>` prompt from the project directory. Replace the password placeholder before creating the account. If the account already exists, use its existing password.

```sql
CREATE DATABASE IF NOT EXISTS mia_parking CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE DATABASE IF NOT EXISTS parking_simulation CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE USER IF NOT EXISTS 'mia_app'@'127.0.0.1' IDENTIFIED BY 'REPLACE_WITH_YOUR_PASSWORD';
GRANT SELECT, INSERT, UPDATE, CREATE, REFERENCES ON mia_parking.* TO 'mia_app'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, CREATE, REFERENCES ON parking_simulation.* TO 'mia_app'@'127.0.0.1';
SOURCE src/main/resources/parking-users.sql
SOURCE src/main/resources/parking-flights.sql
GRANT SELECT ON parking_users.* TO 'mia_app'@'127.0.0.1';
GRANT SELECT ON parking_flights.* TO 'mia_app'@'127.0.0.1';
```

Keep all four databases on the same MySQL instance. The seed scripts populate shared users, vehicles, subscriptions and flight templates. The application initializes the airport layout and simulation tables as needed.

Open `pom.xml` in IntelliJ IDEA, select JDK 21 and run `org.example.Main`. Leave **Program arguments** empty. In **Run → Edit Configurations**, set the environment variables:

| Variable | Value |
| --- | --- |
| `MIA_DB_USER` | `mia_app` |
| `MIA_DB_PASSWORD` | Your MySQL application password |
| `MIA_DB_URL` | Optional JDBC URL override |

If JavaFX has rendering problems, add `-Dprism.order=sw` to **VM options**. Do not commit your password.

Alternatively, in Bash or Zsh:

```bash
export MIA_DB_USER=mia_app
printf 'MySQL password: '
read -rs MIA_DB_PASSWORD
printf '\n'
export MIA_DB_PASSWORD
mvn clean javafx:run
```

For an existing database, if creating a new run fails because of the old unique `layout_run` index, check it as administrator:

```sql
SHOW INDEX FROM parking_simulation.sim_run WHERE Key_name='layout_run';
-- Run only if Non_unique = 0:
ALTER TABLE parking_simulation.sim_run
  DROP INDEX layout_run,
  ADD INDEX layout_run (layout_database, airport_id, run_id);
```

Airport connection settings are in [airports.properties](src/main/resources/airports.properties).

### 2. Using the dashboard

#### Overview

Shows the airport map, overall and regional occupancy, vehicle categories and security alerts. Regional load includes parked, assigned and reserved spaces. The configured warning and admission limits are 80% and 90% respectively.

#### User settings

Set the arrival interval, maximum concurrent vehicles, zone preferences, parking duration weights and probabilities of wrong parking, entry delay, exit delay and overstay. **Save settings** saves the configuration for the next run. **Start new run** creates a separate run without deleting previous runs.

#### Live / Replay

Use **Play**, **Pause**, **Step** and **Speed** to control virtual time. All event times use UTC. In **Replay**, select a previous run to inspect its history; use **Return to live** to resume the current view. Restarting the application can restore the latest persisted run.

#### Zone detail

Select a zone and lane group to inspect spaces and their occupancy. Hover over a space for vehicle and violation information; click it for details.

| Colour | Meaning |
| --- | --- |
| Grey | Available |
| Flashing green | Assigned / approaching |
| Green | Correctly parked |
| Light blue | Reserved |
| Red | Unauthorized parking |
| Orange | Overstay |
| Black | Unavailable |

To close a lane temporarily, select an individual lane, enter its reopening time in **Lane access**, then click **Close lane**. Existing vehicles may continue their journeys.

#### Gate

Inspect planned arrivals for the next 5, 15 or 30 minutes. Select a plate to view the user, vehicle dimensions, flight and assigned or suggested bay. The orange route represents driving and the green dashed route represents walking. G1/G2 are illustrative entrances.

Switch to **Departures** to inspect vehicles travelling to the exit, waiting for payment or already exited.

#### Bills

Invoices are generated when vehicles leave their spaces. Search by plate or invoice ID, select an invoice and click **Open payment / exit**.

In **Payment & gate**, select a digital method and `APPROVE`, then click **Pay digital balance**. Close the payment window and use **Play** or **Step** to process exit events. Paid invoices may leave the pending list; use **Settlement history** to inspect receipts. **Monthly ledger** and **Automatic collection** show staff accounts and collection tasks.

Subscription debits, staff monthly collection and digital payments are simulated. Unpaid required fees or fines prevent exit. Rates are configured in [billing-rates.properties](src/main/resources/billing-rates.properties). See [Automatic settlement](AUTOMATIC-SETTLEMENT.md).

#### Statistics

Select a run and zone, set the UTC date range (or use **Use run dates**), choose the occupancy and visit aggregation intervals, then generate the report. The tabs show occupancy history, daily/monthly terminal visits (including all-terminal totals) and average travel times. Visits count vehicles rather than passengers. Empty ranges may show zero or N/A. See [Statistics](STATISTICS.md).

#### Maintenance

Select a bay and camera or sensor, then use **Simulate fault** to create a fault. Use **Repair & self-test** to simulate repair; a failed test keeps the bay unavailable. After a successful test, use **Reopen bay** to restore allocation. See [Maintenance](MAINTENANCE.md).

#### Security and accessibility

In **Security**, choose the control centre or patrol identity using **Act as**. The control centre assigns cases; the assigned patrol starts handling and submits field feedback. The control centre reviews, closes or returns the case. Manual case handling is separate from simulated driver behaviour.

The accessibility section supports demo permits, field inspections and control-centre review. Confirmed unauthorized use produces a fine. See [Security operations](SECURITY-OPERATIONS.md) and [Accessibility](ACCESSIBILITY.md).

### 3. Simulation rules

| Violation | Fine (CNY) |
| --- | ---: |
| Wrong parking | 1,000 |
| Entry travel timeout | 30 |
| Exit travel timeout | 30 |
| Parking overstay | 500 |
| Confirmed unauthorized accessible parking | 2,000 |

Wrong parking requires an available alternative bay. The simulator records the violation and sends simulated security notifications. After 120 virtual seconds, approximately 80% of offending drivers cooperate and move to their assigned bay, waiving the wrong-parking fine. The remaining approximately 20% leave for the exit with the fine still payable. These are deterministic simulated behaviours, not fixed counts per run. Red bays show a potential fine; a cooperating vehicle should show `Wrong-parking fine: CNY 0.00 (Waived)` after relocation. Other fines are separate.

For a demonstration, set **Wrong parking** to 100%, other anomalies to 0%, start a new run and use 5× speed. A wrong-parking event takes about 24 real seconds to reach its scheduled response (120 virtual seconds). At 300× it takes only 0.4 seconds, so red bays may be difficult to observe. Pause to inspect them.

Entry and exit travel times use an estimated distance, congestion and seeded random variation. The baseline is `(30 + d / (15 / 3.6)) * (1 + 0.8 * r)` seconds, where `d` is the available walking distance in metres used as a driving-distance approximation, and `r` is overall occupancy from 0 to 1. Normal travel varies by ±10%; the timeout threshold is `1.5 * baseline + 60` seconds. Configured delay anomalies are extended beyond the threshold.

Allocation considers user eligibility, vehicle size, facilities, distance and congestion. The updated allocator is intended to stop new allocations to a region at its admission limit, including reservation requests, and try eligible alternatives. Existing reservations remain recorded.

### 4. Other commands and notes

Use `--simulate=1000` in Program arguments to process up to 1,000 events without the dashboard; `--simulate` defaults to 200 events. Add airports through XML and [airports.properties](src/main/resources/airports.properties), using a separate layout database with the same permissions.

For `Access denied`, check the password and the account host `127.0.0.1`. For missing users or flights, rerun the seed scripts and check SELECT grants. On Windows, the repository includes `settlement-test.cmd`, `local-integration-test.cmd`, `automatic-settlement-test.cmd`, `maintenance-test.cmd`, `security-operations-test.cmd`, `accessibility-test.cmd` and `statistics-test.cmd`. Set `SETTLEMENT_MYSQL_HOME` to the MySQL 8.4 directory; `SETTLEMENT_JDBC_JAR` and `SETTLEMENT_JAVAFX_LIB` can override dependency locations.

Current limitations: physical devices and payments are simulated; independent background occupancy notifications and their history, further device/time abstraction, complete gate records and high-load testing remain unfinished. The latest changes require a full regression run; the descriptions above are not a claim that every scenario has passed.

---

## 中文

## 运行环境

- JDK 21
- Maven 3.x，或 IntelliJ IDEA 的内置 Maven
- MySQL 8.4，已启动并可通过 TCP 访问
- 使用 JavaFX 桌面界面需要图形环境

克隆后，在项目根目录操作：

```bash
git clone https://github.com/HanZongshuo/Advanced_Java-project.git
cd Advanced_Java-project
```

## 1. 创建数据库、导入数据并授权

在项目根目录打开终端，用 MySQL 管理员账号登录。macOS 使用官方安装包、且 `mysql` 未加入 PATH 时，可用 `/usr/local/mysql/bin/mysql -u root -p`。

```bash
mysql -u root -p
```

下列语句在 **`mysql>`** 提示符下执行。首次创建应用账号时，先将 `REPLACE_WITH_YOUR_PASSWORD` 换成你自己设置的密码。已有的 `mia_app` 账号继续使用它原来的密码。

```sql
CREATE DATABASE IF NOT EXISTS mia_parking CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE DATABASE IF NOT EXISTS parking_simulation CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE USER IF NOT EXISTS 'mia_app'@'127.0.0.1'
  IDENTIFIED BY 'REPLACE_WITH_YOUR_PASSWORD';

GRANT SELECT, INSERT, UPDATE, CREATE, REFERENCES ON mia_parking.* TO 'mia_app'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, CREATE, REFERENCES ON parking_simulation.* TO 'mia_app'@'127.0.0.1';

SOURCE src/main/resources/parking-users.sql
SOURCE src/main/resources/parking-flights.sql

GRANT SELECT ON parking_users.* TO 'mia_app'@'127.0.0.1';
GRANT SELECT ON parking_flights.* TO 'mia_app'@'127.0.0.1';
```

两个 `SOURCE` 命令会创建并填充共享用户库和航班库，种子脚本可重复执行。应用首次启动时初始化所选机场的停车库，首次运行模拟时初始化 `parking_simulation` 中的表。四个数据库放在**同一台 MySQL 实例**上，车位状态和运行事件才能用同一个事务提交。

| 数据库 | 内容 |
| --- | --- |
| `mia_parking` | 各机场的航站楼、区域、车道、车位、状态和步行距离 |
| `parking_users` | 共享的模拟用户、车牌和订阅 |
| `parking_flights` | 共享的虚构航班模板，预置时刻覆盖 2026 年 12 月 1–30 日，使用 UTC |
| `parking_simulation` | 各机场独立的运行批次、虚拟时钟、快照、停车会话和待执行事件 |

## 2. 配置 MIA 连接

默认启动 Meridian International Airport（MIA），从 `mia_parking` 加载 4 座航站楼和 10,000 个车位。连接地址和布局文件在 [airports.properties](src/main/resources/airports.properties) 设置。

| 变量 | 值 |
| --- | --- |
| `MIA_DB_USER` | `mia_app` |
| `MIA_DB_PASSWORD` | 创建 `mia_app` 时设置的密码 |
| `MIA_DB_URL` | 可选。覆盖所选机场的 JDBC 地址 |

密码在本机运行配置或终端环境中填写。连接地址默认使用所选机场的 `jdbcUrl`。

## 3. 启动和试跑

### IntelliJ IDEA 启动配置

1. 打开项目根目录的 `pom.xml`，等待 Maven 依赖下载完成，选择 JDK 21。
2. 在 Run → Edit Configurations 中选择 `org.example.Main`，Program arguments 留空。
3. Environment variables 设置 `MIA_DB_USER=mia_app` 和 `MIA_DB_PASSWORD=你的数据库密码`，不要提交真实密码。
4. 如果 JavaFX 渲染异常，可在 VM options 加入 `-Dprism.order=sw`。
5. 点击 Run。首次启动需要初始化布局和相关数据表。

Bash / Zsh 也可运行：

```bash
export MIA_DB_USER=mia_app
printf 'MySQL password: '
read -rs MIA_DB_PASSWORD
printf '\n'
export MIA_DB_PASSWORD
mvn clean javafx:run
```

旧版数据库若存在唯一索引 `layout_run`，由管理员检查并一次性迁移（新库或 Non_unique=1 无须执行）：

```sql
SHOW INDEX FROM parking_simulation.sim_run WHERE Key_name='layout_run';
-- 仅当 Non_unique=0 时执行：
ALTER TABLE parking_simulation.sim_run
  DROP INDEX layout_run,
  ADD INDEX layout_run (layout_database, airport_id, run_id);
```

## 4. 界面操作指南

### Overview — 全场监控

查看机场地图、各区域及车辆类别占用率、Security alerts 和离场车辆。区域负荷计入已停入、已分配及预约车位；80%显示警告，90%停止新分配，具体阈值来自机场配置。历史统计的实际停车占用率与分配负荷并非同一指标。

### Zone detail — 区域与车位

选择区域、Lane group 或车位编号，查看车道占用率。悬停查看车位和车辆信息，点击查看详细信息。

| 颜色 | 含义 |
| --- | --- |
| 灰色 | 空闲 |
| 闪烁绿色 | 已分配、正在前往车位 |
| 实心绿色 | 已正确停车 |
| 浅蓝色 | 预约 |
| 红色 | 错停 |
| 橙色 | 停车超时 |
| 黑色 | 不可用 |

选中单条车道，在 Lane access 输入虚拟 UTC 重新开放时间，点击 Close lane。已有车辆继续通行，关闭期间限制新分配，到期恢复。

### Gate — 入场与出场

在 Arrivals 查看未来5、15或30分钟的入场计划，按车牌选择车辆，查看身份、尺寸、关联航班、建议或实际车位及示意路线。橙色实线为驶入，绿色虚线为步行。G1/G2 为示意入口。

切换 Departures 查看驶向出口、等待付款和已出场车辆，选择车牌查看离位、到闸及放行时间。

### User settings — 用户模拟配置

| 设置 | 用途 |
| --- | --- |
| 入场间隔 | 控制车辆生成频率 |
| 最大并发车辆数 | 限制场内车辆数量 |
| 区域偏好 | 调整首选区域权重 |
| 停车时长权重 | 调整不同停车时长的分布 |
| Wrong parking | 错停概率 |
| Entry delay / Exit delay | 进场／出场延迟概率 |
| Overstay | 超过申报停车时长的概率 |

Save settings 保存下一轮配置；Start new run 创建独立运行批次，历史批次仍可查询。当前批次使用已保存的配置，重启可继续最近一轮。预约车辆和车位可用性仍受分配规则约束。

### Live / Replay — 模拟时间与回放

Play 开始或继续，Pause 暂停，Step 单步推进，Speed 调整倍率。所有停车计时、超时及排期使用模拟 UTC 时间。Replay 选择历史批次，Return to live 返回实时状态。

| 倍率 | 推进120秒模拟时间所需现实时间（约） |
| --- | ---: |
| 1× | 120秒 |
| 5× | 24秒 |
| 20× | 6秒 |
| 60× | 2秒 |
| 300× | 0.4秒 |

暂停时不推进时间。实际刷新可能受事件处理速度影响。

### Bills — 账单与支付

按车牌、账单编号、用户类别或结算方式筛选账单，选择账单并点击 Open payment / exit。车辆驶离车位时按实际模拟停车时长生成账单。

- Payment & gate：选择支付方式及模拟结果 APPROVE，点击 Pay digital balance 清偿数字支付余额；继续 Play / Step 推进出口事件。
- Settlement history：查询历史支付及收据。
- Monthly ledger：查询员工月账。
- Automatic collection：查看自动收款任务（启用时）。

临时用户支付停车费及罚款；订阅用户可模拟自动扣款；员工停车费可月结，现场罚款须清偿；专业运输订阅覆盖符合条件的停车费。未支付或支付失败时车辆在出口等待。已完成订单可能不再出现在待支付列表，历史记录保留。所有支付均为模拟，不涉及真实银行交易。

费率配置见 [billing-rates.properties](src/main/resources/billing-rates.properties)，详细结算规则见 [AUTOMATIC-SETTLEMENT.md](AUTOMATIC-SETTLEMENT.md)。

### Statistics — 历史统计

1. 选择 Run（编号及起止时间）和区域。
2. 设置 From (UTC) 与 Through，或点击 Use run dates 使用批次日期。
3. 选择 Occupancy by 和 Visits by 的统计粒度，点击 Generate report。
4. 在 Occupancy、Terminal visits、Travel times 三个子页查看图表和明细。航站楼访问量支持日／月及 All terminals 汇总。

访问量统计入场车辆而非乘客；实际占用率不计预约和未停入车辆；平均行车时间只统计已完成行程，出口时间包含支付等待。无匹配数据时显示空结果或 N/A。详见 [STATISTICS.md](STATISTICS.md)。

### Maintenance — 设备与维护

选择空闲车位及 CAMERA 或 SENSOR，Fault delay=0，点击 Simulate fault。车位应停止分配并显示黑色。选择 FAIL 执行 Repair & self-test 时保持关闭；选择 PASS 后设备恢复健康，再点击 Reopen bay 恢复分配。也可通过 Close for maintenance 人工关闭，或设置未来虚拟秒数安排故障。详见 [MAINTENANCE.md](MAINTENANCE.md)。

### Security — 安保工单

进入页面会暂停模拟。Act as 选择 CC-01 或 PATROL-01 / PATROL-02。可在 New patrol report 主动上报，或选择系统生成的案件。

1. 控制中心填写说明并 Assign / reassign。
2. 切换指定巡逻员，点击 Start handling。
3. 填写现场反馈，选择 RESOLVED、NOT_FOUND 或 NEEDS_SUPPORT，点击 Submit field feedback。
4. 切回控制中心，Review & close 或 Return for follow-up。

工单操作和车辆自动行为是独立流程；关闭工单不会直接免罚或代付款。详见 [SECURITY-OPERATIONS.md](SECURITY-OPERATIONS.md)。

### Security → Accessibility — 无障碍核验

控制中心可在 Demo permits 签发或撤销演示凭证。巡逻员在 Field inspections 选择车辆并 Report for inspection，经派单、到场后使用 Record field check 提交凭证及证据。控制中心 Review finding / confirm fine，确认无资格使用时产生 CNY 2000 罚款。车辆离位后在 Bills 中结算。详见 [ACCESSIBILITY.md](ACCESSIBILITY.md)。

## 5. 模拟规则

### 违规与罚款

| 违规 | 检测条件 | 演示罚款（CNY） |
| --- | --- | ---: |
| 错停 | 实测车牌或车位与分配不符 | 1000 |
| 到车位超时 | 超过动态进场阈值 | 30 |
| 到出口超时 | 超过动态出场阈值 | 30 |
| 停车超时 | 超过申报停车时长 | 500 |
| 无障碍违规 | 现场核验及控制中心确认 | 2000 |

错停需要存在可用的替代错停车位。检测后产生红色车位、违规记录及控制中心／移动安保模拟通知。120个模拟秒后，确定性模拟约80%的司机配合重新停车，错停罚款免除；约20%离开错误车位前往出口，保留1000元罚款并结算。该比例不是固定每批数量。悬停可查看潜在罚款，配合后显示 Wrong-parking fine: CNY 0.00 (Waived)。正常停车的错停罚款为0。其他违规仍独立计费。

车辆行为由模拟器自动推进，无须逐车人工处理；人工工单仍可独立操作。逃避车辆的违规结案流程尚需完善。

### 动态行驶时间

预计正常耗时 T = (30 + d / (15 / 3.6)) × (1 + 0.8r)，其中 d 为米、r 为全场占用率（0～1）。现有步行距离作为模拟行驶距离的近似值，非真实道路长度。正常实际耗时在预计值上下10%波动；超时阈值为 1.5T + 60 秒（向上取整）。延迟异常额外延长行驶时间，并确保超过阈值。进出场共用该计算方式。

### 分配与预约

分配综合身份、订阅、车辆尺寸、设施、距离、区域和车道拥堵。预约车位保留给对应车辆；达到配置的90%区域负荷阈值时，分配器不再对该区域进行新分配，包括预约分配请求。预约受限后的具体等待／改派结果需结合运行验证。

## 6. 当前实现边界

真实设备、真实支付及外部消息均未连接。区域占用率已有界面预警和分配限制，独立后台阈值通知及历史尚未完善；设备接口和独立时间管理仍可进一步解耦。完整入场信息采集、出入口记录及长时间高负载测试仍需完善。最新修改应重新执行回归测试，不将旧版本测试结果视为本版本已通过。

## 7. 其他运行方式与故障排查

### 批量推进事件

在 IntelliJ 的 **Program arguments** 填 `--simulate=1000`。程序会处理最多 1,000 个事件，终端会显示已提交的事件数和 UTC 虚拟时间。同一机场再次运行会继续已有批次。使用 `--simulate` 时，默认推进 200 个事件。

### 添加自己的机场

将 XML 放到 `src/main/resources`，格式参考 [MIA 布局](src/main/resources/mia-airport.xml)。每区车位总数须能被 100 整除，以保持当前的精确车位比例。为新机场创建空库，并授予应用账号与 `mia_parking` 相同的权限；随后加入 `<ID>.xml` 和 `<ID>.jdbcUrl`，把 `activeAirport` 指向新 ID。各机场可复用已有用户与航班模板。程序从已有机场数据库恢复布局和状态；测试改动后的布局时，使用新空库。

### 常见问题

- **Access denied** 时，核对运行配置里的 `MIA_DB_PASSWORD`，并确认授权账号是 `'mia_app'@'127.0.0.1'`。可用 `mysql --protocol=TCP -h 127.0.0.1 -u mia_app -p mia_parking` 单独测试。
- **Unknown database** 时，核对 `jdbcUrl` 里的库名，并完成前面的建库步骤。
- **模拟报缺少用户或航班数据**时，确认两条 `SOURCE` 命令已执行成功，且应用账号拥有共享库的 `SELECT` 权限。

### 回归测试

Windows 上可顺序运行 `settlement-test.cmd`、`local-integration-test.cmd`、`automatic-settlement-test.cmd`、`maintenance-test.cmd`、`security-operations-test.cmd`、`accessibility-test.cmd` 和 `statistics-test.cmd`。脚本在 `target/settlement-it` 或 `target/integration-it` 下使用独立的回环 MySQL 实例和 MIA 测试数据。

| 变量 | 值 |
| --- | --- |
| `SETTLEMENT_MYSQL_HOME` | MySQL 8.4 目录，包含 `bin/mysqld.exe` |
| `SETTLEMENT_JDBC_JAR` | 可选。MySQL Connector/J 26.10.0 JAR 路径，默认查找本机 Maven 缓存 |
| `SETTLEMENT_JAVAFX_LIB` | 可选。包含 JavaFX 21.0.10 Windows base、graphics 和 controls JAR 的目录，默认查找本机 Maven 缓存 |
