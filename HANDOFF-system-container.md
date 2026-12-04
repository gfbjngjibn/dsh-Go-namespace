# 交接：dsh-Go 本地引擎换容器（自用改造）

> 2026-11-10 拆分。本文只写**现在的状况**：决定、环境、关键事实、实现概览、已知问题、下一步。
> 每一轮怎么做的、验证记录、设计取舍、审查材料都在 [handoff/system-container-history.md](handoff/system-container-history.md)，节号保持原来的 §1–§11，本文里写「历史 §n」就是指它。真机测试脚本在 [runtime/container/tests/](runtime/container/tests/README.md)。
> **新会话先读本文，再读 `CLAUDE.md`；要动某一块时再翻历史里对应的节。** 新一轮的实现和验证记录写进历史文件末尾，本文只更新状态。

## 0. 现在到哪了

**2026-12-04**　一加 15 已装 arm64 APK `12041620`（1.5.0）。系统容器里的手机桥和 OpenAI 登录已改走 Unix socket，只允许容器 root 连接。VPN 开启时已列出手机工具，在正式 App 看到了 OpenAI 官方订阅入口，模拟授权回调也已走通。各审查项和真实账号等未验范围见[审查记录](REVIEW-system-container.md)。

- 分支 `system-container`，都已提交并推送到 fork：`09e4691`（第一期 + 存储、备份）、`6e688aa`（独立网络、Docker/Podman）、`1eaa590`（中继泄漏）、`c512310`、`66bb44e`（补内核后的一轮：必需内核项、pids、nft、IPv6）、`635f493`（交接）、`4017336`（2026-11-10 的一轮，见下一条）、`72e6d47`（交接拆分、`runtime/container/tests/` 的测试脚本）、`7c717ce`（第九个会话：时区跟随手机、实测记录），`a5a563e`（上游合并难度评估），**合并上游 `e73000e3`（v1.0.15）的合并提交** `7a6f3857`（第十到十二个会话，历史 §15–§18），以及之后的时区修复（历史 §18 末尾）。原来的分叉点是 `bf62b596`（2026-11-02，v1.0.9 之后）；合并后与上游的差异是 67 个文件。
- **`4017336` 里有什么**：第七个会话的改动（tun/FUSE 设备节点、`/home` 放进容器存储、签名带 launcher、启动失败时的清理、`PhoneBridge` 重绑、「容器存储」文案；历史 §10 末尾和 §11），加上审查后的三处小改（提示词加了"拒绝 root 的程序用 `ubuntu` 跑"一条、monitor 忽略 SIGPIPE、`dshns run` 失败时也清理 cgroup；历史 §12）。平板上的 APK 11102027（launcher `d37e6799…`）就是这个提交的代码，已在真机验收。
- **审查结论（2026-11-10，第八个会话）**：主线没有走歪。审查发现的问题和处理结果记在 §5 开头。
- **第九个会话（2026-11-10 晚）做了 §6 第 1 步**：在 App 的新对话里，agent 没被提醒就用 `su - ubuntu` 跑了 PostgreSQL 的 `initdb`（数据放 `/home/ubuntu`、自己处理了属主），也真调通了一次 `mcp__phone__screen`。新发现：`su -` 会丢掉 App 传进来的 `TZ`。按用户的决定改成**容器时区跟随手机**（§1、§4），APK 11102106 真机验过。中间我在设备上对 App 数据目录跑了一次递归 `grep`，把平板搞到内核 OOM 崩溃重启（§2 那条警告），存储下次启动时自动重放了日志，没有损失。详情在历史 §13、§14。代码、测试、文档和 `trace.sh` 在提交 `7c717ce` 里。测试用的 PostgreSQL 已清掉，三个测试对话留在 App 里。
- **合并上游已完成、已提交并推送（2026-11-12，第十到十二个会话）**：本机验证全过（Kotlin 2288 个、`flutter analyze`、生成物检查、Python 测试；Dart 的失败项和上游逐一相同）。APK 11121729（1.0.15）真机回归过了：运行时升级、系统容器、agent 端到端、启动失败自动回退（三处入口里的第一处）、兼容启动、容器开着时上游的 `killStrays()` 关卡（工作区索引救援两个方向）、「退出 DSH Go（含容器）」（引擎页和常驻通知各一次，重新打开 App 后都回来了）。怎么合的、各处的取舍见历史 §16、§17，收尾见 §18。
- **合并之后改了时区（已提交并推送，紧跟在合并提交之后）**：用户定改，`followTimezone` 遇到容器建的 `/etc/localtime`（App 读不了、换不掉）时经 root `restorecon` 再试一次；`/etc/timezone` 写成 0644（以前是 0600，`ubuntu` 读不了）。单元测试和真机都过了（APK 11121848），见 §4「时区」、历史 §18 末尾。
- **减少和上游冲突的整理（第十二个会话，2026-11-12 晚到 11-13，提交 `8f4c2075`，2026-11-29 随下面的 C 类一起推送）**：本机合并配置（rerere、生成物取我们这边，§2）+ 把系统容器的文案、Android 字符串、指南、测试、系统镜像构建搬进我们自己的文件（§4、§6 第 0 条）。产物逐字节相同；测试、完整构建、真机（APK 11130005）都验过，见历史 §19。要手合的上游文件从 39 个降到 22 个（另有 7 个生成物）。
- **C 类（第十三个会话，2026-11-13 凌晨做完，2026-11-29 审完、修完后提交 `8672d01b`、`65607669` 并推送到 fork）**。`RuntimeController`、`DshProcess`、`PhoneBridge`、`RuntimePlugin`、`runtime_bridge.dart` 里的系统容器代码收进了 4 个新文件（`runtime/SystemEngine.kt`、`runtime/SystemPlugin.kt`、`phone/ContainerGateway.kt`、`lib/runtime/system_container_bridge.dart`），`PhoneControl.kt`、`RuntimePlugin.kt` 回到和上游完全相同；唯一的行为改动是**容器在 phone bridge 之前启动**（§4）。要手合的上游文件 22 → 21 个，其中的改动 +764/−58 → +318/−40。本机测试、APK 11130133 真机回归都过了（两处启动失败回退都在真机上触发过）；回归中发现一个老问题（`CrashClassifier.SYSTEM_FAILED` 把每次都打印的 `[dshns] [net] forwarding` 行也算成启动失败），用户说改，已改、单元测试过，2026-11-29 也在真机上确认了（历史 §21）。详情见历史 §20。
- **Fable 审过了（2026-11-29，历史 §21）**：结论是有条件合并。审出一个回归 R1：容器先于 overlay 启动后，全新的 rootfs（reset 后重装，或运行时还没装就先打开开关）里还没有 `opt/dsh-app`，`dshns` 跳过这个绑定，引擎读不到 `--patch` 文件、反复失败，最后进安全模式。**已修**：`SystemEngine.prepare()` 在启动容器前先建好这个目录，一行。修之前在真机上复现过、修之后验证过（APK 11291841），`CrashClassifier` 的修改也在真机上确认了（审查的两条条件都满足）。用户随后让提交并推送：`8672d01b`（重构 + `opt/dsh-app` 修复）、`65607669`（`CrashClassifier` + 交接文档），连同之前没推的 `8f4c2075` 一起推到了 fork。
- **又合了一批上游（2026-11-29，第十三个会话续，历史 §22）：已提交并推送到 fork**（合并提交是 `Merge upstream origin/main (85fb94a17, v1.4.1+) into system-container`）。`origin/main` = `85fb94a17`（v1.4.1 之后，4167 个提交）。上游改写过历史（只删了提交信息里的 `Co-Authored-By`，树都没变），所以先 `git merge -s ours 3829be913`（已提交 `a67517836`，不改任何文件，记下改写后的 `3829be913` = 我们合过的 `e73000e3`），再 `git merge --no-commit origin/main`：13 个文件 29 处冲突，都已解决并暂存。上游新加的 **tawcroot**（默认开）排在系统容器后面：系统容器开着时它和 Direct 都不参与，系统容器失败后由它接手。本机：Kotlin 2525 个、Dart 629 个、Python 137 个全过，`flutter analyze` 干净。真机 APK **11291920（1.4.1，`--no-companion`）**：先备份（`dsh-system-20261129-192624.tar.gz`，2578 MB）再装，运行时升级 13 秒，系统容器、relay、回退入口二、通知里的退出都过了。要手合的上游文件 21 → 19 个。遗留见 §5「其他」前三条。
- **容器的程序以 App 的 SELinux 级别运行（2026-11-29 晚，历史 §23）：做完、验完，已提交并推送到 fork**。`dshns --level` + `SystemContainer.Layout.level`：容器里的进程是 `ksu:s0:c90,c257,c512,c768`，建出的文件和链接 App 都能碰；两棵 rootfs 的存量已在平板上用 `chcon` 补完。时区跟随、tawcroot（现在能跑了）都在真机上验过。
- **伙伴小屋的死循环（2026-11-30，历史 §24，没改代码，交接文档已提交推送）**：我们的包一直 `--no-companion`，手机上没装过伙伴时，工坊的伙伴（只带角色、不带 Live2D 运行库）装不上，提示"先请一位角色"，小屋又只给"去创意工坊找一位"。在一加 15 上导入上游正式版里的 `whale-girl.zip` 解开了；以后打包带上它（§2）。上游 issue（这个 + b23 短链）草稿给了用户，由用户自己发。
- **合并上游 v1.5.0 之后（`578b0432b`，2026-11-30，第十五个会话，历史 §25）：已提交并推送到 fork**（合并提交 `86328389c`）。0 冲突（9 个两边都改的文件里 3 个自动合、6 个生成物重新生成），合完相对上游的改动和合并前逐字节相同。本机 Kotlin 2527、Dart 1020、Python 137 全过，`flutter analyze` 干净。APK **11301550（1.5.0，第一次带伙伴素材包）**在一加 15 上回归过：装新包容器不重启、`system` 启动、从本地导入插件包（系统容器模式走 guest 路径）、引擎重启、agent 端到端，以及**删掉容器用上游新的 `TarExtractor` 重解镜像**（7 秒，`dpkg --verify` 0 个不一致，1169 个文件成了稀疏文件）。同一轮把测试脚本的 uid 改成在设备上读（单独提交）。顺带查清这台手机上更新前就有的两个问题：relay 连不上网关是 v2rayNG 的 VPN 给 App 的 uid 加了 `IIF_MATCH`；内核没开 Landlock（§5「其他」）。
- **relay 改由 dshns 转发（2026-11-30，历史 §26）：一加 15（开着 VPN）上验过，已提交 `119d2023b` 并推送**。`dshns exec --gateway P` 以 root 在 `10.213.0.1:P` 上监听并 accept（容器那一侧的套接字都属 root，VPN 的 `IIF_MATCH` 管不到），每个连接的子进程降到 App 的 uid 后连 App 的 `127.0.0.1:P`；App 不再自己绑网关（`addTcp` 那条兜底除外）。第一版先降权再 accept，上机发现 accept 出来的套接字属 App 的 uid、照样被丢，已改。一加 15 当时是 APK **11301701**（launcher `a4cc6107…`）。平板没测。
- 平板当前（2026-11-29 晚）：**APK 11292002（1.4.1 + 上面的合并 + SELinux 级别改动，运行时 `r15-dsh0.2.2-rc.1…5e373c61f146`，launcher `60efabd2…`）**，引擎在系统容器里，「接管 Docker 配置」开、「局域网访问容器」关。之前是 APK 11291841（`65607669` 的代码，运行时 `…2caa7df10841`）、APK 11130133、11130005，引擎在系统容器里跑，用原工作区索引（第十二个会话切过一次救援索引又切回，救援索引留在磁盘上）；装之前用 App 做了备份 `dsh-system-20261112-174714.tar.gz`（813 MB）。以下是装之前的记录：APK 11102027；容器是备份 Y 恢复的（`/home` 在存储上），装着 docker.io 和 podman（各有一个 alpine）；引擎在容器里（3080），手机操控 relay 连着，无障碍服务绑定着；Docker 接管开。`Download/DSH-Go/backups` 里有 11-07 14:46 的一份和 11-10 的两份（X 15:14 旧格式、Y 15:26 新格式），都含对话和 API 配置，要不要删由用户决定。

