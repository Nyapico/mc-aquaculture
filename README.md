# DomAquaculture

同じ種類の魚2匹を水槽に登録すると、10分ごとに料理用の魚が1匹ずつ増える養殖プラグインです（Paper 1.21.8）。

- `/aquaculture give <player>`: 水槽を渡す（管理者用）
- `/aquaculture status`: 自分の水槽の状態を見る
- 在庫は16匹まで、1人1台です。
- `config.yml` の `allowed-world-uuids` を自分のワールドの UUID に変えてください。
- 釣り・料理プラグインの魚アイテムと、改造版 MySqlPlayerBridge の API を前提にしています。

## ビルド

`build.sh` を参照。Java 21 と Paper 1.21.8 の API が必要です。

## ライセンス

MIT
