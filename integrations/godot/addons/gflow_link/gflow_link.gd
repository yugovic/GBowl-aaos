extends Node
## G FLOW Link — Godot で走っている車の G を、AAOS エミュレーターの加速度センサーへ流し込む。
## autoload 名は GFlowLink を想定。
##
## エミュレーターのコンソール（既定 127.0.0.1:5554）へ TCP で常時接続し、
## `sensor set acceleration x:y:z` を毎秒 SEND_HZ 回送る。AAOS 上の G FLOW を
## 「実センサー」入力モードにすると、ゲームの G でボールが動き、走行評価も付く。
## 仕組みは ACxAndroidAuto の bridge/phase1_accel.py と同じ（あちらは AC → Python → コンソール）。
##
## 対象の車
##   - グループ "gflow_target" に入っているノードの先頭。set_target() で直接指定してもよい
##   - lat_g / long_g プロパティがあればそれを使う（右向き加速＝右旋回で lat_g 正、加速で long_g 正）
##   - なければ速度の差分から計算する（RigidBody3D / VehicleBody3D / CharacterBody3D は速度、他は位置）
##
## 軸（G FLOW の想定マウント: 端末を水平、上端を進行方向）
##   x = 横G × 9.80665（右旋回で正） / y = 前後G × 9.80665（加速で正） / z = 9.80665（重力）
##
## 送り方（3通り）
##   既定                 コンソールの `sensor set acceleration`。G FLOW は「実センサー」モードで受ける
##   --gflow-net          エミュレーターに UDP で送る。コンソールで `redir add udp:47474:47474` を張り、
##                        127.0.0.1:47474 へ "G 横 前後" を送る。G FLOW は「ネットワーク」モードで受ける
##   --gflow-udp=HOST[:PORT]  実機のヘッドユニットなどへ UDP で直接送る（コンソールは使わない）。
##                        環境変数 GFLOW_UDP=HOST[:PORT] でも同じ
##
## UDP のときだけ、ドリル・レッスンの開始と走行終了の合図も送れる（start_drill / start_lesson / finish_drive）。
## 約束ごとは G FLOW の NetProtocol（app/.../NetInput.kt）と docs/network-input.md。
##
## 起動引数（`--` の後ろ）
##   --no-gflow           送らない（環境変数 GFLOW_LINK=0 でも同じ）
##   --gflow-port=5556    コンソールのポート（2台目のエミュレーターなど）
##
## エミュレーターが起動していなければ、数秒おきに静かに接続を試みるだけで何もしない。

const G := 9.80665
const SEND_HZ := 30.0
const SMOOTH_TAU := 0.06        # 秒。物理フレーム差分のガタつきを落とす一次遅れ
const MAX_G := 2.5              # 衝突時のスパイクを丸める（G FLOW は 3 G 超を不正入力扱い）
const RETRY_SEC := 2.0
const REPLY_TIMEOUT_SEC := 3.0
const MAX_INFLIGHT := 3         # 応答待ちコマンドの上限。エミュレーターが重いときは間引く
const TARGET_GROUP := "gflow_target"
const NET_PORT := 47474          # G FLOW のネットワーク入力（NetProtocol.PORT）

enum State { OFF, IDLE, CONNECTING, AUTH, READY }
enum Transport { CONSOLE, EMU_UDP, DIRECT_UDP }

## 接続状態（HUD などで表示したいとき用）
var state := State.IDLE
var host := "127.0.0.1"
var port := 5554
## いま送っている G（横, 前後）
var current_g := Vector2.ZERO
## 送り方
var transport := Transport.CONSOLE
var udp_host := "127.0.0.1"
var udp_port := NET_PORT

var _udp := PacketPeerUDP.new()
var _redir_ready := false          # EMU_UDP: コンソールで UDP の転送を張ったか
var _warned_cmd := false

var _target: Node = null
var _tcp := StreamPeerTCP.new()
var _rx := ""
var _inflight := 0
var _ok_needed := 0             # AUTH 中に待つ OK の数（バナー + auth）
var _last_reply_ms := 0
var _retry_at_ms := 0
var _send_acc := 0.0
var _smoothed := Vector2.ZERO
var _last_vel := Vector3.ZERO
var _last_pos := Vector3.ZERO
var _have_last := false
var _warned_token := false


