# Godot のゲームで走って G FLOW を動かす（G FLOW Link）

## 要旨

Godot で作ったドライブゲームの車の G を、AAOS エミュレーターの加速度センサーへ流し込み、G FLOW を「実センサー」モードで動かせるようにした。Godot 側はアドオン `gflow_link`（autoload 1つ）を入れて、プレイヤー車をグループ `gflow_target` に入れるだけで動く。**アプリ側の変更はない**。Sonnet Drive（`D:\00_Dev\Godot_TEST\Godot_TEST_Sonnet5.5`）に組み込み、2026-11-06 にエミュレーター上で、制動でボールが上、右旋回で左へ動き、評価ランプと点数も付くことを確認した。

![Sonnet Drive の走行](img/godot-link-game.jpg)

![そのときの G FLOW（右コーナー、横 +0.64 G）](img/godot-link-corner.png)

## しくみ

```text
Godot（Sonnet Drive など）
  └ GFlowLink（autoload）… 車の横G・前後G を平滑化して毎秒30回
       │  TCP 127.0.0.1:5554（エミュレーターのコンソール）
       │  sensor set acceleration x:y:z
       ▼
AAOS エミュレーター（AVD: ACxAA）の加速度センサー
       ▼
G FLOW「実センサー」モード … いつもの描画・評価・音
```

ACxAndroidAuto の `bridge/phase1_accel.py`（Assetto Corsa → Python → コンソール）と同じ注入口を、Godot から直接使っている。中継プログラムは要らない。

| 項目 | 値 |
|---|---|
| 送信 | 30 Hz。応答待ちが3件を超えたら間引く（エミュレーターが重いとき用） |
| 軸 | x = 横G × 9.80665（右旋回で正）、y = 前後G × 9.80665（加速で正）、z = 9.80665 |
| 平滑化 | 一次遅れ 0.06 秒（物理フレーム差分のガタつき対策） |
| 上限 | ±2.5 G で丸める（衝突のスパイク対策。G FLOW は 3 G 超を不正入力扱い） |
| 再接続 | 切れたら2秒おきに再試行。エミュレーターが無くても静かに待つだけ |
| 認証 | `%USERPROFILE%\.emulator_console_auth_token` を読む（エミュレーターを一度起動すると作られる） |
| 終了時 | 静止状態（0, 0, 1 G）を送ってから切る |

車の G は、対象ノードに `lat_g` / `long_g` プロパティがあればそれを使う（Sonnet Drive の `Vehicle` はこれ）。無ければ `RigidBody3D` / `VehicleBody3D` / `CharacterBody3D` の速度、それ以外は位置の差分から計算する。

## 使い方

1. **加速度センサーのある AVD を起動する。** `ACxAA` を使う。`GBowl_AAOS` は `hw.accelerometer=no` なので注入できない。

   ```bash
   D:/Android/Sdk/emulator/emulator.exe -avd ACxAA -no-snapshot-load
   ```

   スナップショットから起動すると `adb devices` が offline のまま進まないことがあった。そのときはコールドブート（`-no-snapshot-load`）で起動し直す。

2. **G FLOW を入れて起動し、操作バーの「入力モード」を「実センサー」にする。** 右上が「LIVE / 実センサー」になれば待ち受け状態。

3. **Godot のゲームを起動してレースを始める。** 出力に `[gflow] connected to emulator console 127.0.0.1:5554` が出れば流れている。

4. 走り終えたら G FLOW の「走行終了」で振り返りを出す。

起動引数（`--` の後ろ）で `--no-gflow` を付けると送らない（環境変数 `GFLOW_LINK=0` も同じ）。2台目のエミュレーターなら `--gflow-port=5556`。

## 別の Godot プロジェクトに入れる

1. `integrations/godot/addons/gflow_link/` をそのプロジェクトの `addons/` へコピーする（これが正本。Sonnet Drive のものはコピー）。
2. プロジェクト設定 → プラグインで「G FLOW Link」を有効にする（autoload `GFlowLink` が登録される）。または `project.godot` の `[autoload]` に次の1行を足す。

   ```ini
   GFlowLink="*res://addons/gflow_link/gflow_link.gd"
   ```

3. プレイヤー車を作ったところで `car.add_to_group("gflow_target")`、または `GFlowLink.set_target(car)`。

Sonnet Drive での変更は、`project.godot` の autoload 1行と、`scripts/race/race.gd` でプレイヤー車をグループに入れる1行だけ。

## 確認したこと（2026-11-06）

- Sonnet Drive を `--scene=res://scenes/race/race.tscn --skip-intro` で起動し、`debug_autodrive` で AI にプレイヤー車を運転させて約2分走行。
- G FLOW（ACxAA エミュレーター、実センサーモード）で、制動時に前後 −0.37 G・ボールが上、コーナーで横 +0.64 G・ボールが左（外側）へ動いた。評価ランプ、点数、G HISTORY も連動。
- Godot 側のログは接続1回のみで、切断・エラーなし。

![制動中の G FLOW（前後 −0.37 G）](img/godot-link-brake.png)

## UDP で送る（2026-11-10 追加）

G FLOW に「ネットワーク」入力モード（UDP 47474）を足したので、アドオンも UDP で送れるようにした。UDP のときだけ、ドリル・レッスンの開始と走行終了の合図も送れる。

| 起動引数 | 送り先 | G FLOW の入力モード |
|---|---|---|
| なし（既定） | エミュレーターの加速度センサー（コンソール） | 実センサー |
| `--gflow-net` | エミュレーター。コンソールで `redir add udp:47474:47474` を張り、127.0.0.1:47474 へ送る | ネットワーク |
| `--gflow-udp=IP[:PORT]`（環境変数 `GFLOW_UDP`） | 実機のヘッドユニットなどへ直接 | ネットワーク |

合図の API（`start_drill` / `start_lesson` / `finish_drive` など）、約束ごと、Sonnet Drive の練習コースは [lessons-network.md](lessons-network.md) にまとめた。

## 制約と次の一手

- **コンソール方式はエミュレーター専用。** 実機のヘッドユニットにはコンソールが無いので、実機では `--gflow-udp=<端末のIP>` と G FLOW のネットワーク入力を使う。
- レースゲームの G は 0.5 G を超えることが多く、ボウルの表示範囲（0–0.50 G）からはみ出す。評価式は G の大きさでは減点しないが、ゲームの車は一般道の運転より揺れが大きく判定されやすい。
- 上下G（段差・ジャンプ）は送っていない。z は常に 1 G。
