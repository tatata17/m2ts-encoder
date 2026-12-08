# m2ts リモコン(Android アプリ)

外出先のスマホから、Tailscale ごしに、PC の m2ts-encoder を操作するアプリです。
PC の側には、プラグイン「スマホから操作する」(`remote_control_plugin.py`)を入れます。

- できること: 一覧を見る / 選んでエンコードを始める・止める / 進み具合とログを見る / フォルダを選んでスキャンしなおす / 終わったら通知 / 変換済みの録画の元ファイル(m2ts・ts)を削除する(PC のプラグインの画面で、許したときだけ)
- PC とは、プラグインの画面に出る QR コードを読み取って、つなぎます(アドレスと合言葉を、手で入れることもできます)
- アプリの更新は、アプリの「設定」からできます
- APK は、[Releases](https://github.com/tatata17/m2ts-encoder/releases) の `remote-v…` から入れます
- 始めかたは、[プラグインのページ](https://tatata17.github.io/m2ts-encoder/plugins.html#remote)にあります

## ビルド

GitHub Actions(`.github/workflows/android.yml`)でビルドします。

- `android/` を変えて push すると、ビルドだけ確かめます
- `app/build.gradle.kts` の `versionName`(と `versionCode`)を上げて main に入れると、署名した APK を Releases に `remote-v版番号` として置きます(同じ版番号がもうあれば、置きません)
- 署名の鍵は、リポジトリには置きません。Secrets の `REMOTE_KEYSTORE_BASE64` と `REMOTE_KEYSTORE_PASSWORD` から渡します
