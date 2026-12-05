# Reverse Anything

给所有含 WebView 的应用注入 eruda 调试控制台、抓包落盘，并提供 MCP 服务让 AI 直接操作页面；
同时把 Layout Inspect 那类逆向能力（布局 / 类 / Dex / 内存 / 资源 / 安全限制）收在同一个面板里。

- **作用域管理**：直接在模块内勾选 / 取消 LSPosed 作用域，不用再跳 LSPosed 管理器
- **UI**：KernelSU 风格（miuix），顶栏渐变模糊，支持莫奈取色与自定义背景色
- **面板**：宿主内内置全屏面板（无需悬浮窗权限），点一次开、再点一次关，淡入淡出
- **MCP**：24 个逆向工具 + 10 个网页工具，跑在宿主进程内，零 IPC 直读数据

## 构建

CI 负责构建（GitHub Actions），本地不构建。

```bash
# 静态护栏（CI 第一步就跑这个）
python3 tools/check_sources.py
```

## 模块声明要点

| 项 | 值 | 说明 |
|---|---|---|
| `xposedminversion` | 93 | modern API 基线 |
| libxposed api | 102.0.0 | `compileOnly`，运行时由框架注入 |
| libxposed service | 102.0.0 | **必须打包**，提供 XposedProvider 与 XposedService |
| `XposedProvider` authorities | `${applicationId}.XposedService` | 逐字匹配，写错就连不上 |
| minSdk | 26 | miuix-blur 要求 33，用 `tools:overrideLibrary` 放行 + 运行时降级 |
| compileSdk | 37 | miuix 0.9.4 的 AAR 元数据硬约束 |

## 作用域读写怎么work

官方 `io.github.libxposed:api` 里**没有**作用域方法。作用域读写全在
`io.github.libxposed:service`：

```
XposedService.getScope(): List<String>
XposedService.requestScope(List<String>, OnScopeEventListener)
XposedService.removeScope(List<String>)
```

拿到 `XposedService` 的唯一途径是 `XposedProvider`（ContentProvider），
框架把 IBinder 通过 `Provider.call()` 递进来，`XposedServiceHelper` 再分发。
详见 `app/src/main/java/dev/webinject/mcp/scope/ScopeManager.kt`。

## 低版本降级

顶栏在 API 33+ 走 miuix `progressiveTextureBlur` 真渐变模糊；
API < 33 走**纯色蒙版 alpha 渐变**（非模糊），颜色跟随莫奈取色，
或用户在 设置 → 外观 里自定义的背景色。
详见 `app/src/main/java/dev/webinject/mcp/ui/component/BlurExt.kt`。

## 目录

```
app/src/main/java/dev/webinject/mcp/
├── inspect/     反射采集：View 树 / 类 / 内存 / Dex / 活动进程
├── mcp/         MCP 服务：McpServer / HttpServer / InspectTools / PageStore
├── scope/       LSPosed 作用域读写（XposedService）
├── settings/    跨进程配置（MODE_MULTI_PROCESS）
├── store/       抓包内存环形缓冲 + 落盘
├── ui/          Miuix 界面：theme / component / navigation3 / screen
└── xposed/      模块入口、Hook、宿主面板
```

## 致谢

miuix · libxposed · KernelSU-Style-UI-Kit · eruda