## 1. 用户已经拍板的决定

- 自用分叉，不提 PR；不 commit、不 push，除非用户明确要求。
- 启动方式只有 系统容器 / 直接启动 / 兼容启动。命名空间启动已删（历史 §3）。
- **系统容器**：systemd 做 PID 1，要能跑数据库和 Docker/Podman，不需要图形界面。用预制的 Ubuntu noble（LXC）镜像，打进 APK 但能单独更新；可以抄 Droidspaces（GPL-3.0，和本项目 AGPL-3.0 兼容），但不依赖它运行。现有 proot 那套保留。
- **proot 和系统容器共用 `/root`**（引擎数据、工作区都在这里）。
- **容器调用手机桥与 OpenAI 登录**只允许容器 root（UID 0）连接。手机桥令牌和凭据库的 HMAC 握手继续生效。
- **容器是守护进程**：App 被杀不影响它。「退出 DSH Go（含容器）」在引擎页和常驻通知里：确认 → 停引擎 → systemd 正常关机（约 60 秒超时强杀）→ 关 App。
- **dshns 有变化的 App 更新会重启一次容器**（2026-11-10 定）：容器签名里带 launcher 的 sha256。用户的原话："带上就带上吧，这个认下来，因为不认的话加了新特性最终还是要重启，真有不应该重启的时候，更新时间应该让位置"——不想被打断时，由用户自己挑更新的时机。只换 App、dshns 没变的更新仍然不重启。
- **只面向自己补过内核的设备**，不支持原厂内核；新补的内核选项是必需项，缺了不让启动。不做内存/CPU 限制（Android 把这些控制器放在 cgroup v1），不用 k8s，不补 `CGROUP_DEVICE`（历史 §9）。
- **存储与备份**：容器存储是 32 GB 稀疏 ext4 镜像（`files/system/storage.img`，不放 `/data/adb`），引擎页可「扩容 16 GB」；「删除系统容器」连存储一起删；备份是 容器系统 + 存储 + `/root`，只走 App 里的按钮。被别的 App 检测时让用户先「退出 DSH Go（含容器）」，不用 `ksud kernel nuke-ext4-sysfs`。
- **网络**：容器有自己的网络命名空间，经 NAT 上网，默认跟 App 当前的网络（VPN 开时跟 `tun0`）；宿主 loopback 用 TCP 中继；Docker 的 `daemon.json` 由 App 接管（默认开）；「局域网访问容器」默认关。
- **容器的系统时区跟随手机**（2026-11-10 定，两种做法里用户选了这一种）：不只修 `su - ubuntu`，systemd 服务、cron、日志也要对；手机换时区后等下次启动引擎才同步。
- **设备节点**：容器里的 `/dev/net/tun`、`/dev/fuse` 由 monitor 自建。不 chmod、chown 宿主的节点；不把宿主的 `/dev/loop*`、`/dev/block` 绑进容器。
- **`/home` 在容器存储里**，和 Docker 共用一块，不另挂；`/root` 不挪进存储。界面上叫「容器存储」。
- **这一版不做 / 不测**：`/sys` 不重挂；热点不测（平板不能插卡）；R3（VPN 锁定时的阻止规则）不测。
- **安全模型**：App 已在 SukiSU 授权 root；容器里的进程必须带 KernelSU 的 no-new-privs 标志（`su --ksu-no-new-privs`，dshns 自己也调 ioctl `_IO('K',21)`）。带标志后容器内执行 su 和 GRANT_ROOT 都会被拒；被拒时 su 仍会执行、退出码 0，只是以 App 身份运行，所以不能拿退出码判断（`dshns trial` 看 `id -u`）。
- `THIRD_PARTY_NOTICES.md` 里 proot 的版本不改（仍写 `5.1.107.98`，和上游一致；实际钉的是 `.102`，2026-11-12 定）。
- 第一次推送带了真实邮箱的那个旧提交：用户决定不处理，**不要再提起**，也不要建议联系 GitHub Support 或删 fork；新提交只用 noreply 邮箱。

## 2. 环境与操作要点

- 设备：一加平板 OPD2513，Android 16，内核 6.12 GKI，SukiSU Ultra **v4.3.0（版本号 41100）**，SELinux Enforcing，root 域 `u:r:ksu:s0`。
  - App 包名 `io.github.ccch1mneyyy.dsh_app`，uid **10346**，附加组 `3003 9997 20346 50346`，SELinux 上下文 `untrusted_app_27:s0:c90,c257,c512,c768`。
