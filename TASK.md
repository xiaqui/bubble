# TASK — Bubble Overlay 0.3.2 Android 6 最終吹き出しからの直接ページ送りの検証

repo: xiaqui/bubble
parent: bubble.ch
状態：0.3.2のAPI23試作を作業ブランチで検証中。第1〜5節が現行タスク。第6節は後続覚書。
基準：0.3.1 / code 6、PR #5、Z3TCの左側案内タップ成功・まじおk・merge済み（57aa91223acc084f07d6ad500e59f795858c9ad8）。
対象：Public repo xiaqui/bubble。着手時の最新mainを使う。

## 1. 目的

Z3TC（Android 6 / API23）で、最後の吹き出しそのものを元の位置で1回タップすると次ページへ進む方法を検証する。0.3.1の「次ページ／ここを押す」は実タップの透過に成功したが、社長報告では通常の左側タップでも同じようにめくれるため、目印以上の効果が乏しい。今回は吹き出しを左へ強制移動する方式ではなく、BookLiveの正規のAccessibility操作を実機で確認することを最優先とする。

- Android 7以降の合格済みdispatchGesture経路、既存の自動認識、解除によるモード終了、範囲外タップによる追従継続を維持。
- [0.3.1実機承認](https://github.com/xiaqui/bubble/pull/5#issuecomment-7443749156)。完了済みPR #5は再開しない。旧TASKはGit履歴、作業経過はdocs/WORK_PROGRESS.mdを参照。
- 今回はAndroid 6での直接ページ送りの可能性を確かめる段階であり、BookLiveで成立することは未確認。通常の左タップや物理音量キーからの自動認識は維持する。

## 2. 調査済みの根拠と採否

- dispatchGestureはAPI24から。API23で通常アプリが他アプリの任意座標へ疑似タップを発行する手段としては使えない。公式 https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#dispatchGesture(android.accessibilityservice.GestureDescription,android.accessibilityservice.AccessibilityService.GestureResultCallback,android.os.Handler)
- AccessibilityNodeInfoのACTION_SCROLL_FORWARD/BACKWARD、API23のACTION_SCROLL_LEFT/RIGHT、対象が明示的に公開するACTION_CLICKは正規の候補。API29のACTION_PAGE_LEFT/RIGHTをAPI23で前提にしない。操作を公開しているだけでは実際の次ページ方向・送り幅・漫画閲覧への適合は保証されない。公式 https://developer.android.com/reference/android/view/accessibility/AccessibilityNodeInfo.AccessibilityAction
- BookLive公式FAQは左右タップ・フリック・音量ボタンでのページ移動を説明しているが、Accessibility操作への対応は確認できない。作品・設定による操作差もある。https://faq.booklive.jp/faq/show/2486
- IMEのInputConnection.sendKeyEventは接続中の入力先を対象とするAPIであり、読書画面で有効な入力接続がある証拠はない。キーボードを新設する方式は採用しない。音量変更APIで音量キーの押下は再現できない。root、ADB常時依存、特権入力注入、隠しAPI、APK改変、保護回避は禁止。

### 0.3.1で記録済みの提供APK静的確認
（倫、2026-12-06）

- 社長提供のBookLive Reader APKを端末外で読み取り専用解析。manifest実測：jp.booklive.reader、versionName 3.3.0、versionCode 100362、minSdk21、targetSdk28。SHA-256: f2a623c404c951f3d6b1e0fa76641de71787c39d9256914cf1095d283c7a5638。APKは公開repoに転載しない。
- classes.dexの全クラス・定義メソッドを調査。独自読書ビュー（PagerSurfaceView: View、AbsViewPager: ViewGroup、PageScrollView: HorizontalScrollView、NativePageView: FrameLayout、WebPageView等）およびgoNextPage、jumpNextPage、onNextPageEvent等の内部ページ送りメソッドを確認。Android同梱サポートライブラリ側を除くDEX定義にはAccessibility系の名前を持つメソッドが見当たらず、読書ビュー独自のperformAccessibilityAction/onInitializeAccessibilityNodeInfo等の実装は確認できなかった。
- 内部メソッドの存在は他アプリから呼べる公開Accessibility操作の証明ではない。HorizontalScrollView/WebView由来の継承操作や動的なノード公開、ネイティブ実装の可能性が残るためACTION_SCROLL_FORWARD等の可否は実機未確認。現時点ではタッチ透過を第一候補のままとする。第二候補を試す場合は実際の読書画面の操作能力と送り方向だけを確認し、安全な操作がない場合は実行しない。今回のAPKだけで全BookLiveバージョンを一般化しない。
- APKの改変、再署名、内部メソッドの強制呼出、DRM回避は行わない。静的確認はDEXの型・メソッド表とmanifestが中心であり、端末上の実行・ネイティブコードの詳細解析は未実施。

## 3. 第一段階：API23実機の操作能力確認（最小試作）

- 既存のBookLivePageTurnService、PageTurnAttempt、PageFollow等を調査し、API23でのみ利用する明示的な「ページ送り確認（試験）」を最小構成で追加する。OSアクセシビリティ設定で利用者が許可した場合のみ有効。API23のサービス有効化とリソース分岐を安全に設計し、既存のAPI24以降の権限・動作を変えない。既定は試験OFF、許可しない場合も現在の読書が可能。
- 実際のBookLive読書画面で利用者が明示的に確認操作をしたときに限り、既存の窓識別・前面状態・共有同意・全画面・ロック・対象パッケージを確認したうえで、対象窓の公開操作を確認する。対象のノードのクラス・操作ID・必要最小限の位置情報のみを端末内で一時確認する。本文、テキスト、コンテンツ説明、入力履歴、個人情報、ノード全文ダンプ、画像保存・外部送信は禁止。ノード・窓参照は適切に解放する。
- 結果は簡潔な専用診断表示（例：読書用スクロール候補なし／候補1件・方向左対応／対象不明）に限定する。一般の検出枠診断とは混同しない。根拠がない候補を適当に選ばず、明示的な読書用の水平スクロール操作が一意に特定できないときは何もしない。任意のACTION_CLICKの試行や全操作の総当たりは禁止。
- 安全な候補がある場合だけ、利用者自身が指定した1回の試験操作で1回performActionを呼ぶ。候補と方向を明示し、結果がtrueでも成功と断定せず、実ページが次へ進んだか・1ページだけか・拡大されたかを社長が確認する。ページの向きや作品差を記録し、失敗時の自動再試行・他の操作への自動切替をしない。診断による操作は最後の吹き出しからの通常送りとはまだ結びつけない。
- 実機がない環境では候補の絞込み・許可・対象照合・操作消費を模擬先と単体テストで検証する。実機がないことを理由に検証用機能まで省略しないが、BookLiveへの直接送り完成と称さない。

## 4. 第二段階：結果に応じた本実装

- 社長の実機試験で安全な次ページ操作と送り幅・方向が確認できた場合に限り、その操作を最後の吹き出し画像または「次へ」に接続する。必要な実機証拠が得られるまでは本実装を有効化しない。今回のPRは第一段階の検収用試作までで品質審査に提出してよい。確認後の本実装は別TASKで指示する。
- 本実装では現行のPageTurnAttemptに相当する1回限りの操作、窓消去・厳格なページ再照合・対象窓/前面/共有/権限/世代の再確認、失敗時の手動フォールバック、実際のページ変化と安定を待った自動認識を条件とする。既存の拡大位置を維持し、最後の吹き出しを無理に左へ移動しない。
- 安全な操作がない場合は直接送りを断念して既存の手動送り＋自動認識を残す。「次ページ」案内は実用上の効果が乏しいという報告を記録する。今回の検証用試作では合格済み0.3.1の案内を勝手に廃止せず、診断結果を受けて整理する。左側の吹き出しだけ透過するなど操作が位置に依存する方式は今回追加しない。

## 5. 開発・検収・配送

- 最新main、AGENTS.md、TASK.md、WORK_PROGRESS、関連コード、既存PR、xiaqui/rin最新mainのREADME・DEVELOP・DELIVERYを確認。新規branch・PR。versionName 0.3.2 / versionCode 7（既存タグとの衝突確認）、applicationId・minSdk23・既存署名互換を維持。
- 既存39件のテストを維持し、API23の候補なし・複数・不適切な操作・権限なし・窓不明・対象外・連打・画面変化・停止・消灯・回転・取消・解除を回帰検証。API24以降の既存経路と案内の非表示も確認する。試験表示には個人情報や漫画画像を含めない。
- Z3TCでAppDate更新、アクセシビリティ許可・試験OFF/ON、実際の読書画面での候補検出とユーザーによる1回の操作、結果の向き/幅、許可取消、通常読みへの復帰を検収する。安全な候補なしは調査結果として報告する。BIGの既存直接送り、解除・範囲外タップも回帰確認。実機未確認と実機でしか分からない点を明記。
- 段階commit/pushとWORK_PROGRESS更新、testDebugUnitTest、lintDebug、assembleDebug、未署名assembleRelease、使い捨て鍵による署名検証、既存CI、独立レビュー・指摘修正・最新headのCI・PR報告。実装・自動テストに正式鍵は使用しない。
- 倫の品質審査後のみ既存mainの配送workflowと.github/release/request.jsonによる正式署名・通常Release v0.3.2を許可する。試験機能の目的を明記する。社長のAppDate実機検収・まじおkまでmerge禁止。merge後の再build・再署名・再配送なし。既存配送基盤・他repo・過去Release変更なし。

## 6. 後続覚書（今回の対象外、着手禁止）

### 0.4.0候補：認識・描画品質
- 吹き出し6個に対し7件検出、余分な選択では操作列しか見えない例。誤検出・重複・分裂・空に近いマスクを切り分ける。
- ギザギザ形状や放送マイク風の装飾線入りの特殊吹き出しで検出漏れ・文字欠け。閾値・マスクを調査する。通常形状の認識品質を犠牲にせず、特殊形状への対応は効果と副作用を比較する。
- 尻尾先端をなるべく元位置に合わせて拡大し、話者の顔を隠しにくくする。尻尾なし・判定不能なら中心基準へ戻す。既存マスク活用を優先し顔認識AIを前提にしない。
- 読み順：上段左右2コマ、下段右上下2コマ＋左縦長の構図で右下が左より後回しになる。現行144×144以下の標本、明るさ96%以上・2本連続という共通条件では細い縦余白を見逃す可能性。縦横の余白幅の違いは漫画の読み順を示すことがある。縦境界の標本化密度・閾値・余白幅の扱いを横と分けて検証する。原因未確定。単純な閾値緩和や縦優先への一律変更は避け、模擬ページで回帰を確認。
- 診断UI：中央固定と検出枠の同時選択はAIを使わない中央固定枠表示となり分かりにくい。通常・認識診断・固定領域テストの排他3択を候補とする。
- [認識所見](https://github.com/xiaqui/bubble/pull/2#issuecomment-7441352225)・[読み順追加所見](https://github.com/xiaqui/bubble/pull/2#issuecomment-7441727176)・[診断UI所見](https://github.com/xiaqui/bubble/pull/3#issuecomment-7441862491)

### 0.5.0候補：消灯復帰・速度
- 消灯時の終了と正規の共有再開方法を検討。消灯中の取得や保護回避は禁止。
- 追加高速化は端末計測に基づく。Rakuten BIG単発計測は推論551ms、表示要求まで1062ms（条件未記録）。

### 将来
- APK容量・依存・メモリ負荷を評価し、xiaqui/overlayへの統合可否を検討。現段階では独立アプリを維持する。

- 無言の最終コマが最後の吹き出しより後にあるページを飛ばす懸念。実機で問題があれば最終コマを基準とした判定を検討する。今回の認識・コマ判定は変更しない。

今回の範囲はAPI23の正規ページ操作の実機確認用試作のみ。認識・読み順・尻尾・消灯復帰は後続。
