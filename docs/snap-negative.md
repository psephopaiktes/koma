# α11 スナップの現像と検証

現像対象はスナップのRAW。撮影後の自動現像、DNGの取り込み、DNGを使った編集に同じ処理を使う。一眼、取り込みJPEG、RAWを取得・現像できなかった場合のJPEGの色と粒子はα10のまま。

## 参照実装と判断

### [Bloomの投稿](https://x.com/almonk/status/2138630433684250667)

調査時点は [ea8b81e](https://github.com/almonk/bloom/tree/ea8b81ee64b47c6c2ac80c9f9a3cf478f254aa3c)。[現像の説明](https://github.com/almonk/bloom/blob/ea8b81ee64b47c6c2ac80c9f9a3cf478f254aa3c/docs/film-lab.md)と以下の処理を照合した。

- [film.blood](https://github.com/almonk/bloom/blob/ea8b81ee64b47c6c2ac80c9f9a3cf478f254aa3c/film.blood#L358-L494) は入力と感光層をつなぐ行列、濃度曲線、抑制、印画紙の基準露光などを準備する。RGBから未知の光源スペクトルを復元する処理ではない。
- [native/lab.m](https://github.com/almonk/bloom/blob/ea8b81ee64b47c6c2ac80c9f9a3cf478f254aa3c/native/lab.m#L271-L308) はフィルム上の画素間隔から各処理の大きさを決め、切り出し位置を考慮して乱数場を作る。α11では粒子にこの考え方を使う。光学的なぼけ、周辺減光と赤のにじみはα10を維持。
- [resources/film.metal](https://github.com/almonk/bloom/blob/ea8b81ee64b47c6c2ac80c9f9a3cf478f254aa3c/resources/film.metal#L51-L165) は層ごとの露光、ハレーション、現像抑制、濃度に応じた粒子を処理する。ネガから印画紙、印画紙から観察光への変換で41波長を積分する。KOMAでは二度目の焼き付けを加えると既存の明るさが変わる。今回はネガの透過光の計算を採用し、仕上げの明るさは従来の関数に任せる。

### [SOLBEの投稿](https://x.com/1umsensor/status/2138923438282801446)

調査対象は [v1.1.0](https://github.com/shibten/SOLBE/releases/tag/v1.1.0) の 8dfa625。[ScannerParams.swift](https://github.com/shibten/SOLBE/blob/v1.1.0/ios/Packages/SpektrafilmCore/Sources/SpektrafilmCore/Params/ScannerParams.swift#L34-L50) の適用条件を確認。SP-3000とHS-1800のカラーネガ直接スキャンに限定されている。[Swift](https://github.com/shibten/SOLBE/blob/v1.1.0/ios/Packages/SpektrafilmCore/Sources/SpektrafilmCore/Pipeline/ScanningStage.swift#L182-L206) と [Metal](https://github.com/shibten/SOLBE/blob/v1.1.0/ios/Packages/SpektrafilmCore/Sources/SpektrafilmCore/Resources/SpektrafilmShaders.metal#L1460-L1501) は反転後の対数域と線形域で別々に色を混合し、元の輝度に合わせてから強い色を滑らかに抑える。

KOMAはこの輝度の扱いと色域の制限を採用する。色を混ぜる工程は、下記の濃度の合成と透過光の積分に集約した。既に色が混ざっているので、SOLBEの経験的な行列をさらに掛けない。両プロジェクトのコード、LUT、プロファイル、推定行列は同梱していない。

## 濃度と透過光

使い切りフィルムカメラに採用例のあるISO400のカラーネガを参考にした。乳剤は機種や製造時期によって異なる可能性がある。

1. カラーネガの技術資料の5ページ、図20の曲線を対数露光量−3.5〜0.25で0.25刻みに読み、各曲線の最低濃度を引く。−2〜−1の勾配は赤0.611、緑0.663、青0.709。露出・光学処理後の線形RGBを各層の露光と近似し、0.18が−1.5に対応すると仮定する。
2. 図23にある中間濃度と最低濃度を400〜700nmの10nm刻みで読む。図の曲線は複数の色素の合計で、単独の色素特性は分からない。中間と最低の差を各波長で赤・緑・青に対応する3つの重みで分ける。中心660、540、450nm、標準偏差46、34、34nmのガウス関数を波長ごとに合計1へ正規化した。各層の露光に応じて基準からの濃度の比率を掛け、最低濃度を一度加える。
3. 各波長で合計濃度Dから透過率10の−D乗を求める。3つの仮想センサーは同じ中心波長、標準偏差18nmとして各帯域の透過光を積分する。257段の無彩色を同じ過程で読み、チャンネル別に逆引きする。分光の分け方、スキャナーの帯域、基準露光はいずれもKOMA側の仮定。
4. [SnapNegative.kt](../app/src/main/java/dev/koma/camera/SnapNegative.kt) の数値から、初回に33×33×33点の変換表をメモリ上に作る。線形RGBを直接等間隔に刻むと暗部が粗くなるので、平方根と中間灰を使って刻み幅を変えた。四面体補間の後に元画像の輝度を戻す。スキャンの色差55%、従来の色差45%を合わせ、一眼と同じ滑らかな色域制限を使う。元の符号付きRGBはスキャン用に切り詰めた値で置き換えない。
5. [SnapGrain.kt](../app/src/main/java/dev/koma/camera/SnapGrain.kt) は同資料の項目18、濃度1で直径48µmの測定窓、拡散RMS粒状度4を基準とする。測定窓と等面積の正方形の一辺は約42.54µm。画素間隔は切り出す前の36mm幅を基準とする。濃度の標準偏差を0.004×42.54÷画素間隔と近似し、緑の勾配で線形光の変化量に換算。共通成分と各層の細かい成分を合成し、黒と白の端では変化を弱める。粒子の実測分布や紙への焼き付けの再現ではない。

## 比較

- 同一画素値で比べる。係数の異なる色の変化と、補間精度を別々に検証する。光量0〜1を各軸9段に分けた729組で、直接積分と補間のチャンネル絶対誤差は平均0.00291、最大0.00912未満。これは計算の近似誤差で、KOMAと使い切りフィルムカメラの実写の色差を示す数値ではない。保存する表は431,244バイト。
- 色の比較は同じ輝度にそろえた赤系と青系で行う。テストの2組は独立した行列計算でも確認した。無彩色の輝度、露光不足、同じシードでの再現、切り出し、粒子の平均と偶数・奇数画素の相関、既存の一眼とJPEGの画素列を検証する。
- 手元の非公開DNGでフルサイズ現像を確認。一眼はα10と同じ画素列。発光記録がないDNGのスナップは新しい色と粒子だけを適用。発光あり、非発光の比較は実機で別途行う。実写や署名鍵はリポジトリに含めない。

[設計とレビュー](review/alpha11/consolidated_review_report.md) ・ [実機テスト](verification.md)
- デスクトップJVMの同じプロセスでα10とα11を交互に4回ずつ現像。初回を除いた3回の中央値は3000×2000で2.14秒から2.56秒。非公開DNG読み出しから描画までで、JPEG圧縮・端末への保存は含まない。Leitzphoneでの所要時間は未測定。