- 第二台设备（2026-11-30 起也用，用户说"和平板的条件一样"）：一加 15 PLK110，Android 16（ColorOS 16.0.3），内核 `6.12.23-android16-5`，`ksud 4.2.0`，SELinux Enforcing；1272×2772 竖屏。App uid **10436**，附加组 `3003 9997 20436 50436`，上下文 `untrusted_app_27:s0:c180,c257,c512,c768`——uid 和分类都和平板不同；`runtime/container/tests/` 的脚本从 2026-11-30 起在设备上读 App 数据目录的属主当 uid（`stat -c %u /data/user/0/io.github.ccch1mneyyy.dsh_app`），级别从跑着的 App 读，两台都能直接用。2026-11-30 验证时装的是 APK 11301701，容器 2026-11-30 删掉重解过。内核虽然版本串是 GKI 的样子，但我们要的容器选项全开着（`IP_SET`、`VXLAN`、`NF_TABLES`…），是补过的内核。和平板不同的两点（历史 §25）：**内核没开 Landlock**（`CONFIG_SECURITY_LANDLOCK is not set`），引擎的 `workspace-write` 沙箱用不了；**开着 v2rayNG 的 VPN，App 的 uid 被加了 `IIF_MATCH tun0`**，旧版手机操控 relay 曾因此连不上网关（§5「其他」）。
- USB 是用户手动挂给 WSL 的，开始前先 `~/android-sdk/platform-tools/adb devices` 确认设备在。
- **在设备上用 root 执行命令要写成 `adb shell su <<'EOF' ... EOF`**。`adb shell su -c 'a; b'` 只有 a 以 root 运行。
- 工具链：`source ~/dev/env.sh`，内含 JDK17、Flutter 3.47.7、`ANDROID_HOME=~/android-sdk`、`GRADLE_USER_HOME=~/dev/gradle-home`。用户的 `~/.gradle` 代理失效且缓存损坏，**不要用它**。
- **Gradle 代理**：`~/dev/gradle-home/gradle.properties` 里设了 `127.0.0.1:7897` 的代理；在家里的局域网它连不上，而直连镜像是通的（用户："现在的环境是我的家庭局域网，你应该能直连任何源"）。平时有本地缓存不碍事，但 `bcpkix` 依赖的 `bcutil-jdk15to18:[1.81,1.82)` 是动态版本，元数据过期后要联网，就会报 "Could not resolve … Repository maven2 is disabled due to earlier error"。Kotlin 测试加 `--offline` 就行；打 APK 时在 `~/dev/gradle-home/init.d/` 临时放一个清掉 `http(s).proxyHost/Port`、`http.nonProxyHosts` 系统属性的初始化脚本，在沙箱外跑 `build-apk.sh`，打完连目录一起删掉（2026-11-29 这样做过，`gradle.properties` 没动）。**环境变量里的 `http(s)_proxy` 能用时**（2026-11-30，用户："这次是从环境变量里扣代理出来"），初始化脚本改成读 `https_proxy`/`http_proxy` 设 `http(s).proxyHost/Port`，同样打完删掉（历史 §25）；开始前用 `curl -x` 试一下哪条通。
- **pub 镜像会改锁定的版本**（2026-11-29 踩到）：`env.sh` 的 `PUB_HOSTED_URL=https://pub.flutter-io.cn` 和上游 `pubspec.lock` 里的 pub.dev 对不上，`flutter analyze`/`test`/`build` 隐式的 `pub get` 会重新解析，这次把 `android_file_picker` 升到了编译不过的 2.2.2。在家里跑 flutter 命令前先 `unset PUB_HOSTED_URL`，需要时 `flutter pub get --enforce-lockfile`；跑完确认 `git diff --quiet origin/main -- app/pubspec.lock`（合并期间）或 `git diff --quiet -- app/pubspec.lock`。
- 打 release 包**带上伙伴素材包，不再加 `--no-companion`**（2026-11-30 用户定："这毕竟是开源项目，我的是fork，没有另立门户"）。`whale-girl.zip` 放在 `build-apk.sh` 默认读的 `~/keys/dsh-go/companion-pack-whale-girl.zip`（sha256 `3aff0e7e…68a8`，取自上游 v1.5.0 正式版 APK 的 `assets/flutter_assets/assets/companion/whale-girl.zip`，运行库摘要等于 `companionRuntimeDigest`），构建时 `tooling/companion_pack.py place` 把它放进 `app/assets/companion/`（`app/.gitignore` 挡着，不进 fork），打完 `check` 确认 APK 里有它。不带它的包在手机上没装过伙伴时，工坊的伙伴装不上（历史 §24）。`build-apk.sh` 还会按钉死的提交联网编 `libtawcroot.so`。
- 构建：`tooling/build-apk.sh -f arm64`，增量约 3 分钟，结束后 `git checkout app/pubspec.lock`（构建会把镜像地址改成国内源）。APK 约 310 MB（含 99 MB 系统镜像；2026-11-07 前是 347 MB / 134 MB）。
- 安装：`adb install` 在 ColorOS 上会卡住。改用 `adb exec-in "cat > /data/local/tmp/dshgo-<构建号>.apk" < apk`（346 MB 约 2 秒），两边 `sha256sum` 对上后在 su 里执行 `pm install -r -t` 并删除临时文件。
- `adb push` 经常**整个卡死**（第五个会话连续两次）；被中断的 push 之后还可能把目标文件删掉（连同后来用别的方式写进去的同名文件），所以换个文件名、用上面的 `exec-in`。不要重启 adb 服务（会丢掉 USB 权限，要用户用 root 重新拉起）；不要用 `pkill -f "adb push"`，它会把发起它的那条 shell 命令一起杀掉。
- 在用户的系统容器里跑命令（容器 root 身份）：把脚本放到 `files/system/rootfs/tmp/` 并 `chown` 给 App 的 uid（`U=$(stat -c %u /data/user/0/io.github.ccch1mneyyy.dsh_app)`），然后在 `adb shell su` 里执行下面这段。`dshns exec` 的 stdin 一关就会结束命令（App 就是这样停引擎的），所以要用 fifo 撑住 stdin，脚本跑完再杀掉占位的 sleep：
  ```sh
  S=/data/user/0/io.github.ccch1mneyyy.dsh_app/files/system
  L=$(ls /data/app/*/io.github.ccch1mneyyy.dsh_app*/lib/arm64/libdshns.so | head -1)
  F=/data/local/tmp/cx.fifo; rm -f $F; mkfifo $F; sleep 600 > $F & H=$!
  V=$(cut -d: -f4- /proc/$(pidof io.github.ccch1mneyyy.dsh_app)/attr/current | tr -d '\0')   # App 的 SELinux 级别
  U=$(stat -c %u ${S%/files/system})   # App 的 uid（平板 10346、一加 15 10436）
  su $U -c "su -W --ksu-no-new-privs -c '$L exec --name dsh --state $S/state --level $V -- /bin/bash /tmp/x.sh'" < $F
  kill $H; rm -f $F
  ```
  不要用 `</dev/null`（命令会立刻被结束，退出码 143），也不要在 `su -c` 里套多层引号。
- **不要在设备上对 App 的数据目录跑递归 `grep -r`（或任何会整段读文件的命令）**：`files/system/storage.img` 是 32 GB 的稀疏文件，几乎全是零、没有换行，toybox 的 `grep` 按行读、会把整个文件当成一行读进内存（实测 200 MB 稀疏文件峰值 RSS 约 390 MB）；而 `adb shell`（含 `su`）起的进程都继承 adbd 的 `oom_score_adj -1000`，OOM 杀不掉它。第九个会话这样跑了一次：内核把别的进程（连 system_server、容器）杀光后 "Kernel panic - not syncing: System is deadlocked on memory"，平板重启。找文件用 `find -name`，搜内容先限定目录（比如 `files/runtime/logs`）或用 `grep --exclude=storage.img`。崩溃记录在 `/data/persist_log/backup/SYSTEM_LAST_KMSG.txt`（上一次开机的 kmsg），`getprop persist.sys.oplus.abnormalreboot_type` 是 `dump` 表示内核崩溃。
  `runtime/container/tests/cx.sh` 是这段的封装。**要带 `--level`**（App 自己的调用都带），否则在容器里建的东西是 `s0`，App 碰不了其中的符号链接（§3、历史 §23）；脚本文件本身也要 `chcon` 成 App 的标签。
- Git：这是用户自用的分叉，推到用户自己的 fork（公开）：远端 `fork` = https://github.com/gfbjngjibn/dsh-Go-namespace ，分支 `system-container`；`origin` 是上游，**绝不推送**。本仓库的 git 配置（只在本仓库）：`user.name gfbjngjibn`，`user.email 74477599+gfbjngjibn@users.noreply.github.com`（**不要用用户的真实邮箱**），`credential.helper` 是 Windows 的 Git Credential Manager。推送要在 Bash 沙箱外执行。只在用户要求时提交、推送；只暂存明确路径。已推送的提交见 §0。
  - 第一次推送时带了用户的真实邮箱（提交 `30425e7`），已改成 noreply 并 force-push，但 GitHub 仍能按 SHA 查到这个旧提交。**用户决定不处理（2026-11-03："那个邮箱的事情不用管了"），不要再提起，也不要建议联系 GitHub Support 或删 fork**；新提交照样只用 noreply 邮箱。
- 界面自动化：`uiautomator dump` 能拿到 Flutter 的语义节点（文字和坐标），比截图可靠。脚本在 `runtime/container/tests/`（`ui.py`、`sw.py`、`stop-engine.sh`、`restart-engine.sh`）。**按钮一律按整段文字精确匹配（`ui.py tapx`）或按开关的 checkable 节点去点**：子串匹配会命中整个区块、点在区块中心（第七个会话就这样误关过「接管 Docker 配置」）。
  - 引擎页系统容器区块里的按钮（「停止容器」等）节点文字带着副标题，`tapx` 精确匹配不上，要按 dump 出来的坐标点；滚到页面顶部附近时，按钮的上半截会被顶栏盖住，点上去没反应，要先往回滚一点。在页面上滚动要从左边空白处划（`input swipe 400 2200 400 400`），在日志区里划只会滚日志。诊断页的「系统容器启动」从关切到开会弹出检查页，`sw.py` 最后一步找不到开关是正常的，往下滚找「开启」。
  - 引擎进了安全模式后，引擎页「启动」区块里有「恢复正常模式」（区块节点本身可点、里面还嵌着两个开关，要看截图按坐标点那一行），点了会弹确认框，再点框里的「恢复正常模式」才会正常启动；打开 App 时的自动启动仍走安全模式。
  - 查 relay 有没有连上网关：`/proc/net/tcp6` 里找 `:<端口的四位十六进制>`（用 `printf '%04X'` 算，别手算），本地地址 `…0100D50A`、对端 `…0200D50A`、状态 `01` 就是连上了。
  - **agent 在用手机操控时不要 `uiautomator dump`**（`ui.py` 的每个子命令都会 dump）：dump 会把 App 的无障碍服务断开约 1 秒，App 当成停止请求，那一轮被中止（第九个会话就这样断过一次）。发完消息用 `runtime/container/tests/trace.sh` 从会话记录看 agent 做了什么，这一轮结束后再 dump。
  - 给 agent 发消息只能用 ASCII（`adb shell input text`，空格写 `%s`）：用英文写，末尾加 "Please reply in Chinese."。做法见 `runtime/container/tests/README.md`。
