# ArmoraMC

[English](../../README.md) · [한국어](../ko/README.md) · [日本語](../ja/README.md) · [简体中文](../zh-CN/README.md) · **繁體中文**

**適用於 Minecraft Java Edition 26.3、Linux ARM64 的實驗性 Purpur 分支。**

Purpur 負責世界、tick 迴圈與外掛。ArmoraMC 使用 Java 25 的 Foreign Function & Memory API，測試以 Zig 實作、透過 ARM NEON 進行的 4 位元區塊調色盤封裝。原生加速預設為 **OFF**。

[版本列表](https://github.com/Coozzi/ArmoraMC/releases) · [安裝指南](INSTALL.md) · [安全性](SECURITY.md) · [參與貢獻](CONTRIBUTING.md) · [ARM64 測試結果](../arm64-worker-matrix.md)

**[v1.1.0-alpha](../releases/v1.1.0-alpha.md)** · 此測試版本減少了每個 tick 的工作量和記憶體用量，並修正了 ARM64 上光照更新遺失的錯誤。新的啟動指令則縮短了記憶體清理時間。這些改動減少了[指令碼模擬的一般遊玩](../gameplay.md)中的長 tick。此外還包含旨在加快生物尋路、縮短世界儲存期間伺服器停頓時間的實驗功能，預設關閉。尚未在 ARM64 實體伺服器上驗證實際遊戲效能。

歷次測試結果 · [v0.3.0-alpha](../benchmark-v03.md) · [v0.2.0-alpha](../benchmark-v02.md)

## 試用 alpha 版本

請使用新的測試世界。本版本適用於搭載 Java 25 的 Linux ARM64。 請使用同一版本的 ZIP 和 SHA256SUMS。在 GitHub 發布之前，請使用候選版本隨附的檔案。

`ArmoraMC-v1.1.0-alpha-linux-arm64.zip` · `SHA256SUMS`

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v1.1.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -Xms2G -Xmx2G -XX:+UseTransparentHugePages -XX:MaxTenuringThreshold=1 -XX:+UseCompactObjectHeaders -jar server.jar --nogui
```

首次啟動時會下載 Minecraft 相依項目。伺服器不需要安裝任何外掛即可啟動，`plugins.required` 預設為 `[]`；在主控台執行 `armoramc doctor` 可確認沒有必需外掛。LuckPerms 為選用外掛，安裝方式請參閱[安裝指南中的選用 LuckPerms 說明](INSTALL.md#選用安裝-luckperms)。只有隔離的相容性測試會依設計要求 LuckPerms。請先閱讀 [Minecraft EULA](https://www.minecraft.net/eula)，只有在同意條款後才接受。開放玩家加入前，請先依照[安裝指南](INSTALL.md)完成設定。

ArmoraMC 先前名為 MCServer。在主控台執行 `armoramc native status`，即可查看加速狀態。`mcserver.yml` 檔案、`mcserver` 主控台指令、權限節點與部署路徑皆維持相容。

## 基準測試結果

**一般遊玩。** 在 ARM64 KVM 虛擬機器上，由指令碼控制的玩家在同一個世界中遊玩，兩個伺服器都使用上述啟動指令。三十名玩家時，v1.1.0-alpha [超過 50 ms 的 tick](../gameplay.md) 比 Purpur 2662 少 88%，平均 tick 從 24.7 ms 降至 20.7 ms。九名玩家時，這樣的 tick 從 33 個減少到 3 個。較早的版本在 Galaxy A23 上沒有變快，也未在 ARM64 Linux 實體伺服器上測試。

**原生加速。** 首個 alpha 版本測試每批次處理 4,096 個調色盤項目，計時包含 FFM 與緩衝區複製。不同裝置的測試時間有所差異。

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
| [驗證紀錄](../validation.md) | 各版本的測試結果與限制 |

## 上游專案與授權

ArmoraMC 是以 [Purpur build 2662](https://github.com/PurpurMC/Purpur/tree/f819952d96ff5fa5304ddcd0a15616a0bfb58174) 和 [Paper 26.3 build 278](https://github.com/PaperMC/Paper/tree/3ea487e49eb132f29170873cde9bf5816a4dfda3) 為基礎的獨立分支。[在此回報 ArmoraMC 問題](https://github.com/Coozzi/ArmoraMC/issues)。分享記錄前，請移除憑證、玩家識別資訊與私人網路位址。

請參閱 [MIT 授權](../../LICENSE)、各個修補檔的標頭，以及 [Purpur](https://github.com/PurpurMC/Purpur)、[Paper](https://github.com/PaperMC/Paper) 和 [paperweight](https://github.com/PaperMC/paperweight) 的上游聲明。
