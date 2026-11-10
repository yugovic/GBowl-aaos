@tool
extends EditorPlugin
## プラグインを有効にすると autoload「GFlowLink」を登録する（無効にすると外す）。

const AUTOLOAD := "GFlowLink"


func _enable_plugin() -> void:
	add_autoload_singleton(AUTOLOAD, "res://addons/gflow_link/gflow_link.gd")


func _disable_plugin() -> void:
	remove_autoload_singleton(AUTOLOAD)
