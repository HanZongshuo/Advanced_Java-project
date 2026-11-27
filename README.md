# MIA Parking

机场停车场模拟课程项目。程序根据 XML 生成机场布局，在 MySQL 中保存停车状态和虚拟事件，通过 JavaFX 展示车辆入场、分配车位、停入、驶离车位和出场的完整过程。

## 当前进度

| 模块 | 进度 |
| --- | --- |
| 机场布局 | 已实现 XML 校验和确定性生成。MIA 有 4 座航站楼、10,000 个车位，HIA 有 3 座航站楼、1,000 个车位。支持通过配置文件添加机场。 |
| 模拟数据 | 已实现跨机场共享的 50,010 名虚构用户、55,011 辆车、20,008 条订阅和 19,216 条航班模板。航站楼在使用当前机场布局时确定。 |
| 停车模拟 | 已实现身份和订阅资格验证、车辆尺寸与设施筛选。按步行距离、周边拥堵和车位匹配程度加权分配，并模拟车位释放和出口通行。停车时长按虚拟停入和驶离时间计算。 |
| 数据与恢复 | 已实现虚拟时钟、航班和车辆快照、停车会话及持久化事件队列。在隔离 MySQL 中验证过 JVM 强制终止后续跑及 MySQL 进程重启后的恢复。 |
| JavaFX 界面 | 已实现全场、区域和分类占用率、车道拥堵、预警与限入、车位详情、离场车辆、播放暂停、调速、单步及只读历史回放。 |
| 后续工作 | 接入违规停车、停车超时和设备故障的具体触发规则及通知。完善收费规则、支付流程和更长时间的高负载测试。 |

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
| `parking_simulation` | 各机场独立的运行批次、虚拟时钟、快照、停车会话和待执行事件 |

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

在 IntelliJ 运行 `org.example.Main`，将 **Program arguments** 留空。也可在 Bash 或 Zsh 终端执行：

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

### 批量推进事件

在 IntelliJ 的 **Program arguments** 填 `--simulate=1000`。程序会处理最多 1,000 个事件，终端会显示已提交的事件数和 UTC 虚拟时间。同一机场再次运行会继续已有批次。使用 `--simulate` 时，默认推进 200 个事件。

### 添加自己的机场

将 XML 放到 `src/main/resources`，格式参考 [HIA 示例](src/main/resources/harbor-airport.xml)。每区车位总数须能被 100 整除，以保持当前的精确车位比例。为新机场创建空库，并授予应用账号与 `harbor_parking` 相同的权限；随后加入 `<ID>.xml` 和 `<ID>.jdbcUrl`，把 `activeAirport` 指向新 ID。各机场可复用已有用户与航班模板。程序从已有机场数据库恢复布局和状态；测试改动后的布局时，使用新空库。

### 常见问题

- **Access denied** 时，核对运行配置里的 `MIA_DB_PASSWORD`，并确认授权账号是 `'mia_app'@'127.0.0.1'`。可用 `mysql --protocol=TCP -h 127.0.0.1 -u mia_app -p harbor_parking` 单独测试。
- **Unknown database** 时，核对 `jdbcUrl` 里的库名，并完成前面的建库步骤。
- **模拟报缺少用户或航班数据**时，确认两条 `SOURCE` 命令已执行成功，且应用账号拥有共享库的 `SELECT` 权限。
