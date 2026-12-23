# ArmoraMC のインストール

[English](../../INSTALL.md) · [한국어](../ko/INSTALL.md) · **日本語** · [简体中文](../zh-CN/INSTALL.md) · [繁體中文](../zh-TW/INSTALL.md)

[概要](README.md) · [セキュリティ](SECURITY.md) · [ソースからビルド](../architecture.md)

## 必要環境

Linux ARM64 上で Java 25、`unzip`、`sha256sum` を使い、専用のテストディレクトリを使用してください。Python 3 が必要なのは、任意のプラグインインストーラーや管理ツールを使う場合だけです。サーバーは管理者権限のない専用ユーザーで実行します。初回起動時には依存ファイルの取得にインターネット接続が必要です。本番データは分離して保管してください。

## 検証と展開

ZIP と SHA256SUMS は同じ配布版のものを使用してください。GitHub での公開前は、候補版と一緒に提供されたファイルを使用してください。

[同じリリース](https://github.com/Coozzi/ArmoraMC/releases)から **ArmoraMC-v1.1.0-alpha-linux-arm64.zip** と **SHA256SUMS** をダウンロードしてください。自動生成されるソースアーカイブには、実行可能な JAR は含まれません。ダウンロード先のディレクトリで次のコマンドを実行し、検証に失敗した場合は中止してください。

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v1.1.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -version
```

## 起動

プラグインなしでサーバーを起動できます。`plugins.required` のデフォルトは `[]` で、コンソールの `doctor` は必須プラグインがないことを確認します。

```sh
java -Xms2G -Xmx2G -XX:+UseTransparentHugePages -XX:MaxTenuringThreshold=1 -XX:+UseCompactObjectHeaders -jar server.jar --nogui
```

[Minecraft EULA](https://www.minecraft.net/eula) を確認してください。同意する場合に限り、生成された `eula.txt` で `eula=true` に設定します。この例では 2 GiB の Java ヒープを使用し、短時間のテストではプロセスがさらに約 600 MB を使用しました。プラグインを使う場合は余裕を持たせてください。3 つの `-XX` オプションは、[10 人のプレイヤーを模した ARM64 テスト](../gameplay.md)で遅いティックとメモリ整理による停止を減らしました。Huge page には Linux と、それを許可するカーネルが必要です。カーネルが許可していない場合、Java は警告を表示し、この機能なしで起動します。ほかの OS では `-XX:+UseTransparentHugePages` を外してください。複数のプレイヤーが探索する場合は、ヒープを 2 GiB 未満にしないでください。

次回起動する前に `server.properties` を編集してください。ローカルテストでは、接続元を同じマシンに限定し、認証を必須にするため、次の設定を使用します。[Paper のサーバー設定](https://docs.papermc.io/paper/reference/server-properties/)も参照してください。

```properties
server-ip=127.0.0.1
online-mode=true
white-list=true
enable-rcon=false
```

同じ Java コマンドで再起動します。起動完了後、サーバーコンソールで次を確認してください。

```text
armoramc doctor
armoramc native status
```

必須プラグインがないことと、ネイティブモードが `OFF` であることを確認します。コンソールで `whitelist add <player>` を実行してテストプレイヤーを追加し、同じマシン上の Minecraft Java 26.3 から接続してください。保存して正常に停止するには `stop` を使用します。


## リージョン圧縮のテスト

テスト用のワールドのコピーで、`-jar` の前に `-Darmoramc.fastRegionDeflate=true` を追加すると、DEFLATE レベル 1 を試せます。ネイティブ高速化が OFF でも使える Java のオプションです。必要な保存容量が増える場合があります。オプションを外して再起動すると、次の書き込みから標準の圧縮設定に戻ります。以前保存したチャンクも引き続き読み込めます。

## LuckPerms を任意で導入する

LuckPerms Bukkit 5.5.96 を使いたい場合は、Python 3 を用意してサーバーを停止してから次を実行してください。このスクリプトは LuckPerms を取得し、SHA-256 を検証します。既存の JAR は上書きしません。

```sh
python3 deployment/scripts/stage-luckperms.py .
```

サーバーを再起動し、コンソールで `lp info` を実行して確認します。起動時に LuckPerms を必須にするには、`mcserver.yml` の `plugins` の下に `required: [LuckPerms]` を設定してください。ほかの設定は保持します。LuckPerms を明示的に必須にしている既存の設定は、引き続き必須として扱われます。互換性の分離テストでは設計上 LuckPerms が必要です。


## トラブルシューティング

- **Java のバージョンが違う** — サーバー起動に使ったものと同じシェルまたはサービスアカウントで `java -version` を確認します。
- **LuckPerms が見つからない** — `mcserver.yml` の必須リストを確認します。サーバーが LuckPerms に依存する場合は、再開前にインストーラーの出力と `plugins/LuckPerms.jar` を確認してください。
- **ネイティブエラー** — `mcserver.yml` の `native.mode` を `"OFF"` に設定して再起動します。分離環境での SHADOW テストについては[ネイティブ ABI ガイド](../native-abi.md)を参照してください。

## アップグレードとロールバック

`stop` を実行してプロセスの終了を待ってから、インスタンス全体と外部権限データベースをバックアップしてください。新しいアーカイブは新規ディレクトリで検証します。バックアップのコピーをそのディレクトリに復元し、新しいバイナリはそのまま保持して、ログイン、権限、保存、再起動をテストします。テスト中は古いインスタンスを停止したままにしてください。戻す場合は新しいインスタンスを停止し、対応するバックアップと組み合わせて以前のバイナリを使用します。互換性のあるバックアップがない状態で、アップグレード済みのワールドを古いビルドで開かないでください。[運用と復旧](../recovery.md)も参照してください。
