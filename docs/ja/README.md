# ArmoraMC

[English](../../README.md) · [한국어](../ko/README.md) · **日本語** · [简体中文](../zh-CN/README.md) · [繁體中文](../zh-TW/README.md)

**Minecraft Java Edition 26.3 向けの、ARM64 Linux 上で動作する実験的な Purpur フォークです。**

Purpur がワールド、ティックループ、プラグインを処理します。ArmoraMC は Java 25 の Foreign Function & Memory API を使い、ARM NEON 上で Zig による 4 ビットチャンクパレットのパッキングを検証します。ネイティブ高速化はデフォルトで **OFF** です。

[バージョン v0.3.0-alpha をダウンロード](https://github.com/Coozzi/ArmoraMC/releases/tag/v0.3.0-alpha) · [インストール](INSTALL.md) · [セキュリティ](SECURITY.md) · [コントリビューション](CONTRIBUTING.md) · [ARM64 の結果](../benchmark-v03.md)

**v0.3.0-alpha** · Java で 4 ビットのチャンクセクションを専用ループで読み取ります。[ARM64 仮想マシンでの計 9 回の測定](../benchmark-v03.md)では、NEON 使用時の強制保存 12 回の合計時間の中央値は OFF より 7.9% 短くなりました。3 ラウンド中 2 回は NEON の方が遅かったため、初期設定は **OFF** のままです。

[v0.2.0-alpha の測定結果](../benchmark-v02.md) · ARM64 で計 9 回測定しました。NATIVE の保存時間の中央値は ArmoraMC OFF より 1.4% 短く、元の Purpur より 3.4% 長くなりました。チャンク生成と強制保存を行う負荷試験では、ArmoraMC の両モードとも実効 TPS の中央値は 12.31 でした。新しいバッチ API は別の実験でのみ使用し、高速化の既定値は **OFF** です。

## アルファ版を試す

新しいテストワールドを使用してください。このリリースの対象は Java 25 を使用する Linux ARM64 です。リリースページから `ArmoraMC-v0.3.0-alpha-linux-arm64.zip` と `SHA256SUMS` をダウンロードし、ダウンロード先のディレクトリで次のコマンドを実行します。

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v0.3.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -Xms1G -Xmx2G -jar server.jar --nogui
```

サーバーはプラグインがなくても起動します。`plugins.required` のデフォルトは `[]` で、コンソールの `doctor` は必須プラグインがないことを確認します。初回起動時に Minecraft の依存ファイルがダウンロードされます。LuckPerms は任意で、導入方法は[インストールガイド](INSTALL.md)を参照してください。[Minecraft EULA](https://www.minecraft.net/eula) を確認し、同意する場合に限り受諾してください。プレイヤーを受け入れる前に[インストールガイド](INSTALL.md)に従ってください。

ArmoraMC は以前 MCServer という名前でした。コンソールで `armoramc native status` を実行すると、高速化の状態を確認できます。`mcserver.yml` ファイル、`mcserver` コンソールコマンド、権限ノード、デプロイ先のパスは引き続き互換性があります。

## ベンチマーク結果

最初のアルファ版では、FFM とバッファーのコピーを含む 4,096 個のパレットエントリーを1バッチとして測定しました。時間はデバイスによって異なりました。

| プラットフォーム | Java | Zig NEON | 処理時間の変化 |
|---|---:|---:|---:|
| [ARM64 Linux VM](../arm64-vm.md) | 1.785 µs | 1.524 µs | −14.6% |
| [Galaxy A23](../android-a23.md) | 5.473 µs | 6.856 µs | +25.3% |

VM の強制保存テストでは、合計保存時間が 7.4%、p99 ティック時間が 7.3%増加しました。テストでは1 CPU 分の処理時間とインメモリファイルシステムを使用しました。この結果から TPS の向上は確認できません。分離したテスト以外では高速化を無効のままにしてください。

## ドキュメント

| ガイド | 内容 |
|---|---|
| [アーキテクチャ](../architecture.md) | Purpur のパッチ、Java ビルド、Zig 0.15.2、ARM64 パッケージ |
| [ネイティブ ABI](../native-abi.md) | メモリ所有権、検証、ベンチマーク |
| [互換性](../compatibility.md) | LuckPerms、ログイン、権限、保存、再起動 |
| [運用と復旧](../recovery.md) | 診断、バージョンロック、ロールバック |
| [検証履歴](../validation.md) | テスト結果と最初のアルファ版の制約 |

## 上流プロジェクトとライセンス

ArmoraMC は [Purpur build 2662](https://github.com/PurpurMC/Purpur/tree/f819952d96ff5fa5304ddcd0a15616a0bfb58174) を基にした独立したフォークです。[ArmoraMC の問題はこちらから報告してください](https://github.com/Coozzi/ArmoraMC/issues)。ログを共有する前に、認証情報、プレイヤー識別子、非公開アドレスを削除してください。

[MIT ライセンス](../../LICENSE)、個々のパッチヘッダー、上流プロジェクトの [Purpur](https://github.com/PurpurMC/Purpur)、[Paper](https://github.com/PaperMC/Paper)、[paperweight](https://github.com/PaperMC/paperweight) に関する告知を確認してください。
