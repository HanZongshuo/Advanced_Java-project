# 本地机场支付联动副本

本目录：`D:\javacode\javahomework\Advanced_Java-payment-integration-20261208`。
从队友版本 e25c04a 和已有支付实验复制后，在这个副本内接入。本轮交付使用独立分支 `codex/parking-operations-20261209`，不直接修改或合并到主分支。

保留不动的目录：

- `D:\javacode\javahomework\Advanced_Java-project`
- `D:\javacode\javahomework\Advanced_Java-payment-exit-20261208`

开始接入前保存了这两个目录内145个源码及文档文件的 SHA-256，完成后核对相同。清单在本副本的 `target/protected-source-hashes.json`。

## 启动

双击 **local-integration.cmd**。程序编译并打开队友的机场仪表盘，标题包含 **LOCAL INTEGRATION COPY**。
窗口使用 HIA 的1,000车位布局，机场标识为隔离实验的 DEMO；原机场配置文件保持原样。
MySQL 使用本副本自己的 `target/settlement-demo/data`、回环端口 **33314**。没有读取或复制原机场运行数据库。
依赖路径配置沿用 [SETTLEMENT-EXPERIMENT.md](SETTLEMENT-EXPERIMENT.md) 的 JavaFX/JDBC/MySQL 说明。
关闭、重开窗口会保留当前进度。
关闭机场窗口后，可运行 `local-integration-stop.cmd` 停止本副本的数据库，演示数据仍然保留。

## 如何演示

1. 在机场仪表盘点击 **Bills**，搜索 `LOCAL-001`，点击右侧 **Open payment / exit**。
2. 结算窗口自动选中同一张账单，显示停车费28元和罚款50元，总数字应付78元。
3. 付款前，在机场仪表盘使用 **Play / Step** 推进到出口事件，车辆保持 `LEFT_SPOT`，新闸机记录等待原因，不会直接变成 `EXITED`。
4. 支付窗口选择模拟结果 **DECLINE** 或 **ERROR** 可以演示失败；选择 **APPROVE** 后点击 **Pay digital balance**。
5. 关闭支付窗口，在机场仪表盘继续 **Play / Step**。等待中的出口事件每30个虚拟秒复查一次；满足结算规则后，原会话更新为 `EXITED`，并保存唯一的实际通过记录。
6. 再从 Bills 打开这张账单，可见 **Passage recorded** 和机场状态 `EXITED`。结算历史页显示付款、拒绝/许可及通过记录。

演示推进较快时可选择20×或60×，检查结果后暂停。现场验证已将 `LOCAL-001` 完成付款并出场；其余样例保留各自状态，不会重置。

| 车牌 | 演示 |
| --- | --- |
| LOCAL-001 | 临时用户，28元停车费＋50元罚款，先付款后出场 |
| LOCAL-002 | 普通订阅，到达原出口时自动扣16元停车费，成功后出场 |
| LOCAL-003 / LOCAL-004 | 员工停车费各10元，原出口记入月账后出场，不要求现场支付停车费 |
| LOCAL-005 | 有效专业运输套餐，本次停车免费，通过原出口 |
| LOCAL-006 | 专业运输停留超过24小时，规则未定，保持待核对并拦截 |
| LOCAL-007 | 纠正错停后按演示策略免收该罚款，停车费10元 |

这七条虚构样例直接准备在“已驶离车位”的阶段，方便快速演示结算；原模拟器仍继续生成入场、分配、停入、驶离和出场事件。
样例停入／驶离时刻可能在本次模拟起点之前，月账使用账单实际驶离月份。演示按仿真UTC时间运行。

## 接入位置

八个来自队友版本的 Java 文件仅在本副本中调整（包括后续统计、维护和无障碍资格联动）：

| 文件 | 调整 |
| --- | --- |
| SimulationRunner | 接入开关开启时初始化新增表；欠费出口事件延后重试；在同一虚拟时钟处理设备故障，预约故障车位改派；接入安保异常同步及无障碍资格校验 |
| SpotAllocator | 本地启用无障碍核验时，仅为持有效凭证的车辆分配无障碍车位 |
| ParkingLifecycleSimulator | 原 EXIT 调用结算检查；付款等待不误报迷路；故障车位在车辆离开后仍停用，前往故障车位的车辆重新分配 |
| MysqlAirportRepository | 提供同一机场数据库的连接工厂给支付窗口 |
| SimulationView | 使用真实出口相机到达时间显示等待车辆；历史回放应用当时的车位维护状态与改派前的位置 |
| GateForecast | 入口预览排除故障预约车位和无资格使用的无障碍车位 |
| BillingPanel | 为选中账单增加打开结算窗口的按钮 |
| AirportDashboard | 连接结算窗口；新增 Statistics、Maintenance、Security 页面与维护／安保通知，标题标记为本地副本 |

