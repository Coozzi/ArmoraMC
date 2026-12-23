# 安裝 ArmoraMC

[English](../../INSTALL.md) · [한국어](../ko/INSTALL.md) · [日本語](../ja/INSTALL.md) · [简体中文](../zh-CN/INSTALL.md) · **繁體中文**

[概覽](README.md) · [安全性](SECURITY.md) · [從原始碼建置](../architecture.md)

## 系統需求

請在 Linux ARM64 上使用獨立的測試目錄，並準備 Java 25、`unzip` 和 `sha256sum`。Python 3 僅供選用的外掛安裝程式與管理工具使用。請以專用的非管理員帳戶執行伺服器。首次啟動時需要網際網路連線以下載相依項目。正式環境資料請分開存放。

## 驗證並解壓縮

請使用同一版本的 ZIP 和 SHA256SUMS。在 GitHub 發布之前，請使用候選版本隨附的檔案。

從[同一個發行版本](https://github.com/Coozzi/ArmoraMC/releases)下載 **ArmoraMC-v1.1.0-alpha-linux-arm64.zip** 和 **SHA256SUMS**。自動產生的原始碼封存檔不含可直接執行的 JAR。請在下載目錄執行以下指令。若驗證失敗，請停止操作。

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v1.1.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -version
```

## 啟動伺服器

LuckPerms 為選用外掛，伺服器不安裝任何外掛也能啟動。預設 `plugins.required` 為 `[]`，主控台的 `doctor` 會確認沒有必需外掛。

```sh
java -Xms2G -Xmx2G -XX:+UseTransparentHugePages -XX:MaxTenuringThreshold=1 -XX:+UseCompactObjectHeaders -jar server.jar --nogui
```

請閱讀 [Minecraft EULA](https://www.minecraft.net/eula)。只有在同意條款後，才將產生的 `eula.txt` 中的 `eula=true` 設定為接受。範例使用 2 GiB 的 Java 堆積記憶體，在短時間測試中，程序另外使用了約 600 MB。若使用外掛，請預留更多記憶體。在[模擬十名玩家的 ARM64 測試](../gameplay.md)中，這三個 `-XX` 選項減少了緩慢的 tick 和記憶體回收造成的停頓。Huge page 需要 Linux，且核心必須允許。若核心不允許，Java 會顯示警告，並在不使用該功能的情況下啟動。在其他系統上，請移除 `-XX:+UseTransparentHugePages`。若有多名玩家探索新地形，請勿將堆積記憶體設為低於 2 GiB。

下次啟動前請編輯 `server.properties`。若要在本機測試，請使用以下設定，讓連線限制在同一台機器並要求驗證。設定說明請參閱 [Paper 伺服器設定](https://docs.papermc.io/paper/reference/server-properties/)。

```properties
server-ip=127.0.0.1
online-mode=true
white-list=true
enable-rcon=false
```

使用相同的 Java 指令重新啟動。啟動完成後，請在伺服器主控台檢查狀態。

```text
armoramc doctor
armoramc native status
```

預期 `doctor` 會顯示沒有必需外掛，原生模式則為 `OFF`。在主控台執行 `whitelist add <player>`，加入測試玩家，再從同一台機器上的 Minecraft Java 26.3 連線。請使用 `stop` 儲存資料並正常關閉伺服器。

## 可選用的區域檔案壓縮設定

使用測試世界的副本，在 `-jar` 前加入 `-Darmoramc.fastRegionDeflate=true` 即可試用 DEFLATE 等級 1。即使原生加速為 OFF，此 Java 選項仍會生效。它可能增加儲存空間需求。移除選項並重新啟動後，後續寫入會恢復預設壓縮設定，先前儲存的區塊仍可讀取。

## 選用安裝 LuckPerms

若想使用 LuckPerms，請先在主控台執行 `stop`，並等候伺服器完全關閉。接著使用 Python 3 執行安裝程式，固定安裝 LuckPerms Bukkit 5.5.96。程式會驗證 SHA-256，且不會覆寫既有 JAR。

```sh
python3 deployment/scripts/stage-luckperms.py .
```

若要在啟動時要求 LuckPerms，請在 `mcserver.yml` 的 `plugins` 區段設定 `required: [LuckPerms]`，並保留該檔案中的其他設定。例如：

```yaml
plugins:
  required: [LuckPerms]
```

重新啟動伺服器後，可在主控台執行 `lp info` 確認 LuckPerms 狀態。明確設定為必需的既有使用者設定仍會照常要求該外掛。只有隔離的相容性測試會依設計要求 LuckPerms。

## 疑難排解

- **Java 版本不符** — 請在啟動伺服器所用的相同 shell 或服務帳戶中執行 `java -version` 檢查。
- **啟動診斷顯示缺少必需外掛** — 檢查 `mcserver.yml` 中的 `plugins.required` 是否明確列出該外掛，並確認對應 JAR 位於 `plugins/` 且能正常載入。若要求 LuckPerms，請參閱[選用安裝 LuckPerms](#選用安裝-luckperms)。
- **原生功能錯誤** — 將 `mcserver.yml` 中的 `native.mode` 設為 `"OFF"`，然後重新啟動。若要在隔離環境測試 SHADOW 模式，請參閱[原生 ABI 指南](../native-abi.md)。

## 升級與回復

執行 `stop` 並等待程序結束，再備份完整伺服器目錄與任何外部權限資料庫。請在新的目錄中驗證新版封存檔，並將備份副本還原至該目錄，保留新版執行檔後測試登入、權限、儲存與重新啟動。測試期間請保持舊伺服器停止。若要回復，請停止新版伺服器，改用先前的執行檔與相符的備份。若沒有相容的備份，切勿以舊版建置開啟已升級的世界。詳細說明請參閱[維運與復原](../recovery.md)。
