package com.aniket.melodify.app.widget.wave

import androidx.annotation.LayoutRes
import androidx.annotation.StringRes
import com.aniket.melodify.app.R

enum class WaveWidgetKind(
    @LayoutRes val layoutRes: Int,
    @StringRes val descriptionRes: Int,
    val targetCellWidth: Int,
    val targetCellHeight: Int,
) {
    STRIP(R.layout.widget_wave_strip, R.string.wave_widget_strip_description, 4, 1),
    GLASS(R.layout.widget_wave_glass, R.string.wave_widget_glass_description, 2, 2),
    CIRCULAR(R.layout.widget_wave_circular, R.string.wave_widget_circular_description, 2, 2),
    LIBRARY(R.layout.widget_wave_library, R.string.wave_widget_library_description, 4, 2),
}
