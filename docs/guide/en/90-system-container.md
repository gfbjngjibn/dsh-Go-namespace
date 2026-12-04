# Running the engine in the system container

<!-- nav: commonSettings,phoneEngineDiagnostics,phoneDeveloperOptions -->
`Settings › Diagnostics › Developer options` · [Open](dshgo://open/diagnostics)

**System container launch** is off by default and meant for rooted phones (KernelSU 3.2.5 or SukiSU 4.2.0 or later): the engine runs in an Ubuntu container with systemd as PID 1, so services such as databases can be managed with `systemctl`, and Docker and Podman can be installed. It also needs a kernel patched with the options containers need (the pids controller, nftables, IPv6 NAT, bridge netfilter and more, all built in): a stock kernel will not do. Turning it on runs a requirement check first, and any unmet item blocks it; a kernel option that is off lists what is missing. The first start unpacks a system image of about 480 MB.

- It is a separate system from compatible launch: chats, workspaces and settings in `/root`, and DSH itself, are shared; software installed with apt is not, so install it again after switching.
- The container keeps running after the app closes: force-stopping or updating the app leaves it alone, and the next engine start uses it as it is. To shut it down for good, use **Quit DSH Go (with container)** on the engine page, or **Quit** in the ongoing notification.
- Docker's and Podman's data and the users' homes in `/home` live in a container storage of their own, capped at 32 GB. It takes only what is written, and what is deleted goes back to the phone; when it runs short, tap **Add 16 GB** on the engine page. `/root` is not on it: compatible launch shares it. Both Docker (`apt-get install -y docker.io`) and Podman (`apt-get install -y podman`) run containers, with their default bridges; Docker's network configuration is written by **Take over Docker config** on the engine page (on by default).
- The container has a network of its own, online through the phone, at `10.213.0.2`: on the phone, reach services in the container (ports published with `-p` included) at that address, for example `http://10.213.0.2:8080` in a browser. Other devices on the LAN cannot reach them by default; turn on **LAN access to the container** on the engine page when needed (only on a network you trust). When the phone's current network has IPv6, the container (`fd10:213::2`) and Docker's default bridge reach IPv6 through the phone too.
- Phone control connects to the app over a Unix socket. Only processes running as root (UID 0) in the container can connect to the phone bridge. Tool calls still follow the permissions set in the app.
- Only container root can access the credential store for OpenAI Sign in with ChatGPT (SIWC). The phone browser returns to the engine through a temporary loopback port that closes when the sign-in attempt ends.
- Backup and restore: **Back up system container** on the engine page stops the container, then packs the system, the container storage and `/root` into `Download/DSH-Go/backups`; it needs **Access phone files**. The backup holds your chats and API settings: keep it safe. **Restore from backup** replaces the container with a backup.
- When an app detects root or the container: **Quit DSH Go (with container)** first; the container's mounts and its entries in the kernel go with it. Open DSH Go again when you are done with that app.
- **Delete system container** deletes the software, `/home` and Docker data in the container and keeps `/root`. Quit with the container before uninstalling DSH Go; if you don't, the container ends itself once DSH Go's data starts being deleted.

<!-- nav: commonSettings,hubSettingsEngine -->
`Settings › Local engine` · [Open](dshgo://open/engine)
