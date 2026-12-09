# 本地设备故障与车位维护

开发目录：`D:\javacode\javahomework\Advanced_Java-payment-integration-20261208`。
这是独立本地实验副本，使用纯 Java、JavaFX 和 JDBC；本轮交付分支为 `codex/parking-operations-20261209`。
原队友目录和独立支付实验目录保持原样。启动入口为 **local-integration.cmd**，导航点击 **Maintenance**。

## 已实现

| 功能 | 行为 |
| --- | --- |
| 摄像头／传感器故障 | 可立即报告或安排在未来1～86400个虚拟秒发生；自动停止该车位的新分配，并在 Overview 通知区显示告警 |
| 单车位维护 | 可人工关闭、查询原因和操作历史，再单独重新开放 |
| 设备自检与维修 | 可模拟 PASS／FAIL；失败自动关闭，已报告故障必须通过 Repair & self-test 清除；两设备均正常后仍需 Reopen bay |
| 在用车位 | 保留 PENDING／OCCUPIED／违规占用状态及车辆计时；车辆离开后仍保持 UNAVAILABLE，直到显式开放 |
| 预约与改派 | 故障预约车位不再被入口预览或实际分配选中；正在前往故障车位的车辆复用现有分配规则改派 |
| 无可用替代车位 | 保留原会话、每30个虚拟秒重试；不提前计费，不因维护等待误报入场行车超时 |
| 操作记录 | 故障、关闭、自检、维修、开放、改派、排期和取消均持久化；支持单车位最近100条记录 |
| 重启和新批次 | 重开程序保留状态；创建新模拟批次会继承未解决的设备限制，避免自动恢复故障车位 |
| 历史回放 | 按当时的维护记录重建关闭／开放状态；改派之前仍显示原分配车位 |

## 页面操作

1. 点击 **Maintenance**。输入车位编号后按 Enter，或按 Zone、Allocation access 筛选；每页50条。
2. 选中一个 **AVAILABLE** 车位。Device 选择 CAMERA 或 SENSOR；Fault delay 保持0，点击 **Simulate fault**。
3. 此时 Vehicle state 变为 **UNAVAILABLE**，Allocation access 显示 **DEVICE FAULT**。Overview 通知区可见车位和原因，分区图的空闲故障车位呈黑色。
4. 选择模拟自检结果 **FAIL**，点击 **Repair & self-test**，车位仍关闭。选择 **PASS** 再次维修自检，设备变 HEALTHY，但状态仍为 **READY TO REOPEN**。
5. 点击 **Reopen bay** 才恢复开放。如果另一设备仍故障，系统拒绝开放。人工关闭状态也不会被单次自检自动取消。
6. 需要普通维护时，填写 Reason，点击 **Close for maintenance**；完成维护后点击 **Reopen bay**。
7. 将 Fault delay 改为例如60再点击 Simulate fault，可创建持久化故障事件。使用机场 **Play / Step** 推进虚拟时间才会发生；Upcoming faults 中可选择并取消尚未执行的事件。

进入维护页面会暂停机场模拟，便于操作。日期和排期使用模拟 UTC 时间；现实时间流逝不会触发排期。
当前占用的故障车位继续显示其车辆占用状态，设备故障在维护表与控制中心通知中展示。设备故障不会清空车辆或重置停车／计费时间。

## 与老师要求的对应及实验边界

老师要求的单车位人工关闭／重新激活、摄像头和传感器自检、故障警报自动停用车位、控制中心通知，以及故障事件模拟已覆盖。
设备接口 `DeviceGateway` 与数据库管理／分配服务分离，当前驱动仅模拟自检结果；持久化设备事件队列由 `SimulatedDeviceEvents` 提供，接入原虚拟时钟。未连接真实摄像头、传感器或网络设备。
改派复用现有 `SpotAllocator`，继续遵守车型、尺寸、充电、无障碍、预约、分区阈值和通道限制。30秒改派等待与原入场宽限延长是明确的本地演示策略，不是老师给定的交通参数。
本次没有新增定期自动自检周期；操作员可触发自检，故障可立即或定时注入。

## 数据与事务

新增三张 InnoDB 表：`parking_simulation.maintenance_bay`、`maintenance_operation`、`maintenance_fault_event`，不修改原表结构。
必要联动仅在本地副本的模拟器、回放、入口预览和仪表盘中完成。空闲故障／维护车位复用原 **UNAVAILABLE** 状态，现有分配器自然排除；在用车辆另外保存分配限制。
设备与操作命令按当前机场／布局／运行批次隔离。设备上报、车位状态和审计记录共同提交，写入失败共同回滚；重复操作编号不会重复执行，旧版本开放请求会被拒绝。
设备事件与原车辆事件共用运行时钟行锁，同一时刻先执行设备故障。发生故障后的改派记录和原移动事件延迟也在同一事务提交。

## 验证

运行 **maintenance-test.cmd**：真实隔离 MySQL 的12组场景、53项断言通过。
覆盖双设备故障、成功／失败自检、显式开放、预约与入口预览、在用车辆计时计费、等待改派、排期与取消、审计失败回滚、历史回放、持久化恢复、并发故障和开放、机场／数据库隔离及新批次继承。
测试独占本副本 `target/integration-it/data`、回环端口33315，并在结束时停止测试数据库。

已有功能回归入口：`settlement-test.cmd`（26组／132项）、`local-integration-test.cmd`（8组／29项）、`statistics-test.cmd`（13组／47项）。这些测试亦已通过。
`maintenance-test.cmd`、`statistics-test.cmd` 与 `local-integration-test.cmd` 共享隔离测试实例，必须顺序运行。

界面现场验证已在 `WEST-L08-01` 完成：摄像头故障 → 空闲车位变黑并显示控制中心告警 → 维修自检 PASS 后仍为 READY TO REOPEN → 手动 Reopen bay 恢复 AVAILABLE／OPEN，三次操作均可在历史中查看。该车位已恢复开放，模拟保持暂停。
同时修正了维护页重复刷新打断输入、启动器通过 Oracle Java 跳板导致重复窗口的问题；重复运行启动入口只保留一个本地实验窗口。

演示程序使用本副本自己的端口33314和 `target/settlement-demo/data`，与上述测试分开。编译产物、数据目录和日志均在 target 中。
