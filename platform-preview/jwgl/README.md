# 教务课表 · 上海电机学院

`schedule.jwgl` 1.1.0 为口袋电机 Dev 47 及兼容版本提供 `schedule.source@1`。使用学校统一认证与教务系统，不执行选课或退课。体验虚构数据可使用[模拟教务课表](../schedule/)。

## 使用

1. 在「插件管理」中安装「课表」和「课表服务」。从「配置课程来源」安装「教务课表 · 上海电机学院」。如提示缺少学校适配器，先安装内置的 `school.sdju` 1.0.0。
2. 在「学校账号」中选择「登录校园账号」，输入学号和统一认证密码。密码仅用于本次登录。开发版使用单独的应用数据目录，需独立登录。
3. 为教务课表插件授予「读取真实教务课表、学期和每日课次」权限。在课表服务中试读并选用此来源。原先用模拟课表时选择「替换已选来源」。
4. 返回上一层，在课表页面配置中试读并选用课表服务。若需要编辑本地规则，可开启「允许本地编辑」。
5. 学校会话到期后可继续查看已缓存的学期。如需更新，请在「学校账号」中重新登录并授权。切换学校账号或退出后，原账号的课表和规则与新账号隔离。

## 接口和数据范围

[插件入口](main.ts) 仅声明 `school.query` 和 `sdju.jwgl.session@1` 的 `jwgl.schedule.read`。输入包括 `week`、可选的完整学期名称 `term` 和可选的主动刷新标记 `refresh`。例如可传入 `{"term":"2026-2027学年第1学期","week":1,"refresh":true}`。

- 受信任的宿主模块使用固定教务接口和[既有学校适配器](../../schedule/src/main/kotlin/com/sh1roko/sdjupocket/adapters/sdju/schedule/SdjuScheduleSource.kt)。宿主在本机加密保存教务会话和成功读取的学期数据。试读不会落盘新的学期缓存，主动刷新失败保留已有课表。
- 插件把教务的周课次转换成公共课程结构，日期遵循上海时区。星期一至星期日对应 1 到 7，五个大时段使用 1 到 5。非标准节次额外提供实际起止时间 `startTime` 和 `endTime`。课程名称、课程目录及地点仅在展示时规整空白，不截断原始值。教务日程没有独立的教师字段，`teacher` 为空。
- 回复包含 `terms`、`counts` 及本周课程，每周最多 35 次课。来源有采集时间时传递 `updatedAt`，单位为 Unix 毫秒。读缓存时沿用原时间。宿主预读只使用已有本地学期，未命中时不触发联网。`catalog` 是该学期去重课程名列表。名称格式不符合公共契约或加上目录会超过 12,288 字节时省略目录。周课表本身超过 SDK 限制会返回错误，避免把缺失部分当作无课。
- 不接受自定义网址、令牌、请求头或账号标识。试读和选源会向使用此来源的插件提供课表数据，请确认插件可信。

## 本地构建

以下命令在本仓库根目录执行，依赖同级 `SDJUPocket-SDK` 的 Dev 47 TypeScript 契约。构建和合成数据测试无需真实账号。

```sh
npm --prefix ../SDJUPocket-SDK/platform-preview/typescript ci --ignore-scripts
node platform-preview/jwgl/build.mjs
node --test platform-preview/jwgl/test.mjs
python -B ../SDJUPocket-SDK/platform-preview/plugin.py check dist/jwgl/schedule.jwgl.sdplugin
```
