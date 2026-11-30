# OmniProxy 架构与工程交接文档

> **文档版本**：`v1.1.1` ｜ **最后更新**：2026-11-30 ｜ **仓库**：[Aa-creat/OmniProxy](https://github.com/Aa-creat/OmniProxy)

---

## 1. 项目定位与技术栈

**OmniProxy** (`io.github.aacreat.omniproxy`) 是一款面向 Android 8.0+（`minSdk = 26`, `targetSdk = 35`, `compileSdk = 36`）的免 Root 局域网/热点代理服务器与网关管理工具，核心解决**“单机同时开启 VPN 与热点时，从设备默认绕过 `tun0` 直连物理网卡”**的痛点：代理进程运行在手机用户空间，出站请求天然穿透系统当前激活的 VPN 隧道。

| 模块 | 选型与关键实现 |
| :--- | :--- |
| **UI 层** | Jetpack Compose + Material 3 Expressive（`HeroCardShape` 32dp / `PillShape` 50% / `CardInnerShape` 16dp、弹簧动效 `dampingRatio=0.7f, stiffness=400f`、Monet 动态取色、ZXing 二维码配网） |
| **架构与状态** | `MainViewModel` (`StateFlow`) + `ProxyRepository` + Coroutines/Flow |
| **本地存储与加密** | Jetpack DataStore + `CryptoHelper`（Android Keystore AES-256-GCM，API 28+ 优先 StrongBox，每字段独立 AAD） |
| **网络与热点** | `NetworkManager`（多网卡识别、`/proc/net/arp` 在线设备探测）+ `WifiDirectManager`（Wi-Fi Direct 热点控制） |
| **底层代理引擎** | Go 1.22+ `c-shared` JNI (`libomniproxy.so`)：HTTP/HTTPS CONNECT、SOCKS5 (RFC 1928/1929)、PAC 服务、原子流量计数 |
| **系统保活与入口** | `OmniProxyService`（`specialUse` 前台服务 + `PARTIAL_WAKE_LOCK` + `WIFI_MODE_FULL_LOW_LATENCY`）、`ProxyTileService`、`BootReceiver`（`goAsync()`） |

---

## 2. 目录结构

```
Every Proxy/
├── .github/
│   ├── dependabot.yml                        # Gradle / Go / Actions 每周依赖安全更新
│   └── workflows/release.yml                 # Tag(v*) / 手动触发：测试、NDK 编译、v2/v3 签名与发布
├── app/
│   ├── build.gradle.kts                      # R8 混淆与资源压缩、NDK ABI (arm64-v8a/armeabi-v7a/x86_64)
│   ├── proguard-rules.pro                    # JNI 与 Model 混淆保留规则
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml           # allowBackup=false, networkSecurityConfig, 权限与四大组件
│       │   ├── res/xml/network_security_config.xml # 禁止应用自身明文 HTTP 流量
│       │   └── java/io/github/aacreat/omniproxy/
│       │       ├── MainActivity.kt & OmniProxyApplication.kt
│       │       ├── core/data/{CryptoHelper,PreferencesManager,ProxyRepository}.kt
│       │       ├── core/jni/NativeProxy.kt   # .so 动态加载与真实启动状态回传
│       │       ├── core/model/Models.kt
│       │       ├── core/network/{NetworkManager,WifiDirectManager}.kt
│       │       ├── service/{OmniProxyService,ProxyTileService,BootReceiver}.kt
│       │       └── ui/{MainViewModel.kt, theme/, components/, screens/}
│       └── test/java/io/github/aacreat/omniproxy/OmniProxyUnitTest.kt
├── core-proxy-go/
│   ├── go.mod & build-android.sh             # Go 1.22 模块与全平台 NDK 交叉编译脚本
│   ├── cmd/jni/main.go                       # CGO/JNI 桥接（含 1..65535 端口校验与 C 字符串封装）
│   └── pkg/proxy/
│       ├── security.go                       # SSRF 防护、恒定时间认证、Accept 退避
│       ├── http.go & socks5.go               # HTTP CONNECT & SOCKS5（并发上限 512、15s 握手超时）
│       ├── pac.go & stats.go                 # PAC 服务（Host 注入过滤与 HTTP 超时）& 原子流量统计
│       └── proxy_test.go                     # SSRF、认证与 PAC 注入防护单元测试
├── PROJECT_HANDOVER.md                       # [本文档] 架构、安全策略与交接指南
└── README.md                                 # 对外说明文档
```

---

## 3. 安全策略与 CI/CD 规范 (Security Policy & Release)

### 3.1 密钥、数据与网络安全
- **本地凭据加密**：代理账密与 Wi-Fi Direct 随机生成口令均通过 Android Keystore `AES-256-GCM`（API 28+ 优先 `StrongBox`，否则回退 TEE）加密存储，绑定字段级 AAD 与随机 96-bit IV，加密失败严禁静默回退明文；`allowBackup="false"` 防止备份导出。
- **SSRF 与网络隔离**：Go 代理层通过 `net.Dialer.Control` 在 DNS 解析后、`connect()` 前拦截回环（`127.0.0.0/8`、`::1`）、未指定（`0.0.0.0/8`、`::`）、链路本地/云元数据（`169.254.0.0/16`、`fe80::/10`）、组播及私有内网（`10.0.0.0/8`、`172.16.0.0/12`、`192.168.0.0/16`、`fc00::/7`），防范直接 IP 与 DNS 重绑定攻击。
- **鉴权与抗 DoS**：HTTP Basic / SOCKS5 RFC 1929 在用户名或密码任一非空时即强制鉴权（`subtle.ConstantTimeCompare`）；单服务并发连接上限 `512`、握手超时 `15s`、`Accept()` 指数退避（5ms–1s）；PAC 服务配置 `ReadHeaderTimeout`/`ReadTimeout`/`WriteTimeout`/`IdleTimeout` 并校验 `proxyHost`。
- **漏洞反馈**：请通过 GitHub Security Advisories（`Security` -> `Advisories` -> `Report a vulnerability`）私密提交。

### 3.2 CI/CD 与生产签名
- **触发与权限**：[.github/workflows/release.yml](.github/workflows/release.yml) 仅在 `push: tags: ['v*']` 或 `workflow_dispatch` 触发；顶层 `permissions: contents: read`，checkout 设置 `persist-credentials: false`。
- **构建与测试**：依次执行 `go test -v ./pkg/...`、NDK 交叉编译 `.so`、`./gradlew testDebugUnitTest assembleRelease`（含 R8 混淆与资源压缩）。
- **生产签名（仅 v2/v3）**：必须配置 Secrets（`RELEASE_KEYSTORE_BASE64`、`KEY_ALIAS`、`KEYSTORE_PASSWORD`、`KEY_PASSWORD`），口令通过 `env:` 传递（`--ks-pass env:...`），禁用存在 Janus/SHA-1 风险的 v1 签名（`--v1-signing-enabled false`）；缺少 Secrets 时直接失败终止。
- **代码扫描**：仓库已启用 GitHub CodeQL（`java-kotlin`、`go`、`actions`）与 Secret Scanning（含 Push Protection）。

---

## 4. 关键踩坑与避坑指南 (AI 必读)

> [!WARNING]
> 修改或扩展本项目时请严格遵守以下约束：
> 1. **Windows 编码陷阱**：PowerShell 5.1 的 `Set-Content` / `Out-File` 默认 UTF-16 LE，严禁直接用于修改源码；请使用文件工具或 `pwsh`（UTF-8）。
> 2. **CGO 与 JNI 类型**：Go 中不能对 `jstring` 直接判 `== nil`，必须经 `cmd/jni/main.go` 中的 C 辅助函数转换后判断 `cStr == nil`；宿主机无 NDK `jni.h`，跑 Go 单测需限定 `./pkg/...`。
> 3. **Android 14/15 前台服务**：`AndroidManifest.xml` 中 `OmniProxyService` 依赖 `foregroundServiceType="specialUse"` 与 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`，不可删除。
> 4. **Git 推送歧义**：远端存在名为 `main` 的历史 Tag，推送主分支请显式使用 `git push origin refs/heads/main`。

---

## 5. 当前状态与后续路线 (Roadmap)

- **已交付**：最新 Pre-Release [`v1.1.1`](https://github.com/Aa-creat/OmniProxy/releases/tag/v1.1.1)（含 Go/Android 单元测试、SSRF/DoS/Keystore 加固、ViewModel/Repository 重构、v2/v3 生产签名）；CodeQL 扫描 `0` 开放告警。
- **后续演进**：
  - [ ] **热点设备限速与断开**：结合 `/proc/net/arp` 与 `iptables`/`tc`（Root 场景）实现单设备限速与踢出。
  - [ ] **Tun2Socks 全局透明代理**：引入 `VpnService` + `tun2socks`，让从设备无需手动填代理即可穿透。
  - [ ] **级联代理 (Proxy Chaining)**：支持配置上游 HTTP/SOCKS5 代理实现多级中继。
