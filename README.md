# WatchBili（腕上哔哩）

面向小米手表等 Android 手表的第三方 B 站客户端，使用原生 Android View 实现，适配 480×480 圆屏。

> 本项目是独立开发的第三方客户端，**不是** B 站官方安装包，也不包含或修改任何官方 APK。应用仅调用哔哩哔哩公开 Web 接口，供个人学习与自用。

## 下载

- [WatchBili v1.7.0 APK](https://github.com/qwerko2026/watchbili/releases/download/v1.7.0/WatchBili-1.7.0.apk)

## 功能

- 首页推荐信息流：热门分页、已看过滤、每次进入换一批
- 搜索：热门搜索词、搜索历史、WBI / 聚合 / 客户端接口多级兜底
- 视频详情：封面、播放量、弹幕数、UP 主、简介、相关推荐、评论
- UP 主主页：头像、签名、粉丝数、投稿视频分页加载，点击 UP 主即可进入
- 分P 与合集：完整列表页、点击播放、列表内连续播放
- 播放器：进度拖动、音量、倍速、清晰度切换、弹幕开关、画面适应/裁切
- 循环模式：播放页顶栏直接切换（不循环 / 单曲循环 / 列表循环），设置自动保存
- 本地观看历史：未登录也会记录访问与播放进度，登录后可切换为云端历史，清除封面缓存不影响
- 网络自适应：WiFi 默认 480P，移动网络默认 360P，连续缓冲自动降档
- 智能预加载：分页预加载、下一集播放地址预取
- 后台释放：切到后台暂停并释放播放器与音频焦点，返回时恢复进度
- 历史记录续播、稍后再看、收藏夹
- 账号：扫码登录、Cookie 本地保存
- 手表表冠滚轮：可开关、小步平滑滚动、逐格物理震动反馈（强度随滚动速度变化）
- 全量刷新：重建页面并清空封面缓存
- 圆润视觉与字体：全局统一圆角、系统无衬线字体与字距/行距优化、弹幕字号自适应且仅占画面上部区域
- 缓存：分页数据短期缓存、播放地址 10 分钟缓存、封面内存/磁盘缓存，不缓存视频文件

## 构建

### 环境要求

- Windows + PowerShell 5+
- JDK 17（默认路径 `C:\Program Files\Java\jdk-17`，可在 `build.ps1` 中修改）
- Android SDK：Platform 35、Build-Tools 35.0.0
- ZXing Core 3.5.3（用于生成登录二维码）

`build.ps1` 默认从以下位置读取 SDK 和 ZXing：

```text
%LOCALAPPDATA%\Android\Sdk          （build-tools 36.1.0 + platforms/android-35）
%TEMP%\watchbuild\zxing-core-3.5.3.jar
```

请按自己的环境修改脚本中的 `$sdk`、`$zxing`、`$jdk` 路径。

### 签名配置

签名密码不会提交到仓库。构建前二选一：

1. 设置环境变量：

```powershell
$env:WATCHBILI_KS_PASS = "你的密码"
```

2. 在项目根目录创建 `keystore.properties`（已被 `.gitignore` 忽略）：

```properties
storePassword=你的密码
```

然后运行：

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

产物输出到 `build\WatchBili-<version>.apk`。

### 安装

在手表开发者模式中开启 ADB 调试，通过 USB 或无线 ADB 安装：

```bash
adb install -r WatchBili-1.7.0.apk
```

## 已知限制

- 仅使用公开接口，无法做到与手机官方 App 的推荐/搜索结果逐条一致。
- 未登录通常只能获取 360P，登录后一般可获取 480P；更高清晰度受官方策略限制。
- 不包含直播、动态、会员高清、弹幕发送、投币/收藏等写操作。
- 若手表运行的是非 Android 系统（如 Vela），无法安装 APK。

## 免责声明

- 本项目仅供个人学习、研究与自用，请勿用于商业用途。
- 请遵守哔哩哔哩用户协议、robots 协议及当地法律法规。
- 项目与哔哩哔哩官方无任何关联。
- 使用本软件产生的任何后果由使用者自行承担。

## License

[MIT](LICENSE)