- 测试：
  - Kotlin：`cd app/android && ./gradlew :app:testArm64DebugUnitTest`
  - Dart：`DSH_TEST_FONT_DIR=<放 NotoSansCJK-{Regular,Bold,Light}.ttc 的目录> env -u http_proxy -u https_proxy -u HTTP_PROXY -u HTTPS_PROXY flutter test ...`。本机只有 Regular 和 Bold，Light 用 Regular 的软链顶替。
  - Dart 测试要在 Bash 沙箱外跑，否则 flutter_tester 连不上测试进程（WebSocket upgrade 报错）。全量跑有 43 个截图比对和依赖外网的测试在本机失败，与改动无关。
  - 静态检查：`flutter analyze`
  - 文案：系统容器的在 `app/lib/l10n/parts/system_container_{zh,en}.arb`（Android 原生的在 `res/values{,-zh}/system_container_strings.xml`），改完跑 `python3 app/tool/l10n_merge.py`
- App 内跳转：`adb shell am start -a android.intent.action.VIEW -d dshgo://open/diagnostics`（另有 `engine`），开发者选项在诊断页最下面。平板是 3392×2400 横屏，有时会转成竖屏；截图后再点。
- runtime 构建：`runtime/build-runtime.sh arm64-v8a`。proot 5.1.107.98 已从所有 Termux 镜像下架，`build-runtime.sh` 里改钉成 **5.1.107.102**（本地改动）。
- 只构建系统容器（镜像 + `libdshns.so`，约 1 分钟）：`runtime/build-runtime.sh --system-only arm64-v8a`。需要 NDK 28.2.13676358（`NDK_VERSION` 可改）。系统容器的构建在 `runtime/container/build-system.sh`（`build-runtime.sh` 最后一行 `main "$@"` 前 source 它，它把上游的 `main` 包一层）和 `runtime/container/system_image.py`。
- 只想试 `build-runtime.sh` 的完整构建、不想覆盖 `runtime/out`：`RUNTIME_OUT=<临时目录> runtime/build-runtime.sh arm64-v8a`。运行时版本号里有 `build-runtime.sh`、`rtbuild.py` 的哈希，改这两个文件就会换版本号，装上去会升级运行时并重启容器。
- **本机的合并配置**（只在 `.git/`，重新 clone 要重做）：`git config rerere.enabled true`、`git config merge.dsh-regen.driver true`，`.git/info/attributes` 让 `app/lib/l10n/app_*.arb`、`app/lib/l10n/gen/*.dart`、`app/assets/skills/dsh-go-guide/*` 用 `merge=dsh-regen`（冲突时取我们这边）。所以合完上游**必须**跑 `l10n_merge.py`、`guide_sync.py` 重新生成，再跑 `--check`。
- 预制镜像已下载并核对过校验和：`runtime/.cache/lxc/ubuntu-noble-arm64-20261018_1335/rootfs.tar.xz`，sha256 存在同目录 `rootfs.sha256`，来源 images.linuxcontainers.org。**上游每天重建并删除旧版本，务必保留这份缓存**。

## 3. 实测得到的关键事实（不要再踩）

第一、二个会话测到的：

- App（`untrusted_app_27`）**看不到 ksu 域进程的 /proc，也不能给它们发信号**（被 SELinux 拦截）。所以要停容器，只能关闭 su 进程的 stdin，或再通过 su 去杀。
- 必须用 **`su -W`**，否则 KernelSU 的 fd 包装会吞掉 stdin 的 EOF。
- toybox 的坑：`pkill -P` 不带进程名时什么都匹配不上，要用 `kill $(pgrep -P ..)`；`mount -o bind` 绑定一个文件时会当成镜像去建 loop 设备；`remount` 要用绝对路径；toybox 有 `pivot_root`。
- ksu 域创建的文件标签是 `app_data_file:s0`（没有 MLS 分类），App 仍然可以读、写、删**普通文件**；**软链接不行**（策略对 `lnk_file` 要求级别完全相等，历史 §17），见 §5「其他」。
- 不属于任何 App 的 uid（如 1100000000），亮屏时联网正常；后台没测。
- cgroup v2（`/sys/fs/cgroup`）**一个控制器都没开**，内存、CPU、cpuset 都在 `/dev/...` 下的 v1 层级。所以容器做不了资源限制。
- 预制镜像内容：有 systemd、dbus、udev、sudo、curl、cron、python3、apt、resolved；**没有 git、iptables**。有 26 个非 root 属主的条目、18 个 setuid/setgid 文件、2 个带 xattr 的条目（ping、journal）。

第二个会话（做系统容器时）实测到的：

- `/data` 的 f2fs 开了 **casefold**，overlayfs 直接拒绝（dmesg：`overlay: case-insensitive capable filesystem ... not supported`）。**Docker/Podman 的 overlay 存储不能放在 `/data` 下面**，所以有 ext4 的容器存储镜像（§4）。
- `/data` 挂载带 `nosuid,nodev`。dshns 的 monitor 先 `unshare(NEWNS)`，再把 rootfs 自绑定一次并去掉 nosuid（只在 monitor 和容器的命名空间里），容器里的 sudo/passwd 才能用。
- 在 user 命名空间里新挂 `proc` **没被** mount_too_revealing 拒绝，`/sys` 的 rbind 也正常。
- 在 `sys/fs/cgroup` 上挂 cgroup2 会 EBUSY：那里是宿主同一个 cgroup2 超级块，内核拒绝把同一个文件系统挂在它自己的挂载点上。先盖一层 tmpfs 再挂。
- 从 monitor 命名空间复制进来的挂载带 MNT_LOCKED，`pivot_root` 会报 EINVAL。要在容器子进程里再 bind 一次 rootfs，新 bind 的根不带锁。
- `/storage` 的权限是 `0710 shell:everybody`，必须带附加组 9997 才进得去。monitor 在 clone 前 `setgroups` 成 App 的附加组，容器里显示为 nogroup；`exec` 从容器 1 号进程的 `/proc/<pid>/status` 复制同一组附加组。
- 根 cgroup 没有 `cgroup.kill` 文件，只有子 cgroup 有，所以检查要在 `dsh-go/` 下面做。toybox `unshare` 支持 `-C`（cgroup 命名空间）。
- 容器里 systemd 关机最后调用 reboot(HALT)，内核按 PID 命名空间的规则用 **SIGINT** 结束 init（monitor 日志里是 "killed by signal 2"），属于正常现象。整个关机约 0.6 秒。
- ksu 域是 permissive：容器进程碰到的 SELinux 拒绝只记日志，不拦截。
- 容器进程已移出 App 的 cgroup v2 子树（现在在 `/dsh-go/dsh/...`），但 **v1 的 memory/cpu/cpuset 还停在启动它的 App 所在组**（`memory:/apps`、`cpu:/top-app`）。
- 防提权实测：分别在 `dshns exec` 的进程、root 身份的 systemd 服务、nobody 身份的 systemd 服务里，伪造 `/data/adb/ksud` 后执行 `/system/bin/su`，都**没有**被 KernelSU 重定向（返回 127）。seccomp 过滤器也从 init 一路继承了下去。

之后几轮测到的（出处在括号里）：

