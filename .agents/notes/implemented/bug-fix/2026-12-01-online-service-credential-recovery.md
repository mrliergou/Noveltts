# Agent Note: 在线服务换 Key 与配置提交共用恢复日志

Status: implemented

## Problem

在线服务的 Key 密文和服务配置分两次落盘。普通异常会恢复旧密文，进程在两次提交之间退出时没有机会执行异常处理。启动后旧服务可能读到新 Key，跨来源编辑还可能丢失原凭据。

## Decision

当前身份兼容范围见[取消旧应用自动迁移](../simplification/2026-12-05-remove-legacy-app-migration.md)：仅保留旧凭据文件的密文复制与旧密钥读取，不改变本篇恢复顺序、显式清除和账号摘要约束。

复用现有配置恢复事务，将服务配置文件与在线凭据的 SharedPreferences 文件纳入同一次可恢复提交。沿用同一把配置锁、账号锁和应用冷启动恢复入口。普通异常同步回滚内存中的偏好，冷启动先恢复文件再读凭据。备份、导出和稳定音色 ID 的格式保持兼容。

[在线服务多 Key 调度](../architecture/2026-12-13-online-service-key-rotation.md)已将单凭据扩展为单服务多槽位 Key 池，继续沿用本篇的提交与恢复顺序。本篇持有写入与恢复契约。前台按需查看/复制已保存 Key 见[凭据管理](../feature/2026-12-01-saved-api-key-management.md)。读取不写配置或变更账号版本，与本事务分工维护；查看/复制的设备验收范围由该笔记单独说明。

[状态职责专项](../../rejected/architecture/2026-12-01-state-ownership-and-duplication.md)对备份/配置操作的拆分继续受本事务及锁顺序约束；迁出 ViewModel 不意味着把跨文件提交拆成独立写入，该专项已否决。

[主身份与旧身份兼容](../architecture/2026-12-05-noveltts-identity-and-legacy-compatibility.md)引入新密钥和版本化密文，旧密钥只读；读取不重加密，账号 stamp 不因迁移改变。主偏好文件名变化后的恢复集合随迁移更新，本篇的事务、锁顺序和冷启动先恢复保持。

## Alternatives considered

只在保存异常时恢复密文，日常成功路径开销小，但无法处理进程终止。另建一份带凭据版本的配置协议可以避免跨文件回滚，却要给已有服务、备份与恢复增加迁移逻辑。

## Consequences

在隔离的 Android 存储中，于密文提交后、配置替换前终止进程。冷启动恢复旧服务及匹配的旧密文。正常替换、异常回滚、删除和无 Key 备份导出均通过。跨设备仍需重新配置凭据。
