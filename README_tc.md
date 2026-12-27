<!--
SPDX-FileCopyrightText: 2015 - 2026 Rime community

SPDX-License-Identifier: GPL-3.0-or-later
-->

# 同文 Android 輸入法平臺

![build](https://github.com/TheHMBB/trime/actions/workflows/commit-ci.yml/badge.svg?branch=develop)
[![License: GPL v3](https://img.shields.io/badge/License-GPL%20v3-blue.svg)](https://www.gnu.org/licenses/gpl-3.0)
[![GitHub release](https://img.shields.io/github/release/TheHMBB/trime.svg)](https://github.com/TheHMBB/trime/releases)

[English](README.md) | [简体中文](README_sc.md) | 繁體中文

## 關於

同文（Trime）是一個 Android 輸入法前端，基於著名的 [RIME] 輸入法框架，使用 Kotlin 撰寫並透過 JNI 呼叫原生程式碼。它源自開源的[注音倉頡輸入法]專案，支援 Android 8.0 以上版本，旨在保護漢語各地方言母語，是音碼、形碼通用的輸入法平臺。

[查看文檔](https://github.com/osfans/trime/wiki)

## 關於本 Fork（TheHMBB/trime）

本倉庫是 [osfans/trime](https://github.com/osfans/trime) 的 Fork，方向是：保留 Trime 最高的自定義權限，同時一步步讓新手也能輕鬆上手。懶人做法優先、按鈕式一鍵操作，新功能默認關閉並說明清楚。包名為 `com.thehmbb.trime`，可與官方版共存安裝。

### Fork 新增功能

- **開箱即用**：首次啟動且用戶目錄沒有方案時，自動種入五筆86（含 z 拼音反查、增廣字符集默認開）、白霜拼音 26 鍵與九鍵（精簡版）和專門的英文 26 鍵方案（單詞補全、自動空格、emoji 候選，默認不啟用），方案列表已排好，不用自己拷文件；已有配置的用戶不受影響，種子永不覆蓋已有文件。五筆•簡入繁出文件一併帶上，默認不啟用，可在方案頁自行添加。
- **詞庫自動更新**（默認關）：按間隔（每天/3 天/每週/每月）下載詞庫並靜默重新部署；內置詞庫（[Wubi-Dictionary](https://github.com/TheHMBB/Wubi-Dictionary) 的五筆補充詞庫與白霜拼音詞庫）經簽名清單更新並強制簽名驗證，只更新已啟用方案用到的詞庫；也可另外添加自定義 https 詞庫地址並給詞庫起名。總閘關閉時定時任務取消、相關設置變灰，後台完全靜默。
- **emoji 候選**：五筆或英文打出詞時附帶 emoji 候選（如「高興」、happy），每個方案可單獨開關。
- **詞庫管理**：列出已安裝詞庫及狀態（主詞表/被引用/未引用），一鍵引用、取消引用、移到回收站（30 天自動清理），不用手改 YAML。
- **圖片剪貼板與截圖暫存**（截圖暫存默認關）：複製圖片或截圖後，建議條帶縮略圖一鍵貼圖，剪貼板頁雙列瓷磚顯示。
- **空格滑動移光標**：空格鍵上自由滑動上下左右移動光標，長按仍切換方案。
- **健壯性**：部署失敗不崩潰、librime 日誌落用戶目錄 `logs/` 只保留最新 30 個。

### 權限說明

- `INTERNET`：僅供詞庫自動更新下載詞庫；功能默認關閉，關閉時不聯網。代碼完全開源，可自行審查。
- `READ_MEDIA_IMAGES`：僅供截圖暫存監聽新截圖；默認關，打開該功能時才申請。

### 內置資源致謝與授權

首次啟動種子引用的第三方資源（授權說明亦隨包附於種子內 `SEED_LICENSES.txt`）：

- [白霜拼音 rime-frost](https://github.com/gaboolic/rime-frost)（方案、詞庫、Lua 腳本、OpenCC 數據，精簡版）：GPL-3.0
- 五筆86 詞庫：源自 ibus-table（LGPL），合併 [極點五筆 rime-wubi86-jidian](https://github.com/KyleBing/rime-wubi86-jidian)（MIT，KyleBing）
- wubi86_frost 五筆補充詞庫：由白霜詞頻轉換生成（GPL-3.0），見 [Wubi-Dictionary](https://github.com/TheHMBB/Wubi-Dictionary)
- 遍黑體 Plangothic 子集字體（`fonts/`，僅含內置詞庫出現的擴展區字）：SIL Open Font License 1.1
- pinyin_simp 詞庫：Rime 社群（LGPL），含合併讀音擴充
- 英文詞頻：[FrequencyWords](https://github.com/hermitdave/FrequencyWords)（CC BY-SA 4.0，數據源自 OpenSubtitles）
- 英文 emoji 關鍵詞：[emojilib](https://github.com/muan/emojilib)（MIT）

## 下載

- 正式版與測試版：本 Fork 的 [GitHub Releases](https://github.com/TheHMBB/trime/releases)（包名 `com.thehmbb.trime`，可與官方版共存）。本 Fork 未上架 F-Droid；F-Droid 上的是上游官方版，不含上面的 Fork 功能。

- 配置文件 [rimerc](https://github.com/Bambooin/rimerc)

## 沿革

TRIME 是 Tongwen RIME 或是 ThaeRv Input Method 的縮寫：

- 最初，輸入法是寫給[泰如拼音](http://taerv.nguyoeh.com/ime/)（tae5 rv2）的，中文名為“泰如輸入法”；
- 然後，添加了吳語等方言碼錶，做成了一個輸入法平臺，更名為“漢字方言輸入法”；
- 後來，相容了五筆、兩筆等形碼，在太空衛士、徵羽的建議下，更名為“[同文輸入法平臺 2.x](https://github.com/osfans/trime-legacy)”。寓意音碼形碼同臺，方言官話同文；
- 之後，藉助 JNI 技術，享受了 [librime](https://github.com/rime/librime) 的成果，升級為“同文輸入法平臺 3.x”，簡稱“同文輸入法”。

歡迎參與[貢獻](CONTRIBUTING.md)！

## 開發入門

### 準備

#### 開發環境要求

- Android SDK 和 Android NDK
  - 如果還不熟悉 Android 開發，建議安裝 [Android Studio](https://developer.android.com/studio)，它會自動安裝並配置所需的 SDK、NDK 和 CMake 版本。

- JDK（OpenJDK）17
- Python 3（用於給 OpenCC 生成詞典文字檔案）

#### Windows 上的前提條件

目前建置設定會在建置過程中建立符號連結，開發者需要：

- 啟用[開發人員模式](https://learn.microsoft.com/zh-tw/windows/apps/get-started/enable-your-device-for-development) 以在無管理員權限的情況下建立符號連結。

- 啟用 `git` 的符號連結支援：

  ```powershell
  git config --global core.symlinks true
  ```

如果無法或不想啟用上述設定也沒關係。建置系統會在符號連結建立失敗時自動改用複製。

### 建置

#### 1. 克隆此專案並拉取所有子模組：

```sh
git clone https://github.com/TheHMBB/trime.git
cd trime
git submodule update --init --recursive

# 或使用部分克隆節省時間：
# git submodule update --init --recursive --filter=blob:none
```

#### 2. 編譯偵錯版本：

```sh
# On Linux or macOS
make debug

# On Windows
.\gradlew assembleDebug
```

首次原生建置會自動下載 Boost，需要網路連線。

#### 3. 編譯正式版本：

請在倉庫根目錄建立 `keystore.properties` 檔案，包含以下[簽名資訊](https://developer.android.com/studio/publish/app-signing)：

```properties
storePassword=myStorePassword
keyPassword=mykeyPassword
keyAlias=myKeyAlias
storeFile=myStoreFileLocation
```

然後執行：

```sh
# On Linux or macOS
make release

# On Windows
.\gradlew assembleRelease
```

### 檢查

執行單元測試和 Android Lint：

```sh
make check
```

套用程式碼風格格式化：

```sh
make style-apply
```

### 疑難排解

如果在更新子模組或工具鏈後原生建置失敗，請清除建置產物後重試：

```sh
# On Linux or macOS
make clean

# On Windows
.\gradlew clean
```

其他問題：

1. 確認所有子模組都已初始化且為最新版本。如果修改了一個或多個子模組，請確保它們與目前修訂版本相容。
2. 如果問題仍然存在，嘗試重新克隆倉庫。
3. 檢查是否有相關的 issue 或 PR，並嘗試其中建議的解決方案。
4. 如果以上方法都無效，請附上建置日誌開啟 issue。

## 鳴謝

- 開發：[osfans](https://github.com/osfans)
- 貢獻：[boboIqiqi](https://github.com/boboIqiqi)、[Bambooin](https://github.com/Bambooin)、[senchi96](https://github.com/senchi96)、[heiher](https://github.com/heiher)、[abay](https://github.com/a342191555)、[iovxw](https://github.com/iovxw)、[huyz-git](https://github.com/huyz-git)、[tumuyan](https://github.com/tumuyan)、[WhiredPlanck](https://github.com/WhiredPlanck)、[nopdan](https://github.com/nopdan)。完整名單見 [AUTHORS](AUTHORS)。
- [維基](https://github.com/osfans/trime/wiki)：[xiaoqun2016](https://github.com/xiaoqun2016)、[boboIqiqi](https://github.com/boboIqiqi)......
- 翻譯：天真可愛的滿滿（繁體中文）、點解（英文）......
- 鍵盤：天真可愛的滿滿、皛筱曉小笨魚、吳琛 11、熊貓阿 Bo、默默ㄇㄛ ˋ......
- 捐贈：[Releases](https://github.com/osfans/trime/releases) 中的“打賞”實時更新
- 社群：在 [Issues](https://github.com/osfans/trime/issues)、[QQ 群 (811142286)](https://jq.qq.com/?_wv=1027&k=AXdR80HN)、[QQ 群 (224230445)](http://qm.qq.com/cgi-bin/qm/qr?_wv=1027&k=pg_q7UVumWYLq1Rk8kIAqkK1xGt64VnX&authKey=04m9l7OBO5H5vgrEL8IbpsmtnptWM60xy%2FUwYCfyvw9VcRhe8zRzAS1ezoemZdFr&noverify=0&group_code=224230445)、[貼吧](http://tieba.baidu.com/f?kw=rime)、[Telegram](https://t.me/trime_dev) 中反饋意見的網友
- 專案：[RIME]、[OpenCC]、[注音倉頡輸入法]等開源專案

## 第三方庫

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
- [注音倉頡輸入法](https://code.google.com/archive/p/android-traditional-chinese-ime/) (Apache License 2.0)

[注音倉頡輸入法]: https://code.google.com/archive/p/android-traditional-chinese-ime/
[RIME]: https://rime.im
[OpenCC]: https://github.com/BYVoid/OpenCC