结算服务新增“加入调用方事务”的入口。放行许可、通过记录、原会话 `EXITED`、原事件确认和虚拟时钟共同提交；任一步数据库写入失败则整次事件回滚。之前已经成功提交的付款保留，重试不重复收费。
新表 `settlement_airport_gate` 保存出口相机到达时刻、等待/通过状态和原因。仍使用模拟付款与一个演示出口 EXIT-1。

## 验证

```powershell
.\settlement-test.cmd
.\local-integration-test.cmd
```

前者为原支付与查询测试：26组场景／132项断言；后者通过原机场事件执行器运行：8组场景／29项断言。合计34组场景、161项断言通过。
覆盖欠费拦截、拒付、普通订阅与罚款分别结算、员工月账、专业运输套餐、未知金额、付款等待不误罚、出场写入故障回滚、重新打开执行器后重试和支付并发。
联动测试独占本副本 `target/integration-it/data` 和端口33315，运行后停止。测试校验真实MySQL数据目录和实验标识。

本地界面和出口已联动；后续已接入普通订阅出口自动扣款及虚拟 UTC 自动月结，支付端使用模拟银行。其他机场需求缺口仍按审校结果保留。

## 新增历史统计

机场导航新增 **Statistics**，提供按批次、日期和分区查询的占用率历史、大厅车辆访问量（日／月）、入口到车位及车位到出口的平均耗时。报表只读现有数据，不新增业务表。
操作、统计口径和测试说明见 [STATISTICS.md](STATISTICS.md)，测试入口为 `statistics-test.cmd`。

## 新增设备故障与车位维护

机场导航新增英文 **Maintenance**。支持摄像头／传感器故障、自检与维修、单车位关闭／开放、控制中心告警、虚拟时间排期、故障车位改派及持久化历史。
故障不会抹除在用车辆和停车计时；维修自检通过后需显式重新开放。操作和实验规则见 [MAINTENANCE.md](MAINTENANCE.md)，测试入口为 `maintenance-test.cmd`（12组／53项）。

## 自动订阅扣款与自动月结

普通订阅在出口事件中自动扣停车费；员工月账在虚拟 UTC 跨月时自动收取。默认订阅60秒／月结3600秒后重试，连续失败3次转 REVIEW。结算窗口新增 **Automatic collection**，可查看任务、选择模拟银行结果并恢复待处理任务。
完整规则见 [AUTOMATIC-SETTLEMENT.md](AUTOMATIC-SETTLEMENT.md)，测试入口为 `automatic-settlement-test.cmd`（17组／75项）。

## 安保主动上报与处理反馈

新增英文 **Security** 页，支持巡逻员主动上报、控制中心派单、指定巡逻员到场和现场反馈、退回、复核关闭及重新打开。原系统活跃违规同步为 SENSOR 工单，主仪表盘收件箱显示巡逻报告与处理反馈。
工单关闭不改变原车位、罚款或付款；关联的传感器异常未清除时拒绝关闭。操作指南见 [SECURITY-OPERATIONS.md](SECURITY-OPERATIONS.md)，测试入口为 `security-operations-test.cmd`（15组／70项）。

## 无障碍资格核验与处罚

新增 **Security → Accessibility**，含巡逻现场核验和控制中心演示凭证管理。资格按人车及虚拟有效期验证，分配／入口预览／维护改派均排除无资格车辆使用无障碍车位。
确认的未授权使用罚款接入现有数字支付及原出口拦截。未知凭证转待核对，待复核检查保持出口等待；证据不足的已离位车辆有控制中心处置入口。演示罚款默认 CNY 200，可配置。
操作和边界见 [ACCESSIBILITY.md](ACCESSIBILITY.md)，测试入口为 `accessibility-test.cmd`（20组／83项）。
