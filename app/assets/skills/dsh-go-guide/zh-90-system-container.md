# 用系统容器跑引擎

<!-- nav: commonSettings,phoneEngineDiagnostics,phoneDeveloperOptions -->
`设置 › 诊断 › 开发者选项` · [打开](dshgo://open/diagnostics)

**系统容器启动**默认关闭，给已 root 的手机用（KernelSU 3.2.5 或 SukiSU 4.2.0 以上）：引擎运行在以 systemd 为 1 号进程的 Ubuntu 容器里，可以用 `systemctl` 管理数据库等服务，也能装 Docker 和 Podman。它还需要补过容器所需选项的内核（pids 控制器、nftables、IPv6 NAT、bridge netfilter 等，都要编进内核），原厂内核不行。打开前会先检查运行要求，有一项没满足就开不了；内核选项没开时会列出缺了哪些。第一次启动会解压约 480 MB 的系统镜像。

- 和兼容启动是两套系统：`/root` 里的对话、工作区和设置，以及 DSH 本身是共用的；用 apt 装的软件不共用，换启动方式后要重新装。
- App 关了，容器还在跑：强行停止或更新 App 都不影响容器，下次启动引擎直接接着用。要彻底关掉，用引擎页的**退出 DSH Go（含容器）**，常驻通知里的**退出**也一样。
- Docker、Podman 的数据和用户目录 `/home` 放在单独的容器存储里，上限 32 GB，只占实际写入的空间，删掉的会还给手机；不够用时在引擎页点**扩容 16 GB**。`/root` 不在里面，它和兼容启动共用。Docker（`apt-get install -y docker.io`）和 Podman（`apt-get install -y podman`）都能跑容器，默认网桥可用；Docker 的网络配置由引擎页的**接管 Docker 配置**写入（默认打开）。
- Ubuntu 与手机共用网络。升级前请检查已有服务，监听 `0.0.0.0` 或 `::` 的服务可能向外部开放。仅供本机使用时绑定 `127.0.0.1`。
- Docker 和 Podman 服务使用独立网络。安装 Podman 后用 `systemctl enable --now podman.socket` 启用服务，引擎通过 `CONTAINER_HOST` 连接它。`-p` 发布的 IPv4 TCP 和 UDP 端口默认只转到手机本机，例如 `http://127.0.0.1:8080`。打开引擎页的**对外开放容器发布的 TCP 端口**后，发布到所有地址的 TCP 端口会在手机所有 IPv4 接口上开放。仅在信任的网络里打开。此开关不影响普通 Ubuntu 服务。
- 手机操控通过 Unix 套接字连接 App。容器里只有以 root（UID 0）运行的进程能连接手机桥，工具调用仍遵循 App 的授权设置。
- OpenAI SIWC（使用 ChatGPT 登录）的凭据库只允许容器 root 访问。登录期间，手机浏览器通过临时回环端口回到引擎；完成或取消后，端口会关闭。
- 备份和恢复：引擎页的**备份系统容器**会先停止容器，再把系统、容器存储和 `/root` 打包到 `Download/DSH-Go/backups`，需要先打开**访问手机文件**。备份里有对话和 API 配置，请妥善保管。**从备份恢复**会用备份替换当前的容器。
- 某个 App 检测到 root 或容器时：先**退出 DSH Go（含容器）**，容器的挂载和内核里的登记会随之消失；用完那个 App 再打开 DSH Go。
- **删除系统容器**会删掉容器里装的软件、`/home` 和 Docker 数据，`/root` 保留。卸载 DSH Go 前最好先退出（含容器）；没退出也没关系，DSH Go 的数据开始被删除时，容器会自己结束。

<!-- nav: commonSettings,hubSettingsEngine -->
`设置 › 本机引擎` · [打开](dshgo://open/engine)
