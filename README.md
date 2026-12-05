# GT Diagnostic Studio V2 / Android updater V1 (experimental)

既存Studio V1の24項目診断は維持し、GT 20261102系のローカルZIPによるUSB DFU更新を追加。
既存GitHubリポジトリの app/src/main/java/jp/local/gtreceiver/MainActivity.java だけ置換可能。Packet.java、ビルド用YAMLは変更不要。
全体ZIPの場合は `.github/workflows/build.yml` も必要（ブラウザでフォルダがアップロードできない場合はCreate new fileで作成）。

## 初回確認（書き込みなし）
1. GitHub ActionsでassembleDebug。PixelにAPKをインストール。
2. 公式RayNeo XRアプリを終了し、十分充電したPixelにGTを接続。装着しない。PC公式復旧手段と純正20261102 ZIPを保存済みにする。
3. USB再検出、USBアクセス許可、強制claim許可にチェック。
4. ファームウェアZIPを選択（Studio V1の外側パッケージまたは内側ZIP）。SHA256とDFU CRCを確認する。
5. DFUへ移行。AF51を検出しなければUSB再検出。自動再送なし。
6. DFUアクセス許可 / 接続先確認を押し、許可後にもう一度押す。両alternateの名称、転送サイズ、GETSTATEをログに記録。DNLOADは行わない。
7. 初回はここまでの画面ログをコピーして共有。書き込みを始めない。

## 更新（初回接続確認後）
確認済みZIPを書き込む→確認ダイアログ。公式OTA JSと同じ順序（OSD images、firmware）、1024Bの連番DNLOAD、各ブロックGETSTATUS、空DNLOADとmanifest確認。エラーなら停止し自動再試行しない。
アプリを前面に維持し、抜き差し、画面消灯、アプリ終了をしない。電源断やアプリの強制終了による破損を防ぐ保証はない。
転送完了表示は実機起動やフラッシュ読み戻しを保証しない。通常モードへの復帰と実際の表示を確認する。
純正ZIPの更新も同じ手順。ただしAndroid経由の復旧は未検証。失敗時は既知のPC復旧手順（メニューを押しながらPCへ接続、公式 https://ota.rayneo.com/ の修復）を使用する。

## 制限
GT向け20261102系の既知のファイル名、長さ、DFU suffix、FWヘッダ、CRCのみ許可。任意機種、異なる版、複数の内部ZIPには未対応。CRCは改ざん防止署名ではない。製造元署名の検証・読み戻し検証は未実装。OSD省略はしない。接続先名が取れない場合はalt番号を推測せず停止する。DFU通信・APKビルドは未検証。

## 検証
公式OTA JSの buildDfuZipUpgradeTasks, dfuDownLoad, getStatus, download を参照。
JDKコンパイラの構文解析および純JavaのZIP検証テストを実施。Android SDKなしのため型検査を含むAPKビルドは未実施。
