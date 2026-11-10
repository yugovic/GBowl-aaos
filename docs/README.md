# G FLOW ドキュメント

## 要旨

G FLOWの設計根拠・設定値・検証方法をまとめます。

| ファイル | 種類 | 概要 |
|---|---|---|
| [g-flow-overview.html](g-flow-overview.html) | 概要（HTML） | READMEの内容をエミュレーターのスクショ付きで見せる概要ページ（画像は img/） |
| [play-guide.html](play-guide.html) | ガイド（HTML） | プレイヤー向けの遊び方ガイド。2つの技能（Gを一定に保つ・転がす）、デモと画面の見方、入力モード、音、レッスン Lv1〜6（おすすめの順番）、ドリル7課題と直し方、振り返りとゴースト、記録と成長、Godot のネットワーク連携と練習コース、安全の注意をスクショ付きで |
| [learning-update-2026-11-06.html](learning-update-2026-11-06.html) | 検討（HTML） | 「Gを一定に保つ」「Gを転がす」を学べるようにする教育アップデートの整理。測り方・機能候補・練習の場・段取り・進め方、なぞりデモ付き |
| [roll-metrics.md](roll-metrics.md) | 設計・検証 | 学びのモード Phase 1: 転がしの計測（円弧/近道/L字）、コーナーカード、デモ字幕、なぞり練習の定義・閾値・検証 |
| [roll-drills.md](roll-drills.md) | 設計・検証 | 学びのモード Phase 2: 音の谷と転がし成功のチャイム、目標の帯、ドリル5課題の自動判定、ゴースト、受け渡しの速報と切り返しの指標 |
| [lessons-network.md](lessons-network.md) | 設計・検証 | 学びのモード Phase 3: レッスン Lv1〜6 と場所ごとの保存、記録と成長グラフ、UDP のネットワーク入力と合図、gflow_link の UDP 送信、Sonnet Drive の練習コース3つ |
| [godot-link.md](godot-link.md) | 連携・手順 | Godot のゲームで走った G をエミュレーターの加速度センサーへ流し、G FLOW を動かす（アドオン gflow_link） |
| [idm-coaching.md](idm-coaching.md) | 設計・検証 | i-DMの公開技術を参考にした独自コーチングの計算、履歴、相違点 |
| [viewer.html](viewer.html) | ツール | ドキュメントを横切替で読むライブビューア |