- **新内核的版本串和旧内核完全相同**，分不出新旧；只能看 `/proc/config.gz` 和运行时状态（如 `cgroup.controllers` 里有没有 `pids`）。（历史 §9）
- **宿主的 `bridge-nf-call-*` 默认是 0，别的网络命名空间默认是 1**（内核补丁）。dsh-go 不要改宿主这三个值。（历史 §9）
- **根组的 `+pids` 只在容器运行期间开着**，是 dshns 加的才撤，记录带本次开机的 boot_id；Droidspaces 加了从不撤。（历史 §9）
- **Android 把接口的 IPv6 前缀路由放进按接口分的表**，所以网桥地址加 `noprefixroute`，路由在网桥 up 之后手动加进 main。（历史 §9）
- **Docker 默认把 FORWARD 策略改成 DROP**，宿主连 Podman 发布的端口会被丢，所以 `daemon.json` 里有 `ip-forward-no-drop`。（历史 §5e）
- **容器 root 杀不掉宿主 root 的进程，PDEATHSIG 也发不出去**：`exec --forward` 的中继靠管道的 HUP 退出。（历史 §5e）
- **`dshns exec` 的 stdin 是停止线**：从 adb 直接 heredoc 跑会立刻被结束（退出码 143），要用 fifo 撑住（§2、`cx.sh`）。
- **monitor 放锁、`stop` 返回的时机**：monitor 先拿锁再回收 init，收尾完才退出放锁；`stop` 等这把锁。（历史 §5e）
- **镜像不能带 apt 索引**：App 解压不保留 mtime，旧索引会让 `apt-get update` 拿到 304，装包 404。（历史 §9 末尾）
- **容器自己的用户命名空间里挂的 tmpfs 是 nodev，`/data` 也带 nodev**：设备节点只能建在 monitor（宿主真 root）挂的 tmpfs 里再绑进容器。宿主的 `/dev/fuse` 是 `root 0600`、`/dev/tun` 是 `system:vpn 0660`，容器里映射不到。（历史 §10）
- **非 App 的 uid 访问 `/sdcard` 报 "Bad address"**：Android 的存储只认 App 自己的 uid，只有容器 root 映射到它。（历史 §10「还没定的方向」）
- **runc 在用户命名空间里，`--device` 只支持同名映射**，和 `CGROUP_DEVICE` 无关。（历史 §7）
- **`pm install -r` 之后 ColorOS 可能不重新绑定无障碍服务**：重装 APK 后测手机操控前先看 `dumpsys accessibility`。（历史 §7）
- **toybox `mount -o loop` 路径超过 64 字节会失败并留下没有 autoclear 的 loop**。（历史 §10）
- **新建文件的 SELinux 级别来自建它的进程**：ksu 域的进程默认是 `s0`，建出的文件没有 App 的分类；App 能读写这种普通文件，但碰不了这种符号链接（要求级别完全相等）。写 `/proc/self/attr/exec`（或 `runcon u:r:ksu:<App 的级别>`）后执行的程序就带上 App 的分类。KernelSU 的 `--ksu-no-new-privs` 不设 Linux 的 NNP，不妨碍这样做。KernelSU 不让 root 把 shell 切进 `untrusted_app_27`。（历史 §23）
- **App 数据下 `restorecon -R` 会跳过东西**，单个文件的 `restorecon` 才可靠；批量补标签用 `chcon -R -h u:object_r:app_data_file:<App 的级别>`。（历史 §23）

## 4. 现在的实现（概览）

细节和每一处的理由在历史 §5–§5e、§9、§10、§11。

- **启动器 `runtime/container/dshns.c`**（约 2300 行，以宿主 root 经 `su -W --ksu-no-new-privs -c` 调用）：子命令 `start | exec | stop | status | run | grow | trial`。
  - `start`：拿锁 → fork 出 monitor（setsid）→ 建 cgroup、开 pids 并封顶（`pid_max / 2`，最多 65536）→ 私有挂载命名空间、rootfs 去 nosuid、在 `state/dev` 的 tmpfs 里建 `fuse`、`net/tun` 节点 → 挂存储（`e2fsck -p`、loop、挂到 `var/lib/dsh-go/storage`，把 `docker`、`containerd`、`containers` 绑到 `var/lib/` 下）→ clone 出容器 1 号进程（user、mount、pid、uts、ipc、net 命名空间）→ 写 uid 映射、宿主侧网络。
  - 容器 1 号进程：挂 proc、sys、cgroup2、`/dev`、`/run`，绑定共享目录 → pivot_root → 首次启动恢复镜像的属主和 setuid → seccomp（只拦 KernelSU 的魔法 reboot）→ `/home` 绑到存储（首次搬迁）→ 配 eth0 → exec systemd。
  - monitor：读控制台到 `console.log`；每 2 秒对账网络规则、看 4 个哨兵（App 数据被删就 `cgroup.kill`）；init 退出后先拿锁再回收，清网络、cgroup、pids，卸载，退出时放锁。
  - `run`：同样的命名空间和存储，但前台跑一条命令代替 systemd（备份、恢复），没有网络。
  - `exec --forward PORT`：在宿主 netns 起 TCP 中继（127.0.0.1:PORT → 容器的 127.0.0.1:PORT）。
- **SELinux 级别**（历史 §23）：App 把自己的级别（`/proc/self/attr/current` 的第四段起，`SystemContainer.appLevel()`）放进 `Layout.level`，start、run、exec 都带 `--level`；dshns 在执行容器的 1 号进程和 `exec` 的 guest 命令前写 `/proc/self/attr/exec`，容器里的程序就是 `ksu:<App 的级别>`，建的东西 App 都能读、换、删。设不上就启动失败、回退。
- **uid 映射**：容器 root = 宿主上的 App uid（10346）；容器里的其他用户 = 宿主 `2100000000` 起的一段（容器 uid N → `2100000000 + N - 1`，ubuntu 是 `2100000999`），不属于任何 App。
- **网络**：宿主网桥 `dsh-br0` `10.213.0.1/16`、`fd10:213::1/64`；容器 `10.213.0.2`、`fd10:213::2`；MASQUERADE、FORWARD、TCPMSS，`ip rule` 6060/6070 跟 App 的路由表；v4、v6 各做一遍。
- **`/home` 的四种状态**（`home_on_storage()`；`HOME_MOVED` 是 rootfs 里的 `/var/lib/dsh-go/home-on-storage`）：

  | 存储里有 `home` | rootfs 里有标记 | 处理 |
  |---|---|---|
  | 没有 | 没有 | 首次搬迁：`cp -a` 到 `home.partial` → `syncfs` → rename → `syncfs` → 删原件 → 写标记 → bind |
  | 没有 | 有 | 启动失败（存储丢了 `/home`：恢复备份，或删除系统容器） |
  | 有 | 没有 | 补写标记 → bind |
  | 有 | 有 | bind |

  复制失败也是启动失败，原件不动，下次重来。
- **镜像**：`runtime/container/system_image.py image`（由 `runtime/container/build-system.sh` 调；deb 和 tar 成员的小工具从上游的 `rtbuild.py` 导入，镜像条目和写 tar 是自己的，保留属主），以 LXC noble rootfs 为基础，不带 apt 索引；额外的 deb（`git` 的闭包）锁在 `runtime/container/locks/`，解析时在子 shell 里换掉 `LOCKS`、`UBUNTU_EXTRA` 复用上游的 `ubuntu_extra_debs`。`runtime/build-runtime.sh --system-only arm64-v8a` 约 1 分钟。当前镜像 `s1-ubuntu-noble-20261018_1335-3b39e6fc5c2b`。已解压的旧镜像不会被新镜像替换。
- **App（Kotlin）**：`runtime/SystemContainer.kt`（安装、启动、签名、存储、备份恢复、Docker 配置）、`SystemCheck`（检查页 25 项，其中 10 个必需内核选项）、`RootShell`、`QuitActivity`、`GuestSetup`（给 agent 的环境说明）。
  - **`runtime/SystemEngine.kt`**（C 类，历史 §20）：`SystemEngine` 是 `RuntimeController` 的系统容器部分（偏好、status 字段、开关、`beforeLaunch`、`launchFailed`、引擎页的 `action`、`quit`、`stopForReset`），控制器的私有状态经 `SystemEngine.Host` 借给它；控制器里只剩构造块和几处一行调用（`*systemEngine.status()`、worker 里的 `beforeLaunch` 和 `p.systemLaunch`、catch 和 `onExit` 里的 `launchFailed`、`reset` 里的 `stopForReset`）。同文件的 `SystemExec` 是 `DshProcess` 的部分（日志里显示的命令、取宿主 PID、经 stdin 停止）；控制器在 `start()` 前写 `p.systemLaunch`，启动时传入本次手机桥端点和 SIWC socket 名。
  - **`runtime/SystemPlugin.kt`**：MethodChannel `dsh/system`（`check`、`setEngine`、`setDockerTakeover`、`setLanAccess`、`action`、`quit`），在 `DshFlutterEngine.getOrCreate()` 里紧跟 `RuntimePlugin` 注册（上游 v1.4 把插件注册从 `MainActivity` 挪到了这里）。
  - **和上游 tawcroot 的关系**（历史 §22）：`DshProcess.start()` 里系统容器（`exec`）最先定；选中它时 tawcroot、Direct 都当没请求，也不整理 l2s；上游在非 tawcroot 启动前会把 tawcroot 模拟的硬链接还原成文件，系统容器启动也走这一步。系统容器失败后的「下一种方式」通常是 tawcroot（上游默认开），它起不来再回 proot。status 仍走 `dsh/runtime`。
  - **手机桥和 OpenAI 登录**共用 `dshns exec` 的 Unix socket 转发。App 用 `--phone-socket`、`--siwc-socket` 传入本次启动的抽象 socket 名。转发器用 `SO_PEERCRED` 检查容器调用者映射后的 UID 和宿主监听者的 UID。浏览器回调用的宿主回环端口只在一次登录期间监听。
  - **启动顺序**：worker 里 `beforeLaunch`（必要时解镜像、启动或重启容器）在 `PhoneControl.prepareLaunch` 之前，随后引擎启动时才把端点交给 `dshns exec`。容器起来时 overlay 还没写：`opt/dsh-app` 不在运行时包里，所以 `prepare()` 启动容器前先 `mkdirs` 它（`dshns` 会跳过不存在的绑定，容器起来后绑定不会再补；历史 §21 的 R1）。`SHARED` 里以后再加 App 自己写的目录，也要照这样先建好。
