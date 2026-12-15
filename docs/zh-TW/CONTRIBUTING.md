# 參與 ArmoraMC 貢獻

[English](../../CONTRIBUTING.md) · [한국어](../ko/CONTRIBUTING.md) · [日本語](../ja/CONTRIBUTING.md) · [简体中文](../zh-CN/CONTRIBUTING.md) · **繁體中文**

請先閱讀[建置說明](../architecture.md)。本專案追蹤 [Purpur](https://github.com/PurpurMC/Purpur)，固定的上游 commit 位於 [upstream.json](../../deployment/manifests/upstream.json)。

## 進行變更

1. 使用 Git 複製你的 fork，並從預設分支建立新分支。
2. 使用 JDK 25 套用上游修補。Minecraft 與 Paper 產生的原始碼變更，請放在對應的 Purpur 修補目錄。ArmoraMC 自有的 Java 程式碼請放在 `purpur-server/src/main/java/org/mcserver`。
3. 關閉加速功能，測試 Java 執行路徑。若變更涉及原生程式碼，請另以 Zig 0.15.2 執行 `./gradlew testNative`，並依照[驗證流程](../native-abi.md)比對兩種實作。
4. 使用一次性世界進行[整合測試](../compatibility.md)。請勿將伺服器檔案、私人位址、憑證、產生的原始碼或玩家資料納入 commit。
5. 向 ArmoraMC 提交 pull request，說明變更內容、已執行的檢查，以及仍存在的限制。

首要目標是盡可能提升 ARM64 上長時間運行時的遊戲效能。請依照[基準測試指南](../benchmarking.md#performance-priority)回報硬體、工作負載與各模式的結果。請列出遊戲刻處理時間的 p99、超出時間預算的遊戲刻數、最佳化作業的延遲與資源用量。

## 回報問題

安全性問題請依照[私下回報流程](SECURITY.md)處理。

請使用[問題回報表單](https://github.com/Coozzi/ArmoraMC/issues/new/choose)。若你也在未修改的 Purpur 上測試過相同行為，請附上版本與結果。上游問題請依照 [Purpur 貢獻指南](https://github.com/PurpurMC/Purpur/blob/HEAD/CONTRIBUTING.md)回報。
