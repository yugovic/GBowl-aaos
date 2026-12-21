package jp.yogilab.marug.vehicle

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader

/** Exactly one v1 JSON object per UDP datagram. No reflection or JSON coercion. */
internal sealed interface SonnetMessage {
    data class Hello(val compatible: Boolean, val gpsPlaceholder: Boolean?) : SonnetMessage
    data class Frame(
        val seq: Long,
        val ms: Long,
        val full: Boolean,
        val signals: Map<String, Any?>,
    ) : SonnetMessage

    companion object {
        fun decode(text: String): SonnetMessage? {
            if (text.length > 2048) return null
            return try {
                JsonReader(StringReader(text)).use { r ->
                    r.strictness = Strictness.STRICT
                    r.setNestingLimit(12)
                    r.message()
                }
            } catch (_: IOException) {
                null // truncated or malformed JSON
            } catch (_: IllegalStateException) {
                null // unexpected token
            } catch (_: IllegalArgumentException) {
                null // duplicate field
            }
        }

        private fun JsonReader.message(): SonnetMessage? {
            var type: String? = null
            var version: Long? = null
            var seq: Long? = null
            var ms: Long? = null
            var full: Boolean? = null
            var sig: Map<String, Any?>? = null
            var frame: String? = null
            var schema: Long? = null
            var placeholder: Boolean? = null
            members { key ->
                when (key) {
                    "t" -> type = scalar() as? String
                    "v" -> version = integer()
                    "seq" -> seq = integer()
                    "ms" -> ms = integer()
                    "full" -> full = scalar() as? Boolean
                    "sig" -> {
                        val data = mutableMapOf<String, Any?>()
                        members { name -> data[name] = scalar() }
                        sig = data
                    }
                    "schema" -> schema = integer()
                    "frame" -> frame = scalar() as? String
                    "gps_origin" -> members { name ->
                        if (name == "placeholder") placeholder = scalar() as? Boolean else skipValue()
                    }
                    // src.real means a Godot property. It can never promote SIM to a car.
                    else -> skipValue()
                }
            }
            if (peek() != JsonToken.END_DOCUMENT || version != 1L) return null
            return when (type) {
                "veh_hello" -> Hello(schema == 1L && frame == "aaos_level_xyz", placeholder)
                "veh" -> Frame(
                    seq?.takeIf { it > 0 } ?: return null,
                    ms?.takeIf { it >= 0 } ?: return null,
                    full ?: return null,
                    sig ?: return null,
                )
                else -> null
            }
        }

        private inline fun JsonReader.members(read: (String) -> Unit) {
            beginObject()
            val keys = hashSetOf<String>()
            while (hasNext()) {
                val name = nextName()
                require(keys.add(name))
                read(name)
            }
            endObject()
        }

        private fun JsonReader.integer(): Long? =
            if (peek() == JsonToken.NUMBER) nextString().toLongOrNull() else { skipValue(); null }

        private fun JsonReader.scalar(): Any? = when (peek()) {
            JsonToken.NUMBER -> nextString().toDoubleOrNull()?.takeIf { it.isFinite() }
            JsonToken.STRING -> nextString()
            JsonToken.BOOLEAN -> nextBoolean()
            else -> { skipValue(); null }
        }
    }
}
