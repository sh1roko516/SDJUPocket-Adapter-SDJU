# 口袋电机 · 上海电机学院适配器

这里维护[口袋电机](https://github.com/sh1roko516/SDJUPocket)使用的上海电机学院数据适配器。教务、课表、资讯、校园卡、宿舍用电、空间预约和校园地图可分别构建和接入。应用从已审核的提交固定源码，使用时无需另装插件。

## 开发版考试与成绩插件

[教务考试与成绩和模拟考试与成绩](platform-preview/academic/) 从 Dev 50 起提供统一的只读来源 `academic.source@1`。真实账号和模拟账号分别登录、授权和选源。来源提供考试安排、已公布成绩和按学期计算的 GPA。

## 开发版课表插件

[上海电机学院教务课表](platform-preview/jwgl/) 从 Dev 46 起可用。当前 1.1.0 版本面向 Dev 47，支持满课表和真实采集时间。登录开发版的学校账号并为该插件授予只读权限后，可在课表服务中选择真实教务来源。教务登录和原始课表解析由宿主中受信任的桥接模块完成，插件只接收学期、课次统计、课程目录与指定周的授课信息。

[模拟教务课表](platform-preview/schedule/) 可单独打包为 `schedule.sdju.sdplugin`，在 Dev 中为「课表服务」提供按周查询的 `schedule.source@1`。示例只读宿主在本机模拟的课程，与正式版 Kotlin 课表模块独立构建。

## 空间预约与校园地图

- [空间预约](seats/src/main/kotlin/com/sh1roko/sdjupocket/data/remote/seat/SdjuSeatSource.kt)的 `read` 回调只接收只读路径和查询参数。宿主限定允许的查询，完成认证并返回成功响应的 `data`。座位、研讨室、时段、当前预约、历史和违约记录共用此入口。预约提交和取消仍需用户在学校表单里确认。示例见[离线测试](seats/src/test/kotlin/com/sh1roko/sdjupocket/data/remote/seat/SdjuSeatSourceTest.kt)。
- [校园地图](map/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/map/SdjuMapSource.kt)通过 `fetch` 获取学校公开的 GeoJSON 和地点。宿主核对域名、路径和体积上限，先解码再保存。两个校区各自保留底图和地点缓存，读取旧版地点数组无需联网。定位权限、设备坐标和离线文件均由宿主管理。示例见[合成地图](map/src/test/kotlin/com/sh1roko/sdjupocket/data/map/CampusMapCoordinatesTest.kt)。
- `./gradlew :seats:publish :map:publish` 在本地生成 `sdju-seats`、`sdju-map` 和共用的 `sdju-json`。两个适配器版本独立，更新其中之一无需重新同步另一个。

## 宿舍用电与校园卡

宿主负责登录、请求、核对账号和房间、写入缓存及备份。小程序令牌、付款码和支付通知留在宿主。各模块只处理查询所需的数据。

| 模块 | 调用方式 | 数据含义 |
| --- | --- | --- |
| `:electricity` | 由 `ElecPayloadParser` 解析房间和月流水，[SdjuMeter](electricity/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/electricity/SdjuMeter.kt) 汇总同一房间的抄表记录，使用 `ElecPayloadParser.month` 按服务端页长读取并核对整月 | `date` 和余额属于抄表日，`yesterdayUsage` 属于前一天。负值代表未知，零代表确实没有用电 |
| `:epay` | [EpayHtmlParser](epay/src/main/kotlin/com/sh1roko/sdjupocket/data/remote/epay/EpayHtmlParser.kt) 解析校园卡余额与交易页，以及 epay 的房间电费响应 | 宿主应区分无记录、解析失败与会话过期。无法识别的流水页不能当作最后一页 |
| `:card` | [SdjuCardSource](card/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/card/SdjuCardSource.kt) 接收余额和按页读取流水的函数，将 `EpayTransaction` 转成 SDK 的 `CardTx` | 宿主应读取成功交易页（`tabNo=3`），保留原始分页长度。金额单位为元，消费为正、充值为负。余额有效但近期流水未能读取时，`transactionsUpdated` 为 `false` |

例如，1 月 1 日读取的「昨日用电量」计入上年 12 月 31 日。存储和导出时保留 1 月 1 日的抄表日期，只有按用电日汇总时才回退一天。同日多条记录采用最后一次抄表，避免重复计入。

## 考试、成绩与培养方案

宿主为每次校园账号登录创建一个[教务来源](academic/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/academic/SdjuAcademicSource.kt)，三个栏目共享该实例。切换学校或账号后重新创建。以下代码在协程中按需调用，单独打开一个栏目只需调用对应的方法。

```kotlin
val source = SdjuAcademicSource { openAcademicSession() }
val exams = source.exams()
val terms = source.grades()
val plan = source.plan()
```

- 宿主实现 [`SdjuAcademicSession`](academic/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/academic/SdjuAcademicSession.kt)。`login()` 完成统一认证并返回菜单 JSON，`read()` 接收站内路径和可选来源路径，返回去掉查询参数的最终路径与正文。宿主的 `JwglWeb` 持有凭据与 Cookie，检查请求、重定向、读取权限和响应大小。
- 适配器首次读取时才创建会话，按菜单找到对应栏目。复用会话遇到 `SdjuSessionExpired` 时只重新登录一次。宿主可在调用的协程上下文提供 `AcademicReadGuard`，使等待中的旧请求在账号或页面失效后停止。
- [考试与成绩解析](academic/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/academic/AcademicRecords.kt)按学期读取已公布成绩。部分学期读取失败时应检查 `GradeTerm.problem`，保留该学期原有快照。所有学期都失败时向调用方报告错误。[培养方案解析](academic/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/academic/TrainingPlan.kt)保留模块层级与完成情况。缓存、备份和界面由宿主管理。
- [教务测试](academic/src/test/kotlin/com/sh1roko/sdjupocket/adapters/sdju/academic)提供可离线运行的会话和页面样本。单独运行 `./gradlew :academic:test` 即可检查解析与会话行为。

## 课表与教学日历

[课表适配器](schedule/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/schedule/SdjuScheduleSource.kt)提供两种调用方式。在线取数时，宿主提供只接收 `YearMonth` 的读取函数，持有教务地址、凭据并限制响应大小。离线重读不需要创建网络客户端。

```kotlin
val source = SdjuScheduleSource { month -> session.readMonth(month) }
val document = source.fetch(AcademicTerm(2026, 2))
val semester = document.index.semester
val offline = SdjuScheduleFormat.decode(document.term, document.payload)
```

- 第一学期请求学年起始年的 11 月，第二学期请求次年 5 月。在跨学期的响应中，根据每条记录的日期和周次回推学期首周的周一，只选择目标学期。教学日历保留没有课程的教学周。响应冲突无法消解时拒绝覆盖。
- 在线响应上限为 1 MiB。`compactLegacy` 可在备份时压缩超限旧记录，并检查学期和逐日课程一致性。旧缓存读取不需要在线凭据。[测试](schedule/src/test/kotlin/com/sh1roko/sdjupocket/adapters/sdju/schedule/SdjuScheduleSourceTest.kt)使用虚构课表。
- 应用根据当前学年与本地已有学期生成选择列表。学期切换、课表规则、手动课表和 ICS 由宿主处理。

## 资讯

1. 宿主创建绑定当前学校和账号的 `SdjuNoticeSession`，分别注册公开来源和可选的校内来源。
2. [资讯来源](notice/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/notice/SdjuNoticeSources.kt)按[栏目规则](notice/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/notice/SdjuNoticeDirectory.kt)请求页面。公开列表要求 `publicOnly = true`。校内栏目解析门户配置和从零开始的页码。用户点开文章后才可能按宿主策略访问受保护的正文。
3. 宿主负责每次请求与跳转的地址检查、登录、账号切换、取消和响应大小限制。传给适配器的最终地址需去掉查询参数和片段。适配器不持有 Cookie、认证票据或密码。
4. [解析器](notice/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/notice/NoticeParser.kt)返回 SDK 的标题列表和已清理的正文。图片及 PDF 由宿主按需加载。异常响应抛出 `NoticeError`，宿主可保留之前的缓存。

## 构建与测试

安装 Git、Python 3.10+ 和 JDK 21。将 [SDJUPocket-SDK](https://github.com/sh1roko516/SDJUPocket-SDK) 和本仓库放在同一目录下，或用 `--sdk` 指定本地 SDK 路径。SDK 仓中需要有 [gradle.properties](gradle.properties) 固定的提交。准备命令在临时目录中构建这次提交中的接口，使用前请先审阅对应的 SDK 构建脚本。

```sh
python -B tools/prepare_sdk.py --sdk ../SDJUPocket-SDK
./gradlew check publish
```

Windows 使用 `.\gradlew.bat`。已有依赖缓存时，两条命令均可追加 `--offline`。测试采用[虚构的响应与会话](notice/src/test/kotlin/com/sh1roko/sdjupocket/adapters/sdju/notice)，不需要校园账号。

- [教务](academic/contract.sha256)、[课表](schedule/contract.sha256)、[资讯](notice/contract.sha256)、[校园卡](card/contract.sha256)、[宿舍用电](electricity/contract.sha256)、[预约](seats/contract.sha256)与[地图](map/contract.sha256)分别记录所需的接口源码摘要。升级 SDK 时先核对变更，再根据[准备脚本](tools/prepare_sdk.py)中指定的文件重新计算清单。无需因为无关接口变化升级模块。
- [接口](https://github.com/sh1roko516/SDJUPocket-SDK/tree/0ce92d18e3534617ed5ab83dfd7c90738b6801ae/adapter-api)固定为 `adapter-api:0.2.0`。宿主提供接口类，Android 自带 `org.json`。纯 JVM 调用方按需提供这两项运行依赖。`:epay` 与 `:json` 两个公共模块不依赖 SDK。
- 本地 Maven 仓库位于 `build/repository/`，发布组为 `com.sh1roko.sdjupocket.adapters`。运行 `./gradlew :card:publish` 会同时生成 `sdju-card`、`sdju-epay` 和 `sdju-json`。运行 `./gradlew :electricity:publish` 可单独生成 `sdju-electricity`。[各模块版本](gradle.properties)独立维护。主分支 CI 保留三天构建产物。
- 宿主使用同一份源码和测试编译独立 JVM 模块，按提交、接口版本与文件摘要核对。原生适配器随应用构建和升级。声明式组件入口不接受 JAR。

## 独立发行

[发行工作流](.github/workflows/notice.yml)在主分支构建后生成两份压缩包和一份摘要，构建产物保留三天。[发行版本](gradle.properties)由 `adapterBundleVersion` 指定，独立于应用、SDK 和各业务模块。例如发行包 0.2.0 可同时包含资讯 0.1.1 和课表 0.2.0。

| 文件 | 用途 |
| --- | --- |
| `sdju-sources.zip` | 主应用维护者审阅和同步。包含八个业务模块的源码、测试、七份接口摘要、共享 JSON 源码、版本配置及许可证。`manifest.json` 记录仓库提交、SDK 基线、直接依赖、各模块版本和逐文件 SHA-256 |
| `sdju-maven.zip` | JVM 开发验证。解压到空目录并将该目录作为本地 Maven 仓库地址，各模块使用固定版本。只包含九个模块相应版本的 JAR、源码 JAR、POM 和 Gradle 元数据。SDK 及第三方依赖另行提供 |
| `SHA256SUMS` | 核对两份下载文件的完整性。摘要与包来自同一次构建，来源仍需通过受信任的提交核对 |

在干净的提交上完成上方的 SDK 准备和 `check publish` 后执行以下命令。打包脚本只从 Git 的 `HEAD` 读取发行源码，打包前会核对本地 Maven 产物的版本、依赖、JAR 摘要和源码。若源码有修改，请先提交再重新构建。

```shell
python -B -m unittest discover -s tools
python -B tools/package_release.py
python -B tools/package_release.py --verify-sources build/release/sdju-sources.zip
```

产物在 `build/release/`。要独立复核下载的源码包，在已审核的对应提交上运行最后一条命令，把路径替换为下载文件即可。该步骤无须 Gradle，也不会执行包内代码。主应用编译审核过的源码，应用内插件管理器不加载这两种压缩包。

### 创建发行草稿

1. 提交并合入模块版本、发行版本与更新记录。在 GitHub Actions 的 **SDJU adapters** 中选择 **main**，填写与 `adapterBundleVersion` 一致的三段版本号，例如 `0.2.0`。留空只做构建。
2. 工作流检查产物后以运行对应的提交创建 `v0.2.0` 形式的草稿。默认构建只读仓库，仅草稿任务具有写权限。已有同名标签、草稿或版本时停止，不覆盖已有内容。
3. 维护者复核目标提交、发行说明、接口变更及压缩包后再手动发布。主应用仍需同步、审核和重新构建。

## 修改和交付

在本仓库修改学校接口、解析规则或样本。新增依赖、入口或请求域名时，需要宿主单独评审。先用合成响应覆盖正常和异常路径，更新版本与 [CHANGELOG](CHANGELOG.md)，提交后再在主仓用 `python -B tools/sdk/sdju.py --from ../SDJUPocket-Adapter-SDJU` 同步，审核差异并重新构建应用。不要提交真实网页、凭据、学生信息或带票据的链接。

代码源自口袋电机 [应用基线](https://github.com/sh1roko516/SDJUPocket/tree/1740c4f89a717039d11636a9f08c477c27a8324c/adapters/sdju)。JSON 深度和重复字段检查沿用 [BoundedJson](https://github.com/sh1roko516/SDJUPocket/blob/1740c4f89a717039d11636a9f08c477c27a8324c/core/common/src/main/kotlin/com/sh1roko/sdjupocket/core/common/BoundedJson.kt)。独立仓库用 `:json` 提供这个函数，主应用复用内容一致的 `:core:common`，避免在 APK 中生成重复类。

[MIT 许可证](LICENSE)