- **App（Dart）**：`lib/runtime/system_container_bridge.dart`（`SystemStatus`，作为 `RuntimeStatus.system`；`SystemContainerBridge` 和 `systemContainerBridgeProvider`；检查项、备份、存储的类型）、`lib/ui/engine/system_container_section.dart`（引擎页的系统容器区块）、诊断页的开关和检查表单；文案在 `lib/l10n/parts/system_container_{zh,en}.arb`；用户指南是 `docs/guide/{zh,en}/90-system-container.md`。
- **容器签名**（不同就先停再起）= runtime 版本 + launcher 的 sha256（取自 `system.json`）+ 启动参数（不含启动器路径）+ 接管 Docker 时的整份 `daemon.json`。
- **时区**（`SystemContainer.followTimezone`，`RuntimeController` 在写 Docker 配置之后、启动容器之前调）：把 rootfs 的 `etc/localtime` 换成指向 `../usr/share/zoneinfo/<手机时区>` 的软链接（临时名再 rename，和 `timedatectl` 一样的形式），镜像有 `etc/timezone` 就同步改写（0644；内容对但权限不对也重写）；没变就什么都不做、不写日志，变了记一行 "system container time zone: …"。镜像的 tzdata 里没有这个时区（或者名字不像时区）、`etc` 不是 rootfs 自己的目录时不动，记一行 "keeps its time zone"。容器里重建过的 `/etc/localtime`（`timedatectl`、tzdata 升级）标签没有 App 的分类，App 读不了也换不掉，碰到 `AccessDeniedException` 时经 root（`su -W --ksu-no-new-privs`）对这一个链接 `restorecon` 再试一次（历史 §18）。**不进签名**：rootfs 就是容器的 `/`，容器在跑时新起的进程和 systemd 服务立刻读到新值（实测），不用重启。引擎进程另外仍有 `TZ`。
- **启动失败**：App 记下失败时的 runtime 版本，之后改用直接或兼容启动，直到用户重新打开「系统容器启动」开关。

## 5. 已知问题 / 没验证的

### 2026-11-10 审查发现的

- **monitor 没有忽略 SIGPIPE**——**已改，真机验过**（`sigpipe.sh`：旧版调用方一死 monitor 就没了，之后停容器要等超时强杀，网桥、规则、cgroup、根组 `+pids`、`ip_forward=1` 全留在宿主上；新版 monitor 还在，停止后宿主干净）。原来 `signal(SIGPIPE, SIG_IGN)` 只在 `cmd_exec` 里：`dshns start` 的父进程如果在 monitor 回 `ok` 之前没了（比如在 adb 里手动跑时 Ctrl-C），monitor 写 ready 管道时会被杀，留下一个没有 monitor 的容器（没有网络对账、没有卸载保护、停止时不收尾）。现在 monitor 在回 `ok` 之前忽略 SIGPIPE；放在 `spawn()` 之后，所以容器的 1 号进程不会继承这个设置。
- **`dshns run` 失败不清理 cgroup**——**已改，真机验过**。原来 `cmd_run` 里 `storage_attach()`、`spawn()`（第七个会话起还包括 `home_on_storage()`）失败会直接 `die`，留下 `dsh-go/<名字>`，没有别的容器在跑时还留下 `dsh-go` 和根组的 `+pids`。现在 `die()` 会先调 `run` 登记的 `run_release()`（和正常结束走同一个函数）。真机上用 `runfail.sh` 对比过，用户的容器跑着、停着各一遍：旧版失败后留下 `dsh-go/dshtest`，容器停着时还留下 `dsh-go`、根组的 `+pids` 和 `pids.root`；新版两种失败后什么都不留。
- **首次搬迁撞上 60 秒启动超时**——**不改**。历史 §11.6 第 1 条说 App 会 destroy 掉 `dshns start` 的父进程，但 App 给 ksu 域的进程发不了信号（§3 第一条），多半杀不掉。更可能的后果是：App 记一次失败、回退到兼容启动，容器稍后在后台照常起来，下次打开开关时因为签名文件没写而再重启一次。这条路现在走不到（见下一条的理由）。
- **两个边角情况**——**评估后不改**。首次搬迁时 rootfs 里没有 `/home`，会一直启动失败（`cp` 找不到源）；`/home` 是相对路径的软链接时，搬完后软链接在存储里指向不存在的地方，之后一直报"存储丢了 `/home`"。不改的理由：首次搬迁今后只会从干净的镜像开始（新装，或恢复备份时先解镜像再搬，镜像里 `/home` 是普通目录、只有 skel 的三个文件）；唯一带着旧布局的容器（用户平板上那个）已经搬完。处理软链接要给状态表加第五种状态，还得上机测，不值得。真遇到了，monitor.log 里有 `cp` 的原话，删掉系统容器重来即可。
- **`PhoneBridge` 那个 "Socket closed" 的原因**（审查时凭对 AOSP 的记忆，没验证）：多半是 netd 在接口地址被删时销毁绑在该地址上的 socket，监听 socket 变成关闭状态，Android 把 `accept` 的 EINVAL 报成 "Socket closed"。如果是这样，旧 socket 确实不能再用，"清掉重绑"是正解。
- **`/home` 放进存储的收益原来没人用到**：agent 以容器 root 在 `/root`（f2fs）工作，`/home/ubuntu` 默认没人用。现在提示词里让 agent 在程序拒绝 root 时切到 ubuntu，`/home` 才有了使用者。见 §6「agent 以非 root 用户工作」。

### 2026-11-10 agent 实测发现的（第九个会话）

- **`su - ubuntu` 下的程序是 UTC**：App 把手机时区以 `TZ` 传给引擎（`RuntimeController.kt:508`），agent 的 root shell 有它；`su -` 清环境，容器的系统时区又是 `Etc/UTC`，所以 `ubuntu` 跑的 `initdb` 选了 UTC。`su - ubuntu -w TZ -c` 能保留（实测）。不经过 agent shell 的程序（systemd 服务、cron、Docker 守护进程）本来就一直是 UTC。——**已改**：容器的系统时区跟随手机（§4「时区」），真机上 root、`su - ubuntu`、systemd 服务、journal 都是 `+08:00`（历史 §14）。

### `/home`、设备节点、签名（第七个会话）

- **App 从宿主侧读不到 `/home` 里的文件**：`GuestFiles` 按系统容器的 rootfs 找文件，`/home` 现在只挂在 monitor 和容器的命名空间里。`/var/lib/docker` 等一直如此。
- **`/home` 里有复制不了的文件时，首次搬迁一直失败**（设备节点；属主映射不到、其他人又不可读的文件）：monitor.log 里有 `cp` 的原话，要从宿主处理掉那个文件，或者删容器。属主映射不到但可读的文件，复制后属主变成 nobody。
- **没测的**：`trusted.*` 的 xattr（应该是静默丢掉）；断电和崩溃窗口（只做了分析，历史 §11.4）；`make_nodes()` 的失败路径；这一版上的在线扩容；rclone mount。
- **`make_nodes()` 会跟随 `state/dev` 上的软链接**：`state` 属于 App，而 App 本来就有 root，不构成新的越权；容器看不到 `state`。
- **`systemLaunchFailed` 记的是 runtime 版本，不含 launcher**：某个 dshns 版本启动失败后，换一个修好的 dshns（runtime 没变）不会自动清掉失败记录，要手动重新打开开关。
- **`system.json` 的 `launcher.sha256` 和 APK 里 `libdshns.so` 的字节不同**（gradle 打包时又 strip 了一次）：签名用的是前者，不影响用途，只是不能拿它核对设备上的文件。
- **启动失败后 `state/storage.dev` 会留下**，内容过时但没人用它判断状态。
- **引擎页「容器存储」的用量不实时刷新**，要等下一次状态事件。
- ~~第七个会话之后没有在新对话里真调过一次 `mcp__phone__*`~~：第九个会话调通了 `mcp__phone__screen`（历史 §13）。

### Docker / Podman

- **接管关着时的 Docker 没测过**：App 不写 `daemon.json`，默认网桥是否可用取决于文件当时的内容。开关只在下次启动引擎时生效。
- **Podman 容器的 1 号进程不理 SIGTERM 时，停容器会超时被强杀**：systemd 最多等 90 秒，超过 dshns 的 60 秒。收尾照常，只是慢。
- **`--device` 只支持同名映射**（§3）；绕法是同名 `--device` 或 `-v /dev/a:/dev/b`。
- **Podman 默认网络没有 IPv6**：`-p` 的端口从宿主经 `[fd10:213::2]` 连不上，经 `10.213.0.2` 可以；Docker 两个都行。
- `podman build` 会有几行 `can't raise ambient capability` 警告，不影响构建。
- **`/sys` 没重挂**：Docker 启动时警告缺 `docker0/bridge/stp_state` 等，不影响默认网桥；容器里看得到宿主全部网卡和 wlan0 的 MAC。

### 网络、后台

- **VPN 开关切换、熄屏、Doze、后台、低内存查杀都没实测**；v1 的 memory/cpu/cpuset 还挂在启动它的 App 所在组。
- **手机操控的 TCP 回退绑在 `10.213.0.1`**：只对容器网段开放，有 32 字节 token；跨 netns 的连接拿不到 uid，校验放行，这是接受的弱化。
- **引擎只绑 127.0.0.1**（`dsh web` 拒绝 `0.0.0.0`），所以用中继而不是 DNAT。
- **nf_tables 的安全代价**：容器 root 能直接碰到，内核源码停在 6.12.58，要跟安全补丁。

