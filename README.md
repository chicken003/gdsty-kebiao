# 广生态课表 · Gdsty Kebiao

<p align="center">
  <strong>广东生态工程职业学院 · 课表 App</strong><br/>
  登录一次，整学期课表存进手机；下节课在哪、还有多久上课，抬眼就知道。
</p>

<p align="center">
  <a href="https://github.com/chicken003/gdsty-kebiao/actions/workflows/android.yml"><img src="https://github.com/chicken003/gdsty-kebiao/actions/workflows/android.yml/badge.svg" alt="Android CI" /></a>
  <img src="https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 7.0+" />
  <img src="https://img.shields.io/badge/Kotlin-1.9.24-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue" alt="MIT License" /></a>
</p>

> **非官方项目**：个人自制的小工具，与广东生态工程职业学院官方无关。只读取登录账号下、学校开放给学生的课表数据，不改动教务系统里的任何内容。

这是 [肇医课表](https://github.com/chicken003/zqmc-kebiao) 的**第二个仓库**：UI、小组件、日历、提醒、本地缓存全部沿用，只把学校从肇庆医学院（正方教务）换成广东生态工程职业学院（强智教务 `jw.gdsty.edu.cn`）。

---

## 和肇医版的区别

| | 肇医课表 | 广生态课表（本仓库） |
|---|---|---|
| 教务系统 | 正方 V9 | 强智科技 `jsxsd` |
| 入口 | `https://jwxt2.zqmc.edu.cn/xtgl/login_slogin.html` | `https://jw.gdsty.edu.cn/jsxsd/` |
| 登录加密 | RSA 加密密码 | `encoded = base64(学号) + "%%%" + base64(密码)` |
| 课表来源 | `kbcx/xskbcx_cxXsgrkb.html`（JSON） | `jsxsd/xskb/xskb_list.do`（HTML 课表） |
| 作息节次 | 教务 RJc 接口，8 节为主 | 校历作息 14 节（上午 4 节、下午 6 节、晚上 4 节） |
| 包名 | `com.zqmc.kebiao` | `com.gdsty.kebiao`（可与肇医版共存） |

两个 App 相互独立，装在同一台手机上互不影响。

---

## 功能

- **下一节课**：课程名、教室、老师、按秒走的倒计时
- **近三日 / 本周**：周表按周翻页，同一门课同一个颜色
- **桌面小组件**：下节课、今日课程、整日课表三种尺寸
- **系统日历**：选日期段批量写入，可一键删除本 App 写入的日程
- **离线可用**：课表、作息、备注、颜色、提醒全部落本地
- **课前提醒**：按提前量提前推送
- **手动改课**：调课、加课、改教室，改完不丢
- **备份与恢复**：导出 / 导入 JSON

---

## 技术说明

### 登录

1. `GET /jsxsd/` 建立 `JSESSIONID`，确认是否需要验证码
2. `GET /jsxsd/verifycode.servlet?t=...` 取验证码图片（同一会话）
3. `POST /jsxsd/xk/LoginToXk`：`userAccount`、`RANDOMCODE`、`encoded`、`pwdstr1/pwdstr2`
4. 用 `GET /jsxsd/xskb/xskb_list.do` 能否拿到课表页来校验登录是否真的成功

### 课表解析

强智课表页是一张 `table#kbtable`：每行是一个大节，每列是星期一至星期日，格子里 `div.kbcontent` 用 `<font title="老师/周次/节次/教室">` 分段。解析器在 `QzKbParser.kt`，不依赖网络，有独立单元测试（`QzKbParserTest`），学校改版时只需要改这一个文件。

### 第一周从哪天算

校历里的第 1 周包含开学报到周。广生态 2026—2027 学年第一学期「第 3 周周日 = 2026-09-20」，反推第 1 周周一 = **2026-08-31**（学生 9 月 7 日开始上正课，即第 2 周）。

已核实的学期登记在 `SchoolConfig.kt` 的 `verifiedStartMonday` 里；没登记的学期按「9 月 1 日所在那一周的周一」推算，界面上也能手动改。

### 作息时间（校历原文）

| 时段 | 节次 | 时间 |
|---|---|---|
| 上午 | 1–4 | 8:30–9:10 / 9:20–10:00 / 10:20–11:00 / 11:10–11:50 |
| 下午 | 5–10 | 12:20–13:00 / 13:10–13:50 / 14:10–14:50 / 15:00–15:40 / 16:00–16:40 / 16:50–17:30 |
| 晚上 | 11–14 | 18:30–19:10 / 19:20–20:00 / 20:10–20:50 / 21:00–21:40 |

课表页如果能解析到时间就以页面为准，否则用这份校历兜底。

---

## 自己编译

需要 JDK 17、Android SDK 34（`compileSdk 34`，`minSdk 24`）。

```bash
git clone https://github.com/chicken003/gdsty-kebiao.git
cd gdsty-kebiao
echo "sdk.dir=/path/to/android-sdk" > local.properties

gradle testDebugUnitTest
gradle assembleDebug
```

产物在 `app/build/outputs/apk/debug/app-debug.apk`。

正式包需要在仓库 Secrets 里配置 `ANDROID_KEYSTORE_BASE64`、`ANDROID_STORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`，推 `main` 后 GitHub Actions 会跑测试、Lint 并出 Release 包。

---

## 常见问题

**登录提示「验证码不正确」？**
验证码区分大小写，且和会话绑定。App 会自动换一张，重输即可。

**登录成功但课表是空的？**
先确认浏览器里能看到课表；如果浏览器正常、App 空，多半是课表页结构变了，请带着脱敏后的页面片段提 issue。

**周次对不上？**
点周标题手动改第 1 周周一，或者在设置里改开学日期。

**换手机 / 重装？**
课表在本地，用「备份」导出 JSON，新机导入即可。账号密码默认不保存。

---

## 隐私与安全

- 账号密码只在你勾选「记住账号密码」时才用 Android Keystore（AES/GCM）加密存到应用私有目录，卸载即删除
- 不收集、不上传任何数据，不接广告与统计 SDK
- 网络请求只发往 `jw.gdsty.edu.cn`
- 发现安全问题请走私密 Security Advisory，不要在公开 Issue 里贴学号、密码、Cookie

---

## 免责声明

本项目仅用于个人查看自己的课表。因使用本工具造成的课表误读、错过上课、账号异常等后果由使用者自行承担；与学校官方无关。请遵守学校教务系统的使用规定，不要用它做高频轮询或批量抓取。

## License

[MIT](LICENSE)
