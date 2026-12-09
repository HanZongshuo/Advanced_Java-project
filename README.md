
需要在edit configurations里面添加VM options，-Dprism.order=sw -Dparking.localSettlement=true -Dparking.localAutomaticSettlement=true -Dparking.localAccessibility=true -Dparking.localMaintenance=true -Dparking.localSecurityOperations=true才能打开一些功能以及MySQL的配置



# MIA Parking

机场停车场模拟课程项目。程序根据 XML 生成机场布局，在 MySQL 中保存停车状态和虚拟事件，通过 JavaFX 展示车辆入场、分配车位、停入、驶离车位和出场的完整过程。

本目录为独立本地整合副本。新增支付、统计、维护、自动结算及安保功能请使用 **local-integration.cmd** 启动；本地运行说明见 [LOCAL-INTEGRATION.md](LOCAL-INTEGRATION.md)。

本轮交付分支为 `codex/parking-operations-20261209`。源码、资源配置、启动／测试脚本和模块说明随分支提供；本机数据库、日志及编译产物不包含在仓库中。其他电脑运行前请按 [依赖配置说明](SETTLEMENT-EXPERIMENT.md#启动与测试) 准备 Java、MySQL、JavaFX 和 JDBC。测试及手工演示产生的数据不会随 Git 上传，首次启动会创建独立演示数据库。

## 当前进度

| 模块 | 进度 |
| --- | --- |
| 机场布局 | 已实现 XML 校验和确定性生成。MIA 有 4 座航站楼、10,000 个车位，HIA 有 3 座航站楼、1,000 个车位。支持通过配置文件添加机场。 |
| 模拟数据 | 已实现跨机场共享的 50,010 名虚构用户、55,011 辆车、20,008 条订阅和 19,216 条航班模板。航站楼在使用当前机场布局时确定。 |
| 停车模拟 | 已实现身份和订阅资格验证、车辆尺寸与设施筛选。按步行距离、车道和区域拥堵、车位匹配程度加权分配。支持车位预约、入位延迟及车位释放。停车时长按虚拟停入和驶离时间计算。 |
| 数据与恢复 | 已实现虚拟时钟、航班和车辆快照、停车会话及持久化事件队列。在隔离 MySQL 中验证过 JVM 强制终止后续跑及 MySQL 进程重启后的恢复。 |
| JavaFX 界面 | 已实现全场、区域和分类占用率、车道拥堵、预警与限入、车位详情、离场车辆、播放暂停、调速、单步及只读历史回放。 |
| 停车收费 | 车辆驶离车位时按实际虚拟停车时长生成账单。支持分时长费率、用户类别优惠、结算方式标记和 JavaFX 账单查询。 |
| 停车违规 | 已接入车牌和指定车位核验、三类超时、罚款记录，以及控制中心和移动安保的模拟通知。 |
| 支付与出口联动（本地副本） | 已接入模拟数字支付、订阅出口自动扣款、虚拟 UTC 员工自动月结、失败重试及收据／月账查询。见 [自动结算说明](AUTOMATIC-SETTLEMENT.md)。 |
| 历史统计（本地副本） | 已实现整体／分区占用率历史、航站楼日／月车辆访问量和平均行车时间。见 [统计说明](STATISTICS.md)。 |
| 设备与维护（本地副本） | 已实现摄像头／传感器故障、自检维修、单车位关闭／开放、告警、排期、改派及维护历史。见 [维护说明](MAINTENANCE.md)。 |
| 安保处理（本地副本） | 已实现巡逻主动上报、控制中心派单、到场／现场反馈、复核与退回、关闭／重开，以及原告警和收件箱联动。见 [安保操作说明](SECURITY-OPERATIONS.md)。 |
| 无障碍核验（本地副本） | 已接入演示凭证签发／撤销、分配资格校验、巡逻现场核验、控制中心复核、罚款及出口结算。见 [无障碍操作说明](ACCESSIBILITY.md)。 |
| 后续工作 | 完整入场信息采集和出入口记录、设备接口进一步分离、其他分配规则完善及长时间高负载测试。 |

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

密码在本机运行配置或终端环境中填写。连接地址由所选机场的 `jdbcUrl` 提供；MySQL 使用不同端口时，修改该值。

## 3. 启动和试跑

### 打开桌面界面

在 IntelliJ 运行 `org.example.Main`，将 **Program arguments** 留空。也可在 Bash 或 Zsh 终端执行：

```bash
export MIA_DB_USER=mia_app
printf 'MySQL password: '
read -rs MIA_DB_PASSWORD
printf '\n'
export MIA_DB_PASSWORD
mvn clean javafx:run
```

- **Overview** 查看航站楼、停车区、全场及分类占用率。区域预警和限入按已停入、已分配和已预约车位的合计比例计算，具体阈值来自机场数据。
- **Gate** 查看未来 5、15 或 30 分钟的已存入场计划和行人预测。最多显示 8 辆普通入场车及时间窗内的预约车。普通车位建议基于当前负荷和分配规则，到达时再确认；对着车辆或行人路线点选可以在右侧高亮。行人组根据模拟车辆、出发航班和步行距离估算。G1/G2 是界面示意入口。
- **Zone detail** 按区域、车道组或车位编号查看。灰色为空闲，闪烁绿为已分配，实心绿为已停入，黑色为不可用。点击车位可查看车辆、航班和订阅。
- **Live / Replay** 用 **Play**、**Pause**、**Step** 和 **Speed** 控制虚拟时间。车辆驶离车位后，车位释放，车辆沿示意环路驶向出口。回放可查看历史状态，**Return to live** 回到当前已提交进度。

### 车位预约和区域拥堵

开始或继续模拟时，程序为每个有可用普通汽车车位的区域安排一条演示预约，关联当前机场模拟的用户、车牌、具体车位和虚拟到场时间，写入 `parking_simulation.sim_reservation`。预约车到场前会保留该车位，普通入场分配会跳过它。预约车辆按计划来场，确认可以入位后将预约转为已使用。预约记录按模拟批次隔离，续跑时继续使用已存记录。

JavaFX 用浅蓝色标出预约车位，点击可查看预约车牌、用户和预计抵达入口的时间。占用率统计已停入车辆，区域预警和限入另外计入预约及已分配的车位。已预约的车辆可使用已预留的车位，即使该区已限制新的普通分配。

区域里驶向车位的车辆越多，或当前车流负荷超过预警阈值，司机抵达车位的预计时间就越长。算法也会下调该区域车位的推荐得分。额外行车时间计入到位 ETA，停车收费从实际停入车位时开始计算。

### 定时关闭车道

在 **Zone detail → Lane group** 选中单条车道（例如 `E-L17`），在 **Lane access** 输入虚拟 UTC 的重新开放时间，点击 **Close lane**。关闭立即生效，可修改尚未到期的开放时间。已在场或已确认分配的车辆按原计划通行和离场。到期后恢复新分配。关闭时段记录在当前批次的 `sim_lane_closure`，可在历史回放中查看。

关闭期间，**Gate** 会重新计算受影响车辆的建议车位，红色为原建议，绿色为替代车位。如果没有合适的替代车位，显示待入场重新检查。车位建议仍在实际入场时确认。

### 违规、超时和罚款

控制中心与移动安保的模拟收件箱位于 **Overview → Security alerts**，可切换接收端。检测时向两个收件箱同时写入通知，并在 MySQL 保存事件、车牌、指定与实测车位、虚拟时间和罚款。违规占用用红色指示，停车超时用橙色指示。当前收件箱在模拟应用内展示。

| 事件 | 检测条件 | 演示罚款 |
| --- | --- | ---: |
| 违规停车 | 传感器读到的车牌或实际停入的车位与分配记录不符 | CNY 100 |
| 到车位超时 | 含拥堵的预计到位时间再过 3 分钟，仍未在指定车位停好 | CNY 30 |
| 到出口超时 | 驶离车位 5 分钟后仍未出场 | CNY 30 |
| 停车时长超时 | 实际停入后超过申报停车时长 | CNY 50 |

正常运行会按普通入场序号确定性模拟异常车况，预约车辆走正常流程。错停模拟需要附近存在可用的普通车位，发现后 2 分钟安排移回正确车位。罚款保存在 `parking_simulation.sim_violation`，通知保存在 `sim_security_notice`，待执行的限时检查保存在 `sim_compliance_event`。停车账单仍按实际停车时长计算，罚款单独记录。开始或继续模拟时自动建表，已有已完成会话保留原记录。

### 停车收费和账单

在 JavaFX 的 **Bills** 页面可按车牌、账单编号、用户类别或结算方式筛选，并查看账单明细。停车费用以驶离车位时记录的实际虚拟停车时长计算，账单与停车事件在同一事务提交。结算方式是账单上的分类，支付执行留待后续接入。

演示费率在 [billing-rates.properties](src/main/resources/billing-rates.properties) 配置。未满 24 小时按小时、未满 7 天按天、更长的停车按完整周加剩余时段计费。订阅用户、机场员工、航司员工和专业运输运营者按当前策略计算各自的优惠或订阅覆盖。每张账单保存使用的费率版本及快照。修改费率时请更新 `policy.id`。

第一次继续模拟时，程序自动在 `parking_simulation` 创建 `billing_invoice` 表，可使用第 1 节的现有授权。已经停入的车辆从后续离开车位时开始生成账单，更新前已经离开车位的历史会话保留原停车记录。

### 模拟设置、入场计划与批次

在 **User settings** 调整入场间隔、车辆并发上限、区域偏好、停车时长权重及四类异常的发生概率。**Save settings** 保存下次开跑用的配置。**Start new run** 保存配置并创建新批次，上一轮仍可在 **Replay** 的批次列表中选择。重启后 **Play**、**Step** 或批量推进都会继续最近一轮并使用该轮保存的配置。已经存在的旧批次首次继续时会用默认设置补齐剩余入场计划。

区域权重影响首选区域及对应航班，车位仍按实时分配规则选定。预约车辆保留入场资格，普通车达到场内上限时顺延处理。设置页的四类异常仅控制生成概率，停车检测、罚款和通知仍由已有流程处理。

MySQL 按批次保存配置及未来约 30 分钟的待入场计划，并在运行时持续补充。Gate 的 **Planned** 是原计划到场时间。实际入场、车位分配和出场分别记录，方便重启续跑及历史回放。

如旧版数据库使用现有账号启动第一轮新批次时报缺少 ALTER 权限，管理员可一次性更新旧索引，再按原账号运行：

```sql
ALTER TABLE parking_simulation.sim_run
  DROP INDEX layout_run,
  ADD INDEX layout_run (layout_database, airport_id, run_id);
```

### 批量推进事件

在 IntelliJ 的 **Program arguments** 填 `--simulate=1000`。程序会处理最多 1,000 个事件，终端会显示已提交的事件数和 UTC 虚拟时间。同一机场再次运行会继续已有批次。使用 `--simulate` 时，默认推进 200 个事件。

### 添加自己的机场

将 XML 放到 `src/main/resources`，格式参考 [HIA 示例](src/main/resources/harbor-airport.xml)。每区车位总数须能被 100 整除，以保持当前的精确车位比例。为新机场创建空库，并授予应用账号与 `mia_parking` 相同的权限；随后加入 `<ID>.xml` 和 `<ID>.jdbcUrl`，把 `activeAirport` 指向新 ID。各机场可复用已有用户与航班模板。程序从已有机场数据库恢复布局和状态；测试改动后的布局时，使用新空库。

### 常见问题

- **Access denied** 时，核对运行配置里的 `MIA_DB_PASSWORD`，并确认授权账号是 `'mia_app'@'127.0.0.1'`。可用 `mysql --protocol=TCP -h 127.0.0.1 -u mia_app -p mia_parking` 单独测试。
- **Unknown database** 时，核对 `jdbcUrl` 里的库名，并完成前面的建库步骤。
- **模拟报缺少用户或航班数据**时，确认两条 `SOURCE` 命令已执行成功，且应用账号拥有共享库的 `SELECT` 权限。

