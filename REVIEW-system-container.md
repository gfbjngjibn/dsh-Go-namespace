# Android 系统容器代码审查

## 当前处理状态（2026-12-04）

以下编号对应本文件的首轮审查。R1–R5 和 R9 的处理在 `e54872993`，手机桥和登录的真机结果对应 arm64 APK `12041620`。

| 编号 | 状态 | 修复范围和验证结果 |
|---|---|---|
| R1 备份恢复 | 部分修复 | 删除旧容器之前已通读 gzip，截断和 CRC 损坏有单测覆盖。当前仍会在校验后原地恢复。讨论的 App 导出标识（magic）尚未实现。 |
| R2 局域网访问 | 代码已修 | 关闭开关时，IPv4、IPv6 均显式丢弃发往容器的新转发连接。热点客户端的实际连通性待 V4e 验证。 |
| R3 停机误判 | 代码已修 | 删除、重置和退出改用启动器确认结果。真机独立状态目录已验证锁超时报错，释放锁后可重试。App 内停止和删除流程见待验 V1。 |
| R4 备份与引擎互斥 | 代码已修 | 原生入口与界面都检查本机引擎状态，启动会等待备份或恢复释放锁。真机并发场景待 V2 验证。 |
| R5 状态文件符号链接 | 已加固，真机已验 | `open_state()` 使用 `O_NOFOLLOW`。真机用符号链接作锁文件时，启动器报错，外部文件属主保持原值。 |
| R6 VPN 下首次启动 | 已修 | 系统容器从首次启动就使用 Unix socket，启动和延迟检查均不依赖 TCP 偏好。单测覆盖已保存 TCP 偏好，VPN 开启的真机已完成手机桥握手并列出工具。未清除用户数据重演首次安装。 |
| R7 转发目标来源 | 已修 | 启动器只接收 App 本次创建的内存端点。已删除从客体 `bridge.json` 回读宿主端口的路径，启动参数有单测覆盖。 |
| R8 relay 发送目标 | 已修 | 已删除固定网关回退。系统容器只发布本次手机桥的 Unix 端点，兼容启动的 TCP 回退只连 `127.0.0.1`。 |
| R9 宿主网络规则清理 | 部分修复 | `ip rule` 删除已限定子网，真机临时规则验证通过。TCPMSS 清理仍可能匹配相同的外部规则。 |
| R10 OpenAI SIWC 登录入口 | 已修，真实账号授权待验 | 正式 App 已显示 OpenAI 官方订阅入口。真机验证了原生凭据库握手、模拟 OAuth 回调和取消后的端口回收。 |
| R11 App 读取容器 `/home` | 已知限制，保留 | 聊天附件仍无法直接读取仅在容器挂载命名空间可见的文件。 |

## 首轮审查（`86d585e17`）

**当时结论：Request changes。** 优先修复恢复失败时的数据丢失、停机误判，以及局域网开关未完整落实的访问限制。最近的手机桥修复还遗漏了 VPN 覆盖 App 时的首次启动。

| 审查范围 | 取值 |
|---|---|
| Fork 与分支 | `gfbjngjibn/dsh-Go-namespace` 的 `system-container` |
| 已审版本 | `86d585e176760846ca63af47b984f9142e6ab367`，审查时本地与 fork 远端一致 |
| 提交筛选 | 分支中作者匹配 `gfbjngjibn` 的 26 个提交，含 4 个上游同步合并。上游只用于核对调用契约 |
| 比较基线 | 分支最后合入的上游提交 `578b0432b`。审查时上游最新为 `1eb4b54d6` |
| 验证边界 | 源码、桌面单测与 Android NDK 编译。本轮无真机。下列代码链接固定到已审版本 |

## 数据与宿主边界

### R1 · P1 · 损坏的备份能导致原容器丢失