### 其他

- ~~**tawcroot 在这台平板上用不了**~~：**已解决**（历史 §23，标签补完后 tawcroot 能跑了）。原文：proot rootfs 里 `usr/lib/aarch64-linux-gnu/libcurl.so.4` 等 2 个符号链接是 root 建的（不带分类的 `app_data_file:s0`，多半是很早以前命名空间启动时留下的），App 碰不了，tawcroot/Direct 前的 l2s 整理每次在这里失败、退回兼容启动。功能不受影响。修法：root 对这 2 个链接 `restorecon`。要不要修由用户定。
- 系统容器刚失败、改用 tawcroot 启动成功时，tawcroot 开关的提示会说"这次用了兼容启动"（上游只看有没有回退原因），不准。
- App 切成英文时，系统容器模式下 agent 拿到的仍是中文提示词（我们的替换只有中文版）；环境说明是对的。
- ~~`CrashClassifier.SYSTEM_FAILED` 把 `[dshns] [net] forwarding …` 也算作启动失败的证据~~：**已改**（第十三个会话，历史 §20 末尾，提交 `65607669`）。以前系统容器模式下，引擎在就绪之前以非 0 退出、又没有认得出的致命错误行时，一律被判成"系统容器启动失败"。现在 `[net]` 行不算；单元测试过，2026-11-29 在真机上确认过（APK 11291841，历史 §21）。
- 「系统容器启动失败 → 自动回退」有三处入口（容器起不来、`dshns exec` 失败、token 超时且尾部有 `[dshns]` 行），真机上触发过前两处（历史 §17、§20）。
- ~~**App 读不了、删不了、换不掉容器里建的软链接**~~：**已解决**（历史 §23：容器的程序以 App 的级别运行，存量已补）。原文：`/etc/localtime` 已由 `followTimezone` 处理（§4「时区」）；`GuestFiles` 沿这种链接（rootfs 里 apt 建的有 262 个）打开文件仍会失败，用户定这次不管。
- 上游自己的毛病，没动：token 超时（180 秒）后走 Direct 回退或"自动进安全模式重启"时 `restartNow` 会卡在 STOPPING（按一次停止能恢复）；系统容器的回退已绕开（历史 §17）。
- 容器里执行 `reboot`：monitor 当作退出，**不会自动重启**。容器自己停掉时，引擎页的状态要等下一次状态事件才刷新。
- 存储授权变化、runtime 升级、dshns 变化时，下次启动引擎会自动重启容器，日志里有一行说明。
- `dsh-exec` cgroup 在 systemd 的 unit 体系之外。
- ping 的 file capability 没保留。x86_64 没钉镜像，不显示系统容器功能。
- LXC 镜像只剩 `runtime/.cache/lxc/` 里这一份，换 serial 时要同时更新 `runtime/container/build-system.sh` 里的 `SYSTEM_PIN`。
- App 的 `files/` 下还有一个 `ns-launch.sh`（命名空间启动留下的），与系统容器无关。
- `node --test runtime/tests/*.test.mjs` 在本机有 10 个失败，原因是没设 `DSH_PREFIX`/`DSH_TEST_PREFIX`（要打好补丁的 DSH 安装）；这几轮都没改 bridge/patches，没处理。
- 第一份交接里未验证的项（su 强杀兜底、`WRITE_SECURE_SETTINGS`）仍未验证。
- **VPN 开着时容器里的手机操控用不了**（2026-11-30 在一加 15 上查清，历史 §25；**用户定用 dshns 转发修，已在一加 15 上验过，已提交 `119d2023b` 并推送**，历史 §26）：relay 连 `10.213.0.1:<端口>` 一直 `connect timeout`。原因：v2rayNG（`com.v2ray.ang`）的 VPN 把 App 的 uid 包进了它的范围，Android 给这类 uid 加 eBPF 的 `IIF_MATCH`（只收 VPN 接口和 lo 进来的包，`dumpsys connectivity trafficcontroller` 里 `10436 … IIF_MATCH … 36`，36 是 `tun0`），手机 bridge 的监听属于 App 的 uid，容器从 `dsh-br0` 来的 SYN 就被丢了；iptables 的 DROP/REJECT 计数都是 0，回包路由正常。uid 0 没有这条规则。可选的修法有：v2rayNG 里把 DSH Go 排除出代理；由以 root 跑的 dshns 在网关上转发到 App 的 `127.0.0.1:<端口>`（走 lo）；给 bridge 加一个共享进容器的文件 Unix socket。2026-11-30 的修复采用 `exec --gateway`（历史 §26）。2026-12-04 起手机桥走 Unix socket，当前实现见 §4。
- **没有 Landlock 的内核上提示词说错了**：`GuestSetup` 的系统容器说明写"容器里 Landlock 完全生效、沙箱可用"。一加 15 的内核（补过容器选项，但 `CONFIG_SECURITY_LANDLOCK is not set`）上引擎的 `workspace-write` 拒绝执行，agent 要自己提权到 `danger-full-access`。平板为什么有：不是自己加的，是平板那棵源码（`oneplus/sm8850_b_16.0_pad_3_pro`，6.12.58 / android16-6）的 `gki_defconfig` 第 756 行本来就有 `CONFIG_SECURITY_LANDLOCK=y`，平板原厂内核（ab15072794）也开着；一加 15 那棵（6.12.23 / android16-5）的 `gki_defconfig` 没有这一行，原厂内核也没开，但 `security/landlock` 的代码在。编内核项目（`/mnt/d/oneplus_sm8850`）的 `build.sh` 和第二轮配置片段都没提 Landlock。平板现在的 `out_pad3pro2/.config` 和 11-07 在设备上读的配置都是 `=y`（历史 §25）。要不要给一加 15 的内核加上、把 Landlock 加进检查页、或按内核改提示词，用户没定。

## 6. 下一步和还没定的方向

0. ~~合并上游~~：**v1.0.15（`e73000e3`）已完成（历史 §15–§18）；v1.4.1 之后（`85fb94a17`）已合并、提交并推送（历史 §22）；v1.5.0 之后（`578b0432b`）已合并、提交并推送（`86328389c`，历史 §25，0 冲突）**。下次再合上游时要注意的：
   - 先 `git merge-tree --write-tree HEAD origin/main` 在内存里试合，能不碰工作区看到冲突文件；本机的 `dsh-regen` 驱动对它同样生效（生成物取我们这边）。
   - 运行时（`runtime/` 的 Android 部分）和 `dshns.c` 都没变时，不用重建运行时，装包也不会重启容器，可以不先备份（历史 §25）。
   - **第十二个会话做了减少冲突的整理**（历史 §19）：文案、Android 字符串、指南、测试、系统镜像构建都搬进了我们自己的文件，`rtbuild.py` 与上游一致，`build-runtime.sh` 只差 proot 的 4 行和 source 的 3 行。还留在上游文件里的接入点：`RuntimeController.kt`（启动 worker、启动的 catch、`onExit` 三处嵌着系统容器的启动和回退；上游重写启动生命周期时最容易冲突）、`DshProcess.kt`（`start()` 的参数顺序）、`PhoneBridge.kt`、`PhoneControl.kt`（3 处，上游最热的文件）、`GuestFiles.kt`、`CrashClassifier.kt`、`GuestSetup.kt`、`DshService.kt`、`RuntimePlugin.kt`、`runtime_bridge.dart`、`engine_screen.dart`、诊断页、`AndroidManifest`、`ProcessLaunchGuardTest` 白名单一行、`docs/guide/README.md` 两行。
   - **第十三个会话的 C 类之后**（历史 §20，`8672d01b`）：`PhoneControl.kt`、`RuntimePlugin.kt` 和上游相同；`RuntimeController.kt` 剩构造块（16 行）和 8 处一两行的调用，其中最可能冲突的仍是启动 worker（`beforeLaunch` 在 `PhoneStorage.syncShortcut` 之后、`prepareLaunch` 之前，`p.systemLaunch = system` 在 `p.start(` 前一行）；`DshProcess.kt` 剩 7 处（`start()` 开头选启动方式那几行、拼 `dshns exec` 命令的 5 行、两行日志、stop 线程第一行、日志泵一行）；`runtime_bridge.dart` 剩 4 行加 import；`MainActivity.kt` 多一行注册。合的时候冲突一般都是"两边都留"，把我们那一行放回原位即可。
   - **git 不报冲突、测试才暴露的**：`build-runtime.sh` 的 `PIN` 表由上游的 `runtime/lib/input_store.py` 校验，我们把 proot 钉在 `5.1.107.102`（上游 `.98` 已从 Termux 下架，上游靠不公开的输入仓取），表里三条和 `runtime/tests/test_input_store.py` 里的 PIN 名要跟着；LXC 镜像的校验和在 `runtime/container/build-system.sh` 的 `SYSTEM_PIN` 里。上游的 `runtime/tests` 会把 `build-runtime.sh` 里 `main "$@"` 之前的部分复制到临时目录当函数库用，所以 source 那一行要在文件不存在时跳过，`main "$@"` 也必须是最后一行。
   - **v1.4.1 那次合并之后**（历史 §22）：要手合的上游文件 19 个（+310/−29）。`MainActivity.kt`、`LaunchDiagnostics.kt`、`test_input_store.py` 和上游相同；`build-runtime.sh` 只剩 source 的 3 行（上游也换成了 proot `.102`）；新的接入点是 `DshFlutterEngine.kt` 一行注册。`DshProcess.start()` 选启动方式那几行现在和 tawcroot 交织在一起，上游再改这里最容易冲突。
   - **先看上游有没有改写历史**：`git merge-base HEAD origin/main` 不是上次合的那个提交时，找 `origin/main` 里和它树相同的提交（`git log origin/main --format='%h %T'` 对 `git rev-parse <上次合的>^{tree}`），先 `git merge -s ours <它>`，再合 `origin/main`（2026-11-29 就是这样，见历史 §22）。
   - 做法同这次：`git fetch origin` → `git merge --no-commit origin/main`（不 rebase）→ 先跑 `l10n_merge.py`、`guide_sync.py` 重新生成（生成物冲突时取的是我们这边）→ 本机全量（Kotlin、Dart 对照上游基线、`flutter analyze`、`l10n_merge --check`、`guide_sync --check`、`python3 -m unittest discover -s runtime/tests`）→ `build-runtime.sh arm64-v8a` → 打 APK → 先在 App 里备份再装 → 真机回归（系统容器、兼容启动、启动失败回退、退出含容器）。
   - 还没测：**容器开着时升级运行时**（要另一个运行时版本不同的 APK；这次装的时候容器是停着的）。
