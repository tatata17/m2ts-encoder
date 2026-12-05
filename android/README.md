# m2ts リモコン(Android アプリ)

外出先のスマホから、Tailscale ごしに、PC の m2ts-encoder を操作するアプリです。
PC の側には、プラグイン「スマホから操作する」(`remote_control_plugin.py`)を入れます。

- できること: 一覧を見る / 選んでエンコードを始める・止める / 進み具合とログを見る / フォルダを選んでスキャンしなおす / 終わったら通知
- APK は、[Releases](https://github.com/tatata17/m2ts-encoder/releases) の `remote-v…` から入れます
- 使い方は、[プラグインのページ](https://tatata17.github.io/m2ts-encoder/plugins.html)にあります

## ビルド

GitHub Actions(`.github/workflows/android.yml`)でビルドします。

- `android/` を変えて push すると、ビルドだけ確かめます
- `remote-v1.2.3` の形のタグを push すると、署名した APK を Releases に置きます(タグの番号は、`app/build.gradle.kts` の `versionName` と同じにします)
- 署名の鍵は、リポジトリには置きません。Secrets の `REMOTE_KEYSTORE_BASE64` と `REMOTE_KEYSTORE_PASSWORD` から渡します
