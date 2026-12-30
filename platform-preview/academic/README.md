# 考试与成绩来源

口袋电机 Dev 50 可独立导入两个格式 5 的来源。二者依赖 `school.sdju` 1.0.0，各自仅申请一项只读学校查询权限。

| 包 | 授权的操作 | 适用场景 |
| --- | --- | --- |
| [academic.jwgl](academic.jwgl/) | `jwgl.academic.read` | 已登录学校账号的真实教务数据 |
| [academic.sdju](academic.sdju/) | `demo.academic.read` | 模拟账号的虚构演示数据 |

先安装学校适配器并登录对应账号。真实来源需在「学校账号 → 连接考试与成绩」中使用同一校园账号连接教务网页，再安装来源、授予查询权限。在考试与成绩服务中试读并选择该来源，最后为页面选择服务。单独运行来源只展示考试场数与缓存状态。试读或选择来源会让相应服务接收考试、成绩等敏感信息，请仅授权可信插件。

## 数据流

[两个入口共用的实现](source.ts) 向 `sdju.jwgl.session@1` 传递四个字符串参数。`column` 为 `exams` 或 `grades`，`group` 和 `offset` 是从零开始的十进制下标，`refresh` 为 `0` 或 `1`。操作由各自入口绑定。客户端不能自行指定账号、网址或另一项学校操作。授权失败时直接报告失败。

宿主负责教务登录、固定查询、解析和账号隔离的加密缓存。真实成绩读取沿用[学校适配器](../../academic/)与整学期 GPA 计算。缓存命中沿用成功采集时间，刷新失败时保留可用旧数据和提示。来源只验证并转发 `academic.source@1` 约定的字段，不写入第二份成绩副本。每页至多五条记录，超过字节预算可缩短当前页。使用实际返回的组号、偏移和行数翻页。

## 本地构建

需要同级的 `SDJUPocket-SDK` Dev 50 工作区。也可以用 `SDJU_ADAPTER_SDK` 指定 SDK 根目录。首次构建前安装 TypeScript 依赖，以下命令在本仓库根目录执行。

```sh
npm --prefix ../SDJUPocket-SDK/platform-preview/typescript ci --ignore-scripts
node platform-preview/academic/build.mjs
node --test platform-preview/academic/test.mjs
python -B ../SDJUPocket-SDK/platform-preview/plugin.py check dist/academic/academic.jwgl.sdplugin
python -B ../SDJUPocket-SDK/platform-preview/plugin.py check dist/academic/academic.sdju.sdplugin
```

构建只生成 `dist/academic/` 下的两个独立插件包和可读脚本。测试使用合成数据，检查清单、权限、请求参数、空列、考试附注、学期 GPA、重复课程和异常处理，不访问教务系统。