func _ready() -> void:
	process_mode = Node.PROCESS_MODE_ALWAYS
	if OS.get_environment("GFLOW_LINK") == "0":
		state = State.OFF
	var direct := OS.get_environment("GFLOW_UDP")
	for a in OS.get_cmdline_user_args():
		if a == "--no-gflow":
			state = State.OFF
		elif a.begins_with("--gflow-port="):
			port = int(a.substr(13))
		elif a == "--gflow-net":
			transport = Transport.EMU_UDP
		elif a.begins_with("--gflow-udp="):
			direct = a.substr(12)
	if direct != "":
		transport = Transport.DIRECT_UDP
		var parts := direct.split(":")
		udp_host = parts[0]
		if parts.size() > 1:
			udp_port = int(parts[1])
	if state == State.OFF:
		print("[gflow] disabled")
		return
	if transport != Transport.CONSOLE:
		_udp.set_dest_address(udp_host, udp_port)
	if transport == Transport.DIRECT_UDP:
		print("[gflow] sending UDP to %s:%d" % [udp_host, udp_port])


## 対象の車を直接指定する（null で解除）。グループを使わない場合に。
func set_target(node: Node) -> void:
	_target = node
	_have_last = false


func is_ready() -> bool:
	if transport == Transport.DIRECT_UDP:
		return state != State.OFF
	if transport == Transport.EMU_UDP:
		return state == State.READY and _redir_ready
	return state == State.READY


## UDP で送っているか（合図を送れるか）
func uses_udp() -> bool:
	return transport != Transport.CONSOLE


## G FLOW へ合図を送る（UDP のときだけ）。例: "DRILL HOLD"、"LESSON 4"、"FINISH"
func send_command(line: String) -> void:
	if state == State.OFF:
		return
	if not uses_udp():
		if not _warned_cmd:
			push_warning("[gflow] commands need --gflow-net or --gflow-udp (console mode only carries G)")
			_warned_cmd = true
		return
	_udp.put_packet((line + "\n").to_utf8_buffer())
	print("[gflow] command: " + line)


func start_drill(drill_name: String) -> void:
	send_command("DRILL " + drill_name.to_upper())


func stop_drill() -> void:
	send_command("DRILL STOP")


func start_lesson(level: int) -> void:
	send_command("LESSON %d" % level)


## 練習の場所: "SIM"（シミュレーター）など
func set_venue(venue: String) -> void:
	send_command("VENUE " + venue.to_upper())


func finish_drive() -> void:
	send_command("FINISH")


# ---------------------------------------------------------------- G の計算
func _physics_process(delta: float) -> void:
	if state == State.OFF:
		return
	var t := _resolve_target()
	var raw := Vector2.ZERO
	if t != null and not get_tree().paused:
		raw = _measure(t, delta)
	raw = raw.clamp(Vector2(-MAX_G, -MAX_G), Vector2(MAX_G, MAX_G))
	var k := 1.0 - exp(-delta / SMOOTH_TAU)
	_smoothed += (raw - _smoothed) * k
	current_g = _smoothed


func _resolve_target() -> Node:
	if is_instance_valid(_target) and _target.is_inside_tree():
		return _target
	for n in get_tree().get_nodes_in_group(TARGET_GROUP):
		if is_instance_valid(n) and n.is_inside_tree():
			if n != _target:
				_target = n
				_have_last = false
			return n
	_target = null
	return null


func _measure(t: Node, delta: float) -> Vector2:
	if "lat_g" in t and "long_g" in t:
		return Vector2(float(t.lat_g), float(t.long_g))
	if not (t is Node3D):
		return Vector2.ZERO
	var n3 := t as Node3D
	var vel: Vector3
	if t is RigidBody3D:
		vel = (t as RigidBody3D).linear_velocity
	elif t is CharacterBody3D:
		vel = (t as CharacterBody3D).velocity
	else:
		var pos := n3.global_position
		vel = (pos - _last_pos) / maxf(delta, 0.0001) if _have_last else Vector3.ZERO
		_last_pos = pos
	if not _have_last:
		_last_vel = vel
		_last_pos = n3.global_position
		_have_last = true
		return Vector2.ZERO
	var acc := (vel - _last_vel) / maxf(delta, 0.0001)
	_last_vel = vel
	var b := n3.global_transform.basis
	return Vector2(acc.dot(b.x.normalized()), acc.dot(-b.z.normalized())) / G


