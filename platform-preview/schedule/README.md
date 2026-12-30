# 模拟教务课表 · 1.0.0

口袋电机 Dev 44 可以将 [`schedule.sdju`](main.ts) 选作「课表服务」的课程来源。插件通过宿主查询当前模拟账号的课程。数据在本机生成，无需学校账号，插件不访问网络、不接触凭据、不保存课表。

## 试用

1. 在 Dev 插件管理中安装并启用内置的「上海电机学院适配器示例」`school.sdju`，导入并启用 `schedule.sdju.sdplugin`。
2. 选择模拟账号，为「模拟教务课表」授权课表查询。手动运行可查看第一周的课程、授课教师和教室。切换模拟账号或会话过期后需重新授权。
3. 从 [SDJUPocket-Components](https://github.com/sh1roko516/SDJUPocket-Components) 构建并导入 Dev 44 的「课表服务」和「课表预览」。在「课表服务」的「课程来源」中选择「模拟教务课表」，在「课表预览」中选择「课表服务」。打开页面即可按周浏览。只选这个来源时，第 18 周应显示无课。

## 每次读取的数据

[清单](manifest.json) 使用格式 5 的 `service@1`，依赖 `school.sdju` 1.0.0，只申请 `school.query`。对外提供 `schedule.source@1`。例如，收到 `{"week":2}` 后，插件向 `sdju.jwgl.session@1` 发起一次 `demo.schedule.read`，参数为 `{"week":"2"}`。SDK 接受 1 至 30 的整数，宿主模拟学期开放第 1 至 18 周。

| 模拟教务字段 | 周课表字段 | 含义 |
| --- | --- | --- |
| `xq`、`kxrq`、`zcs`、`zc` | `term`、`start`、`weeks`、`week` | 学期、第一周周一的日期、学期总周数、实际返回的周次 |
| `kb[].jxb`、`kcmc`、`xm`、`cdmc` | `courses[].id`、`name`、`teacher`、`room` | 本周唯一的教学班编号、课名、教师和教室 |
| `xqj`、`jc` | `day`、`first`、`last` | 周一到周日为 1 至 7。节次范围如 `"3-4"`，单节课如 `"3-3"`，起止均在 1 至 16 以内 |

插件只返回表内的标准字段。请求周次必须与返回周次一致。无课时 `kb` 为空数组。缺少课程列表、节次不合法、单条课程损坏、返回错周或未通过授权时，本次读取失败。

## 构建和离线测试

需要 Node.js 20+、npm、Python 3.10+，以及支持 `@sdjupocket/sdk/schedule` 的 Dev 44 [SDJUPocket-SDK](https://github.com/sh1roko516/SDJUPocket-SDK/tree/5d5ec279704b55b1d4cde204d07e26b8de3f71a6)。默认将 SDK 与本仓库放在同一层。如果 SDK 在其他位置，将 `SDJU_ADAPTER_SDK` 设为 SDK 仓库根目录，并相应调整 npm 和 Python 命令。

在本仓库根目录执行，已安装 SDK 开发依赖时跳过第一行。

```sh
npm --prefix ../SDJUPocket-SDK/platform-preview/typescript ci --ignore-scripts
node platform-preview/schedule/build.mjs
python -B ../SDJUPocket-SDK/platform-preview/plugin.py check dist/schedule/schedule.sdju.sdplugin
node --test platform-preview/schedule/test.mjs
```

[构建脚本](build.mjs) 生成未签名安装包 `dist/schedule/schedule.sdju.sdplugin` 和可读的 `dist/schedule/schedule.sdju/{manifest.json,main.js}`。[测试](test.mjs) 加载编译产物，用模拟响应检查字段转换、请求次数、周次及失败处理。宿主的授权和选源流程需在 Dev 中验证。
