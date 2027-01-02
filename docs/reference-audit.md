# KOMAの参照実装と測定データ

2027年1月2日。対象はα12のソースと履歴および署名済みAPK。対象を現像、端末連携、検証素材に絞った調査記録で、法的な適合保証は含まない。

**参照先のすべてがMITではない。** KOMA独自部分の[MITライセンス](../LICENSE)は第三者の権利に及ばない。調査した範囲では、下表のGPLコードや外部フィルムプロファイルの組み込みは見つからなかった。公開・配布の判断で残る確認事項は、主に測定に使った資料と写真の利用条件。

## コードと素材の出所

| 参照先と確認した版 | 条件 | KOMAでの扱い |
|---|---|---|
| SOLBE [b31b507](https://github.com/shibten/SOLBE/blob/b31b50751315f80ea27cdf6d2e20b26a7535521b/THIRD_PARTY_NOTICES.md)・[8dfa625](https://github.com/shibten/SOLBE/blob/8dfa625c4a5fcb13394ea5c06e8b98028b88c243/THIRD_PARTY_NOTICES.md)、[spektrafilm](https://github.com/andreavolpato/spektrafilm) | 本体はGPLv3。SOLBEが明示するフィルム・印画紙プロファイルとその派生LUTはCC BY-SA 4.0。他のデータに別条件あり | RAW処理順、輝度を保つ考え方を参照。KOMAは独自の分光近似から変換表を生成。参照元のスキャン行列、LUT、プロファイル、学習済みモデルの同梱は確認されず。 |
| [Bloom ea8b81e](https://github.com/almonk/bloom/tree/ea8b81ee64b47c6c2ac80c9f9a3cf478f254aa3c) | 本体コードの再利用許諾は確認できず。[CC BY-SA 4.0の表示](https://github.com/almonk/bloom/blob/ea8b81ee64b47c6c2ac80c9f9a3cf478f254aa3c/resources/FILM_DATA_LICENSE.txt)は指定のフィルムデータに適用 | [ネガの透過光と粒子の設計](snap-negative.md)を検討。Blood・Metal実装、フィルムデータ、サンプル写真の取り込みは確認されず。 |
| Rawr [本家 4bd0dd4](https://github.com/adityawarmanfw/rawr/blob/4bd0dd49c815ae558292bacd4b2bb76432a9ab8b/LICENSE)・[17U版 b8544dd](https://github.com/utalpt/rawr/blob/b8544dd4786c4a97205b37d3f778a0c644a1ff1d/LICENSE) | 両方GPLv3 | 本家の端末定義と17U版のリング読取例を確認。型番、センサー番号、累積値の位置などを参照。端末定義JSONは同梱せず、レンズの段階切替と異常値処理はKOMAで実装。 |
| [Cysharp RingController ae9dbc9](https://github.com/Cysharp/RingController/blob/ae9dbc9518bbe65c40aaaca81bacea77eb0cd47b/LICENSE) | MIT | センサー名とデータ形式の照合。C#ライブラリは同梱していない。 |
| [Xの作例](https://x.com/altiplan0/status/2117114897209471146)・[Chromagraph Camera](https://chromaticapplications.com/chromagraph/chromagraph) | 写真やコードの転載許諾は未確認 | 撮影から自動現像までの操作を参考にした。[他機種のDNG](https://github.com/aoyukkk/dng-raw-evidence)は読込テスト用。原画像は配布物に含めていない。 |

粒子用の `grainHash` の整数演算は [lowbias32](https://github.com/skeeto/hash-prospector)（Unlicense）と一致する。検証用の [measure.py](../scripts/reference/measure.py) は [Björn OttossonのOklab](https://bottosson.github.io/posts/oklab/) の変換行列を使う。著者は変換例をパブリックドメインまたはMITで提供している。このスクリプトはAPKに含まれない。

## 掲載資料から得た数値

- **スナップ**　ISO400カラーネガの技術資料の項目20・23から、一定間隔で読んだ濃度の近似値計110点を [SnapNegative.kt](../app/src/main/java/dev/koma/camera/SnapNegative.kt) に記録。項目18の粒状度を [SnapGrain.kt](../app/src/main/java/dev/koma/camera/SnapGrain.kt) で参照。PDFや図版は同梱していない。掲載元の利用条件にはダウンロード目的や改変の制限がある。
- **一眼**　一眼レフで色票を撮影したRAWとJPEGから、無彩色6対の輝度と有彩色18点から推定した補正係数を [CameraResponse.kt](../app/src/main/java/dev/koma/camera/CameraResponse.kt) に使用。写真・切り抜きは同梱していない。[測定手順](../scripts/reference/README.md)はローカルの原本を使う。掲載元の利用条件にはコンテンツの複製、要約やデータベース作成などの制限がある。

[著作権法](https://laws.e-gov.go.jp/law/345AC0000000048)第2条、第10条第3項、第12条・第12条の2を踏まえ、プログラムの解法や個々の測定事実と、コード表現・写真・図表・創作的なデータの選択や構成を区別した。数値の利用だけで侵害とは判断できない。一方、上記の規約が数値の抽出や係数の公開にどう適用されるかは未確認。出典表示で解消すると決めつけず、必要に応じて条件を確認するか、自前または利用許諾の明確な測定に置き換える。

## α13の同梱表示

「KOMAについて → ライセンスと著作権」から端末内で全文を確認できる。この変更でα12の現像ロジックや係数は変えていない。

- KOMA独自部分の[MIT全文](../LICENSE)、DNGの指定文、lowbias32の[Unlicense](../app/src/main/assets/lowbias32-UNLICENSE.txt)を表示する。
- 配布用の [61モジュール](../app/src/main/assets/android-libraries.txt) は、betaRuntimeClasspath で解決されたAndroidX 54件、Kotlin・kotlinx・JetBrains Annotations 5件、Guava ListenableFuture、JSpecify。配布先のPOMで宣言されている条件は、いずれも[Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)。ListenableFuture 1.0 は親の guava-parent 26.0-android で確認。開発・テスト専用ライブラリは含まない。
- [Google Material Icons](https://github.com/google/material-design-icons) の6点をAndroidリソースに変換。各XMLに変換の注記がある。[Apache License 2.0全文](../app/src/main/assets/material-icons-LICENSE.txt)は共通で同梱する。Gradleのラッパーにはリポジトリ内のヘッダーと元の配布条件が適用される。
- 依存更新時は配布物のライセンスや追加のNOTICEを再確認し、同梱一覧を更新する。単体テストの前に `verifyNotices` でモジュール名・版とMIT全文の同期を照合する。自動検査は法的な利用可否を判定しない。

## 配布時の注意

- [GPLv3](https://github.com/shibten/SOLBE/blob/8dfa625c4a5fcb13394ea5c06e8b98028b88c243/LICENSE)の適用を受ける派生物の配布では、同ライセンスでの提供や、バイナリに対応するソースの提供等が必要になる。対象プロファイルを加工して配布する場合は[表示・継承と変更の明示](https://creativecommons.org/licenses/by-sa/4.0/deed.ja)も確認する。[ライセンス未指定](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/customizing-your-repository/licensing-a-repository)のコードには転載許可を仮定しない。
- [AdobeのDNG仕様特許ライセンス](https://www.adobe.com/support/downloads/dng/dng_sdk.html)に基づいて配布する際はソースと説明書に次の表示を残す。

**This product includes DNG technology under license by Adobe.**

調査方法は、Git履歴のファイル一覧とAPKの収録物の確認、SOLBE上記2版・BloomとKOMAのファイル一致および空白を除いて35文字以上のソース行の照合、現像処理とリング処理の目視比較。共通するPythonの引数処理などの定型句は除いた。改変や翻訳を含めた完全な非類似性を証明する検査ではない。