`restore()` 检查文件名和 `isFile` 后，先调用 `remove()` 删除旧 rootfs、状态和存储镜像，再安装基础镜像，最后才打开备份。选中截断的归档、解包时空间耗尽，或基础镜像安装失败，都可能留下一个无法恢复的旧容器。归档读到一半才失败时，共享的 `/root` 还可能已被部分覆盖。[SystemContainer.kt:536](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/runtime/SystemContainer.kt#L536) · [SystemContainer.kt:576](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/runtime/SystemContainer.kt#L576)

**修复与验收。** 在独立位置完成恢复，共享 `/root` 的覆盖也应纳入提交或回滚步骤。用截断归档和写入失败两种情况验证，失败后旧容器仍可启动，原有文件内容保持完整。

### R2 · P1 · 关闭局域网访问后，新连接仍可能被宿主放行

关闭分支保留发往容器网桥的 `ESTABLISHED,RELATED` 放行规则，并删除无条件放行规则。新连接会继续匹配宿主 `FORWARD` 链的后续规则。若局域网有到容器网段的路由，且后续规则或默认策略允许转发，容器服务仍可达。代码能确认规则缺口；具体 ROM 的默认策略决定它是否在该设备上显现。[dshns.c:1267](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/runtime/container/dshns.c#L1267)

**修复与验收。** 在发往容器网桥的转发路径明确落实开关。关闭时允许已有连接的回包，拒绝其余入站转发。覆盖 IPv4、IPv6 和宿主默认允许转发的情况，并核对手机自身访问容器的行为。

### R3 · P1 · 删除、重置和退出可能把仍在运行的容器判为已停

Kotlin 用 `init.pid` 的修改时间与推算出的开机时间比较。系统时钟向前校正足够多时，仍在运行的容器也会被判为已停；`remove()` 据此跳过停止步骤。C 端另有一处误报：强杀后的等待循环可以耗尽，`teardown_wait()` 也不返回锁是否已取得，调用方仍打印 `stopped`。这会让上层在 init 或清理过程尚未结束时继续动作。[SystemContainer.kt:164](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/runtime/SystemContainer.kt#L164) · [SystemContainer.kt:576](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/runtime/SystemContainer.kt#L576) · [dshns.c:2187](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/runtime/container/dshns.c#L2187) · [dshns.c:2218](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/runtime/container/dshns.c#L2218)

**修复与验收。** 删除、重置和退出以启动器确认的进程身份及清理锁为准。分别覆盖时钟前跳、init 未退出和清理锁超时，三种情况下都应保留数据并给出可重试的结果。

### R4 · P1 · 备份和恢复允许与其他本机引擎并发读写同一个 `/root`

操作入口只检查 `!engineInside()`。PRoot、Direct 或 tawcroot 正在运行时都能通过。备份读取的、恢复命令绑定并覆盖的 `/root`，正是这些模式存放会话和配置的目录。恢复可能覆盖活动会话，备份可能包含不同时间点的文件。[SystemEngine.kt:198](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/runtime/SystemEngine.kt#L198) · [SystemContainer.kt:247](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/runtime/SystemContainer.kt#L247)

**修复与验收。** 让备份、恢复与所有本机引擎的启动和运行互斥，覆盖操作开始后又请求启动的顺序。运行兼容引擎时，界面与原生调用应一致要求先停引擎。

### R5 · P1 · 宿主 root 打开状态文件时会跟随符号链接

启动器使 App 成为状态目录的属主。`open_state()` 按路径打开其中的文件，然后执行 `fchown`，部分调用还带有 `O_TRUNC`。如果有权写该目录的进程将状态项替换成符号链接，特权操作就可能作用在状态目录之外。影响取决于目录写权限和宿主安全策略；本轮只确认了代码中的文件处理行为。[dshns.c:1060](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/runtime/container/dshns.c#L1060) · [dshns.c:1789](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/runtime/container/dshns.c#L1789) · [dshns.c:1857](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/runtime/container/dshns.c#L1857)

**修复与验收。** 把需要由宿主 root 写入的状态置于受保护的目录，从可信目录描述符打开并检查目标，再执行修改。验证异常文件类型会使操作明确失败，目录外的文件内容和属主保持完整。

## 手机桥与 VPN

最近的 `119d2023b` 把手机桥的网关监听交给 `dshns exec`。以下三项分别涉及端口分配时机、宿主端口的可信来源，以及客体发送令牌的目标。

### R6 · VPN 下首次启用容器可能整次没有手机工具

`tcpFallback` 默认关闭。首次启动若 App 成功创建抽象 Unix socket，就不会预分配 TCP 端口；容器有独立网络命名空间，访问不到这个 socket。此时 `dshns exec` 的参数中没有 `--gateway`。引擎就绪后的延迟检查才调用 `addTcp()`，由 App 自己监听网关，仍会遇到这次修复针对的 VPN 限制。第二次启动会读取已保存的 TCP 偏好，表现不同。历史交接明确记载，一加 15 的那次验证在启动前就已有 TCP。[PhoneControl.kt:467](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/phone/PhoneControl.kt#L467) · [PhoneControl.kt:508](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/phone/PhoneControl.kt#L508) · [PhoneBridge.kt:110](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/phone/PhoneBridge.kt#L110) · [system-container-history.md:1519](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/handoff/system-container-history.md#L1519)

**修复与验收。** 系统容器启动时先分配本次手机桥端口，再构造 `dshns exec` 命令。用无历史 TCP 偏好的输入验证第一次启动已经带有 `--gateway`。VPN 下能否在首轮建立真实连接留待真机验证。

### R7 · 宿主转发端口来自客体可写的配置副本

App 已持有这次手机桥真实监听的 `PhoneGuest.Endpoint`。启动器仍从共享目录的 `bridge.json` 回读 `tcpPort` 并传给 `--gateway`。容器服务可以跨引擎重启继续运行，文件值与内存端点一旦不一致，转发进程就会以 App 的 UID 连接另一个宿主回环端口。[DshProcess.kt:214](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/runtime/DshProcess.kt#L214) · [SystemContainer.kt:271](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/runtime/SystemContainer.kt#L271) · [dshns.c:1412](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/runtime/container/dshns.c#L1412)

**修复与验收。** 直接把本次启动得到的原生端点传给启动器。验证客体配置缺失或与原生端点不一致时，宿主转发目标仍由本次真实监听决定。R6 和 R7 可以在同一处启动接线中修复。

### R8 · 客体 relay 可能把手机桥令牌发给错误的监听者

relay 在存在 TCP 端口时依次尝试 `127.0.0.1` 和 `10.213.0.1`，TCP 一连接就发送本次令牌。系统容器里的回环地址属于客体，若同一端口已有客体服务，令牌会发给它。普通模式下，前面的本地端点都连接失败后，固定网关地址也可能指向当前局域网或 VPN 的另一台主机。源码确认了发送顺序，本轮未观察到实际令牌外发。[PhoneGuest.kt:223](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/phone/PhoneGuest.kt#L223) · [PhoneGuest.kt:243](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/phone/PhoneGuest.kt#L243)

**修复与验收。** 按启动模式生成端点列表。普通模式只使用宿主本地端点，系统容器只使用为该次启动配置的容器端点。分别验证连接失败和端口重合时的目标选择，测试只用占位令牌。

## 宿主网络与功能兼容

### R9 · 容器启动或停止时可能删除其他组件的网络规则

`net_setup()` 开始时先运行清理。清理按优先级 `6060`、`6070` 删除策略路由，还删除没有容器接口限定的 TCPMSS 规则。若 VPN 或其他宿主组件已安装相同优先级的路由或相同规则，首次启动就可能改动它们。[dshns.c:1557](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/runtime/container/dshns.c#L1557) · [dshns.c:1580](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/runtime/container/dshns.c#L1580)

**修复与验收。** 让容器的规则可区分，并只删除属于容器的条目。验证启动前已有的同优先级路由和 TCPMSS 规则在启动、停止后仍然存在。

### R10 · 系统容器模式无法注册 OpenAI SIWC 提供方

Android 凭据存储只监听宿主抽象 Unix socket。客体位于独立网络命名空间，读取宿主标识失败后，`openSiwcStore()` 返回空值，认证插件随即跳过 `openai-siwc` 注册。此结论限于 SIWC 这条登录通道。[SiwcStoreBridge.kt:34](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/runtime/SiwcStoreBridge.kt#L34) · [store.mjs:95](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/assets/engine/auth/siwc/store.mjs#L95) · [index.mjs:99](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/assets/engine/auth/index.mjs#L99)

**修复与验收。** 若系统容器需要支持 SIWC，应提供保留现有对端鉴权的跨命名空间通道。验证提供方注册、原生凭据存储访问和浏览器回调三个环节。

### R11 · 容器 `/home` 下的文件能在客体读取，App 却可能报文件不存在

容器将 ext4 镜像中的目录绑定到 `/home`。Android 端的 `GuestFiles` 把这个路径映射到未挂载镜像的 `files/system/rootfs/home`。例如客体生成 `/home/ubuntu/report.pdf` 后，聊天附件仍从宿主目录查找，解析不到便返回 `missing`。[dshns.c:689](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/runtime/container/dshns.c#L689) · [GuestFiles.kt:98](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/files/GuestFiles.kt#L98) · [artifact_files.dart:205](https://github.com/gfbjngjibn/dsh-Go-namespace/blob/86d585e176760846ca63af47b984f9142e6ab367/app/lib/state/artifact_files.dart#L205)

**修复与验收。** 对仅在客体挂载命名空间可见的产物，走具有相应文件授权的引擎读取接口。验证普通附件和图片快照都能取回客体实际写入的字节，同时保留共享 `/root` 路径的现有行为。

## 已执行的本地验证

以下结果对应 `86d585e17`。

| 检查 | 结果 |
|---|---|
| Android JVM，`./gradlew --offline :app:testArm64DebugUnitTest`，按类过滤 | `SystemContainerTest` 18 项、`SystemModeTest` 4 项、`SystemCheckTest` 6 项、`PhoneBridgeContainerTest` 1 项、`GuestFilesSystemTest` 3 项，共 32 项通过 |
| Flutter，`flutter test --no-pub test/settings/direct_engine_settings_test.dart` | 21 项通过。首次运行被本地代理阻断测试 WebSocket，关闭代理后通过。环境缺少 Light 字重，测试沿用项目交接记录中的 Regular 替代 |
| Android NDK 28.2，`aarch64-linux-android26-clang -static -O2 -Wall -Wextra -Werror -s` 编译 `runtime/container/dshns.c` | arm64 编译通过 |
| `python3 app/tool/l10n_merge.py --check`、`python3 app/tool/guide_sync.py --check`、`git diff --check 578b0432b...HEAD` | 全部通过 |

## 待真机回答的两个问题

1. 目标 ROM 在热点或 VPN 开启时，原有的 IPv4、IPv6 `FORWARD` 规则分别怎样处理发往容器的新连接？这决定 R2 在该设备上的实际暴露范围。
2. VPN 覆盖 App 且没有历史 TCP 回退偏好时，第一次启动系统容器能否在同一次引擎运行中完成手机桥认证？历史记录只覆盖了启动时已有 TCP 的情况。

R1、R3、R4 的数据保护条件，以及 R6、R7 的启动参数来源，都可以先通过代码和本地回归验证。真机验证由维护者另行安排。

---

# 首轮回应与修复（`e54872993`）

> 2026-12-04，Claude Code（Opus 5.5）回应。修复在提交 `e54872993`（基于 `86d585e17`，现已推送到 fork）。每条都对照源码核对过。下面的定级是回应方的看法，和审查原文不同的地方会说明理由。

| 条目 | 核实结果 | 回应方定级 | 处理 |
|---|---|---|---|
| R1 恢复先删后读 | 属实 | 中 | **已修**：删除前先把备份完整读一遍 |
| R2 局域网访问关闭后仍可能放行 | 属实；从真机规则看 IPv6 会放行（还没做实际连接测试） | 中 | **已修** |
| R3 停机误判 | 属实 | 高 | **已修**（C 端和 App 端都改了） |
| R4 备份/恢复与其他引擎并发 | 属实 | 高 | **已修** |
| R5 状态文件跟随符号链接 | 代码行为属实，但不构成越权 | 低 | **已加固**（`O_NOFOLLOW`） |
| R6 VPN 下首次启动没有手机工具 | 属实 | 低 | 待定，见「手机桥与 SIWC 的后续方案」 |
| R7 转发端口来自客体可写的文件 | 理论上成立 | 低 | 待定，同上 |
| R8 relay 可能把令牌发错地方 | 基本不成立 | 忽略 | 待定方案里顺带删掉那个目标 |
| R9 清理时可能删掉别人的规则 | 属实 | 低 | **`ip rule` 已修**；TCPMSS 规则没改 |
| R10 系统容器下没有 SIWC | 属实，已上真机确认原因 | 取决于是否使用 | 待定，见「手机桥与 SIWC 的后续方案」 |
| R11 `/home` 下的文件 App 读不到 | 属实；交接文档 §5 早已登记 | — | 不修 |

## R1 · gzip 损坏预检已修

- **改法。** `SystemContainer.restore()` 在调用 `remove()` 之前，先用 `unpackedSize()` 通过 `GZIPInputStream` 把整个备份读到底。文件被截断会抛 `EOFException`，CRC 不符会抛 `ZipException`，两种都在删除旧容器之前就失败，日志里是 `backup … is damaged or incomplete (…); the system container was left as it was`。新增单元测试 `SystemContainerTest.aBackupCutShortOrDamagedFailsItsCheckBeforeTheRestoreDeletesAnything`。
- **没采纳"在独立位置恢复、再整体切换"。** 共享的 `/root` 是原地覆盖的，要把它纳入回滚，就得先给 PRoot 的 `/root` 做快照，代价和收益不成比例。备份校验通过之后，后面任何一步失败（空间不够、镜像解压失败），都可以用同一份备份再恢复一次，最终得到的正是备份里的状态，而这正是用户点"恢复"时想要的。
- **没做剩余空间预检。** 备份里的 `/root` 是原地覆盖的，不额外占空间。如果按解压后的总大小去估算，会把实际装得下的恢复也拒掉；而且就算先删掉容器也绕不过去，因为 `/root` 那部分始终被算在里面。
- 备份本身是先写 `.partial` 再改名的，所以截断的备份基本只会来自拷贝或传输不完整。

## R2 · 已修

- **真机现状**（一加 15，ColorOS 16，热点关闭）：IPv4 的 `tetherctrl_FORWARD` 末尾有一条 `-j DROP`；IPv6 的同名链是空的；两族 `FORWARD` 的默认策略都是 ACCEPT。按这些规则推断，修复前在局域网访问关闭的情况下，IPv4 的新连接会被 netd 挡住，**IPv6 的新连接却会被转发进容器**（实际连接测试留在 V4e）。前提是对端把 `fd10:213::/64` 路由到手机；热点客户端把手机当作 IPv6 默认路由时，这个前提就成立。
- **改法。** 局域网访问关闭时，`net_base_rules()` 给 IPv4 和 IPv6 都加一条 `-o dsh-br0 -m state ! --state ESTABLISHED,RELATED -j DROP`；打开时删掉；`net_cleanup()` 在停容器时清掉。它和放行回包的那条规则匹配的连接状态互不重叠，所以 netd 冲掉规则、我们按任意顺序补回来都不会出错。
- 手机自己访问容器走的是 OUTPUT 链，不经过 FORWARD，不受这条规则影响。

## R3 · 已修

- **`dshns stop`。** `teardown_wait()` 现在会返回是否拿到了锁；`stop_done()` 只有在拿到锁时才打印 `stopped`。下面三种情况都以非 0 退出，并在 stderr 说明原因，可以重试：强杀之后 init 还在；锁 10 秒内没有释放；锁文件打不开（包括它是符号链接的情况）。如果 state 目录根本不存在，视为从来没启动过，照常打印 `stopped`。
- **App 端。** 新增 `SystemContainer.stopIfRunning()`：只要有 `init.pid` 就去问 `dshns stop`，过期的 `init.pid` 它会立刻回答；没有 `init.pid` 就认为从没启动过，连 su 都不调用。删除、备份、重置（`SystemEngine.stopForReset`）、「退出 DSH Go（含容器）」都改用它，不再依赖 `running()` 的 mtime 推算。这正是 CLAUDE.md 里"危险操作以主机/引擎的实际回答为准"那条规则。
- `running()` 仍保留，用于状态显示和 `start()`。`backup()` 去掉了它自己的 `running()` 检查，因为 `dshns run` 本身就会拒绝正在运行的容器（它要拿锁，还会检查 `running_init()`）。

## R4 · 已修

- **原生端。** `SystemEngine.action` 处理备份和恢复时，要求 `host.engine == null && phase !in ENGINE_BUSY`。
- **界面。** 只要有任何引擎处于运行、启动、停止或安装中，引擎页的「备份系统容器」「从备份恢复」就变灰，并显示新文案 `phoneSystemBackupStopEngine`：「备份和恢复要读写 /root，请先停止引擎。」（中英文都有）。
- **先后顺序。** 不走系统容器的启动，现在也会在 `SystemEngine.beforeLaunch()` 里先等 `lock`；所以备份或恢复进行中请求的启动，会等它做完再继续。系统容器自己的启动本来就要拿这把锁。

## R5 · 已加固，定级不同意 P1

- **理由。** 容器里看不到 state 目录：pivot_root 之后没有把它绑定进去。能写这个目录的只有宿主上以 App uid 运行的进程，而 App uid 本来就能用 su（KernelSU 按 uid 授权），所以这里构成不了新的越权。交接文档 §5 对 `make_nodes()` 跟随 `state/dev` 下的软链接，下过同样的结论。
- **还是加固了。** `open_state()` 加上了 `O_NOFOLLOW`，真机对照结果见「验证 · 已完成」。没有做审查建议的"受保护目录 + 目录描述符"那套改造。

## R6 / R7 / R8 / R10 · 首轮待定，本轮已修

以下是首轮回应对旧实现的判断。本轮实现与验证结果见文首状态表和下文「Unix 手机桥与登录的验证」。

- **R6** 只在装好 App 或清数据后、第一次以系统容器启动、并且 VPN 覆盖了 App 的那一次引擎运行里出现；之后 TCP 偏好会持久化下来，重启引擎就恢复。
- **R7** 要求容器里的进程恰好在 `prepareLaunch` 写 `bridge.json` 和 `DshProcess.start` 读它之间（同一个 worker 线程，间隔不到一秒）把文件改掉。另外，容器 root 本来就读得到 `bridge.json` 里的令牌。
- **R8** 在系统容器里，容器 root 本来就能读到 `bridge.json`（含令牌）。在普通模式下，前两个目标都连不上，说明桥已经停了；令牌下次启动就会换，而 App 的桥不在局域网上监听，外泄出去的令牌用不了。
- **R10** 属实，原因已在真机上确认，见下一节。

## R9 · `ip rule` 已修，TCPMSS 没改

- **`ip rule`。** 删除时带上子网：`to <子网> pref 6060`、`from <子网> pref 6070`。停容器时的清理和 `net_policy()` 里的重建都改了。真机上用优先级 6061/6062 的临时规则确认过：子网不符的删不掉，相符的才删。
- **TCPMSS 没改。** 给它加接口限定会改变 VPN 下的 MSS 行为，需要单独上机验证。真机上 netd 自己的 MSS 规则放在它自己的 `tetherctrl_mangle_FORWARD` 链里；只有当别的组件在 `FORWARD` 链上直接加了一条一字不差的规则时，我们才会误删。

## R11 · 不修

这是交接文档 §5「`/home`、设备节点、签名」第一条早已登记的已知限制；`/var/lib/docker` 等目录一直是这样。

## 审查留给真机的两个问题

1. **部分回答。** 热点关闭时的情况见 R2。热点打开后 netd 会往链里加规则，那部分留在 V4e 验证。
2. **没测。** 如果采用下一节的方案，第一次启动也不再依赖 TCP，这个问题就不存在了。

## 手机桥与 SIWC 的首轮提案（历史记录）

最终实现采用专用参数 `--phone-socket` 和 `--siwc-socket`，两者都从本次启动的内存端点取值，并在转发前核验对端 UID。下文的通用 `--unix` 参数和读取 `bridge.json` 是当时的设想。

**真机定位**（一加 15，2026-12-04，App 正在运行，引擎在系统容器里）。探测程序只发 32 字节挑战，收到回答就断开，从不发操作码，所以不会碰到凭据库。

| 探测身份 | 网络命名空间 | 结果 |
|---|---|---|
| root，`u:r:ksu:s0` | 宿主 | 能连上；App 因为 uid 不对，直接断开 |
| App 的 uid 10436，`ksu:s0`（`dshns` 转发子进程就是这个身份） | 宿主 | 能连上；App 认可 uid，返回 32 字节 HMAC |
| App 的 uid，`ksu` 加 App 的级别 `s0:c180,c257,c512,c768` | 宿主 | 同上 |
| App 的 uid，`ksu:s0` | 引擎所在的容器 | `Connection refused` |

SELinux 是 Enforcing，没有 avc 拒绝记录。引擎进程的环境变量里有 `DSH_APP_SIWC_SOCKET_SECRET`，说明它拿到了地址，只是在容器的网络命名空间里，那个抽象名字上没有人在监听。

**方案。** 手机桥和 SIWC 都用同一个机制：`dshns exec --unix NAME`（可以给多个）在容器的网络命名空间里，用同样的名字监听抽象 socket；每来一个连接，就降到 App 的 uid（照搬现成的 `become_app()`），在宿主那边连 App 的 socket，然后双向转发。容器里的 relay 脚本本来就先试抽象 socket；SIWC 的 HMAC 握手原样穿过。上游的 `store.mjs`、`SiwcStoreBridge.kt` 都不用改。

**好处。**
- 不再经过 TCP，VPN 那条 `IIF_MATCH` 规则管不到 Unix socket。
- R6 消失：桥每次启动都会先建抽象 socket，不依赖 TCP 偏好。
- R8 消失：删掉 `10.213.0.1` 这个回退目标。
- R10 解决。
- R7 缩小。手机桥的 socket 名还得从 `bridge.json` 读，因为 `PhoneControl` 里的 `bridge` 是私有的，而 `PhoneControl.kt` 和上游完全一致，不想动它。读出来以后要严格校验格式：`dsh-app.phone.` 加 16 位十六进制。这个校验是必须的：转发子进程在 `ksu` 域里，不受普通 App 那套 SELinux 限制，名字不校验的话，容器能借它连到系统的抽象 socket。SIWC 的名字从启动参数里取，在内存里，可信。
- 和上游的差异变小：`PhoneBridge.kt`、`PhoneGuest.kt` 恢复成和上游一模一样；`ContainerGateway.kt` 和它的测试删掉；`dshns` 的 `gateway_relay` 删掉。

**代价。**
- 反方向（容器里的引擎 → `dshns` 在容器里的监听）还没测过。
- App 的抽象 socket 连续三次都建不起来、只剩 TCP 时，容器就没路可走了。这种情况很少见。
- App 的 uid 检查只能证明"连接来自 `dshns`"，真正的门槛是令牌和 HMAC 密钥。这一点和现在的网关方案相同。
- 11-30 在一加 15 上开着 VPN 验证过的网关方案会被替换掉，要重新验一遍。

**工作量。** `dshns.c` 加 Unix 转发、删网关转发，净增几十行；`SystemContainer.execCommand` 接收 socket 名；`DshProcess.kt` 改一行；再加上测试。

**不装 APK 就能做的最小验证。** 把新 `dshns` 传到手机上，用 `exec --unix <名字>` 进入正在运行的容器，在容器里用 node 连那个抽象名字，看能不能拿到 SIWC 的 HMAC 回答。

---

# 验证

## Unix 手机桥与登录的验证（2026-12-04）

一加 15（PLK110，Android 16，SELinux Enforcing），系统容器模式，VPN 开启。手机桥先在 APK `12041452` 上验证，再用同时包含 SIWC 的正式 APK `12041620` 复测。

| 检查 | 实测结果 |
|---|---|
| 手机桥 | 容器 root 完成 MCP `initialize`、`ping` 并通过 `tools/list` 列出 16 个工具。最终包复测了初始化和工具列表。本轮未执行屏幕操作。 |
| UID 限制 | 容器 root 可连手机桥、凭据库和登录回调控制端点。容器 UID 65534 在协议握手前即被断开。凭据库向 root 返回了 HMAC 挑战应答。 |
| 登录入口 | 系统容器运行时，正式 App 的「设置 → 模型 → 官方」显示「OpenAI · ChatGPT 官方订阅」。 |
| 授权回调 | 从宿主回环地址访问容器内的回调处理器。错误的 OAuth state 返回 HTTP 400，正确的返回 200。模拟授权服务完成 PKCE 换码和签名令牌验证，成功和取消后宿主临时端口都已关闭。测试授权只存于内存，真实账号授权及其保存、重载、清除尚未验证。 |

引擎认证测试 119 项通过。Android JVM 全量复跑 2532 项通过，首次运行中失败的一项手机任务恢复测试单独重跑也已通过。arm64 启动器和正式 APK 均构建成功。

## 已完成（2026-12-04，Claude Code）

**本机。**
- Kotlin 单元测试全量 2530 项通过（`./gradlew --offline :app:testArm64DebugUnitTest`）。
- `flutter analyze` 没有问题。
- `l10n_merge.py --check`、`guide_sync.py --check`、`git diff --check` 都通过。
- `dshns.c` 用 NDK 28.2 `aarch64-linux-android26-clang -static -O2 -Wall -Wextra -Werror -s` 编译通过。

**真机，没装 APK**（一加 15）。把新编的 `dshns`（sha256 `14203baa…`）传到 `/data/local/tmp`，和 APK 里现有的 `libdshns.so` 对照着跑，用的是测试用的 state 目录，没碰用户的容器：

| 用例 | 旧版 | 新版 |
|---|---|---|
| 没有 state 目录 | `stopped` | `stopped` |
| 过期的 `init.pid` | `stopped` | `stopped` |
| 另一个进程占着锁 | 等 10 秒后照样打印 `stopped` | 等 10 秒后报 `teardown has not finished in 10s` / `not stopped; stop again`，退出码 125 |
| 锁释放后再停一次 | `stopped` | `stopped` |
| `lock` 是指向外部文件的符号链接 | 跟出去，把外部文件属主从 2000 改成 0 | 报 `Too many symbolic links encountered`，外部文件属主仍是 2000:2000 |

**其他命令核对。**
- 新 DROP 规则用 `iptables -C` / `ip6tables -C` 检查，写法都被接受（退出码 1，意思是规则不存在，不是语法错误）。
- `ip rule del` 带子网的写法按预期工作（见 R9），临时规则已删掉。
- 宿主 FORWARD 链的现状见 R2。

测试文件和二进制都已从手机上删掉。

## 首轮修复的待验用例（V1–V6）

### 执行者须知（必须遵守）

- 先读 `HANDOFF-system-container.md` 的 §2（设备操作）和 `CLAUDE.md`。
- 设备是一加 15（PLK110），App 的 uid 是 10436，VPN 用 v2rayNG。adb 在 `~/android-sdk/platform-tools/adb`，开始前先 `adb devices` 确认设备在线。
- 以 root 执行命令要写成 `adb shell su <<'EOF' … EOF`（`adb shell su -c 'a; b'` 只有 a 以 root 运行）。
- 传文件用 `adb exec-in "su -c 'cat > /data/local/tmp/<新文件名>'" < 文件`，传完两边核对 sha256。**不要用 `adb push`，也不要重启 adb server。**
- **不要对 App 的数据目录做递归 grep，也不要整段读里面的文件。** `files/system/storage.img` 是 32 GB 的稀疏文件，曾经让平板 OOM 崩溃重启。查日志只看 `files/runtime/logs/` 和 `files/system/state/monitor.log`。
- agent 正在用手机操控时，不要跑 `runtime/container/tests/ui.py`（它的 `uiautomator dump` 会中断那一轮）；看 agent 进度用 `runtime/container/tests/trace.sh`。
- **不要测「重置」**（会删数据），除非用户明确同意。不要 commit、不要 push。
- 不要回显 API key、手机桥令牌或 SIWC 密钥。`bridge.json`、`/proc/*/environ`，以及 su/`dshns` 进程的 cmdline 里都有这些。

### 准备

1. 构建运行时：`source ~/dev/env.sh; unset PUB_HOSTED_URL`，然后 `runtime/build-runtime.sh --system-only arm64-v8a`。预期：系统镜像字节不变，`system.json` 里的 launcher sha256 变了。把新 sha256 记下来。
2. 构建 APK：`tooling/build-apk.sh -f arm64`。要带伙伴素材包，不要加 `--no-companion`；Gradle 代理按 HANDOFF §2 处理（临时加一个 `init.d` 脚本，打完连同目录删掉）。打完如果 `app/pubspec.lock` 被改了，`git checkout` 回去。记下构建号和 APK 的 sha256。
3. 装之前，先在 App 里用**旧版**备份系统容器：先停引擎，再在引擎页点「备份系统容器」。记下备份文件名，后面 V3 要用。
4. 安装：`exec-in` 传到 `/data/local/tmp/dshgo-<构建号>.apk`，两边 sha256 一致后，在 su 里执行 `pm install -r -t`，再删掉临时文件。装完用 `dumpsys accessibility` 确认 App 的无障碍服务还在。
5. 启动引擎。预期日志里有 `system container runs with an older runtime or other binds; restarting it`（launcher 变了，按设计会重启一次容器）。

**建议执行顺序：** V6 → V4 → V5 → V2 → V3a → V1c → V3b → V1a → V1b。V1c 会删掉容器，V3b 再用准备第 3 步的备份把它恢复回来。

### V1 停止与删除（R3、R5）

- **V1a** 先停引擎，再在引擎页点「停止容器」。预期：日志里有 `[dsh-app] system container stopped`；`files/system/state/init.pid` 不在了。
- **V1b** 用「退出 DSH Go（含容器）」。预期：容器停下、App 退出；重新打开 App、启动引擎后，引擎和容器都能回来。
- **V1c**（会删掉容器）让容器运行着，直接重启手机。开机后先不要启动引擎（如果开了开机自启，先关掉）。在引擎页点「删除系统容器」。预期：日志里先出现 `system container stopped`（`dshns` 对过期的 `init.pid` 会立刻回答），然后是 `system container deleted`；不出现 `did not stop`。

### V2 备份/恢复与引擎互斥（R4）

- **V2a** 先停引擎，关掉「系统容器」启动方式，再用兼容启动（PRoot 或 tawcroot）启动引擎。预期：引擎页的「备份系统容器」「从备份恢复」都是灰的，副标题是「备份和恢复要读写 /root，请先停止引擎。」。
- **V2b** 停引擎。预期：两项都能点了。
- **V2c** 点「备份系统容器」，然后**立刻**启动引擎。预期：引擎一直停在「启动中」，直到备份完成才继续启动；日志里备份完成那一行出现在引擎启动那几行之前。
- **V2d** 把「系统容器」启动方式打开回来。（V2c 产生的那份备份可以留着当第二份。）

### V3 恢复前校验（R1）

- **V3a** 在 su 里，把一份好的备份复制到 `/sdcard/Download/DSH-Go/backups/dsh-system-20000101-000000.tar.gz`，再用 `truncate -s` 把它截到一半大小。在引擎页恢复这一份。预期：日志里先是 `checking backup`，然后是 `is damaged or incomplete (Unexpected end of ZLIB input stream); the system container was left as it was`；容器还在，能正常启动；`/root` 没变（比如对照 `/root/workspace` 的文件列表）。最后删掉这份截断的文件。
- **V3b** 恢复准备第 3 步的那份好备份。预期：日志里依次出现 `is whole (N MB unpacked)`、删除、解压镜像、解包，最后是 `restored from … in Ns`；之后启动引擎，以前的对话还在，容器里以前装的东西也还在。

### V4 局域网访问（R2）

- **V4a** 局域网访问关闭、容器运行时，执行 `iptables -w -S FORWARD; ip6tables -w -S FORWARD`。预期：两族都有 `-o dsh-br0 -m state ! --state RELATED,ESTABLISHED -j DROP` 和放行回包的那条 ACCEPT；没有 `-o dsh-br0 -j ACCEPT`。
- **V4b** 用 `runtime/container/tests/cx.sh` 在容器里执行 `curl -4 -sS -m 10 -o /dev/null -w '%{http_code}\n' https://www.baidu.com`，再执行一次 `-6` 版本。v2rayNG 开着、关着各测一次。预期：结果和修复前一样；IPv6 取决于上行网络有没有 IPv6，按实际情况记录。再让 agent 端到端回一条消息。
- **V4c** 打开局域网访问。预期：2 秒内两族的 DROP 规则和回包 ACCEPT 都消失，出现 `-o dsh-br0 -j ACCEPT`。再关掉，预期恢复到 V4a 的样子。
- **V4d** 停容器。预期：上面这几条规则都不在了。
- **V4e**（可选，需要第二台设备；用来回答审查的第 1 个问题）打开热点，让另一台设备连上并拿到 IPv6 地址。用 `cx.sh` 在容器里起一个 `python3 -m http.server 8000`。局域网访问关闭时，从那台设备执行 `curl -g -m 5 'http://[fd10:213::2]:8000/'`，预期超时，并且 `ip6tables -w -L FORWARD -v -n` 里那条 DROP 的计数增加；打开局域网访问后，预期能访问到。顺便记录热点开着时两族 `tetherctrl_FORWARD` 的内容。测完停掉那个 http.server。

### V5 只删自己的规则（R9）

- **V5a** 先停容器，加两条"外来"规则：`ip rule add to 10.250.0.0/16 lookup main pref 6060`，以及 `ip -6 rule add to fd10:250::/64 lookup main pref 6060`。然后启动引擎（容器会随之启动）。预期：`ip rule` 和 `ip -6 rule` 里 6060 优先级上都有两条，外来的一条加我们的一条。再停容器。预期：外来的两条还在，我们的那条没了。最后手动删掉这两条外来规则。

### V6 回归

- **V6a** 以系统容器启动引擎，让 agent 端到端回一条消息。
- **V6b** 开着 v2rayNG，让 agent 调用一次 `mcp__phone__screen`。用一次真实工具调用验证容器 root 经 Unix socket 访问手机桥。
- **V6c** 在引擎页重启一次引擎。预期正常。

### 结果（执行者填写）

| 编号 | 预期（简写） | 结果 | 关键日志或备注 |
|---|---|---|---|
| 准备 1 | launcher sha256 变了，镜像不变 | | |
| 准备 2 | 构建号、APK sha256 | 已完成 | `12041620`，SHA-256 `49f2cbc7ecb143ebc9be3e9e4839d2c94440157318d80aa8c8914f4bf1d64258` |
| 准备 3 | 用旧版做好备份 | | |
| 准备 5 | 容器因 launcher 变化重启一次 | | |
| V1a | 停容器后打印 `stopped`，`init.pid` 消失 | | |
| V1b | 退出（含容器）后能回来 | | |
| V1c | 重启手机后删除：先 `stopped` 再 `deleted` | | |
| V2a | 兼容引擎运行时，两项变灰并显示新文案 | | |
| V2b | 停引擎后两项可点 | | |
| V2c | 备份进行中请求的启动，等备份完成才继续 | | |
| V3a | 截断的备份被拒，原容器完好 | | |
| V3b | 好备份恢复成功，数据都在 | | |
| V4a | 两族都有 DROP 规则 | | |
| V4b | 容器上网正常（VPN 开、关各一次） | | |
| V4c | 开关在 2 秒内生效 | | |
| V4d | 停容器后规则都清掉 | | |
| V4e（可选） | 热点设备经 IPv6 连不进来 | | |
| V5a | 外来规则保留，自己的规则删掉 | | |
| V6a–c | 回归正常 | | |
