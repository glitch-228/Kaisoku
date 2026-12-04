package org.koitharu.kotatsu.reader.domain

data class UpscaleConfig(val strength: Int = 75, val passes: Int = 0, val threshold: Float = 1.5f, val smoothingPasses: Int = 0)
