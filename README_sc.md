<!--
SPDX-FileCopyrightText: 2015 - 2026 Rime community

SPDX-License-Identifier: GPL-3.0-or-later
-->

# 同文 Android 输入法平台

![build](https://github.com/TheHMBB/trime/actions/workflows/commit-ci.yml/badge.svg?branch=develop)
[![License: GPL v3](https://img.shields.io/badge/License-GPL%20v3-blue.svg)](https://www.gnu.org/licenses/gpl-3.0)
[![GitHub release](https://img.shields.io/github/release/TheHMBB/trime.svg)](https://github.com/TheHMBB/trime/releases)

[English](README.md) | 简体中文 | [繁體中文](README_tc.md)

## 关于

同文（Trime）是一个 Android 输入法前端，基于著名的 [RIME] 输入法框架，使用 Kotlin 编写并通过 JNI 调用原生代码。它源自开源的[注音仓颉输入法]项目，支持 Android 8.0 及以上版本，旨在保护汉语各地方言母语，是音码、形码通用的输入法平台。

[查看文档](https://github.com/osfans/trime/wiki)

## 关于本 Fork（TheHMBB/trime）

本仓库是 [osfans/trime](https://github.com/osfans/trime) 的 Fork，方向是：保留 Trime 最高的自定义权限，同时一步步让新手也能轻松上手。懒人做法优先、按钮式一键操作，新功能默认关闭并说明清楚。包名为 `com.thehmbb.trime`，可与官方版共存安装。

### Fork 新增功能

- **开箱即用**：首次启动且用户目录没有方案时，自动种入五笔86（含 z 拼音反查、增广字符集默认开）、白霜拼音 26 键与九键（精简版）和专门的英文 26 键方案（单词补全、自动空格、emoji 候选，默认不启用），方案列表已排好，不用自己拷文件；已有配置的用户不受影响，种子永不覆盖已有文件。五笔•简入繁出文件一并带上，默认不启用，可在方案页自行添加。
- **词库自动更新**（默认关）：按间隔（每天/3 天/每周/每月）下载词库并静默重新部署；内置词库（[Wubi-Dictionary](https://github.com/TheHMBB/Wubi-Dictionary) 的五笔补充词库与白霜拼音词库）经签名清单更新并强制签名验证，只更新已启用方案用到的词库；也可另外添加自定义 https 词库地址并给词库起名。总闸关闭时定时任务取消、相关设置变灰，后台完全静默。
- **emoji 候选**：五笔或英文打出词时附带 emoji 候选（如「高兴」、happy），每个方案可单独开关。
- **词库管理**：列出已安装词库及状态（主词表/被引用/未引用），一键引用、取消引用、移到回收站（30 天自动清理），不用手改 YAML。
- **图片剪贴板与截图暂存**（截圖暫存默认关）：复制图片或截图后，建议条带缩略图一键贴图，剪贴板页双列瓷砖显示。
- **空格滑动移光标**：空格键上自由滑动上下左右移动光标，长按仍切换方案。
- **健壮性**：部署失败不崩溃、librime 日志落用户目录 `logs/` 只保留最新 30 个。

### 权限说明

- `INTERNET`：僅供词库自动更新下載詞庫；功能默认关閉，關閉時不聯網。代碼完全開源，可自行審查。
- `READ_MEDIA_IMAGES`：僅供截圖暫存監聽新截圖；默认关，打開該功能時才申請。

### 内置资源致谢与授权

首次启动种子引用的第三方资源（授权说明亦随包附于种子内 `SEED_LICENSES.txt`）：

- [白霜拼音 rime-frost](https://github.com/gaboolic/rime-frost)（方案、词库、Lua 脚本、OpenCC 数据，精简版）：GPL-3.0
- 五笔86 词库：源自 ibus-table（LGPL），合并 [极点五笔 rime-wubi86-jidian](https://github.com/KyleBing/rime-wubi86-jidian)（MIT，KyleBing）
- wubi86_frost 五笔补充词库：由白霜词频转换生成（GPL-3.0），見 [Wubi-Dictionary](https://github.com/TheHMBB/Wubi-Dictionary)
- 遍黑体 Plangothic 子集字体（`fonts/`，仅含内置词库出现的扩展区字）：SIL Open Font License 1.1
- pinyin_simp 詞庫：Rime 社群（LGPL），含合并讀音擴充
- 英文词频：[FrequencyWords](https://github.com/hermitdave/FrequencyWords)（CC BY-SA 4.0，数据源自 OpenSubtitles）
- 英文 emoji 关键词：[emojilib](https://github.com/muan/emojilib)（MIT）

## 下载

- 正式版与测试版：本 Fork 的 [GitHub Releases](https://github.com/TheHMBB/trime/releases)（包名 `com.thehmbb.trime`，可与官方版共存）。本 Fork 未上架 F-Droid；F-Droid 上的是上游官方版，不含上面的 Fork 功能。

- 配置文件 [rimerc](https://github.com/Bambooin/rimerc)

## 沿革

TRIME 是 Tongwen RIME 或是 ThaeRv Input Method 的缩写：

- 最初，输入法是写给[泰如拼音](http://taerv.nguyoeh.com/ime/)（tae5 rv2）的，中文名为“泰如输入法”；
- 然后，添加了吴语等方言码表，做成了一个输入法平台，更名为“汉字方言输入法”；
- 后来，兼容了五笔、两笔等形码，在太空卫士、征羽的建议下，更名为“[同文输入法平台 2.x](https://github.com/osfans/trime-legacy)”。寓意音码形码同台，方言官话同文；
- 之后，借助 JNI 技术，享受了 [librime](https://github.com/rime/librime) 的成果，升级为“同文输入法平台 3.x”，简称“同文输入法”。

欢迎参与[贡献](CONTRIBUTING.md)！

## 开发入门

### 准备

#### 开发环境要求

- Android SDK 和 Android NDK
  - 如果还不熟悉 Android 开发，建议安装 [Android Studio](https://developer.android.google.cn/studio)，它会自动安装并配置所需的 SDK、NDK 和 CMake 版本。

- JDK（OpenJDK）17
- Python 3（用于给 OpenCC 生成词典文本文件）

#### Windows 上的前提条件

当前构建配置会在构建过程中创建符号链接，开发者需要：

- 启用[开发者模式](https://learn.microsoft.com/zh-cn/windows/apps/get-started/enable-your-device-for-development) 以在无管理员权限的情况下创建符号链接。

- 启用 `git` 的符号链接支持：

  ```powershell
  git config --global core.symlinks true
  ```

如果无法或不想启用上述设置也没关系。构建系统会在符号链接创建失败时自动改用复制。

### 构建

#### 1. 克隆此项目并拉取所有子模块：

```sh
git clone https://github.com/TheHMBB/trime.git
cd trime
git submodule update --init --recursive

# 或者使用部分克隆节约时间：
# git submodule update --init --recursive --filter=blob:none
```

#### 2. 编译调试版本：

```sh
# On Linux or macOS
make debug

# On Windows
.\gradlew assembleDebug
```

首次原生构建会自动下载 Boost，需要网络连接。

#### 3. 编译正式版本：

请在仓库根目录创建 `keystore.properties` 文件，包含以下[签名信息](https://developer.android.com/studio/publish/app-signing)：

```properties
storePassword=myStorePassword
keyPassword=mykeyPassword
keyAlias=myKeyAlias
storeFile=myStoreFileLocation
```

然后执行：

```sh
# On Linux or macOS
make release

# On Windows
.\gradlew assembleRelease
```

### 检查

运行单元测试和 Android Lint：

```sh
make check
```

应用代码风格格式化：

```sh
make style-apply
```

### 故障排除

如果在更新子模块或工具链后原生构建失败，请清除构建产物后重试：

```sh
# On Linux or macOS
make clean

# On Windows
.\gradlew clean
```

其他问题：

1. 确认所有子模块都已初始化且为最新版本。如果修改了一个或多个子模块，请确保它们与当前修订版本兼容。
2. 如果问题仍然存在，尝试重新克隆仓库。
3. 检查是否有相关的 issue 或 PR，并尝试其中建议的解决方案。
4. 如果以上方法都无效，请附上构建日志提交 issue。

## 鸣谢

- 开发：[osfans](https://github.com/osfans)
- 贡献：[boboIqiqi](https://github.com/boboIqiqi)、[Bambooin](https://github.com/Bambooin)、[senchi96](https://github.com/senchi96)、[heiher](https://github.com/heiher)、[abay](https://github.com/a342191555)、[iovxw](https://github.com/iovxw)、[huyz-git](https://github.com/huyz-git)、[tumuyan](https://github.com/tumuyan)、[WhiredPlanck](https://github.com/WhiredPlanck)、[nopdan](https://github.com/nopdan)。完整名单见 [AUTHORS](AUTHORS)。
- [维基](https://github.com/osfans/trime/wiki)：[xiaoqun2016](https://github.com/xiaoqun2016)、[boboIqiqi](https://github.com/boboIqiqi)......
- 翻译：天真可爱的满满（繁体中文）、点解（英文）......
- 键盘：天真可爱的满满、皛筱晓小笨鱼、吴琛 11、熊猫阿 Bo、默默ㄇㄛ ˋ......
- 捐赠：[Releases](https://github.com/osfans/trime/releases) 中的“打赏”实时更新
- 社区：在 [Issues](https://github.com/osfans/trime/issues)、[QQ 群 (811142286)](https://jq.qq.com/?_wv=1027&k=AXdR80HN)、[QQ 群 (224230445)](http://qm.qq.com/cgi-bin/qm/qr?_wv=1027&k=pg_q7UVumWYLq1Rk8kIAqkK1xGt64VnX&authKey=04m9l7OBO5H5vgrEL8IbpsmtnptWM60xy%2FUwYCfyvw9VcRhe8zRzAS1ezoemZdFr&noverify=0&group_code=224230445)、[贴吧](http://tieba.baidu.com/f?kw=rime)、[Telegram](https://t.me/trime_dev) 中反馈意见的网友
- 项目：[RIME]、[OpenCC]、[注音仓颉输入法]等开源项目

## 第三方库

- [Boost C++ Libraries](https://www.boost.org/) (Boost Software License)
- [darts-clone](https://github.com/s-yata/darts-clone) (New BSD License)
- [LevelDB](https://github.com/google/leveldb) (New BSD License)
- [libiconv](https://www.gnu.org/software/libiconv/) (LGPL License)
- [librime-lua](https://github.com/hchunhui/librime-lua) (BSD 3-Clause License)
- [librime-octagram](https://github.com/lotem/librime-octagram) (GPL-3.0 License)
- [librime-predict](https://github.com/rime/librime-predict) (BSD 3-Clause License)
- [marisa-trie](https://github.com/s-yata/marisa-trie) (BSD License)
- [OpenCC](https://github.com/BYVoid/OpenCC) (Apache License 2.0)
- [RIME](https://rime.im) (BSD License)
- [snappy](https://github.com/google/snappy) (BSD License)
- [utfcpp](https://github.com/nemtrif/utfcpp) (Boost Software License)
- [yaml-cpp](https://github.com/jbeder/yaml-cpp) (MIT License)
- [注音仓颉输入法](https://code.google.com/archive/p/android-traditional-chinese-ime/) (Apache License 2.0)

[注音仓颉输入法]: https://code.google.com/archive/p/android-traditional-chinese-ime/
[RIME]: https://rime.im
[OpenCC]: https://github.com/BYVoid/OpenCC
