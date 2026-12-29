# 口袋电机 · 上海电机学院适配器

这里维护[口袋电机](https://github.com/sh1roko516/SDJUPocket)使用的上海电机学院数据适配器。第一个独立模块 `:notice` 提供校务公告、一周安排和校内通知。应用从已审核的提交固定源码，使用时无需另装插件。

## 数据如何流动

1. 宿主创建绑定当前学校和账号的 `SdjuNoticeSession`，分别注册公开来源和可选的校内来源。
2. [资讯来源](notice/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/notice/SdjuNoticeSources.kt)按[栏目规则](notice/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/notice/SdjuNoticeDirectory.kt)请求页面。公开列表要求 `publicOnly = true`。校内栏目解析门户配置和从零开始的页码。用户点开文章后才可能按宿主策略访问受保护的正文。
3. 宿主负责每次请求与跳转的地址检查、登录、账号切换、取消和响应大小限制。传给适配器的最终地址需去掉查询参数和片段。适配器不持有 Cookie、认证票据或密码。
4. [解析器](notice/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/notice/NoticeParser.kt)返回 SDK 的标题列表和已清理的正文。图片及 PDF 由宿主按需加载。异常响应抛出 `NoticeError`，宿主可保留之前的缓存。

## 构建与测试

安装 Git、Python 3.10+ 和 JDK 21。将 [SDJUPocket-SDK](https://github.com/sh1roko516/SDJUPocket-SDK) 和本仓库放在同一目录下，或用 `--sdk` 指定本地 SDK 路径。SDK 仓中需要有 [gradle.properties](gradle.properties) 固定的提交。准备命令在临时目录中构建这次提交中的接口，使用前请先审阅对应的 SDK 构建脚本。

```sh
python -B tools/prepare_sdk.py --sdk ../SDJUPocket-SDK
./gradlew :notice:check :notice:publish
```

Windows 使用 `.\gradlew.bat`。已有依赖缓存时，两条命令均可追加 `--offline`。测试采用[虚构的响应与会话](notice/src/test/kotlin/com/sh1roko/sdjupocket/adapters/sdju/notice)，不需要校园账号。

- [资讯接口清单](notice/contract.sha256)记录当前使用的接口源码摘要。升级 SDK 时核对 `adapter-api/src/main/kotlin/com/sh1roko/sdjupocket/contracts/notice/` 的变化，必要时在该目录运行 `sha256sum *.kt` 并同步清单。宿主按接口版本和资讯清单校验，可单独升级未影响资讯的 SDK。
- [接口](https://github.com/sh1roko516/SDJUPocket-SDK/tree/08db5f3ec6431eb9b50725dce1278c4a28f3129b/adapter-api)固定为 `adapter-api:0.1.0`。主机提供接口类，Android 自带 `org.json`。纯 JVM 调用方需自行提供这两项运行依赖。
- 产物 `com.sh1roko.sdjupocket.adapters:sdju-notice:0.1.0` 的 JAR、源码包和依赖元数据在 `notice/build/repository/`。`:notice:publish` 只写入本地目录。主分支 CI 保留三天构建产物。
- 宿主使用同一份源码和测试编译独立 JVM 模块，按提交、接口版本与文件摘要核对。原生适配器随应用构建和升级。声明式组件入口不接受 JAR。

## 修改和交付

在本仓库修改学校接口、解析规则或样本。新增依赖、入口或请求域名时，需要宿主单独评审。先用合成响应覆盖正常和异常路径，更新版本与 [CHANGELOG](CHANGELOG.md)，提交后再在主仓用 `python -B tools/sdk/sdju.py --from ../SDJUPocket-Adapter-SDJU` 同步，审核差异并重新构建应用。不要提交真实网页、凭据、学生信息或带票据的链接。

代码源自口袋电机 [第十三批基线](https://github.com/sh1roko516/SDJUPocket/tree/1740c4f89a717039d11636a9f08c477c27a8324c/adapters/sdju)。JSON 深度和重复字段检查沿用 [BoundedJson](https://github.com/sh1roko516/SDJUPocket/blob/1740c4f89a717039d11636a9f08c477c27a8324c/core/common/src/main/kotlin/com/sh1roko/sdjupocket/core/common/BoundedJson.kt)，调整为模块私有实现。

[MIT 许可证](LICENSE)
