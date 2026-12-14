# ArmoraMC

[English](../../README.md) · [한국어](../ko/README.md) · [日本語](../ja/README.md) · [简体中文](../zh-CN/README.md) · **繁體中文**

**適用於 Minecraft Java Edition 26.3、Linux ARM64 的實驗性 Purpur 分支。**

Purpur 負責世界、tick 迴圈與外掛。ArmoraMC 使用 Java 25 的 Foreign Function & Memory API，測試以 Zig 實作、透過 ARM NEON 進行的 4 位元區塊調色盤封裝。原生加速預設為 **OFF**。

[下載 v0.3.0-alpha](https://github.com/Coozzi/ArmoraMC/releases/tag/v0.3.0-alpha) · [安裝指南](INSTALL.md) · [安全性](SECURITY.md) · [參與貢獻](CONTRIBUTING.md) · [ARM64 測試結果](../benchmark-v03.md)

**v0.3.0-alpha** · Java 現在使用專用迴圈讀取 4 位元區塊段。[ARM64 虛擬機上的 9 次測試](../benchmark-v03.md)顯示，啟用 NEON 時，12 次強制儲存的總耗時中位數比 OFF 低 7.9%。但三輪中有兩輪 NEON 較慢，因此原生加速預設仍為 **OFF**。

[v0.2.0-alpha 測試結果](../benchmark-v02.md) · 在 ARM64 上共進行了 9 次測試。NATIVE 的儲存時間中位數比 ArmoraMC OFF 短 1.4%，比原版 Purpur 長 3.4%。在產生區塊與強制儲存的壓力測試中，兩種 ArmoraMC 模式的實際 TPS 中位數皆為 12.31。新的批次處理 API 僅用於獨立實驗，加速預設維持 **OFF**。

## 試用 alpha 版本

請使用新的測試世界。本版本適用於搭載 Java 25 的 Linux ARM64。從發行頁面下載 `ArmoraMC-v0.3.0-alpha-linux-arm64.zip` 和 `SHA256SUMS`，並在下載目錄中執行以下指令。

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v0.3.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -Xms1G -Xmx2G -jar server.jar --nogui
```

首次啟動時會下載 Minecraft 相依項目。伺服器不需要安裝任何外掛即可啟動，`plugins.required` 預設為 `[]`；在主控台執行 `armoramc doctor` 可確認沒有必需外掛。LuckPerms 為選用外掛，安裝方式請參閱[安裝指南中的選用 LuckPerms 說明](INSTALL.md#選用安裝-luckperms)。只有隔離的相容性測試會依設計要求 LuckPerms。請先閱讀 [Minecraft EULA](https://www.minecraft.net/eula)，只有在同意條款後才接受。開放玩家加入前，請先依照[安裝指南](INSTALL.md)完成設定。

ArmoraMC 先前名為 MCServer。在主控台執行 `armoramc native status`，即可查看加速狀態。`mcserver.yml` 檔案、`mcserver` 主控台指令、權限節點與部署路徑皆維持相容。

## 基準測試結果

首個 alpha 版本測試每批次處理 4,096 個調色盤項目，計時包含 FFM 與緩衝區複製。不同裝置的測試時間有所差異。

| 平台 | Java | Zig NEON | 時間變化 |
|---|---:|---:|---:|
| [ARM64 Linux VM](../arm64-vm.md) | 1.785 µs | 1.524 µs | −14.6% |
| [Galaxy A23](../android-a23.md) | 5.473 µs | 6.856 µs | +25.3% |

在 VM 的強制儲存測試中，總儲存時間增加 7.4%，p99 tick 時間增加 7.3%。測試僅使用相當於一顆 CPU 的運算時間，並採用記憶體檔案系統。這些結果不足以證明 TPS 有所提升。除隔離測試外，請保持加速功能關閉。

## 文件

| 指南 | 主題 |
|---|---|
| [架構](../architecture.md) | Purpur 修補、Java 建置、Zig 0.15.2、ARM64 套件 |
| [原生 ABI](../native-abi.md) | 記憶體所有權、驗證、基準測試 |
| [相容性](../compatibility.md) | LuckPerms、登入、權限、儲存、重新啟動 |
| [維運與復原](../recovery.md) | 診斷、版本鎖定、回復 |
| [驗證紀錄](../validation.md) | 測試結果與首個 alpha 版本的限制 |

## 上游專案與授權

ArmoraMC 是以 [Purpur build 2662](https://github.com/PurpurMC/Purpur/tree/f819952d96ff5fa5304ddcd0a15616a0bfb58174) 為基礎的獨立分支。[在此回報 ArmoraMC 問題](https://github.com/Coozzi/ArmoraMC/issues)。分享記錄前，請移除憑證、玩家識別資訊與私人網路位址。

請參閱 [MIT 授權](../../LICENSE)、各個修補檔的標頭，以及 [Purpur](https://github.com/PurpurMC/Purpur)、[Paper](https://github.com/PaperMC/Paper) 和 [paperweight](https://github.com/PaperMC/paperweight) 的上游聲明。
