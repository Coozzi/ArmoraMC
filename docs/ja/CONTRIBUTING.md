# ArmoraMC へのコントリビューション

[English](../../CONTRIBUTING.md) · [한국어](../ko/CONTRIBUTING.md) · **日本語** · [简体中文](../zh-CN/CONTRIBUTING.md) · [繁體中文](../zh-TW/CONTRIBUTING.md)

まず[ビルド手順](../architecture.md)を確認してください。このプロジェクトは [Purpur](https://github.com/PurpurMC/Purpur) を追跡しており、固定された上流コミットは [upstream.json](../../deployment/manifests/upstream.json) に記載されています。

## 変更の作成

1. Git で自分のフォークをクローンし、デフォルトブランチからブランチを作成します。
2. JDK 25 を使って上流パッチを適用します。生成された Minecraft および Paper のソースへの変更は、対応する Purpur パッチディレクトリに置いてください。ArmoraMC 独自の Java コードは `purpur-server/src/main/java/org/mcserver` に置きます。
3. 高速化を無効にして Java の経路をテストします。ネイティブ関連の変更では、Zig 0.15.2 を使って `./gradlew testNative` も実行し、[検証手順](../native-abi.md)に従って両方の実装を比較してください。
4. [統合テスト](../compatibility.md)には使い捨てのワールドを使用します。サーバーファイル、非公開アドレス、認証情報、生成ソース、プレイヤーデータをコミットに含めないでください。
5. 変更内容、実行したチェック、残っている制約を説明して、ArmoraMC にプルリクエストを作成します。

最優先の目標は、ARM64 で長時間プレイしたときの性能を最大限に高めることです。[ベンチマーク手順](../benchmarking.md#performance-priority)に従い、ハードウェア、負荷条件、各モードの結果を報告してください。ティック処理時間の p99、制限時間を超えたティック数、最適化した処理の遅延とリソース使用量を記載してください。

## 問題の報告

セキュリティ上の懸念は[非公開報告の手順](SECURITY.md)に従ってください。

[issue フォーム](https://github.com/Coozzi/ArmoraMC/issues/new/choose)を使用します。未変更の Purpur でも同じ動作を確認した場合は、バージョンと結果を記載してください。上流の問題は [Purpur のコントリビューションガイド](https://github.com/PurpurMC/Purpur/blob/HEAD/CONTRIBUTING.md)に従って報告してください。
