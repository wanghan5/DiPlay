package com.shilapi.xcertplay

import java.lang.reflect.Modifier

/** Only expose unambiguous stream constants the firmware makes publicly readable. */
internal fun publicAudioStreamNames(manager: Class<*>): Map<Int, String> {
    val fields = runCatching { manager.fields }.getOrNull() ?: return emptyMap()
    return fields.mapNotNull { field ->
        if (!field.name.startsWith("STREAM_") || field.type != Int::class.javaPrimitiveType ||
            !Modifier.isStatic(field.modifiers) || !Modifier.isFinal(field.modifiers)
        ) return@mapNotNull null
        val id = runCatching { field.getInt(null) }.getOrNull() ?: return@mapNotNull null
        id to field.name.removePrefix("STREAM_").replace('_', ' ')
    }.groupBy({ it.first }, { it.second })
        .mapNotNull { (id, names) -> names.singleOrNull()?.let { id to it } }
        .toMap()
}