# ---------------------------------------------------------------- 送信
func _process(delta: float) -> void:
	if state == State.OFF:
		return
	var now := Time.get_ticks_msec()
	if transport == Transport.DIRECT_UDP:
		_send_tick(delta)                   # コンソールは使わない
		return
	if state == State.IDLE:
		if now >= _retry_at_ms:
			_start_connect()
		return

	_tcp.poll()
	var st := _tcp.get_status()
	if st == StreamPeerTCP.STATUS_ERROR or st == StreamPeerTCP.STATUS_NONE:
		_drop("connection closed")
		return
	if st == StreamPeerTCP.STATUS_CONNECTING:
		if now - _last_reply_ms > int(REPLY_TIMEOUT_SEC * 1000.0):
			_drop("connect timeout")
		return
	if state == State.CONNECTING:
		var token := _read_token()
		if token == "":
			_drop("no auth token")
			return
		state = State.AUTH
		_ok_needed = 2                      # バナーの OK と auth の OK
		_last_reply_ms = now
		_put("auth " + token)

	_read_replies()
	if state == State.OFF or state == State.IDLE:
		return
	if _inflight > 0 and now - _last_reply_ms > int(REPLY_TIMEOUT_SEC * 1000.0):
		_drop("no reply from emulator")
		return
	if state != State.READY:
		return
	if transport == Transport.EMU_UDP:
		if not _redir_ready:
			# エミュレーターの UDP 転送（ホスト 47474 → 端末 47474）。すでにあれば KO が返るだけ。
			_put("redir add udp:%d:%d" % [udp_port, NET_PORT])
			_redir_ready = true
			print("[gflow] emulator UDP redirect %d -> %d" % [udp_port, NET_PORT])
		_send_tick(delta)
		return

	_send_acc += delta
	var interval := 1.0 / SEND_HZ
	if _send_acc < interval:
		return
	_send_acc = fmod(_send_acc, interval)
	if _inflight >= MAX_INFLIGHT:
		return                              # エミュレーターが追いつくまで間引く
	_put("sensor set acceleration %.3f:%.3f:%.3f" % [current_g.x * G, current_g.y * G, G])


## UDP で G を送る（30 Hz）
func _send_tick(delta: float) -> void:
	_send_acc += delta
	var interval := 1.0 / SEND_HZ
	if _send_acc < interval:
		return
	_send_acc = fmod(_send_acc, interval)
	_udp.put_packet(("G %.4f %.4f\n" % [current_g.x, current_g.y]).to_utf8_buffer())


func _start_connect() -> void:
	_tcp = StreamPeerTCP.new()
	_rx = ""
	_inflight = 0
	if _tcp.connect_to_host(host, port) != OK:
		_drop("connect failed")
		return
	state = State.CONNECTING
	_last_reply_ms = Time.get_ticks_msec()


func _put(line: String) -> void:
	if _tcp.put_data((line + "\n").to_utf8_buffer()) != OK:
		_drop("send failed")
		return
	if state == State.READY:
		_inflight += 1


func _read_replies() -> void:
	var n := _tcp.get_available_bytes()
	if n <= 0:
		return
	var res := _tcp.get_data(n)
	if res[0] != OK:
		_drop("receive failed")
		return
	_rx += (res[1] as PackedByteArray).get_string_from_utf8()
	var lines := _rx.split("\n")
	_rx = lines[lines.size() - 1]           # 改行で終わっていない残り
	for i in lines.size() - 1:
		var line := lines[i].strip_edges()
		if line == "OK":
			_on_ok()
		elif line.begins_with("KO"):
			if state == State.AUTH:
				push_warning("[gflow] emulator console rejected auth: " + line)
				_drop("auth rejected")
				return
			_inflight = maxi(_inflight - 1, 0)
			_last_reply_ms = Time.get_ticks_msec()


func _on_ok() -> void:
	_last_reply_ms = Time.get_ticks_msec()
	if state == State.AUTH:
		_ok_needed -= 1
		if _ok_needed <= 0:
			state = State.READY
			_inflight = 0
			print("[gflow] connected to emulator console %s:%d" % [host, port])
	else:
		_inflight = maxi(_inflight - 1, 0)


func _drop(reason: String) -> void:
	if state == State.READY:
		print("[gflow] disconnected (%s), retrying" % reason)
	_tcp.disconnect_from_host()
	state = State.IDLE
	_redir_ready = false
	_inflight = 0
	_retry_at_ms = Time.get_ticks_msec() + int(RETRY_SEC * 1000.0)


func _read_token() -> String:
	var home := OS.get_environment("USERPROFILE")
	if home == "":
		home = OS.get_environment("HOME")
	var path := home.path_join(".emulator_console_auth_token")
	if not FileAccess.file_exists(path):
		if not _warned_token:
			push_warning("[gflow] %s not found. Start the emulator once to create it." % path)
			_warned_token = true
		return ""
	return FileAccess.get_file_as_string(path).strip_edges()


func _exit_tree() -> void:
	if uses_udp() and state != State.OFF:
		_udp.put_packet("G 0 0\n".to_utf8_buffer())
		_udp.close()
	if state == State.READY and transport == Transport.CONSOLE:
		# 静止状態に戻してから切る（G FLOW のボールが最後の G のまま残らないように）
		_tcp.put_data(("sensor set acceleration 0:0:%.3f\nquit\n" % G).to_utf8_buffer())
	_tcp.disconnect_from_host()