0a. **审查已做完、R1 已修并在真机上验过（历史 §21）；已提交 `8672d01b`、`65607669` 并推送到 fork（2026-11-29）。**`CrashClassifier` 那个老问题也在这批改动里（已改，真机确认过，见 §5「其他」第一条）。下面 0b 是做之前的计划，结果见历史 §20：`RuntimeController`、`DshProcess`、`PhoneControl`、`RuntimePlugin` + `runtime_bridge.dart` 四项都做了。
0b. ~~继续减少和上游的冲突（C 类，用户 2026-11-13 定下个会话做）~~：**已做**（历史 §20，`8672d01b`）。A（本机合并配置）、B（文案、字符串、指南、测试、镜像构建搬进自己的文件）已做完并提交（历史 §19）。C 类只能把冲突缩小、变好解，消不掉：这些接入点必须嵌在上游的流程里，上游改那段就照样冲突。还要手合的 22 个上游文件（`git diff --diff-filter=M --name-only e73000e3`，去掉 7 个生成物）：
   - **值得做的（C）**：
     | 文件 | 现在 | 上游 11-02→11-12 改了几次 | 目标 |
     |---|---|---|---|
     | `runtime/RuntimeController.kt` | +226 行，13 处 | 29 | 167 行的连续块（`systemEngine()`、`prepareSystemContainer`、`systemLaunchFailed`、quit、偏好等）搬进自己的类，剩 5–6 个一行调用：启动 worker 里发布 `process` 之前、启动的 catch、`onExit`、`reset`、`quit`。上次合并最难的就是这里 |
     | `runtime/DshProcess.kt` | +64 行，11 处 | 8 | 系统容器的命令拼装（`dshns exec` 包装）、`execPid`、日志里的 PID 行收进 `SystemContainer`，剩 3–4 处；`start()` 的参数顺序见历史 §16 |
     | `phone/PhoneControl.kt` | 3 处（TCP 回退：已有 TCP 端口时也重绑） | **43**（最热） | 看能不能把逻辑挪到 `PhoneBridge`，让这个文件清零 |
     | `runtime/RuntimePlugin.kt` + `lib/runtime/runtime_bridge.dart` | +41 / +139 | 4 / 2 | 开自己的 MethodChannel 就能完全拿出去（`MainActivity` 多一行注册）；上游很少改，优先级最低 |
     做法：一处一处改，每处跑 Kotlin 全量；全做完打 APK，真机回归启动（`system`）、三处启动失败回退（容器起不来：临时改名 rootfs 的 `usr/lib/systemd/systemd`，见历史 §17；`dshns exec` 失败；token 超时带 `[dshns]` 行）、「退出 DSH Go（含容器）」、停止/重启引擎、工作区索引救援开关（上游 `killStrays()` 关卡）。不要在用户平板上测 reset（删数据）。
   - **很小、不值得动的**：`PhoneBridge.kt`（12 处，但上游只改过 3 次，挪不动）、`GuestFiles.kt`、`CrashClassifier.kt`、`GuestSetup.kt`（提示词）、`DshService.kt`（通知的「退出」）、`LaunchDiagnostics.kt`、`PhoneGuest.kt`、`engine_screen.dart`、`diagnostics_page.dart`、`AndroidManifest.xml`、`dsh-go-support/SKILL.md`、`docs/guide/README.md`（2 行）、`direct_engine_settings.dart` 和它的测试（上游没改过）。
   - **去不掉的（D）**：`build-runtime.sh`（proot `.102` 的 4 行 + source 的 3 行）、`runtime/tests/test_input_store.py`（1 行）、`ProcessLaunchGuardTest.kt`（白名单 1 行）。
1. ~~新对话里让 agent 真用一次 `su - ubuntu -c`，顺便真调一次 `mcp__phone__*`~~：**第九个会话做了，都过了**（历史 §13）。提示词那一条够用，审查后建议的「复制后 `chown`」这次 agent 自己做了，先不加。剩下的是时区（第 4 条）。
2. **测 VPN 开关、熄屏/Doze、后台**：容器和引擎是否跟着 App 的路由表，netd 清规则后 2 秒内是否补回。
3. 视需要支持容器内 `reboot`（monitor 重新启动容器）和容器状态的定期刷新。
4. **App 里 agent 提过、核实后可以做、用户还没定的**：重挂 `/sys`、~~时区跟随手机~~（第九个会话做了，§4「时区」）、日志上限（`daemon.json` 的 `log-opts`、journald 的 `SystemMaxUse`）、`/sdcard` 只读档。它提的"宿主写 cgroup 就能限内存""把宿主 `/dev/loop*` 绑进容器""`lazy_itable_init=0`"是错的或不该做。
5. **给容器整体设内存上限**（没定）：`docker --memory`、`--cpus` 做不到（控制器在 v1）；可行的是 dshns 在 v1 memcg 里给整个容器设一个总上限，或者容器里装 earlyoom。
6. **agent 以非 root 用户工作**（2026-11-10 和用户讨论过，用户原以为已经是非 root；**定下的做法是引擎保持 root，提示词里告诉 agent 某个程序拒绝 root 时用 `su - ubuntu -c '命令'`**，已加进 `GuestSetup.SYSTEM_EXTRA`。把引擎整体换成非 root 没有做，也没有定要做）。现状：引擎由 `dshns exec` 以容器 root 启动，`HOME=/root`，工作区 `/root/workspace`。同日在平板上以 ubuntu 实测：`/root` 是 `root:root 700`，进不去；`/sdcard` 报 "Bad address"；`su - ubuntu` 自带 `XDG_RUNTIME_DIR=/run/user/1000`；sudo 免密。整体换成 ubuntu 会碰到：
   - **根源是 uid 映射**（§4）：App 和容器共享的东西都是按 App uid 做的，只有容器 root 拿得到。
   - **`/root`**：是 proot rootfs 的目录绑进来的，属主是 App uid。chown 给 ubuntu，兼容启动和 App 就读不了；搬去 `/home/ubuntu`，对话和工作区进了 ext4 镜像，兼容启动看不到，「启动失败自动回退」之后是空的。和「共用 `/root`」的决定冲突。
   - **手机文件**：ubuntu 访问 `/sdcard` 报 "Bad address"（§3）。
   - **App 打开、预览 agent 写的文件**：`GuestFiles` 以 App 身份从宿主侧读，ubuntu 的文件读不了，`/home` 里的根本看不到。
   - **手机操控**：`/var/lib/dsh-app/phone/bridge.json`（token）是 0600、属容器 root。
   - **不是安全边界**：ubuntu 有免密 sudo（镜像自带 `/etc/sudoers.d/90-incus`），用 Docker 还得进 docker 组。去掉 sudo 才算边界，但那样装不了包。真正的边界一直是用户命名空间加 KernelSU 的 no-new-privs。
   - **会话环境**：`dshns exec` 不经过 PAM，没有 `XDG_RUNTIME_DIR` 和用户级 systemd（`su - ubuntu` 有）。
   - **后台联网没测**（推断）：容器里非 root 进程在宿主上是不属于任何 App 的 uid，只测过亮屏时能联网。
   - 所以现在的做法是：引擎保持 root，ubuntu 只是"某个工具拒绝 root 时用的普通用户"；`/home` 上存储和 rootless Podman 正好是它的落脚点。
7. **让容器里的 agent 开发调试 Android App**（没定）：adb 和 su 分不开（都是 shell uid 2000）；容器连 adbd 要让它在网络上监听；更合适的是在手机操控通道上加白名单式的开发工具，不要放进 dshns；arm64 上要另找 `aapt2`。细节在历史 §10「还没定的方向」。
