# 贡献指南

这是一个个人维护的校园课表工具，欢迎针对**解析兼容性、机型适配、文档**的改动。

## 欢迎的改动

- 强智课表页（jsxsd/xskb/xskb_list.do）结构变化后的解析修复（请附脱敏后的 HTML 片段或字段说明）
- 新机型上小组件、提醒、后台运行的适配
- 崩溃、闪退、白屏等稳定性问题的修复
- 文案、文档、无障碍与可读性改进
- 性能优化，尤其是列表与周表的重绘、缓存解析

## 不接受的改动

- 绕过验证码、批量抓取、自动撞库、修改学校系统数据的功能
- 内置广告、统计 SDK、第三方账号体系或任何形式的用户数据回传
- 引入体积大、与「只做课表」定位无关的 UI 框架
- 提交签名文件、`keystore.properties`、真实学号 / 班级 / Cookie / 抓包文件

## 本地构建

需要 JDK 17 与 Android SDK 34。

```bash
# 仓库不含 gradle-wrapper.jar（避免提交二进制），首次先本地生成
gradle wrapper --gradle-version 8.7

./gradlew testDebugUnitTest lintDebug assembleDebug
```

Android Studio 打开项目可直接编译，会按 `gradle-wrapper.properties` 自动下载 Gradle。

已配置好 `keystore.properties` 时，`./gradlew assembleRelease` 会产出签名包；没有该文件则产出 `app-release-unsigned.apk`，属正常情况。

## 代码约定

- Kotlin 官方代码风格，4 空格缩进，中文注释
- 新增动效请统一走 `Motion.kt`，不要在页面里散写 `animate()` 的时长与曲线
- 动效只允许改位置与透明度，不允许循环播放，必须跟随系统「动画时长缩放」
- 新增面向用户的文案用中文，标点用中文全角
- 修改解析逻辑时，同步补一条 JUnit 单元测试

## 提交与 PR

- 提交信息用 `类型(范围): 描述`，例如 `fix(parser): 兼容新版课程表字段`
- PR 描述里写清楚：改了什么、为什么、怎么验证、在哪些机型上试过
- PR 需要能通过 CI 的单元测试、lint 与 Debug / Release 构建
- 涉及界面改动时，附脱敏截图（姓名、学号、班级必须打码或替换）

## 隐私

不要在任何 Issue、PR、截图中公开真实学号、姓名、班级、密码、Cookie 或验证码会话信息。发现安全问题时请按 [SECURITY.md](SECURITY.md) 的方式私下报告。
