# Bubble Overlay

ブックライブの漫画画面に吹き出しの拡大を重ねるAndroid技術試作。画像は端末のメモリ内で処理する。互換目標はAndroid 6（API 23）以降。

## 使い方

1. Bubble Overlayを開き、重ねて表示と使用状況へのアクセスを許可する。
2. 「ブックライブで開始」を押してOSの画面共有に同意する。分割画面やフローティングアプリを閉じた状態でブックライブを全画面で開く。
3. 漫画ページの端の「拡大」を押す。拡大画像または「次へ」で進み、「前へ」で戻る。「解除」または拡大表示の外へのタッチで閉じる。
4. 終了するときは共有通知またはBubble Overlayの「停止」を使う。

ブックライブが使えない端末では「模擬ページで開始」を使う。先に「中央の固定領域で投影を確認」を選ぶと認識処理を経由せず画面取得を確認できる。「検出枠を表示」では検出数と処理時間を表示する。

## 開発

Java 17、Android SDK 35、Gradle 8.7で \`gradle testDebugUnitTest lintDebug assembleDebug\` を実行する。開発APKのIDは \`com.xiaqui.bubble.debug\`、正式版は \`com.xiaqui.bubble\`。開発APKは標準のdebug鍵を使う。

[仕様](TASK.md) · [検収手順と進捗](docs/WORK_PROGRESS.md)
