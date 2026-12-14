# ArmoraMC 安全性政策

[English](../../SECURITY.md) · [한국어](../ko/SECURITY.md) · [日本語](../ja/SECURITY.md) · [简体中文](../zh-CN/SECURITY.md) · **繁體中文**

[概覽](README.md) · [安裝指南](INSTALL.md) · [私下回報安全漏洞](https://github.com/Coozzi/ArmoraMC/security/advisories/new)

## 回報安全漏洞

若發現疑似安全問題，請使用 [GitHub 私下回報安全漏洞](https://github.com/Coozzi/ArmoraMC/security/advisories/new)。若系統提示，請先登入 GitHub。請勿在公開 issue、討論區或 pull request 中透露敏感細節。

請提供受影響的發行版本或 commit、平台、Java 版本、外掛版本、原生模式、觀察到的影響，以及在你有權控管的環境中發現問題的簡要步驟。請遮蔽憑證、位址、玩家資訊與私人路徑。請勿附上世界檔、資料庫匯出檔、私密金鑰或完整伺服器記錄。

一般錯誤請使用[公開問題回報表單](https://github.com/Coozzi/ArmoraMC/issues/new/choose)。若問題可能暴露私人資料或導致未經授權的存取，請先使用私下回報管道。

## 發行版本支援範圍

ArmoraMC 仍屬實驗性專案。確認問題是否仍存在時，請先使用[最新的 alpha 版本](https://github.com/Coozzi/ArmoraMC/releases)。本專案不提供長期支援，也不保證回覆時程。歡迎回報舊版問題；若無法安全地重新測試，請註明原始版本。

## 執行測試伺服器

- 依照發行版本附帶的 checksum 驗證封存檔。checksum 相符本身並不能證明發行者身分。
- 使用非特權帳戶和獨立的測試世界。限制伺服器、備份與記錄的存取權。保持驗證功能啟用並限制連入連線。請參閱[安裝指南](INSTALL.md)。
- 只從可信來源安裝外掛，並檢查其權限與相依項目。可行時，請讓執行階段帳戶只能讀取執行檔、原生程式庫與發行資訊清單。
- 原生加速預設應保持 `OFF`。原生程式庫會在 JVM 內執行，發生原生程式崩潰時可能使整個程序終止。
- 建立一致的備份前請先停止伺服器，並在另一份副本上測試復原。公開伺服器絕不可使用離線登入設定，也不可使用 `integration-tests` 中的測試外掛。

若懷疑遭到入侵，請隔離該伺服器、私下保存相關證據，並從可信環境輪替受影響的憑證。恢復服務前請先閱讀[復原指南](../recovery.md)。