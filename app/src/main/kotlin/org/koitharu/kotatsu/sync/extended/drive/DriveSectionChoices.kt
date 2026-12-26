package org.koitharu.kotatsu.sync.extended.drive

import android.content.res.Resources
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.sync.drive.DriveContentSection

/** Keep persisted namespace IDs paired with their labels independently of protocol iteration order. */
internal class DriveSectionChoices(resources: Resources) {
    private val additional = linkedMapOf(
        "chapter_reads_v1" to R.string.extended_drive_chapters,
        "tracker_links_v1" to R.string.extended_drive_links,
        "metadata_overrides_v1" to R.string.extended_drive_metadata,
        "remote_libraries_v1" to R.string.extended_drive_libraries,
        "foreign_import_state_v1" to R.string.extended_drive_imports,
    )
    val keys = resources.getStringArray(R.array.drive_content_section_values).toList() + additional.keys
    val labels = resources.getStringArray(R.array.drive_content_sections).toList() +
        additional.values.map { resources.getString(R.string.drive_extra_name, resources.getString(it)) }

    fun selected(basic: Set<DriveContentSection>, config: ExtendedDriveConfiguration, owner: String?): MutableSet<String> =
        basic.mapTo(linkedSetOf()) { it.name }.apply {
            if (owner != null && config.enabled && config.permissionId == owner) addAll(config.namespaces)
        }
}
