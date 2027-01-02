# スリープから撮影まで

対象は Leica Leitzphone powered by Xiaomi。所要時間は画面にロゴが出るまでと、実際にシャッターを切れるまでを分けて測る。後者を優先する。

## 実装済みの経路（未配布）

コントロールセンターの編集画面から「KOMA」を先頭付近に追加する。画面を点灯し、右上から下にスワイプしてタイルをタップする。ロック画面で開けるかは[端末の設定](https://www.mi.com/jp/support/article/KA-36803/)に依存する。画面消灯中にボタンで端末を起こす機能は含まない。

- [TileService](https://developer.android.com/reference/android/service/quicksettings/TileService) は撮影画面を開く操作だけを担当。タイルが見えただけでカメラやセンサーを起動しない。常駐サービスと新規の利用者権限は不要。
- タップ時のロック状態で起動先を分ける。Android 14以降は変更不可の PendingIntent、12と13では明示的な Intent を使う。KOMAからロックの解除や認証を要求しない。コントロールセンターの表示・タイルの実行にはOS側の制限が残る場合がある。
- **ロック中**は外部非公開の撮影専用画面を独立したタスクで開く。[Androidの起動時の判定](https://android.googlesource.com/platform/frameworks/base/%2B/86c8421c1181816b6cb333eb62a78e32290c4b17/packages/SystemUI/src/com/android/systemui/ActivityIntentHelper.java)に合わせ、この画面だけに `android:showWhenLocked` を指定。過去の写真を読み込まず、取り込み・共有・設定・過去の保存処理の復旧を行わない。履歴やスクリーンショットに残さず、画面を離れたら閉じる。
- 撮影には通常画面と同じRAW現像・保存処理を使う。レンズ、モード、アス比などを変えても通常画面の設定は変更しない。RAW原本の保管は専用画面を開くたびに初期オフ。撮影に必要な権限は、事前に通常のKOMAで許可しておく。
- **ロック解除済み**の場合は通常画面を再利用する。一覧・写真詳細・撮影設定からは撮影画面に戻る。編集、取り込み、書き出し処理、保存処理、削除確認を中断しない。シャッターは自動で切らない。

## 次の候補

1. **電源ボタン2回**　[HyperOS 3の共通ガイド](https://gl123.alsgp0.mi-fds.com/gl123/Generic%20User%20Guide%20for%20HyperOS%203/Generic%20User%20Guide%20for%20HyperOS%203.0_update.pdf) の「Set default Apps」にカメラがある。最初に対象端末の「設定 → アプリ → 右上のメニュー → その他の設定 → デフォルトアプリ」で候補の有無を確認する。通常時の静止画起動要求を受ける試験版で、カメラを選択可能か、電源2回がその設定に従うかを別々に調べる。[Androidの実装](https://android.googlesource.com/platform/frameworks/base/+/HEAD/packages/SystemUI/src/com/android/systemui/camera/CameraIntents.kt)ではメーカーが起動先を固定できる。Leitzphoneでの転送は未確認。
2. **ロック画面の「写真」**　[Xiaomiの設定例](https://www.mi.com/jp/support/faq/details/KA-706536/)には定型の機能が並ぶ。任意のアプリを登録できるか、または「写真」が既定のカメラを起動するかを確認する。[保護された静止画起動](https://developer.android.com/reference/android/provider/MediaStore#INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE)に対応するときは、タイル用の撮影専用画面と同等の制限を維持する。今回の変更で既定のカメラやボタンの割り当ては変わらない。
3. **Photography Kit のシャッター長押し**　Xiaomiの公式回答は[通常版 Q8](https://www.mi.com/jp/support/faq/details/KA-672062/)・[Pro Q9](https://www.mi.com/jp/support/faq/details/KA-672052/)とも他社製カメラ非対応。起動中のシャッター入力と、スリープ中の起動先の指定は分けて扱う。純正カメラを無効化したり、常駐して純正カメラの起動を監視したりする方法は採らない。

## 実機での検証手順

- 端末のOSビルドとカメラ権限、画面点灯・消灯、ロック状態、アプリの終了・待機を記録する。ロック中のタイル起動時にOSから認証を要求されるかを記録する。顔認証などによる自動解除との混同に注意する。専用画面で撮影し、「×」や戻る操作の後も端末がロック中で、過去の写真や共有画面を開けないことを確かめる。解除後に撮った写真とExif、保管を指定したRAWを確認する。
- ギャラリー表示中、編集途中、現像中、権限未許可、連続タップの各状態で確認。編集中のデータ、RAW保管スイッチ、レンズ選択が意図せず変化しないことを確かめる。
- 同じレンズで各経路を複数回比較する。操作開始、認証完了、最初のプレビュー、シャッター受付の時刻を分け、操作回数と受付までの中央値・遅いケースを記録する。撮影後の現像時間は別に測る。
