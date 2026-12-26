# GAS WebApp Gate

Googleログインやブラウザのセッションに依存せず、GASのWebアプリをAndroidのWebViewで利用する個人用ゲートアプリです。接続先のURLとキーはアプリから変更できます。

## スマホからダウンロード

**[最新のAPKを直接ダウンロード](https://github.com/toa-495/gas-webapp-gate/releases/latest/download/gas-webapp-gate.apk)**

初回のActionsビルド完了後に有効になります。

- [Releases（過去バージョン・SHA-256）](https://github.com/toa-495/gas-webapp-gate/releases)
- [GitHub Actions（ビルド状況・Artifacts）](https://github.com/toa-495/gas-webapp-gate/actions)
- Releasesは生のAPKです。ArtifactsはGitHubの仕様によりZIPで配布されます。
- Android 8.0（API 26）以上。端末でダウンロードしたAPKを開き、必要に応じて信頼できるダウンロード元に限ってインストールを許可してください。

## 使い方

1. GAS Webアプリをデプロイし、Googleログインを要求しないアクセス設定（「全員」/ Anyone）にする。
2. GAS側で十分長いランダムな秘密キーを設定する（Script Propertiesを推奨）。
3. アプリの初回起動時に `https://script.google.com/macros/s/DEPLOYMENT_ID/exec` と秘密キーを入力し、「接続して保存」。
4. 成功するとHTMLが表示され、次回以降は内部キャッシュからすぐに起動する。
5. GASのHTMLを変更したら右上のメニュー「画面HTMLを再取得」。接続先の変更は「接続設定」。

GAS側にもdoPostアダプタが必要です。既存のdoPostがある場合は上書きせず、処理を統合してください。[サンプル Code.gs](gas-example/Code.gs) と [Index.html](gas-example/Index.html) は動作検証用の最小実装です。任意のGAS関数を公開するのではなく、公開してよい関数を明示的に許可リストへ登録してください。

## GAS通信仕様

HTTPS POST、Content-Type: application/json; charset=utf-8。接続30秒・読取60秒・書込30秒。個々のHTTP通信は120秒上限。302/303のみ明示的な新しいGET（ボディなし）でGoogleのscript.googleusercontent.comへ追従し、その他のリダイレクトや認証ページはエラー扱いにします。通信の自動再試行は行いません（副作用のある関数の二重実行を避けるため）。

| 処理 | リクエスト | 成功レスポンス |
| --- | --- | --- |
| HTML取得 | `{"secret":"...","action":"getHtml"}` | `{"ok":true,"html":"<!DOCTYPE html>..."}` |
| 関数実行 | `{"secret":"...","action":"call","fn":"echo","args":["文字列"]}` | `{"ok":true,"result":"文字列"}` |
| エラー | — | `{"ok":false,"error":"エラーメッセージ"}` |

```js
google.script.run
  .withSuccessHandler(value => console.log(value))
  .withFailureHandler(error => alert(error.message))
  .echo("こんにちは");
```

- HTMLのhead開始直後に互換スクリプトを挿入し、固定のHTTPSベースURLで読み込みます。headが存在しない場合は補います。
- Proxyで不変のランナーを生成し、並行呼出し・順不同レスポンスに対応します。withUserObjectも対応。
- UTF-8 Base64を経由し、オブジェクト／配列／文字列／数値／真偽値／null、日本語・絵文字・改行を処理します。
- 引数と返り値はJSON互換値に限定します。DOM要素やDateの型そのもの、GAS固有のgoogle.script.host等、Googleのサンドボックス環境は再現しません。
- alert/confirm、DOM Storage対応。HTTP(S)のユーザー操作による外部ナビゲーションは外部ブラウザで開きます。
- キャッシュされるのはHTML。オフラインでもHTMLの表示は可能ですが、GAS呼び出しや外部リソースはネット接続が必要です。

## セキュリティ

- URLと暗号化したシークレットを端末内SharedPreferencesへ保存。秘密キーはAndroid KeystoreのAES-GCMによって保護し、HTMLはアプリ専用内部領域に保存します。クラウドバックアップを無効化。
- キーはJavaScript、APK、GitHub、通信ログに埋め込みません。HTTPSのGAS URLだけを受理し、302/303でキーをリダイレクト先へ再送しません。
- 接続設定の保存はHTML取得成功時のみ。接続先が変わる場合は以前のHTMLキャッシュとWebViewのDOM Storageを削除します。
- ネイティブブリッジを持つWebViewでは外部ページへの遷移、iframe、フォームによる画面遷移、ファイルアクセスを制限します。HTMLに含まれる外部スクリプトも当該GASに対する関数呼び出しが可能なため、自分で管理し信頼できるHTML・外部スクリプトのみを使ってください。
- **公開GASはログインで保護されません。** GAS側のdoPostで、全アクションに秘密キー照合・関数許可リスト・引数検証・必要な権限制御を実装してください。キーが漏れた場合は変更してください。
- Googleログイン必須のGASを、アプリだけで認証なしに使うことはできません。Google Workspaceの管理者ポリシーによってAnyone公開が選べない場合もあります。
- APIのレスポンスは16MiB、関数引数JSONは200万文字まで。過剰な同時通信はエラーになります。

## 自動ビルド・配布

mainへのpushまたはActionsの「Run workflow」で実行。JDK 17、Gradle 8.7（setup-gradle、Wrapper不要）、AGP 8.5.2、Kotlin 1.9.24、compile/target API 34、min API 26。

```sh
gradle assembleDebug
node --test tests/bridge.test.cjs
```

ワークフローはテスト→ビルド→APK署名確認→Artifacts→バージョン付きReleases（v1.0.RUN_NUMBER）→latestタグ／Releaseへの生APK公開を自動実行します。`gas-webapp-gate.apk.sha256` も同時に公開します。

### 署名について（重要）

既定はGradle標準の署名済みデバッグAPKです。GitHub-hosted runnerは毎回新しくなるため、標準デバッグキーは異なる場合があり、そのまま上書きインストールできないことがあります。アプリの削除で設定・キャッシュが消えるため、継続更新には**初回ビルドから同一の署名キー**を推奨します。

Android標準形式の専用デバッグキーストア（alias: androiddebugkey、store/key password: android）を手元で生成し、Base64化したものをリポジトリの Settings → Secrets and variables → Actions の `ANDROID_DEBUG_KEYSTORE_BASE64` に登録すると、ワークフローは同じキーで署名します。キーストアを公開リポジトリにコミットしないでください。キーのバックアップを安全に保管してください。

```sh
keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
  -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=GAS WebApp Gate"
# Unix/Linux: base64 -w 0 debug.keystore
# macOS: base64 -i debug.keystore | tr -d '\n'
```

GitHub ActionsによるAPKビルドとスマホ実機でのGAS疎通は別の確認です。GASサンプルで接続テストし、Unicode値、並行呼び出し、エラー、再起動時キャッシュ表示、HTML再取得、ネット切断時の挙動を確認してください。
