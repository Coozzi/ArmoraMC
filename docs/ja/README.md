# ArmoraMC

[English](../../README.md) · [한국어](../ko/README.md) · **日本語** · [简体中文](../zh-CN/README.md) · [繁體中文](../zh-TW/README.md)

**Minecraft Java Edition 26.3 向けの、ARM64 Linux 上で動作する実験的な Purpur フォークです。**

Purpur がワールド、ティックループ、プラグインを処理します。ArmoraMC は Java 25 の Foreign Function & Memory API を使い、ARM NEON 上で Zig による 4 ビットチャンクパレットのパッキングを検証します。ネイティブ高速化はデフォルトで **OFF** です。

[リリース一覧](https://github.com/Coozzi/ArmoraMC/releases) · [インストール](INSTALL.md) · [セキュリティ](SECURITY.md) · [コントリビューション](CONTRIBUTING.md) · [ARM64 の結果](../arm64-worker-matrix.md)

**[v1.1.0-alpha](../releases/v1.1.0-alpha.md)** · このテストビルドでは、ティックごとの処理とメモリ使用量を減らし、ARM64 で光の更新が失われる不具合を修正しました。新しい起動コマンドはメモリ整理の時間を短縮します。これらの変更により、[スクリプトによる通常のプレイ](../gameplay.md)で長いティックが減りました。モブの経路探索を速くし、ワールド保存中のサーバー停止時間を短縮するための実験機能も含まれ、初期設定では無効です。実機の ARM64 サーバーでのプレイ性能は未検証です。

過去の測定結果 · [v0.3.0-alpha](../benchmark-v03.md) · [v0.2.0-alpha](../benchmark-v02.md)

## アルファ版を試す

新しいテストワールドを使用してください。このリリースの対象は Java 25 を使用する Linux ARM64 です。 ZIP と SHA256SUMS は同じ配布版のものを使用してください。GitHub での公開前は、候補版と一緒に提供されたファイルを使用してください。

`ArmoraMC-v1.1.0-alpha-linux-arm64.zip` · `SHA256SUMS`

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v1.1.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -Xms2G -Xmx2G -XX:+UseTransparentHugePages -XX:MaxTenuringThreshold=1 -XX:+UseCompactObjectHeaders -jar server.jar --nogui
```

サーバーはプラグインがなくても起動します。`plugins.required` のデフォルトは `[]` で、コンソールの `doctor` は必須プラグインがないことを確認します。初回起動時に Minecraft の依存ファイルがダウンロードされます。LuckPerms は任意で、導入方法は[インストールガイド](INSTALL.md)を参照してください。[Minecraft EULA](https://www.minecraft.net/eula) を確認し、同意する場合に限り受諾してください。プレイヤーを受け入れる前に[インストールガイド](INSTALL.md)に従ってください。

ArmoraMC は以前 MCServer という名前でした。コンソールで `armoramc native status` を実行すると、高速化の状態を確認できます。`mcserver.yml` ファイル、`mcserver` コンソールコマンド、権限ノード、デプロイ先のパスは引き続き互換性があります。

## ベンチマーク結果

**通常のプレイ。** ARM64 の KVM 仮想マシンで、スクリプトで動くプレイヤーが同じワールドをプレイしました。どちらのサーバーも上の起動コマンドを使いました。プレイヤー 30 人では、v1.1.0-alpha の [50 ms を超えるティック](../gameplay.md)は Purpur 2662 より 88% 少なく、平均ティックは 24.7 ms から 20.7 ms に下がりました。9 人では、そのようなティックが 33 回から 3 回に減りました。Galaxy A23 では以前のビルドは速くならず、物理 ARM64 Linux サーバーでは測定していません。

**ネイティブ高速化。** 最初のアルファ版では、FFM とバッファーのコピーを含む 4,096 個のパレットエントリーを1バッチとして測定しました。時間はデバイスによって異なりました。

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
| [検証履歴](../validation.md) | 各バージョンのテスト結果と制約 |

## 上流プロジェクトとライセンス

ArmoraMC は [Purpur build 2662](https://github.com/PurpurMC/Purpur/tree/f819952d96ff5fa5304ddcd0a15616a0bfb58174) と [Paper 26.3 build 278](https://github.com/PaperMC/Paper/tree/3ea487e49eb132f29170873cde9bf5816a4dfda3) を基にした独立したフォークです。[ArmoraMC の問題はこちらから報告してください](https://github.com/Coozzi/ArmoraMC/issues)。ログを共有する前に、認証情報、プレイヤー識別子、非公開アドレスを削除してください。

[MIT ライセンス](../../LICENSE)、個々のパッチヘッダー、上流プロジェクトの [Purpur](https://github.com/PurpurMC/Purpur)、[Paper](https://github.com/PaperMC/Paper)、[paperweight](https://github.com/PaperMC/paperweight) に関する告知を確認してください。
