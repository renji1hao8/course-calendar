<img src="branding/logo.svg" width="82" alt="Course Calendar logo"/>

# Course Calendar · 课业日历

一个 Android 日历，把课程截止、普通提醒和显式闹钟放在一起。手机上的已完成归档不自动清除，学期末可以在设置里清空。同步启用后，返回前台会自动刷新，Android 也会定期安排后台同步。

## 项目结构

- Android 应用：本地提醒、完成归档与可选 HTTPS 同步。
- Python 服务：单写者 JSON 日程、增量游标、去重键及手机回执。
- [Agent skill](skills/course-calendar/SKILL.md)、[OpenAPI](service/openapi.json) 与 Python CLI。Agent 不需要点击 App 来编辑服务器日程。

## 本地开始

需要 Python 3.11+。在自己受控的机器上，把随机生成的管理员令牌放到环境变量 COURSE_CALENDAR_TOKEN，再运行：

~~~sh
python service/calendar_service.py --port 8765
python service/calendar_cli.py list
python service/calendar_cli.py add "阅读第 3 章" --at 2030-02-06T17:00:00+08:00 --key example-request-1
~~~

CLI 的完整选项见 `python service/calendar_cli.py --help`。如果要让手机访问，另设一个不同的 COURSE_CALENDAR_DEVICE_TOKEN，并由你自己的 HTTPS 反向代理仅开放 GET /v1/sync 和 POST /v1/acks。设备令牌不能修改服务器事项。服务只监听回环；请不要对外暴露管理接口或写入令牌。手机需在同步设置录入 HTTPS 源地址（不含路径）及设备令牌，默认关闭。收到服务回执和实际收到手机提醒是两个不同的验证步骤。

## Android 构建

Windows PowerShell、JDK 17+、Android SDK 平台 33 或以上和对应 Build Tools。设置 ANDROID_HOME 或用 -Sdk 指定路径。

~~~powershell
./build-android.ps1 -ReleaseCandidate
python -B -m unittest discover -s service -q
./android/tests/run-regression.ps1
~~~

JVM 回归还需要 Android SDK 26 的 Sources，用其中真实 JSON 类代替 Android SDK 的占位类。构建会生成仅供本地使用的签名密钥，不应共享或提交。Android 通知权限用于普通提醒，精确闹钟权限影响提醒的准点性。

本仓库有通用结构化 JSONL 导入，**不提供 QQ 登录客户端、群消息采集、实际群号或凭据**。归档保存在当前设备，不作为跨设备完成状态同步。

[MIT License](LICENSE)
