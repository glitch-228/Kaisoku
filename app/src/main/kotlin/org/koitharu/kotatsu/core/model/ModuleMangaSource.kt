@file:OptIn(org.koitharu.kotatsu.parsers.InternalParsersApi::class)
package org.koitharu.kotatsu.core.model

import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.modules.api.SourceDescriptor

/** Equality is the durable source ID; a refreshed descriptor does not create another library identity. */
class ModuleMangaSource(val descriptor: SourceDescriptor) : MangaSource {
    override val name get() = descriptor.id
    override fun equals(other: Any?) = other is ModuleMangaSource && other.name == name
    override fun hashCode() = name.hashCode()
    override fun toString() = name
}
