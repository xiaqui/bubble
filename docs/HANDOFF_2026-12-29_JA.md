# Bubble 年末引き継ぎ（2026-12-29 23:40 JST）

## 現在地
- 正式安定版0.4.9/code26、PR #16 merge済み。Z3TC Android 6の指定拡大が主用途。Kobo対応、BookLiveオフラインショートカット、履歴除外済み。
- [PR #17](https://github.com/xiaqui/bubble/pull/17) open/Draft、branch work/bubble-practical-integration。main基点 330453c18fa86b7ce7d8cf466529fbc50cbe1fb9、固定TASK 22f3c002f30a6f337cb1114ad1d2e4d2df5730d8。発注 bubble-task24-practical-integration-vc27-29、C席ふわろん、現実task 6b338b90-d984-83ee-b68a-6750a12c00fc。旧task 6b32a20b-44d8-83ee-9563-243dd16a2091 は環境障害で永久停止扱い。重複起動禁止。
- 最新の社長指示は [23:32のPR記録](https://github.com/xiaqui/bubble/pull/17#issuecomment-8188891518)：24.2完了まで、24.3は年明け保留。main TASKの旧3段階指示より優先する。24.3を混ぜない。

## 24.1 Wi-Fi復帰 0.4.10/code27
- head f2b76302fcabcbb3ba8df98a819a2056243da05d。130件成功、独立製品差分PASS [レビュー](https://github.com/xiaqui/bubble/pull/17#issuecomment-8188712514)。
- 社長実機報告：BookLive起動後にWi-FiをONにしても更新チェックは再開しない。本棚で新規DLに必要。白地オレンジロゴから通常画面へ遷移し、同期失敗のオレンジ色トーストが出る。
- API23 UsageEventsではトースト本文取得不可。既存撮像40×60標本、スプラッシュ後の通常画面相当2回、下部オレンジ帯は補助。OFF確認後20秒期限、ON要求後8秒確認。元OFF維持、追加権限なし。実機誤判定・更新チェック終了との同時性は未確認。
- debug APK 77,447,292 bytes、SHA256 e6b7bbabb1ceb501e4e923231f3f2a87828560832d4c3fd830352f6213f5f40a。

## 24.2 Overlay Apps統合 0.4.11/code28
- 作業branchのWORK_PROGRESSに実装・試験記録あり。148件成功、lint 0 errors/21 warnings、debug build成功。独立レビュー完了は今回確認できていない。
- 移植元 overlay 7a5eac307b2c77b16b11854ee97db7614b1f13ff。時計・電池・角丸・全画面判定・アプリ別例外を移植。Navbar対象外。常時表示初期OFF、読書と独立、単独時撮像/ONNXなし。描画矩形を認識から除外。回転時に旧候補破棄、既存仮想ディスプレイresize、読書のみ再同意案内。
- debug APK 77,488,192 bytes、SHA256 17e01237dec246217c8f6eab561c7cb822113cd224906844eef290f26112d4d9。両版とも別ID com.xiaqui.bubble.debug、証明書SHA256 00d1ac8a3971249ea428ec50327c8b8b601013ece5e2fe508aea85f114752719。
- 両APKは作業領域コピーのみ。永続取得未達。社長は[23:28に保全待ち解除](https://github.com/xiaqui/bubble/pull/17#issuecomment-8188769047)。固定SHA・hash・再生成手順を保持。詳細は [branch WORK_PROGRESS](https://github.com/xiaqui/bubble/blob/work/bubble-practical-integration/docs/WORK_PROGRESS.md)。再生成は同環境で source /workspace/android/activate.sh、固定SHAのworktreeで gradle --offline --max-workers=2 testDebugUnitTest assembleDebug（24.2はlintDebugも）。鍵照合、バイト一致は保証しない。

## 年明けの順序
1. PR #17最新head・独立レビュー・完了通知を照合。倫の意図審査後に必要CI・正式配送を判断。現時点で正式配送・merge未実施。
2. Z3TCでWi-Fi復帰、本棚DL、元OFF維持、取消・失敗、読書継続。旧Overlayを手動停止し時計/電池/角丸・例外・消灯復帰・負荷・XIZEN縦横往復・時計変化による誤認を検収。BIG/Kobo回帰。まじおkまでmerge禁止。
3. 24.3高速化は別途再開承認。縦読み停止後の認識、不要再推論抑制、実測ボトルネック改善。0.4.12/code29は候補のみ。
4. A（大型・特殊吹き出し文字欠け、拡大領域）とE（枠なし文字、輪郭・影の滑らかさ）は残課題。B読み順、Cコマ認識、D Play Books風は優先度低め。PR #13 0.5.1/code23は保留、旧head無条件merge禁止。G運用試験も別枠。

今回の引き継ぎは記録のみ。新規発注・CI・配送・merge・追加課金なし。最新PRと作業記録を再確認して再開する。
