# スリープから撮影まで

対象は Leica Leitzphone powered by Xiaomi。所要時間は画面にロゴが出るまでと、実際にシャッターを切れるまでを分けて測る。後者を優先する。

## α12で電源ボタンを試す

1. ロックを解除し、KOMAを開いてカメラの使用を許可する。撮影設定の「KOMAについて」で開発者モードをオンにする。
2. 「カメラ起動テスト」で「通常」「撮影専用」をそれぞれタップする。選択画面が出たらKOMAを選び、優先したい場合は「常時」にする。「撮影専用」は左下に「×」が出る。操作を展開すると右上に鍵のアイコンも出る。テスト中に端末自体をロックする操作は不要。終了したらKOMAに戻る。
3. 「既定のアプリ設定を開く」でカメラを選べる場合はKOMAを指定する。[HyperOS 3の共通ガイド](https://gl123.alsgp0.mi-fds.com/gl123/Generic%20User%20Guide%20for%20HyperOS%203/Generic%20User%20Guide%20for%20HyperOS%203.0_update.pdf) にある経路は、設定 → アプリ → 右上のメニュー → その他の設定 → デフォルトアプリ。機種・OSによって「カメラ」がない場合もある。変更後もホームの純正カメラアイコンは使用できる。
4. [ジェスチャーショートカット](https://www.mi.com/uk/support/faq/details/KA-728047/)で電源ボタン2回によるカメラ起動を有効にする。端末をロックして画面を消し、顔認証で自動解除されない状態で電源ボタンを2回押す。
5. KOMAの撮影専用画面が開いたら、1枚撮って「×」で戻る。ロックが続いていることを確認し、解除後に写真を開く。電源ボタンからの起動、通知パネルのタイルからの起動、ロック画面の「写真」は別々に試す。

### 結果の見方

| 観察 | 分かること |
|---|---|
| 「通常」でKOMAの通常画面、「撮影専用」で鍵と「×」のある画面 | 2種類の標準起動要求がKOMAに届いた |
| 標準起動は両方KOMA、電源2回は純正 | ジェスチャーの宛先が固定されている可能性がある |
| 電源2回でKOMAが開くが「起動元不明」 | 端末から起動元の情報が届かなくても、撮影は可能 |
| KOMAが選択肢に出ない | 標準要求の選択画面と、HyperOSの既定アプリ一覧を区別する。純正カメラを無効にする必要はない |

「前回の受信」は開発者モード中にKOMAが受け取った標準の静止画起動要求だけを対象とする。テストボタンを押すと前回値を消す。電源2回の調査では、直前のテストと同じ記録を見誤らないよう時刻も確認する。情報はメモリ内の最新1件に限り、プロセスの終了か開発者モードをオフにすると消える。起動元の表示は[SystemUIの付加情報](https://android.googlesource.com/platform/frameworks/base/%2B/HEAD/packages/SystemUI/src/com/android/systemui/camera/CameraIntents.kt)と[Androidの定数](https://android.googlesource.com/platform/frameworks/base/%2B/HEAD/core/java/android/app/StatusBarManager.java)による参考値で、アクセス制御には使わない。

### 実装の境界

- Android標準の `STILL_IMAGE_CAMERA` は通常の撮影画面へ、`STILL_IMAGE_CAMERA_SECURE` は[撮影専用画面](https://developer.android.com/reference/android/provider/MediaStore#INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE)へ振り分ける。後者はロック状態を問わず同じ制限で動く。外部からの保存先や自動撮影指示は受け付けない。
- [ほかのアプリへ写真を返す要求](https://developer.android.com/about/versions/11/behavior-changes-11#media-capture)や動画撮影には応答しない。KOMAのインストールだけで既定アプリの設定は変更しない。
- [Android側の実装](https://android.googlesource.com/platform/frameworks/base/%2B/HEAD/packages/SystemUI/src/com/android/systemui/camera/CameraIntents.kt)では、電源ボタンの宛先をメーカーが指定できる。Leitzphoneの実機での挙動は未確認。

## コントロールセンター

コントロールセンターの編集画面から「KOMA」を先頭付近に追加する。画面を点灯し、右上から下にスワイプしてタイルをタップする。ロック画面で開けるかは[端末の設定](https://www.mi.com/jp/support/article/KA-36803/)に依存する。

- [TileService](https://developer.android.com/reference/android/service/quicksettings/TileService) は撮影画面を開く操作だけを担当。タイルが見えただけでカメラやセンサーを起動しない。常駐サービスと新規の利用者権限は不要。
- タップ時のロック状態で起動先を分ける。Android 14以降は変更不可の PendingIntent、12と13では明示的な Intent を使う。KOMAからロックの解除や認証を要求しない。コントロールセンターの表示・タイルの実行にはOS側の制限が残る場合がある。
- **ロック中**は独立したタスクで撮影専用画面を開く。タイルは内部の画面を直接指定し、Androidの標準起動要求には同じ画面を指す公開エイリアスを使う。[Androidの起動時の判定](https://android.googlesource.com/platform/frameworks/base/%2B/86c8421c1181816b6cb333eb62a78e32290c4b17/packages/SystemUI/src/com/android/systemui/ActivityIntentHelper.java)に合わせ、この画面だけに `android:showWhenLocked` を指定。過去の写真を読み込まず、取り込み・共有・設定・過去の保存処理の復旧を行わない。履歴やスクリーンショットに残さず、画面を離れたら閉じる。
- 撮影には通常画面と同じRAW現像・保存処理を使う。レンズ、モード、アス比などを変えても通常画面の設定は変更しない。RAW原本の保管は専用画面を開くたびに初期オフ。撮影に必要な権限は、事前に通常のKOMAで許可しておく。
- **ロック解除済み**の場合は通常画面を再利用する。一覧・写真詳細・撮影設定からは撮影画面に戻る。編集、取り込み、書き出し処理、保存処理、削除確認を中断しない。シャッターは自動で切らない。

## ほかの候補

- **ロック画面の「写真」**　[Xiaomiの設定例](https://www.mi.com/jp/support/faq/details/KA-706536/)には定型の機能が並ぶ。任意のアプリを登録できるか、または「写真」が既定のカメラを起動するかを確認する。
- **Photography Kit のシャッター長押し**　Xiaomiの公式回答は[通常版 Q8](https://www.mi.com/jp/support/faq/details/KA-672062/)・[Pro Q9](https://www.mi.com/jp/support/faq/details/KA-672052/)とも他社製カメラ非対応。起動中のシャッター入力と、スリープ中の起動先の指定は分けて扱う。純正カメラを無効化したり、常駐して純正カメラの起動を監視したりする方法は採らない。

## 実機での検証手順

- 端末のOSビルドとカメラ権限、画面点灯・消灯、ロック状態、アプリの終了・待機を記録する。ロック中のタイル起動時にOSから認証を要求されるかを記録する。顔認証などによる自動解除との混同に注意する。専用画面で撮影し、「×」や戻る操作の後も端末がロック中で、過去の写真や共有画面を開けないことを確かめる。解除後に撮った写真とExif、保管を指定したRAWを確認する。
- ギャラリー表示中、編集途中、現像中、権限未許可、連続タップの各状態で確認。編集中のデータ、RAW保管スイッチ、レンズ選択が意図せず変化しないことを確かめる。
- 同じレンズで各経路を複数回比較する。操作開始、認証完了、最初のプレビュー、シャッター受付の時刻を分け、操作回数と受付までの中央値・遅いケースを記録する。撮影後の現像時間は別に測る。
