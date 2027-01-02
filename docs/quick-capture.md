# スリープから撮影まで

対象は Leica Leitzphone powered by Xiaomi。所要時間は画面にロゴが出るまでと、実際にシャッターを切れるまでを分けて測る。後者を優先する。

## 実装済みの経路（未配布）

コントロールセンターの編集画面から「KOMA」を先頭付近に追加する。画面を点灯し、右上から下にスワイプしてタイルをタップする。ロック画面で開けるかは[端末の設定](https://www.mi.com/jp/support/article/KA-36803/)に依存する。画面消灯中にボタンで端末を起こす機能は含まない。

- [TileService](https://developer.android.com/reference/android/service/quicksettings/TileService) は撮影画面を開く操作だけを担当。タイルが見えただけでカメラやセンサーを起動しない。常駐サービスと新規の利用者権限は不要。
- ロック中は端末の認証を待つ。キャンセルしたときは起動しない。Android 14以降は変更不可の PendingIntent、12と13では明示的な Intent を使う。既存の撮影画面は再利用する。
- 一覧・写真詳細・撮影設定からは撮影画面に戻る。編集、取り込み、書き出し処理、保存処理、削除確認を中断しない。シャッターは自動で切らない。

## 次の候補

1. **電源ボタン2回**　[HyperOS 3の共通ガイド](https://gl123.alsgp0.mi-fds.com/gl123/Generic%20User%20Guide%20for%20HyperOS%203/Generic%20User%20Guide%20for%20HyperOS%203.0_update.pdf) の「Set default Apps」にカメラがある。最初に対象端末の「設定 → アプリ → 右上のメニュー → その他の設定 → デフォルトアプリ」で候補の有無を確認する。通常時の静止画起動要求を受ける試験版で、カメラを選択可能か、電源2回がその設定に従うかを別々に調べる。[Androidの実装](https://android.googlesource.com/platform/frameworks/base/+/HEAD/packages/SystemUI/src/com/android/systemui/camera/CameraIntents.kt)ではメーカーが起動先を固定できる。Leitzphoneでの転送は未確認。
2. **ロック画面の「写真」**　[Xiaomiの設定例](https://www.mi.com/jp/support/faq/details/KA-706536/)には定型の機能が並ぶ。任意のアプリを登録できるか、または「写真」が既定のカメラを起動するかを確認する。ロック解除前の撮影に進む場合は、[保護された静止画起動](https://developer.android.com/reference/android/provider/MediaStore#INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE)に合わせ、ギャラリー、過去のサムネイル、共有・取り込み、設定のない撮影専用画面を分ける。通常画面をそのままロックの上に出さない。この画面はタイルからの呼び出しにも利用できるかを検証する。
3. **Photography Kit のシャッター長押し**　Xiaomiの公式回答は[通常版 Q8](https://www.mi.com/jp/support/faq/details/KA-672062/)・[Pro Q9](https://www.mi.com/jp/support/faq/details/KA-672052/)とも他社製カメラ非対応。起動中のシャッター入力と、スリープ中の起動先の指定は分けて扱う。純正カメラを無効化したり、常駐して純正カメラの起動を監視したりする方法は採らない。

## 実機での検証手順

- 端末のOSビルドとカメラ権限、画面点灯・消灯、ロック状態、アプリの終了・待機を記録する。ロック時の認証成功・キャンセルの両方で、解除前に過去の写真が見えないことを確かめる。
- ギャラリー表示中、編集途中、現像中、権限未許可、連続タップの各状態で確認。編集中のデータ、RAW保管スイッチ、レンズ選択が意図せず変化しないことを確かめる。
- 同じレンズで各経路を複数回比較する。操作開始、認証完了、最初のプレビュー、シャッター受付の時刻を分け、操作回数と受付までの中央値・遅いケースを記録する。撮影後の現像時間は別に測る。
