# G FLOW SIM で Sonnet Drive を試す

非公開の G FLOW に、UDP の模擬車両信号を表示する機能を追加します。画面には常に **SIM** と明記します。すでに走行中の環境では実行せず、停車中の専用テスト環境を使ってください。再生スクリプトの標準モードはドリルを始め、最後に走行を終了します。

## ビルド

JDK 17、Gradle 8.7、Android SDK Platform 34、Build Tools 34.0.0、ADB が必要です。既存の AGP 8.5.2 と Kotlin 2.0.20 を使用します。初回は Google Maven と Maven Central から依存を取得します。既存コミットには Gradle Wrapper の実行ファイルと JAR がないため、ここではインストール済みの Gradle を使います。

~~~sh
gradle :app:testDebugUnitTest :app:assembleSonnetDemo
gradle :app:testSonnetDemoUnitTest
~~~

2行目は Android 13 相当の Robolectric 4.14.1 で起動画面も検査します。初回は追加のテスト用 JAR を取得します。テスト時はホストの UDP 47474 を空けてください。JSON は Gson 2.13.2 の厳格なストリーミング読取を使います。テストは JUnit 4.13.2 です。

## 起動と再生

1. 配布 APK または自分のビルドのどちらかを、専用の AAOS エミュレーターに入れます。アプリは **G FLOW SIM**、ID は `jp.yogilab.marug.sonnetdemo` です。元の G FLOW と履歴を分けたデバッグ版です。署名が異なるビルド同士は上書きできません。
2. 以下の `SERIAL` を `adb devices` で確認した対象に置き換えます。既に同じ UDP 転送がある場合は追加・削除しません。別の転送が使用中なら、空いたホスト側ポートに替えて再生時に `--port` を指定します。既存の Godot セッションと同時実行しないでください。

~~~sh
adb -s SERIAL install app/build/outputs/apk/sonnetDemo/app-sonnetDemo.apk
adb -s SERIAL shell am start -n jp.yogilab.marug.sonnetdemo/jp.yogilab.marug.MainActivity
adb -s SERIAL emu redir list
# 専用AVDに転送がない場合だけ
adb -s SERIAL emu redir add udp:47474:47474
~~~

3. 「入力モード」を押して **ネットワーク / UDP 47474** にします。センサーの有無により1回または2回です。「SIM 車両」で20項目、「Gボウル」で元の画面に戻ります。切替で採点はリセットされません。
4. PC で Python 3.9 以降を使って再生します。標準ライブラリだけで動きます。Windows は `python3` を `py -3` に読み替えられます。

~~~sh
python3 tools/sonnet_replay.py --dry-run
python3 tools/sonnet_replay.py
~~~

**期待結果**　8秒間で G と veh を各240件送信します。SIM は 20 / 20、72.0 km/h、D、燃料80.0%、航続540 km、GPS速度20.00 m/s、基準点は仮置きです。左旋回中は X が約 −3.92 m/s²、ヨーが約 +0.196 rad/s です。無通信から約3秒で「車両信号なし」と 0 / 20、開始約12秒後に FINISH で振り返りが開きます。通常は HOLD が1回成功します。実時間の得点や判定は受信間隔に依存します。

- `--mode vehicle` は車両信号だけを送ります。G の採点も FINISH もありません。`--mode legacy` は既存の G と合図だけです。`--jsonl` は時刻とパケットを出力し、送信しません。
- 配布済みの車両アドオンを含む Sonnet Drive なら、ゲームのユーザー引数 `--gflow-net` で既存 G と veh を同じポートへ送れます。このパッチにゲーム本体やアドオン本体は含みません。無認証の UDP なので信頼できる閉域でのみ使用してください。
- 自分で上記の一時転送を追加した場合のみ、終了後に `adb -s SERIAL emu redir del udp:47474` で戻せます。

## 読み替えの契約

| 入力 | アプリ内の扱い |
| --- | --- |
| テキストの G / DRILL / LESSON / VENUE / FINISH | 従来の NetProtocol。採点に入るサンプルは G のみ |
| v1 の veh / veh_hello | 1データグラム1 JSON、UTF-8、最大2048バイト。全体更新は置換、差分は指定キーだけ更新。未知のキーは無視 |
| 車速・燃料・航続 | km/h → m/s、% → 0〜1、km → m。表示時に換算。R でも車速は大きさ |
| 運動・GPS | 水平車体軸は X 右、Y 前、Z 上。静止 Z は重力込み約 +9.81 m/s²。角速度は X ピッチ、Y ロール、Z ヨーの rad/s。WGS84 は Double、方位は車体前方、北0°から時計回り |
| 欠損・期限 | 未受信・型違い・範囲外は「—」。速い信号は0.5秒、操作状態・燃料・航続は2.5秒、外気温は7.5秒。有効値が全く来ないと3秒で全値を非表示。表示は200 ms周期 |

車両信号は送信元 IP とポートの組で分け、受信中の別送信元や逆行・重複を無視します。送信元の再起動・交代時は最大3秒の無通信判定を経て、次の信号から再開します。欠番の補間はしません。時刻は受信端末の単調時計です。`veh_hello` の `src.real` はゲーム内の値を意味し、実車扱いにはなりません。基準点を受けていない GPS は「未確認」です。

アプリ内部の読み取り口は `vehicle/VehicleSource.snapshot(nowMs)` です。新規の外部公開 API、車両権限、位置権限はありません。将来の実車接続では、許可された公開 API から取得・変換する別実装を用意し、未提供の値は欠損のまま扱います。今回の UDP 入力は Android の燃料計、VHAL、位置・センサーサービス、走行制限に書き込みません。既存の実センサー経路と採点ロジックは変更していません。
